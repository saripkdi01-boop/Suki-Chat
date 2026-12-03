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
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatMessage(val role: String, val text: String, val time: Long)

class ChatRepository(
    private val context: Context,
    private val store: AgentStore,
    private val secure: SecureStore,
    private val relayClient: RelayClient
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val file = File(context.filesDir, "chat_history.json")
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private var saveJob: Job? = null

    // ID pesan yang sedang menunggu balasan lewat relay.
    private val pendingRelay =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    init {
        scope.launch {
            if (file.exists()) {
                runCatching { deserialize(file.readText()) }
                    .onSuccess { _messages.value = it }
            }
        }
        // Balasan agen yang datang lewat relay (asinkron) masuk ke riwayat.
        scope.launch {
            relayClient.incoming.collect { msg ->
                when (msg.type) {
                    "agent_message" -> {
                        if (pendingRelay.remove(msg.messageId) && msg.text.isNotBlank()) {
                            append(ChatMessage("assistant", msg.text, System.currentTimeMillis()))
                        }
                    }
                    "error" -> {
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

    suspend fun send(userText: String): Result<Unit> {
        append(ChatMessage("user", userText, System.currentTimeMillis()))
        // Jalur 1 — relay terhubung: pesan diteruskan ke Mario lewat relay,
        // balasan masuk lewat kolektor incoming dan ditambahkan saat tiba.
        // (API key Jerouter dipegang relay di server, bukan aplikasi.)
        if (relayClient.state.value is RelayState.Connected) {
            val messageId = "m-${System.currentTimeMillis()}"
            pendingRelay.add(messageId)
            if (relayClient.sendChat("mario", userText, messageId)) {
                scope.launch {
                    delay(60_000L)
                    if (pendingRelay.remove(messageId)) {
                        append(
                            ChatMessage(
                                "assistant",
                                "Maaf, relay tidak menjawab dalam 60 detik. " +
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
        // Jalur 2 — langsung ke Jerouter (tanpa relay).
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
            .chat(model, systemPrompt(), history, 1500)
        result
            .onSuccess { append(ChatMessage("assistant", it, System.currentTimeMillis())) }
            .onFailure {
                val reason = it.message ?: it.javaClass.simpleName
                append(ChatMessage("assistant", "Maaf, gagal menghubungi model: $reason", System.currentTimeMillis()))
            }
        return result.map { }
    }

    fun clearHistory() {
        _messages.value = emptyList()
        save()
    }

    private suspend fun systemPrompt(): String {
        val states = store.allAgentStates.first()
        val personas = AgentRegistry.agents
            .filter { states[it.id] == true }
            .joinToString("; ") { it.persona }
        return "Kamu Mario, kepala desainer Suki Office. Persona agen aktif: $personas Jawab singkat berbahasa Indonesia."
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
            array.put(JSONObject().put("role", m.role).put("text", m.text).put("time", m.time))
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
                    time = o.optLong("time", 0L)
                )
            }
        }.takeLast(100)
    }
}
