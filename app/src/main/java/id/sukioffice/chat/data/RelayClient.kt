package id.sukioffice.chat.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Pesan yang datang dari relay. `type` mengikuti protokol relay:
 * "agent_message" (balasan agen), "agent_message_chunk" (potongan jawaban
 * streaming), "agent_typing", "agents_status", "error", "pong".
 * Untuk "agent_message", [agentId]/[text]/[messageId] terisi; untuk tipe lain
 * bisa kosong dan [type]-lah yang dibaca. [replyTo] hanya terisi pada
 * balasan mode "Semua agen": ID permintaan chat_all yang dijawab pesan ini.
 * [imageUrl] terisi bila balasan agen memuat gambar Markdown
 * `![ket](url)` — relay mengekstrak URL gambar pertamanya.
 * [chunk] terisi pada "agent_message_chunk": potongan jawaban streaming.
 */
data class RelayMessage(
    val agentId: String,
    val text: String,
    val messageId: String,
    val type: String,
    val replyTo: String = "",
    val imageUrl: String = "",
    val chunk: String = ""
)

sealed interface RelayState {
    data object Disconnected : RelayState
    data object Connecting : RelayState
    data object Connected : RelayState
    data class Failed(val message: String) : RelayState
}

/**
 * Client WebSocket ke Suki Relay (tanpa dependensi baru — OkHttp sudah ada).
 * Auto-reconnect dengan backoff, maks 5 percobaan (1s, 2s, 4s, 8s, 16s);
 * setelah itu berhenti di [RelayState.Failed] sampai [connect] dipanggil lagi.
 * Kirim manual ("Hubungkan") me-reset hitungan percobaan.
 */
class RelayClient {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // koneksi long-lived; tanpa read timeout
        .build()

    private val _state = MutableStateFlow<RelayState>(RelayState.Disconnected)
    val state: StateFlow<RelayState> = _state.asStateFlow()

    private val _incoming = MutableSharedFlow<RelayMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<RelayMessage> = _incoming.asSharedFlow()

    // Daftar pin + riwayat permanen dari relay (database server).
    private val _incomingPins = MutableSharedFlow<List<ChatMessage>>(extraBufferCapacity = 4)
    val incomingPins: SharedFlow<List<ChatMessage>> = _incomingPins.asSharedFlow()
    private val _incomingHistory = MutableSharedFlow<List<ChatMessage>>(extraBufferCapacity = 4)
    val incomingHistory: SharedFlow<List<ChatMessage>> = _incomingHistory.asSharedFlow()

    /** Nama Owner pengendali, dikirim sebagai label pengirim ke relay. */
    var senderNameProvider: () -> String = { "Owner" }

    private var socket: WebSocket? = null
    private var url: String = ""
    private var reconnectAttempts = 0
    private var wantConnection = false

    fun connect(url: String) {
        this.url = url.trim()
        wantConnection = true
        reconnectAttempts = 0
        if (this.url.isBlank()) {
            _state.value = RelayState.Failed("URL relay belum diisi di Pengaturan")
            return
        }
        openSocket()
    }

    fun disconnect() {
        wantConnection = false
        reconnectAttempts = 0
        socket?.close(1000, "ditutup pengguna")
        socket = null
        _state.value = RelayState.Disconnected
    }

    /** Kirim chat ke satu agen lewat relay. False bila socket belum terhubung. */
    fun sendChat(agentId: String, text: String, messageId: String): Boolean {
        val ws = socket ?: return false
        val payload = JSONObject()
            .put("type", "chat")
            .put("agentId", agentId)
            .put("text", text)
            .put("messageId", messageId)
            .put("senderRole", "owner")
            .put("senderName", senderNameProvider())
            .toString()
        return ws.send(payload)
    }

    /** Kirim chat ke SEMUA 20 agen lewat relay (mode "Semua agen"). False bila socket belum terhubung. */
    fun sendChatAll(text: String, messageId: String): Boolean {
        val ws = socket ?: return false
        val payload = JSONObject()
            .put("type", "chat_all")
            .put("text", text)
            .put("messageId", messageId)
            .put("senderRole", "owner")
            .put("senderName", senderNameProvider())
            .toString()
        return ws.send(payload)
    }

