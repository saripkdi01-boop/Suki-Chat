package id.sukioffice.chat.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Representasi minimal Task A2A v1.0.1.
 *
 * @property id ID task yang dibuat oleh server.
 * @property contextId ID konteks percakapan (opsional).
 * @property state Status lifecycle task dalam format SCREAMING_SNAKE_CASE (mis. `TASK_STATE_COMPLETED`).
 * @property artifacts Daftar artifact hasil kerja agent.
 * @property statusMessage Pesan status terbaru dari `status.message` atau balasan langsung `Message` (opsional).
 */
data class A2aTask(
    val id: String,
    val contextId: String? = null,
    val state: String,
    val artifacts: List<A2aArtifact> = emptyList(),
    val statusMessage: A2aMessage? = null
)

/**
 * Representasi minimal Artifact A2A v1.0.1.
 *
 * @property artifactId ID unik artifact di dalam task.
 * @property name Nama artifact yang dapat dibaca manusia (opsional).
 * @property partsText Kumpulan teks yang diekstrak dari setiap Part di dalam artifact.
 */
data class A2aArtifact(
    val artifactId: String,
    val name: String? = null,
    val partsText: List<String> = emptyList()
)

/**
 * Representasi minimal Message A2A v1.0.1.
 *
 * @property messageId ID unik pesan (UUID dari pengirim).
 * @property role Peran pengirim (`ROLE_USER` atau `ROLE_AGENT`).
 * @property text Gabungan isi teks dari `parts` pesan.
 */
data class A2aMessage(
    val messageId: String,
    val role: String,
    val text: String
)

/**
 * Representasi minimal Agent Card A2A v1.0.1.
 *
 * Field endpoint di v1.0.1 diambil dari `supportedInterfaces[]` (entri pertama yang mendukung
 * binding `JSONRPC`), bukan field top-level `url` milik v0.3 yang sudah usang.
 *
 * @property name Nama agent.
 * @property description Deskripsi kemampuan agent.
 * @property url URL endpoint JSON-RPC terpilih dari `supportedInterfaces`.
 * @property skills Daftar nama/ID skill yang dimiliki agent.
 * @property tenant Nilai tenant routing opsional dari interface terpilih (wajib disalin ke request bila ada).
 * @property streamingSupported Menandakan apakah `capabilities.streaming` bernilai `true`.
 */
data class A2aAgentCard(
    val name: String,
    val description: String,
    val url: String,
    val skills: List<String>,
    val tenant: String? = null,
    val streamingSupported: Boolean = false
)

/**
 * Konstanta status lifecycle Task A2A v1.0.1 (SCREAMING_SNAKE_CASE sesuai `a2a.proto`).
 */
object A2aTaskState {
    const val UNSPECIFIED = "TASK_STATE_UNSPECIFIED"
    const val SUBMITTED = "TASK_STATE_SUBMITTED"
    const val WORKING = "TASK_STATE_WORKING"
    const val INPUT_REQUIRED = "TASK_STATE_INPUT_REQUIRED"
    const val AUTH_REQUIRED = "TASK_STATE_AUTH_REQUIRED"
    const val COMPLETED = "TASK_STATE_COMPLETED"
    const val FAILED = "TASK_STATE_FAILED"
    const val CANCELED = "TASK_STATE_CANCELED"
    const val REJECTED = "TASK_STATE_REJECTED"

    /** Mengembalikan `true` bila task sudah berada pada state terminal dan tidak bisa dilanjutkan. */
    fun isTerminal(state: String): Boolean = when (state) {
        COMPLETED, FAILED, CANCELED, REJECTED -> true
        else -> false
    }
}

/**
 * Exception untuk error protokol A2A, error JSON-RPC 2.0, atau kegagalan respons HTTP/parsing.
 *
 * @property message Pesan error yang dapat dibaca.
 * @property code Kode error JSON-RPC (mis. -32001..-32009, -32601) atau status HTTP/kode internal.
 */
class A2aException(
    override val message: String,
    val code: Int = CODE_UNKNOWN,
    cause: Throwable? = null
) : Exception(message, cause) {

    /** Nama error A2A/JSON-RPC yang berkorespondensi dengan [code]. */
    val errorName: String
        get() = errorNameForCode(code)

    companion object {
        // Kode error spesifik A2A v1.0.1 (-32001 s.d. -32009)
        const val CODE_TASK_NOT_FOUND = -32001
        const val CODE_TASK_NOT_CANCELABLE = -32002
        const val CODE_PUSH_NOTIFICATION_NOT_SUPPORTED = -32003
        const val CODE_UNSUPPORTED_OPERATION = -32004
        const val CODE_CONTENT_TYPE_NOT_SUPPORTED = -32005
        const val CODE_INVALID_AGENT_RESPONSE = -32006
        const val CODE_EXTENDED_AGENT_CARD_NOT_CONFIGURED = -32007
        const val CODE_EXTENSION_SUPPORT_REQUIRED = -32008
        const val CODE_VERSION_NOT_SUPPORTED = -32009

        // Kode error standar JSON-RPC 2.0
        const val CODE_PARSE_ERROR = -32700
        const val CODE_INVALID_REQUEST = -32600
        const val CODE_METHOD_NOT_FOUND = -32601
        const val CODE_INVALID_PARAMS = -32602
        const val CODE_INTERNAL_ERROR = -32603

        const val CODE_UNKNOWN = -1

        /** Memetakan kode error JSON-RPC ke nama error standar A2A v1.0.1. */
        fun errorNameForCode(code: Int): String = when (code) {
            CODE_TASK_NOT_FOUND -> "TaskNotFoundError"
            CODE_TASK_NOT_CANCELABLE -> "TaskNotCancelableError"
            CODE_PUSH_NOTIFICATION_NOT_SUPPORTED -> "PushNotificationNotSupportedError"
            CODE_UNSUPPORTED_OPERATION -> "UnsupportedOperationError"
            CODE_CONTENT_TYPE_NOT_SUPPORTED -> "ContentTypeNotSupportedError"
            CODE_INVALID_AGENT_RESPONSE -> "InvalidAgentResponseError"
            CODE_EXTENDED_AGENT_CARD_NOT_CONFIGURED -> "ExtendedAgentCardNotConfiguredError"
            CODE_EXTENSION_SUPPORT_REQUIRED -> "ExtensionSupportRequiredError"
            CODE_VERSION_NOT_SUPPORTED -> "VersionNotSupportedError"
            CODE_PARSE_ERROR -> "ParseError"
            CODE_INVALID_REQUEST -> "InvalidRequest"
            CODE_METHOD_NOT_FOUND -> "MethodNotFound"
            CODE_INVALID_PARAMS -> "InvalidParams"
            CODE_INTERNAL_ERROR -> "InternalError"
            else -> "UnknownError"
        }
    }
}

