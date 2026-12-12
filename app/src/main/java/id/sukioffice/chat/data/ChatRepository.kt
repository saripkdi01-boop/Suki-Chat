package id.sukioffice.chat.data

import android.content.Context
import id.sukioffice.chat.data.RelayClient
import id.sukioffice.chat.data.RelayState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatMessage(
    val role: String,
    val text: String,
    val time: Long,
    val senderName: String = "",
    val audioPath: String = "",
    // URL gambar lampiran agen (dari field imageUrl agent_message relay).
    val imageUrl: String = ""
)

class ChatRepository(
    private val context: Context,
    private val store: AgentStore,
    private val secure: SecureStore,
    private val relayClient: RelayClient,
    private val relayStore: RelayStore
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val file = File(context.filesDir, "chat_history.json")
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    // Draf jawaban yang sedang di-stream dari relay (per messageId) — tampil
    // sebagai bubble "mengetik" sampai balasan penuh tiba.
    private val _streaming = MutableStateFlow<Map<String, ChatMessage>>(emptyMap())
    val streaming: StateFlow<Map<String, ChatMessage>> = _streaming.asStateFlow()
    // Pesan yang di-pin (ala Telegram): disimpan terpisah supaya tetap ada
    // walau riwayat dibersihkan.
    private val pinnedFile = File(context.filesDir, "pinned_messages.json")
    private val _pinned = MutableStateFlow<List<ChatMessage>>(emptyList())
    val pinned: StateFlow<List<ChatMessage>> = _pinned.asStateFlow()
    // Status terakhir jalur A2A (beta) — tampil di Pengaturan Relay.
    private val _lastA2aStatus = MutableStateFlow("belum pernah dipakai")
    val lastA2aStatus: StateFlow<String> = _lastA2aStatus.asStateFlow()
    private var saveJob: Job? = null

    // ID pesan yang sedang menunggu balasan lewat relay.
    private val pendingRelay =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    // ID semua agent_message yang sudah ditampilkan (balasan owner maupun
    // broadcast otomatis) — supaya tiap pesan tampil tepat satu kali.
    private val seenMessageIds =
        java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    init {
        scope.launch {
            // 1. Muat riwayat + pin lokal dulu (sebelum minta apa pun ke relay).
            if (file.exists()) {
                runCatching { deserialize(file.readText()) }
                    .onSuccess { _messages.value = it }
            }
            if (pinnedFile.exists()) {
                runCatching { deserialize(pinnedFile.readText()) }
                    .onSuccess { _pinned.value = it }
            }
            // 2. Bila riwayat lokal kosong (mis. setelah install ulang),
            //    minta riwayat permanen dari database relay saat terhubung.
            var historyRequested = false
            relayClient.state.collect { state ->
                if (state is RelayState.Connected && !historyRequested &&
                    _messages.value.isEmpty()
                ) {
                    historyRequested = true
                    relayClient.sendHistoryRequest(100)
                }
            }
        }
        // Riwayat permanen dari relay: pulihkan bila lokal masih kosong.
        scope.launch {
            relayClient.incomingHistory.collect { rows ->
                if (_messages.value.isEmpty() && rows.isNotEmpty()) {
                    _messages.value = rows.takeLast(100)
                    save()
                }
            }
        }
        // Pin permanen dari relay: relay menang bila ada; bila relay kosong,
        // unggah pin lokal supaya tersimpan di server.
        scope.launch {
            relayClient.incomingPins.collect { pins ->
                if (pins.isEmpty()) {
                    _pinned.value.forEach { relayClient.sendPin(it) }
                } else {
                    val merged = (pins + _pinned.value)
                        .distinctBy { Triple(it.time, it.text, it.senderName) }
                        .takeLast(20)
                    if (merged != _pinned.value) {
                        _pinned.value = merged
                        savePinned()
                    }
                }
            }
        }
        // Balasan agen yang datang lewat relay (asinkron) masuk ke riwayat.
        scope.launch {
            relayClient.incoming.collect { msg ->
                when (msg.type) {
                    "agent_message_chunk" -> {
                        if (msg.chunk.isNotBlank()) {
                            val name = AgentRegistry.agents.find { it.id == msg.agentId }?.name.orEmpty()
                            // update {} atomik (grok-4.7): baca + tulis dalam
                            // satu CAS loop, supaya chunk tidak hilang bila
                            // timeout 60 detik menghapus draf di saat bersamaan.
                            _streaming.update { current ->
                                val prev = current[msg.messageId]
                                val updated = if (prev != null) {
                                    prev.copy(text = prev.text + msg.chunk)
                                } else {
                                    ChatMessage("assistant", msg.chunk, System.currentTimeMillis(), name)
                                }
                                current + (msg.messageId to updated)
                            }
                        }
                    }
                    "agent_message" -> {
                        _streaming.update { it - msg.messageId }
                        if (msg.text.isNotBlank()) {
                            val name = AgentRegistry.agents.find { it.id == msg.agentId }?.name.orEmpty()
                            // Satu set dedup untuk SEMUA agent_message (balasan ke
                            // pesan owner maupun broadcast otomatis/SOP/Mode Otomatis):
                            // tiap messageId tampil tepat satu kali. pendingRelay
                            // tetap dilepas supaya timeout 60 detik tidak ikut
                            // mengirim pesan "tidak menjawab".
                            if (seenMessageIds.add(msg.messageId)) {
                                pendingRelay.remove(msg.messageId)
                                // Balasan mode "Semua agen" membawa replyTo =
                                // ID permintaan asalnya; balasan pertama yang
                                // tiba membatalkan timeout 60 detik.
                                if (msg.replyTo.isNotBlank()) pendingRelay.remove(msg.replyTo)
                                if (seenMessageIds.size > 500) seenMessageIds.clear()
                                append(
                                    ChatMessage(
                                        "assistant",
                                        msg.text,
                                        System.currentTimeMillis(),
                                        name,
                                        imageUrl = msg.imageUrl
                                    )
                                )
                            }
                        }
                    }
                    "error" -> {
                        _streaming.update { it - msg.messageId }
                        if (pendingRelay.remove(msg.messageId)) {
                            append(
                                ChatMessage(
                                    "assistant",
                                    "Maaf, relay gagal: ${msg.text}",
                                    System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    suspend fun send(userText: String, agentId: String = "mario"): Result<Unit> {
        val agent = AgentRegistry.agents.find { it.id == agentId }
            ?: AgentRegistry.agents.first { it.id == "mario" }
        append(ChatMessage("user", userText, System.currentTimeMillis()))
        // Jalur 1 — A2A (Agent2Agent v1.0.1, beta): bila saklar "Pakai A2A"
        // hidup dan RELAY_URL terisi, pesan dikirim lewat HTTP JSON-RPC +
        // SSE ke /a2a/<agen>. Gagal → pesan error di riwayat, TANPA
        // fallback diam-diam ke WebSocket (supaya kegagalan A2A terlihat,
        // bukan tertutup jalur lama). Relay juga harus A2A_ENABLED=true.
        if (store.a2aEnabled.first()) {
            val relayUrl = relayStore.relayUrl.first().trim()
            if (relayUrl.isNotBlank()) {
                return sendViaA2a(userText, agent)
            }
        }
        // Jalur 2 — relay terhubung (WebSocket): pesan diteruskan ke agen
        // yang dipilih lewat relay, balasan masuk lewat kolektor incoming
        // dan ditambahkan saat tiba. (API key Dahono dipegang relay di
        // server, bukan aplikasi.)
        if (relayClient.state.value is RelayState.Connected) {
            val messageId = "m-${System.currentTimeMillis()}"
            pendingRelay.add(messageId)
            if (relayClient.sendChat(agent.id, userText, messageId)) {
                scope.launch {
                    delay(60_000L)
                    if (pendingRelay.remove(messageId)) {
                        _streaming.update { it - messageId }
                        append(
                            ChatMessage(
                                "assistant",
                                "Maaf, ${agent.name} tidak menjawab dalam 60 detik. " +
                                    "Coba lagi, atau putuskan relay di Pengaturan.",
                                System.currentTimeMillis()
                            )
                        )
                    }
                }
                return Result.success(Unit)
            }
            pendingRelay.remove(messageId)
            // sendChat gagal (socket putus di tengah jalan) — lanjut ke jalur langsung.
        }
        // Jalur 3 — langsung ke Dahono (tanpa relay).
        val apiKey = secure.getApiKey()?.trim().orEmpty()
        if (apiKey.isBlank()) {
            append(
                ChatMessage(
                    "assistant",
                    "Maaf, API key belum diatur di Pengaturan",
                    System.currentTimeMillis()
                )
            )
            return Result.failure(IllegalStateException("API key belum diatur di Pengaturan"))
        }
        val baseUrl = store.baseUrl.first()
        val model = store.selectedModel.first()
        val history = _messages.value.map { it.role to it.text }
        val result = JerouterClient(baseUrl, apiKey)
            .chat(model, systemPrompt(agent), history, 1500)
        result
            .onSuccess { append(ChatMessage("assistant", it, System.currentTimeMillis(), agent.name)) }
            .onFailure {
                val reason = it.message ?: it.javaClass.simpleName
                append(ChatMessage("assistant", "Maaf, gagal menghubungi model: $reason", System.currentTimeMillis()))
            }
        return result.map { }
    }

    /** Jalur A2A: kirim lewat HTTP JSON-RPC + SSE ke /a2a/<agen> (beta).
     * Balasan streaming (snapshot task terakumulasi) masuk ke draf
     * _streaming (bubble "mengetik"), pesan final masuk riwayat.
     * Timeout 120 detik — sama dengan batas otak relay. Gagal → pesan
     * error di riwayat + Result.failure, tanpa fallback ke WebSocket. */
    private suspend fun sendViaA2a(userText: String, agent: Agent): Result<Unit> {
        val httpBase = httpBaseFromRelayUrl(relayStore.relayUrl.first())
        if (httpBase.isBlank()) {
            val msg = "Maaf, RELAY_URL kosong — A2A butuh URL relay di Pengaturan."
            append(ChatMessage("assistant", msg, System.currentTimeMillis()))
            _lastA2aStatus.value = "gagal: RELAY_URL kosong"
            return Result.failure(IllegalStateException(msg))
        }
        val messageId = "a2a-${System.currentTimeMillis()}"
        _streaming.update { it + (messageId to ChatMessage("assistant", "", System.currentTimeMillis(), agent.name)) }
        _lastA2aStatus.value = "mengirim ke ${agent.name}…"
        return try {
            val client = A2aClient(httpBase + "/a2a", agent.id)
            val task = withTimeout(120_000L) {
                client.sendStreamingMessage(userText) { snapshot ->
                    val current = snapshot.artifacts.flatMap { it.partsText }.joinToString("").trim()
                    if (current.isNotBlank()) {
                        _streaming.update { map ->
                            map + (messageId to ChatMessage("assistant", current, System.currentTimeMillis(), agent.name))
                        }
                    }
                    _lastA2aStatus.value = "task ${snapshot.id}: ${snapshot.state}"
                }
            }
            _streaming.update { it - messageId }
            val finalText = task.artifacts.flatMap { it.partsText }.joinToString("").trim()
            if (finalText.isNotBlank()) {
                append(ChatMessage("assistant", finalText, System.currentTimeMillis(), agent.name))
            }
            _lastA2aStatus.value = "task ${task.id}: ${task.state}"
            Result.success(Unit)
        } catch (e: Exception) {
            _streaming.update { it - messageId }
            val reason = e.message ?: e.javaClass.simpleName
            append(
                ChatMessage(
                    "assistant",
                    "Maaf, A2A gagal: $reason",
                    System.currentTimeMillis()
                )
            )
            _lastA2aStatus.value = "gagal: $reason"
            Result.failure(e)
        }
    }

    /** ws://host:8787 → http://host:8787 ; wss:// → https:// ; buang slash akhir. */
    private fun httpBaseFromRelayUrl(relayUrl: String): String {
        var base = relayUrl.trim()
        if (base.startsWith("ws://")) base = "http://" + base.removePrefix("ws://")
        else if (base.startsWith("wss://")) base = "https://" + base.removePrefix("wss://")
        else if (!base.startsWith("http://") && !base.startsWith("https://")) base = "http://$base"
        return base.trimEnd('/')
    }

    /** Kirim pesan owner ke SEMUA 20 agen lewat relay (mode "Semua agen").
     * Balasan tiap agen masuk lewat kolektor incoming sebagai agent_message
     * (dengan replyTo = ID permintaan ini) dan tampil di feed dengan label
     * nama. Tanpa relay, mode ini tidak bisa jalan — tidak ada jalur
     * langsung ke Dahono untuk 20 agen sekaligus. */
    suspend fun sendAll(userText: String): Result<Unit> {
        append(ChatMessage("user", userText, System.currentTimeMillis()))
        if (relayClient.state.value is RelayState.Connected) {
            val messageId = "a-${System.currentTimeMillis()}"
            pendingRelay.add(messageId)
            if (relayClient.sendChatAll(userText, messageId)) {
                scope.launch {
                    delay(60_000L)
                    if (pendingRelay.remove(messageId)) {
                        _streaming.update { it - messageId }
                        append(
                            ChatMessage(
                                "assistant",
                                "Maaf, tidak ada agen yang menjawab dalam 60 detik. " +
                                    "Coba lagi, atau putuskan relay di Pengaturan.",
                                System.currentTimeMillis()
                            )
                        )
                    }
                }
                return Result.success(Unit)
            }
            pendingRelay.remove(messageId)
            // sendChatAll gagal (socket putus di tengah jalan) — beri tahu owner.
        }
        append(
            ChatMessage(
                "assistant",
                "Maaf, mode Semua agen butuh relay yang terhubung. Periksa RELAY_URL di Pengaturan.",
                System.currentTimeMillis()
            )
        )
        return Result.failure(IllegalStateException("Relay belum terhubung"))
    }

    fun clearHistory() {
        _messages.value = emptyList()
        save()
    }

    /** Pin: samakan pesan dari waktu + teks + pengirim (ChatMessage tanpa ID). */
    private fun sameMessage(a: ChatMessage, b: ChatMessage): Boolean =
        a.time == b.time && a.text == b.text && a.senderName == b.senderName

    fun isPinned(message: ChatMessage): Boolean =
        _pinned.value.any { sameMessage(it, message) }

    /** Sematkan pesan ke daftar pin (maks 20, yang lama tetap di bawah). */
    fun pinMessage(message: ChatMessage) {
        if (isPinned(message)) return
        _pinned.value = (_pinned.value + message).takeLast(20)
        savePinned()
        // Teruskan ke relay supaya pin tersimpan permanen di server.
        relayClient.sendPin(message)
    }

    fun unpinMessage(message: ChatMessage) {
        _pinned.value = _pinned.value.filterNot { sameMessage(it, message) }
        savePinned()
        relayClient.sendUnpin(message)
    }

    private fun savePinned() {
        scope.launch {
            runCatching { pinnedFile.writeText(serialize(_pinned.value)) }
        }
    }

    /** Tambah bubble pesan suara owner (audio lokal, bisa diputar). */
    fun addVoiceMessage(audioPath: String) {
        append(ChatMessage("user", "Pesan suara", System.currentTimeMillis(), "", audioPath))
    }

    /** Teruskan pilihan obrolan otomatis ke relay (default hidup di relay). */
    fun setAutoChat(enabled: Boolean) {
        relayClient.sendAutoChat(enabled)
    }

    private fun systemPrompt(agent: Agent): String {
        return "Kamu adalah ${agent.name}, ${agent.role} di Suki Office. ${agent.persona} Jawab singkat berbahasa Indonesia."
    }

    private fun append(message: ChatMessage) {
        _messages.value = (_messages.value + message).takeLast(100)
        save()
    }

    private fun save() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(250)
            runCatching { file.writeText(serialize(_messages.value)) }
        }
    }

    private fun serialize(list: List<ChatMessage>): String {
        val array = JSONArray()
        list.forEach { m ->
            array.put(JSONObject().put("role", m.role).put("text", m.text).put("time", m.time).put("sender", m.senderName).put("audio", m.audioPath).put("image", m.imageUrl))
        }
        return array.toString()
    }

    private fun deserialize(raw: String): List<ChatMessage> {
        val array = JSONArray(raw)
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { o ->
                ChatMessage(
                    role = o.optString("role", "user"),
                    text = o.optString("text"),
                    time = o.optLong("time", 0L),
                    senderName = o.optString("sender", ""),
                    audioPath = o.optString("audio", ""),
                    imageUrl = o.optString("image", "")
                )
            }
        }.takeLast(100)
    }
}