    /** Hidupkan/matikan obrolan otomatis antar agen di relay. False bila socket belum terhubung. */
    fun sendAutoChat(enabled: Boolean): Boolean {
        val ws = socket ?: return false
        val payload = JSONObject()
            .put("type", "auto_chat")
            .put("enabled", enabled)
            .toString()
        return ws.send(payload)
    }

    /** Minta riwayat permanen dari database relay (dipakai bila riwayat lokal kosong). */
    fun sendHistoryRequest(limit: Int = 100): Boolean {
        val ws = socket ?: return false
        return ws.send(JSONObject().put("type", "history").put("limit", limit).toString())
    }

    /** Teruskan pin/unpin ke relay supaya tersimpan permanen di server. */
    fun sendPin(message: ChatMessage): Boolean {
        val ws = socket ?: return false
        return ws.send(
            JSONObject()
                .put("type", "pin")
                .put("message", messageToJson(message))
                .toString()
        )
    }

    fun sendUnpin(message: ChatMessage): Boolean {
        val ws = socket ?: return false
        return ws.send(
            JSONObject()
                .put("type", "unpin")
                .put("message", messageToJson(message))
                .toString()
        )
    }

    /** Minta relay menjalankan backup sekarang (Lapis 1 VPS + Lapis 2 Drive). */
    fun sendBackupRequest(): Boolean {
        val ws = socket ?: return false
        return ws.send(JSONObject().put("type", "backup").toString())
    }

    private fun messageToJson(m: ChatMessage): JSONObject =
        JSONObject()
            .put("agentId", "")
            .put("senderName", m.senderName)
            .put("text", m.text)
            .put("imageUrl", m.imageUrl)
            .put("time", m.time)

    private fun openSocket() {
        if (!wantConnection) return
        _state.value = RelayState.Connecting
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectAttempts = 0
                _state.value = RelayState.Connected
                webSocket.send(
                    JSONObject().put("type", "hello").put("role", "app")
                        .put("senderRole", "owner")
                        .put("senderName", senderNameProvider())
                        .toString()
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val obj = JSONObject(text)
                    val type = obj.optString("type")
                    // Daftar pin / riwayat permanen: bentuknya array, bukan
                    // satu pesan — diteruskan lewat flow khusus.
                    if (type == "pins") {
                        _incomingPins.tryEmit(parseMessages(obj.optJSONArray("pins")))
                        return@runCatching
                    }
                    if (type == "history") {
                        _incomingHistory.tryEmit(parseMessages(obj.optJSONArray("messages")))
                        return@runCatching
                    }
                    val msg = RelayMessage(
                        agentId = obj.optString("agentId"),
                        text = obj.optString("text"),
                        messageId = obj.optString("messageId"),
                        type = type,
                        replyTo = obj.optString("replyTo"),
                        imageUrl = obj.optString("imageUrl"),
                        chunk = obj.optString("chunk")
                    )
                    _incoming.tryEmit(msg)
                    // "error" dari relay HANYA berarti satu pesan gagal (mis. otak
                    // tidak menjawab) — koneksi tetap hidup, jadi state tidak diubah.
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socket = null
                if (wantConnection) scheduleReconnect("ditutup ($code $reason)")
                else _state.value = RelayState.Disconnected
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socket = null
                if (wantConnection) scheduleReconnect(t.message ?: "koneksi gagal")
                else _state.value = RelayState.Failed(t.message ?: "koneksi gagal")
            }
        })
    }

    /** Parse array pesan relay (pins/history) menjadi ChatMessage. */
    private fun parseMessages(array: JSONArray?): List<ChatMessage> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { o ->
                val agentId = o.optString("agentId")
                ChatMessage(
                    role = if (agentId.isNotBlank()) "assistant" else o.optString("role", "assistant"),
                    text = o.optString("text"),
                    time = o.optLong("time", 0L),
                    senderName = o.optString("senderName", o.optString("sender", "")),
                    imageUrl = o.optString("imageUrl", "")
                )
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (!wantConnection) return
        if (reconnectAttempts >= 5) {
            _state.value = RelayState.Failed("Relay tidak terjangkau setelah 5 percobaan: $reason")
            return
        }
        val waitMs = 1000L shl reconnectAttempts // 1s, 2s, 4s, 8s, 16s
        reconnectAttempts++
        _state.value = RelayState.Connecting
        scope.launch {
            delay(waitMs)
            if (wantConnection) openSocket()
        }
    }
}