/**
 * Client A2A v1.0.1 standalone (JSON-RPC 2.0 + SSE) berbasis OkHttp 4.12.0 dan `org.json`.
 *
 * Semua fungsi jaringan bersifat `suspend` dan dijalankan di [Dispatchers.IO] sehingga aman
 * dipanggil dari main thread Android tanpa ketergantungan Android SDK.
 *
 * Mendukung reconnect SSE otomatis via `SubscribeToTask` + header `Last-Event-ID` dan
 * refresh agent card sekali saat server menjawab HTTP 401 (rilis Suki Chat 2.7.0).
 *
 * @property baseUrl URL dasar server A2A (mis. `https://relay.example.com/a2a`).
 * @property agentSlug Slug agent tujuan (mis. `yoga`); digabung ke [baseUrl] membentuk endpoint.
 * @property apiKey Kunci otorisasi opsional (dikirim via header `Authorization: Bearer` atau header API key dari card).
 */
class A2aClient(
    private val baseUrl: String,
    private val agentSlug: String,
    private val apiKey: String? = null
) {
    private val endpoint: String = buildEndpoint(baseUrl, agentSlug)
    private val requestIdSeq = AtomicLong(1L)

    // Disimpan setelah fetchAgentCard() agar request berikutnya memakai URL & tenant resmi dari card
    @Volatile
    private var resolvedRpcUrl: String? = null

    @Volatile
    private var resolvedTenant: String? = null

    @Volatile
    private var resolvedApiKeyHeaderName: String? = null

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        // readTimeout 0 wajib untuk stream SSE agar koneksi tidak diputus saat agent berpikir lama
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * Mengambil dan mem-parsing Agent Card v1.0.1 dari `{endpoint}/agent-card.json`
     * (dengan fallback ke `{endpoint}/.well-known/agent-card.json` bila mendapat HTTP 404).
     *
     * Fungsi ini dipakai sebagai refresh card sekali saat request lain mendapat HTTP 401;
     * pemanggilan card di sini sendiri tidak memicu refresh ulang (tanpa loop).
     */
    suspend fun fetchAgentCard(): A2aAgentCard = withContext(Dispatchers.IO) {
        val primaryUrl = "$endpoint/agent-card.json"
        var rawBody = executeGetCard(primaryUrl, allowNotFoundFallback = true, allowCardRefreshOn401 = false)
        if (rawBody == null) {
            val wellKnownUrl = "$endpoint/.well-known/agent-card.json"
            rawBody = executeGetCard(wellKnownUrl, allowNotFoundFallback = false, allowCardRefreshOn401 = false)
                ?: throw A2aException("Agent Card tidak ditemukan di $primaryUrl maupun $wellKnownUrl")
        }

        val json = parseJsonObject(rawBody)
        val card = parseAgentCard(json)

        // Simpan endpoint JSON-RPC, tenant, dan nama header auth bila tersedia di card
        resolvedRpcUrl = card.url
        resolvedTenant = card.tenant
        resolvedApiKeyHeaderName = extractApiKeyHeaderName(json)
        card
    }

    /**
     * Mengirim pesan ke agent melalui operasi JSON-RPC `SendMessage`.
     *
     * @param text Isi pesan teks pengguna.
     * @param contextId ID konteks percakapan yang sudah ada (opsional).
     * @param taskId ID task lanjutan, misalnya saat status `TASK_STATE_INPUT_REQUIRED` (opsional).
     * @param returnImmediately Bila `true`, server diminta langsung mengembalikan task tanpa menunggu selesai.
     * @return Objek [A2aTask] hasil respons server (baik dari `result.task` maupun `result.message`).
     */
    suspend fun sendMessage(
        text: String,
        contextId: String? = null,
        taskId: String? = null,
        returnImmediately: Boolean = false
    ): A2aTask = withContext(Dispatchers.IO) {
        val params = buildSendMessageParams(
            text = text,
            contextId = contextId,
            taskId = taskId,
            returnImmediately = returnImmediately
        )
        val result = executeJsonRpc(METHOD_SEND_MESSAGE, params)
        parseSendMessageResult(result)
    }

    /**
     * Mengirim pesan dengan respons streaming SSE melalui operasi JSON-RPC `SendStreamingMessage`.
     *
     * Setiap event `data:` pada SSE di-parse sebagai envelope JSON-RPC dan diteruskan ke [onEvent]
     * sebagai snapshot [A2aTask] terbaru (terakumulasi untuk `statusUpdate` dan `artifactUpdate`).
     *
     * Bila koneksi putus sebelum task mencapai state terminal, stream disambung ulang
     * otomatis via `SubscribeToTask` dengan header `Last-Event-ID` (maksimal 3 kali,
     * backoff eksponensial dari nilai `retry:` server).
     *
     * @param text Isi pesan teks pengguna.
     * @param onEvent Callback yang dipanggil setiap kali event streaming diterima.
     * @return Snapshot [A2aTask] terakhir saat stream ditutup.
     */
    suspend fun sendStreamingMessage(
        text: String,
        onEvent: (A2aTask) -> Unit
    ): A2aTask = streamMessageInternal(
        text = text,
        contextId = null,
        taskId = null,
        onEvent = onEvent
    )

    /**
     * Overload [sendStreamingMessage] dengan dukungan `contextId` dan `taskId` untuk percakapan multi-turn.
     */
    suspend fun sendStreamingMessage(
        text: String,
        contextId: String?,
        taskId: String? = null,
        onEvent: (A2aTask) -> Unit
    ): A2aTask = streamMessageInternal(
        text = text,
        contextId = contextId,
        taskId = taskId,
        onEvent = onEvent
    )

    /**
     * Membuka stream SSE untuk task yang sudah ada melalui operasi JSON-RPC `SubscribeToTask`.
     *
     * Server mengirim snapshot task awal, lalu me-replay event dengan nomor urut lebih
     * besar dari header `Last-Event-ID` terakhir bila koneksi sempat putus. Sama seperti
     * [sendStreamingMessage], koneksi yang putus sebelum task mencapai state terminal
     * disambung ulang otomatis (maksimal 3 kali) dengan backoff dari nilai `retry:` server.
     *
     * @param taskId ID task yang sudah ada di server.
     * @param onEvent Callback yang dipanggil setiap kali event streaming diterima.
     * @return Snapshot [A2aTask] terakhir saat stream ditutup.
     */
    suspend fun subscribeToTaskStream(
        taskId: String,
        onEvent: (A2aTask) -> Unit
    ): A2aTask = withContext(Dispatchers.IO) {
        val accumulator = StreamingAccumulator()
        runSseSession(
            buildInitialRequest = { buildSubscribeToTaskRequest(taskId, null) },
            accumulator = accumulator,
            onEvent = onEvent
        )
    }

    /**
     * Mengambil kondisi terbaru suatu task melalui operasi JSON-RPC `GetTask`.
     *
     * @param id ID task yang ingin diperiksa.
     */
    suspend fun getTask(id: String): A2aTask = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("id", id)
            putTenantIfPresent(this)
        }
        val result = executeJsonRpc(METHOD_GET_TASK, params)
        parseTaskOrWrappedResult(result)
    }

    /**
     * Mengambil daftar task melalui operasi JSON-RPC `ListTasks`.
     *
     * @param contextId Filter opsional berdasarkan `contextId`.
     */
    suspend fun listTasks(contextId: String? = null): List<A2aTask> = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            if (!contextId.isNullOrBlank()) {
                put("contextId", contextId)
            }
            putTenantIfPresent(this)
        }
        val result = executeJsonRpc(METHOD_LIST_TASKS, params)
        val tasksArray = result.optJSONArray("tasks") ?: return@withContext emptyList()
        val tasks = ArrayList<A2aTask>(tasksArray.length())
        for (i in 0 until tasksArray.length()) {
            val taskObj = tasksArray.optJSONObject(i) ?: continue
            tasks.add(parseTask(taskObj))
        }
        tasks
    }

    /**
     * Membatalkan task yang sedang aktif melalui operasi JSON-RPC `CancelTask`.
     *
     * @param id ID task yang akan dibatalkan.
     */
    suspend fun cancelTask(id: String): A2aTask = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("id", id)
            putTenantIfPresent(this)
        }
        val result = executeJsonRpc(METHOD_CANCEL_TASK, params)
        parseTaskOrWrappedResult(result)
    }

    // --- Implementasi internal HTTP, JSON-RPC, SSE, dan parsing ---

    /**
     * Inti pengiriman pesan streaming: membuka `SendStreamingMessage`, lalu bila koneksi
     * putus sebelum task mencapai state terminal, menyambung ulang via `SubscribeToTask`
     * (lihat [runSseSession]).
     */
    private suspend fun streamMessageInternal(
        text: String,
        contextId: String?,
        taskId: String?,
        onEvent: (A2aTask) -> Unit
    ): A2aTask = withContext(Dispatchers.IO) {
        val params = buildSendMessageParams(
            text = text,
            contextId = contextId,
            taskId = taskId,
            returnImmediately = false
        )
        val accumulator = StreamingAccumulator()
        runSseSession(
            buildInitialRequest = {
                val requestBody = buildJsonRpcEnvelope(METHOD_SEND_STREAMING_MESSAGE, params)
                    .toString()
                    .toRequestBody(JSON_MEDIA_TYPE)
                baseRequestBuilder(currentRpcUrl())
                    .header("Accept", SSE_CONTENT_TYPE)
                    .post(requestBody)
                    .build()
            },
            accumulator = accumulator,
            onEvent = onEvent
        )
    }

    /**
     * Menjalankan satu sesi SSE sampai task mencapai state terminal, dengan reconnect
     * otomatis bila koneksi putus di tengah jalan.
     *
     * Percobaan pertama memakai [buildInitialRequest]; setiap reconnect memakai
     * `SubscribeToTask` dengan taskId dari [accumulator] dan header `Last-Event-ID`
     * berisi id event SSE terakhir yang diterima, sehingga server me-replay event yang
     * terlewat setelah snapshot task awal. Bila accumulator belum menerima event apa
     * pun (taskId belum diketahui), request awal diulang.
     *
     * Delay antar reconnect mengikuti nilai `retry:` terakhir dari server (default
     * [DEFAULT_SSE_RETRY_DELAY_MS]) dengan backoff eksponensial sampai
     * [MAX_SSE_RETRY_DELAY_MS]; maksimal [MAX_SSE_RECONNECT_ATTEMPTS] kali reconnect.
     * Stream yang berakhir normal dengan task terminal langsung dikembalikan tanpa reconnect.
     */
    private suspend fun runSseSession(
        buildInitialRequest: () -> Request,
        accumulator: StreamingAccumulator,
        onEvent: (A2aTask) -> Unit
    ): A2aTask {
        val session = SseSessionState()
        var reconnectAttempts = 0
        while (true) {
            coroutineContext.ensureActive()
            val buildRequest: () -> Request = if (reconnectAttempts == 0) {
                buildInitialRequest
            } else {
                val taskId = accumulator.latestTask?.id
                if (taskId != null) {
                    { buildSubscribeToTaskRequest(taskId, session.lastEventId) }
                } else {
                    buildInitialRequest
                }
            }

            var ioFailure: IOException? = null
            try {
                executeSseAttempt(buildRequest, accumulator, onEvent, session)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                ioFailure = e
            }

            val task = accumulator.latestTask
            if (task != null && A2aTaskState.isTerminal(task.state)) {
                return task
            }
            if (reconnectAttempts >= MAX_SSE_RECONNECT_ATTEMPTS) {
                if (ioFailure != null) {
                    throw A2aException(
                        "Koneksi streaming A2A gagal: ${ioFailure.message ?: "IO error"}",
                        A2aException.CODE_UNKNOWN,
                        ioFailure
                    )
                }
                if (task == null) {
                    throw A2aException(
                        "Stream SSE selesai tanpa event A2A yang valid " +
                            "(reconnect habis setelah $MAX_SSE_RECONNECT_ATTEMPTS percobaan)",
                        A2aException.CODE_INVALID_AGENT_RESPONSE
                    )
                }
                throw A2aException(
                    "Stream SSE terputus sebelum task mencapai state terminal " +
                        "(reconnect habis setelah $MAX_SSE_RECONNECT_ATTEMPTS percobaan)",
                    A2aException.CODE_UNKNOWN
                )
            }

            delay(session.retryDelayMs)
            session.retryDelayMs = minOf(session.retryDelayMs * 2, MAX_SSE_RETRY_DELAY_MS)
            reconnectAttempts++
        }
    }

    /**
     * Satu percobaan koneksi SSE: mengeksekusi request dari [buildRequest] dan membaca
     * stream sampai EOF (lihat [readSseStream]).
     *
     * Bila server menjawab HTTP 401 dan [apiKey] tersedia, agent card di-fetch ulang
     * sekali (memperbarui [resolvedApiKeyHeaderName]) lalu request yang sama diulang
     * sekali; 401 berikutnya dilempar sebagai error biasa. Satu sesi [runSseSession]
     * hanya melakukan refresh card ini sekali ([SseSessionState.cardRefreshedFor401]).
     *
     * [IOException] dari koneksi dibiarkan naik ke [runSseSession] untuk di-reconnect;
     * error protokol ([A2aException]) tidak di-reconnect.
     */
    private suspend fun executeSseAttempt(
        buildRequest: () -> Request,
        accumulator: StreamingAccumulator,
        onEvent: (A2aTask) -> Unit,
        session: SseSessionState
    ) {
        var request = buildRequest()
        var retried401 = false
        while (true) {
            var needs401Retry = false
            val call = httpClient.newCall(request)
            val jobHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            try {
                call.execute().use { response ->
                    if (response.code == 401 && !retried401 && !session.cardRefreshedFor401
                        && apiKey?.isNotBlank() == true
                    ) {
                        retried401 = true
                        session.cardRefreshedFor401 = true
                        needs401Retry = true
                        return@use
                    }
                    if (!response.isSuccessful) {
                        val errorBody = response.body?.string().orEmpty()
                        throwHttpOrJsonRpcException(response.code, errorBody)
                    }
                    val body = response.body
                        ?: throw A2aException(
                            "Body respons streaming kosong",
                            A2aException.CODE_INVALID_AGENT_RESPONSE
                        )
                    readSseStream(body, accumulator, onEvent, session)
                }
            } finally {
                jobHandle?.dispose()
            }
            if (needs401Retry) {
                fetchAgentCard()
                request = buildRequest()
                continue
            }
            return
        }
    }

    /**
     * Membaca frame SSE dari [body] baris demi baris sampai EOF.
     *
     * Baris `id:` memperbarui [SseSessionState.lastEventId], baris `retry:` memperbarui
     * [SseSessionState.retryDelayMs] (hanya nilai positif), komentar `:` (mis. `: ping`)
     * diabaikan, dan blok `data:` yang diakhiri baris kosong diteruskan ke
     * [processSseDataLine].
     */
    private suspend fun readSseStream(
        body: ResponseBody,
        accumulator: StreamingAccumulator,
        onEvent: (A2aTask) -> Unit,
        session: SseSessionState
    ) {
        val eventDataBuffer = StringBuilder()
        body.source().use { source ->
            while (true) {
                coroutineContext.ensureActive()
                val line = source.readUtf8Line() ?: break
                when {
                    // Baris kosong menandai akhir satu event SSE
                    line.isEmpty() -> {
                        if (eventDataBuffer.isNotEmpty()) {
                            processSseDataLine(eventDataBuffer.toString(), accumulator, onEvent)
                            eventDataBuffer.setLength(0)
                        }
                    }
                    line.startsWith(":") -> {
                        // Komentar/keep-alive SSE (mis. ": ping"), abaikan
                    }
                    line.startsWith("data:") -> {
                        val payload = line.substring(5).let {
                            if (it.startsWith(" ")) it.substring(1) else it
                        }
                        if (eventDataBuffer.isNotEmpty()) {
                            eventDataBuffer.append('\n')
                        }
                        eventDataBuffer.append(payload)
                    }
                    line.startsWith("id:") -> {
                        // ID event terakhir; dikirim sebagai Last-Event-ID saat reconnect
                        line.substring(3).trim().takeIf { it.isNotEmpty() }?.let {
                            session.lastEventId = it
                        }
                    }
                    line.startsWith("retry:") -> {
                        // Server boleh mengubah delay reconnect; hanya terima nilai positif
                        line.substring(6).trim().toLongOrNull()?.takeIf { it > 0 }?.let {
                            session.retryDelayMs = it
                        }
                    }
                    // Field SSE lain (event:) tidak mengubah envelope JSON-RPC
                }
            }
        }

        // Pastikan sisa buffer di akhir stream tetap diproses bila server menutup tanpa newline ganda
        if (eventDataBuffer.isNotEmpty()) {
            processSseDataLine(eventDataBuffer.toString(), accumulator, onEvent)
        }
    }

    /**
     * Membangun request JSON-RPC `SubscribeToTask` untuk menyambung stream task yang
     * sudah ada, dengan header HTTP `Last-Event-ID` bila [lastEventId] diketahui.
     */
    private fun buildSubscribeToTaskRequest(taskId: String, lastEventId: String?): Request {
        val params = JSONObject().apply {
            put("id", taskId)
            putTenantIfPresent(this)
        }
        val requestBody = buildJsonRpcEnvelope(METHOD_SUBSCRIBE_TO_TASK, params)
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val builder = baseRequestBuilder(currentRpcUrl())
            .header("Accept", SSE_CONTENT_TYPE)
        if (!lastEventId.isNullOrBlank()) {
            builder.header(HEADER_LAST_EVENT_ID, lastEventId)
        }
        return builder.post(requestBody).build()
    }

    private fun processSseDataLine(
        rawPayload: String,
        accumulator: StreamingAccumulator,
        onEvent: (A2aTask) -> Unit
    ) {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return

        val envelope = parseJsonObject(trimmed)
        throwIfJsonRpcError(envelope)

        val result = envelope.optJSONObject("result")
            ?: throw A2aException(
                "Envelope SSE JSON-RPC tidak memiliki objek 'result'",
                A2aException.CODE_INVALID_AGENT_RESPONSE
            )

        val updatedTask = accumulator.applyStreamResponse(result)
        onEvent(updatedTask)
    }

    /**
     * Mengambil body Agent Card dari [url]; mengembalikan `null` bila server menjawab
     * HTTP 404 dan [allowNotFoundFallback] bernilai `true`.
     *
     * Bila server menjawab HTTP 401 dan [apiKey] tersedia dan [allowCardRefreshOn401]
     * bernilai `true`, agent card di-fetch ulang sekali lalu request diulang sekali.
     * [fetchAgentCard] selalu memanggil fungsi ini dengan [allowCardRefreshOn401] =
     * `false` agar refresh card tidak memanggil dirinya sendiri (loop).
     */
    private suspend fun executeGetCard(
        url: String,
        allowNotFoundFallback: Boolean,
        allowCardRefreshOn401: Boolean = true
    ): String? {
        var retried401 = false
        while (true) {
            val request = baseRequestBuilder(url)
                .header("Accept", JSON_CONTENT_TYPE)
                .get()
                .build()

            val call = httpClient.newCall(request)
            val jobHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }

            var needs401Retry = false
            val result: String? = try {
                call.execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()
                    if (response.code == 401 && allowCardRefreshOn401 && !retried401
                        && apiKey?.isNotBlank() == true
                    ) {
                        retried401 = true
                        needs401Retry = true
                        null
                    } else if (response.code == 404 && allowNotFoundFallback) {
                        null
                    } else {
                        if (!response.isSuccessful) {
                            throwHttpOrJsonRpcException(response.code, bodyText)
                        }
                        bodyText
                    }
                }
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                throw A2aException("Gagal mengambil Agent Card: ${e.message ?: "IO error"}", A2aException.CODE_UNKNOWN, e)
            } finally {
                jobHandle?.dispose()
            }

            if (needs401Retry) {
                fetchAgentCard()
                continue
            }
            return result
        }
    }

    /**
     * Menjalankan satu panggilan JSON-RPC dan mengembalikan objek `result`.
     *
     * Bila server menjawab HTTP 401 dan [apiKey] tersedia, agent card di-fetch ulang
     * sekali (memperbarui [resolvedApiKeyHeaderName] dan [resolvedRpcUrl]) lalu request
     * yang sama diulang sekali; 401 berikutnya dilempar sebagai error biasa.
     */
    private suspend fun executeJsonRpc(method: String, params: JSONObject): JSONObject {
        var retried401 = false
        while (true) {
            val rpcUrl = currentRpcUrl()
            val envelope = buildJsonRpcEnvelope(method, params)
            val requestBody = envelope.toString().toRequestBody(JSON_MEDIA_TYPE)

            val request = baseRequestBuilder(rpcUrl)
                .header("Accept", JSON_CONTENT_TYPE)
                .post(requestBody)
                .build()

            val call = httpClient.newCall(request)
            val jobHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }

            var needs401Retry = false
            val result: JSONObject? = try {
                call.execute().use { response ->
                    if (response.code == 401 && !retried401 && apiKey?.isNotBlank() == true) {
                        retried401 = true
                        needs401Retry = true
                        null
                    } else {
                        val rawBody = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throwHttpOrJsonRpcException(response.code, rawBody)
                        }
                        val json = parseJsonObject(rawBody)
                        throwIfJsonRpcError(json)
                        json.optJSONObject("result") ?: throw A2aException(
                            "Respons JSON-RPC untuk $method tidak memiliki objek 'result'",
                            A2aException.CODE_INVALID_AGENT_RESPONSE
                        )
                    }
                }
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                throw A2aException("Panggilan JSON-RPC $method gagal: ${e.message ?: "IO error"}", A2aException.CODE_UNKNOWN, e)
            } finally {
                jobHandle?.dispose()
            }

            if (needs401Retry) {
                fetchAgentCard()
                continue
            }
            return result ?: throw A2aException(
                "Respons JSON-RPC untuk $method tidak memiliki objek 'result'",
                A2aException.CODE_INVALID_AGENT_RESPONSE
            )
        }
    }

    private fun baseRequestBuilder(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            // Wajib mengirim A2A-Version: 1.0 (hanya Major.Minor) di setiap request v1.0.1
            .header(HEADER_A2A_VERSION, A2A_WIRE_VERSION)

        val key = apiKey?.takeIf { it.isNotBlank() }
        if (key != null) {
            val customHeader = resolvedApiKeyHeaderName
            if (customHeader != null) {
                builder.header(customHeader, key)
            } else {
                builder.header("Authorization", "Bearer $key")
            }
        }
        return builder
    }

    private fun currentRpcUrl(): String = resolvedRpcUrl ?: endpoint

    private fun buildJsonRpcEnvelope(method: String, params: JSONObject): JSONObject =
        JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", requestIdSeq.getAndIncrement())
            put("method", method)
            put("params", params)
        }

    private fun buildSendMessageParams(
        text: String,
        contextId: String?,
        taskId: String?,
        returnImmediately: Boolean
    ): JSONObject {
        // Part v1.0 memakai oneof langsung ({ "text": ... }) TANPA discriminator "kind"
        val textPart = JSONObject().put("text", text)
        val parts = JSONArray().put(textPart)

        val message = JSONObject().apply {
            put("messageId", UUID.randomUUID().toString())
            put("role", ROLE_USER)
            put("parts", parts)
            if (!contextId.isNullOrBlank()) {
                put("contextId", contextId)
            }
            if (!taskId.isNullOrBlank()) {
                put("taskId", taskId)
            }
        }

        return JSONObject().apply {
            put("message", message)
            if (returnImmediately) {
                put("configuration", JSONObject().put("returnImmediately", true))
            }
            putTenantIfPresent(this)
        }
    }

    private fun putTenantIfPresent(params: JSONObject) {
        val tenant = resolvedTenant?.takeIf { it.isNotBlank() } ?: return
        params.put("tenant", tenant)
    }

    private fun throwHttpOrJsonRpcException(httpStatus: Int, rawBody: String): Nothing {
        if (rawBody.isNotBlank()) {
            try {
                val json = JSONObject(rawBody)
                throwIfJsonRpcError(json)
                // Format google.rpc.Status bila server mengembalikan error HTTP+JSON
                val httpErr = json.optJSONObject("error")
                if (httpErr != null) {
                    val msg = httpErr.optNonBlankString("message") ?: "HTTP $httpStatus"
                    val code = httpErr.optInt("code", httpStatus)
                    throw A2aException(msg, code)
                }
            } catch (e: A2aException) {
                throw e
            } catch (_: JSONException) {
                // Bukan JSON valid; lanjut lempar error HTTP di bawah
            }
        }
        val preview = rawBody.trim().take(200)
        val detail = if (preview.isEmpty()) "HTTP $httpStatus" else "HTTP $httpStatus: $preview"
        throw A2aException(detail, httpStatus)
    }

    private fun throwIfJsonRpcError(envelope: JSONObject) {
        val err = envelope.optJSONObject("error") ?: return
        val code = err.optInt("code", A2aException.CODE_UNKNOWN)
        val message = err.optNonBlankString("message") ?: A2aException.errorNameForCode(code)
        throw A2aException(message, code)
    }

    private fun parseJsonObject(raw: String): JSONObject =
        try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw A2aException("Gagal parsing JSON: ${e.message ?: "format tidak valid"}", A2aException.CODE_PARSE_ERROR, e)
        }

    // --- Parsing objek A2A v1.0.1 ---

    private fun parseAgentCard(json: JSONObject): A2aAgentCard {
        val name = json.optNonBlankString("name")
            ?: throw A2aException("Agent Card tidak memiliki field wajib 'name'", A2aException.CODE_INVALID_AGENT_RESPONSE)
        val description = json.optNonBlankString("description")
            ?: throw A2aException("Agent Card tidak memiliki field wajib 'description'", A2aException.CODE_INVALID_AGENT_RESPONSE)

        // Wajib memakai supportedInterfaces (v1.0.1); tolak card v0.3 yang hanya punya top-level url
        val interfaces = json.optJSONArray("supportedInterfaces")
        if (interfaces == null || interfaces.length() == 0) {
            throw A2aException(
                "Agent Card tidak memiliki 'supportedInterfaces' (wajib di A2A v1.0.1)",
                A2aException.CODE_VERSION_NOT_SUPPORTED
            )
        }

        var selectedUrl: String? = null
        var selectedTenant: String? = null
        for (i in 0 until interfaces.length()) {
            val iface = interfaces.optJSONObject(i) ?: continue
            val binding = iface.optNonBlankString("protocolBinding")
            val version = iface.optNonBlankString("protocolVersion")
            val url = iface.optNonBlankString("url") ?: continue

            val versionCompatible = version == null || version == A2A_WIRE_VERSION || version.startsWith("1.")
            if (binding == BINDING_JSONRPC && versionCompatible) {
                selectedUrl = url
                selectedTenant = iface.optNonBlankString("tenant")
                break
            }
        }

        if (selectedUrl == null) {
            throw A2aException(
                "Agent Card tidak menyediakan interface JSONRPC versi 1.x yang didukung",
                A2aException.CODE_UNSUPPORTED_OPERATION
            )
        }

        val skillsArray = json.optJSONArray("skills")
        val skills = mutableListOf<String>()
        if (skillsArray != null) {
            for (i in 0 until skillsArray.length()) {
                val skillObj = skillsArray.optJSONObject(i)
                if (skillObj != null) {
                    val skillName = skillObj.optNonBlankString("name") ?: skillObj.optNonBlankString("id")
                    if (skillName != null) skills.add(skillName)
                } else {
                    val rawSkill = skillsArray.optString(i, "").takeIf { it.isNotBlank() }
                    if (rawSkill != null) skills.add(rawSkill)
                }
            }
        }

        val capabilities = json.optJSONObject("capabilities")
        val streamingSupported = capabilities?.optBoolean("streaming", false) ?: false

        return A2aAgentCard(
            name = name,
            description = description,
            url = selectedUrl,
            skills = skills,
            tenant = selectedTenant,
            streamingSupported = streamingSupported
        )
    }

    private fun extractApiKeyHeaderName(cardJson: JSONObject): String? {
        val schemes = cardJson.optJSONObject("securitySchemes") ?: return null
        val keys = schemes.keys()
        while (keys.hasNext()) {
            val schemeName = keys.next()
            val schemeWrapper = schemes.optJSONObject(schemeName) ?: continue
            val apiKeyScheme = schemeWrapper.optJSONObject("apiKeySecurityScheme") ?: continue
            val location = apiKeyScheme.optNonBlankString("location")
            val headerName = apiKeyScheme.optNonBlankString("name")
            if (location == "header" && headerName != null) {
                return headerName
            }
        }
        return null
    }

    private fun parseSendMessageResult(result: JSONObject): A2aTask {
        val taskObj = result.optJSONObject("task")
        if (taskObj != null) {
            return parseTask(taskObj)
        }
        val msgObj = result.optJSONObject("message")
        if (msgObj != null) {
            return taskFromDirectMessage(msgObj)
        }
        // Fallback defensif bila server langsung mengembalikan objek Task di root result
        if (result.has("id") && result.has("status")) {
            return parseTask(result)
        }
        throw A2aException(
            "Result SendMessage tidak berisi 'task' maupun 'message'",
            A2aException.CODE_INVALID_AGENT_RESPONSE
        )
    }

    private fun parseTaskOrWrappedResult(result: JSONObject): A2aTask {
        val wrapped = result.optJSONObject("task")
        return parseTask(wrapped ?: result)
    }

    private fun taskFromDirectMessage(msgObj: JSONObject): A2aTask {
        val msg = parseMessage(msgObj)
        val taskId = msgObj.optNonBlankString("taskId") ?: msg.messageId
        val contextId = msgObj.optNonBlankString("contextId")
        return A2aTask(
            id = taskId,
            contextId = contextId,
            state = A2aTaskState.COMPLETED,
            artifacts = emptyList(),
            statusMessage = msg
        )
    }

    private fun parseTask(json: JSONObject): A2aTask {
        val id = json.optNonBlankString("id")
            ?: throw A2aException("Objek Task tidak memiliki field wajib 'id'", A2aException.CODE_INVALID_AGENT_RESPONSE)
        val contextId = json.optNonBlankString("contextId")

        val statusObj = json.optJSONObject("status")
        val state = statusObj?.optNonBlankString("state") ?: A2aTaskState.UNSPECIFIED
        val statusMessage = statusObj?.optJSONObject("message")?.let { parseMessage(it) }

        val artifactsArray = json.optJSONArray("artifacts")
        val artifacts = mutableListOf<A2aArtifact>()
        if (artifactsArray != null) {
            for (i in 0 until artifactsArray.length()) {
                val artObj = artifactsArray.optJSONObject(i) ?: continue
                artifacts.add(parseArtifact(artObj))
            }
        }

        return A2aTask(
            id = id,
            contextId = contextId,
            state = state,
            artifacts = artifacts,
            statusMessage = statusMessage
        )
    }

    private fun parseArtifact(json: JSONObject): A2aArtifact {
        val artifactId = json.optNonBlankString("artifactId") ?: ""
        val name = json.optNonBlankString("name")
        val partsText = extractPartsText(json.optJSONArray("parts"))
        return A2aArtifact(
            artifactId = artifactId,
            name = name,
            partsText = partsText
        )
    }

    private fun parseMessage(json: JSONObject): A2aMessage {
        val messageId = json.optNonBlankString("messageId") ?: ""
        val role = json.optNonBlankString("role") ?: ROLE_AGENT
        val partsText = extractPartsText(json.optJSONArray("parts"))
        return A2aMessage(
            messageId = messageId,
            role = role,
            text = partsText.joinToString("\n")
        )
    }

    private fun extractPartsText(parts: JSONArray?): List<String> {
        if (parts == null) return emptyList()
        val result = ArrayList<String>(parts.length())
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            // Part v1.0 memakai oneof langsung (text | raw | url | data) tanpa field "kind"
            if (part.has("text") && !part.isNull("text")) {
                result.add(part.optString("text", ""))
            }
        }
        return result
    }

    /**
     * Mengakumulasi state task dan chunk artifact sepanjang satu sesi SSE `SendStreamingMessage`.
     */
    private inner class StreamingAccumulator {
        var latestTask: A2aTask? = null
            private set

        private val artifactsById = LinkedHashMap<String, A2aArtifact>()
        private var anonymousArtifactSeq = 0

        fun applyStreamResponse(result: JSONObject): A2aTask {
            // 1. Snapshot Task penuh
            result.optJSONObject("task")?.let { taskObj ->
                val task = parseTask(taskObj)
                artifactsById.clear()
                for (artifact in task.artifacts) {
                    val key = artifact.artifactId.ifBlank { "_anon_${anonymousArtifactSeq++}" }
                    artifactsById[key] = artifact
                }
                val merged = task.copy(artifacts = artifactsById.values.toList())
                latestTask = merged
                return merged
            }

            // 2. Pembaruan status task (TaskStatusUpdateEvent)
            result.optJSONObject("statusUpdate")?.let { statusUpdate ->
                val taskId = statusUpdate.optNonBlankString("taskId") ?: latestTask?.id.orEmpty()
                val contextId = statusUpdate.optNonBlankString("contextId") ?: latestTask?.contextId
                val statusObj = statusUpdate.optJSONObject("status")
                val state = statusObj?.optNonBlankString("state") ?: latestTask?.state ?: A2aTaskState.UNSPECIFIED
                val statusMsg = statusObj?.optJSONObject("message")?.let { parseMessage(it) }
                    ?: latestTask?.statusMessage

                val updated = A2aTask(
                    id = taskId,
                    contextId = contextId,
                    state = state,
                    artifacts = artifactsById.values.toList(),
                    statusMessage = statusMsg
                )
                latestTask = updated
                return updated
            }

            // 3. Pembaruan / chunking artifact (TaskArtifactUpdateEvent)
            result.optJSONObject("artifactUpdate")?.let { artifactUpdate ->
                val taskId = artifactUpdate.optNonBlankString("taskId") ?: latestTask?.id.orEmpty()
                val contextId = artifactUpdate.optNonBlankString("contextId") ?: latestTask?.contextId
                val append = artifactUpdate.optBoolean("append", false)
                val artObj = artifactUpdate.optJSONObject("artifact")
                    ?: throw A2aException(
                        "Event artifactUpdate tidak memiliki objek 'artifact'",
                        A2aException.CODE_INVALID_AGENT_RESPONSE
                    )
                val incoming = parseArtifact(artObj)
                val key = incoming.artifactId.ifBlank { "_anon_${anonymousArtifactSeq++}" }

                val existing = artifactsById[key]
                artifactsById[key] = if (append && existing != null) {
                    existing.copy(
                        name = incoming.name ?: existing.name,
                        partsText = existing.partsText + incoming.partsText
                    )
                } else {
                    incoming
                }

                val updated = A2aTask(
                    id = taskId,
                    contextId = contextId,
                    state = latestTask?.state ?: A2aTaskState.WORKING,
                    artifacts = artifactsById.values.toList(),
                    statusMessage = latestTask?.statusMessage
                )
                latestTask = updated
                return updated
            }

            // 4. Balasan Message langsung (tanpa siklus Task)
            result.optJSONObject("message")?.let { msgObj ->
                val direct = taskFromDirectMessage(msgObj)
                latestTask = direct
                return direct
            }

            throw A2aException(
                "StreamResponse tidak berisi task, statusUpdate, artifactUpdate, maupun message",
                A2aException.CODE_INVALID_AGENT_RESPONSE
            )
        }
    }

    /**
     * State sesi SSE yang dipertahankan sepanjang reconnect dalam satu [runSseSession].
     *
     * @property lastEventId ID event SSE terakhir dari baris `id:`; dikirim sebagai
     * header `Last-Event-ID` saat reconnect via `SubscribeToTask`.
     * @property retryDelayMs Delay reconnect (ms) dari baris `retry:` terakhir; default
     * [DEFAULT_SSE_RETRY_DELAY_MS].
     * @property cardRefreshedFor401 Apakah agent card sudah di-fetch ulang sekali karena
     * HTTP 401 dalam sesi ini.
     */
    private class SseSessionState {
        var lastEventId: String? = null
        var retryDelayMs: Long = A2aClient.DEFAULT_SSE_RETRY_DELAY_MS
        var cardRefreshedFor401: Boolean = false
    }

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val A2A_WIRE_VERSION = "1.0"
        private const val HEADER_A2A_VERSION = "A2A-Version"
        private const val BINDING_JSONRPC = "JSONRPC"

        private const val JSON_CONTENT_TYPE = "application/json; charset=utf-8"
        private const val SSE_CONTENT_TYPE = "text/event-stream"
        private val JSON_MEDIA_TYPE = JSON_CONTENT_TYPE.toMediaType()

        // Nama method JSON-RPC v1.0.1 wajib PascalCase
        private const val METHOD_SEND_MESSAGE = "SendMessage"
        private const val METHOD_SEND_STREAMING_MESSAGE = "SendStreamingMessage"
        private const val METHOD_SUBSCRIBE_TO_TASK = "SubscribeToTask"
        private const val METHOD_GET_TASK = "GetTask"
        private const val METHOD_LIST_TASKS = "ListTasks"
        private const val METHOD_CANCEL_TASK = "CancelTask"

        private const val HEADER_LAST_EVENT_ID = "Last-Event-ID"

        // Reconnect SSE: delay awal (ms) bila server tidak mengirim `retry:`,
        // batas atas backoff eksponensial, dan jumlah maksimal reconnect per sesi
        private const val DEFAULT_SSE_RETRY_DELAY_MS = 1000L
        private const val MAX_SSE_RETRY_DELAY_MS = 30_000L
        private const val MAX_SSE_RECONNECT_ATTEMPTS = 3

        const val ROLE_USER = "ROLE_USER"
        const val ROLE_AGENT = "ROLE_AGENT"

        private fun buildEndpoint(baseUrl: String, agentSlug: String): String {
            val trimmedBase = baseUrl.trimEnd('/')
            val trimmedSlug = agentSlug.trim('/')
            return if (trimmedSlug.isEmpty()) trimmedBase else "$trimmedBase/$trimmedSlug"
        }

        private fun JSONObject.optNonBlankString(key: String): String? {
            if (!has(key) || isNull(key)) return null
            return optString(key, "").takeIf { it.isNotBlank() }
        }
    }
}
