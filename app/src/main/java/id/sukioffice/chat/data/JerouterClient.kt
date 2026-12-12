package id.sukioffice.chat.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class JerouterClient(private val baseUrl: String, private val apiKey: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    // PENTING: base URL TIDAK BOLEH berakhiran /v1 — endpoint di bawah
    // menambahkan /v1/... sendiri (12 Des 2026: /v1 dobel -> HTTP 404).
    private val root get() = baseUrl.trimEnd('/').removeSuffix("/v1")

    suspend fun listModels(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("$root/v1/models")
                .header("Authorization", "Bearer $apiKey")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val payload = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("HTTP ${response.code}: $payload")
                val data = JSONObject(payload).getJSONArray("data")
                (0 until data.length()).map { data.getJSONObject(it).getString("id") }
            }
        }
    }

    suspend fun chat(
        model: String,
        system: String,
        messages: List<Pair<String, String>>,
        maxTokens: Int = 1500
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val array = JSONArray()
            array.put(JSONObject().put("role", "system").put("content", system))
            messages.forEach { (role, content) ->
                array.put(JSONObject().put("role", role).put("content", content))
            }
            val body = JSONObject()
                .put("model", model)
                .put("messages", array)
                .put("max_tokens", maxTokens)
                .toString()
            val request = Request.Builder()
                .url("$root/v1/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .post(body.toRequestBody(jsonType))
                .build()
            client.newCall(request).execute().use { response ->
                val payload = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("HTTP ${response.code}: $payload")
                JSONObject(payload)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
            }
        }
    }
}
