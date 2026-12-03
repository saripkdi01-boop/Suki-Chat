package id.sukioffice.chat.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class FeedItem(val title: String, val body: String, val time: String)

class McpBoardClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchFeedItems(): Result<List<FeedItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("https://mcp-kantor-suki.vercel.app/feed")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val payload = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("HTTP ${response.code}: $payload")
                parse(payload)
            }
        }
    }

    private fun parse(raw: String): List<FeedItem> {
        val text = raw.trim()
        val array = if (text.startsWith("[")) {
            JSONArray(text)
        } else {
            val obj = JSONObject(text)
            listOf("announcements", "items", "feed", "data")
                .firstNotNullOfOrNull { key -> obj.optJSONArray(key) }
                ?: JSONArray()
        }
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            FeedItem(
                title = pick(item, "judul", "title", "nama"),
                body = pick(item, "isi", "body", "text", "deskripsi"),
                time = pick(item, "waktu", "created_at", "time", "tanggal")
            )
        }
    }

    private fun pick(obj: JSONObject, vararg keys: String): String =
        keys.firstNotNullOfOrNull { key -> obj.optString(key).takeIf { it.isNotBlank() } }.orEmpty()
}
