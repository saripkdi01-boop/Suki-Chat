package id.sukioffice.chat.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class FeedItem(val title: String, val body: String, val time: String)

data class BoardAgent(
    val appId: String,
    val name: String,
    val role: String,
    val checkedIn: Boolean,
    val lastCheckIn: String,
    val currentTask: String
)

data class BoardTask(
    val id: String,
    val title: String,
    val agentId: String,
    val status: String,
    val priority: String,
    val updatedAt: String
)

data class BoardAnnouncement(
    val fromAgentId: String,
    val text: String
)

data class BoardState(
    val agents: List<BoardAgent>,
    val tasks: List<BoardTask>,
    val announcements: List<BoardAnnouncement>,
    val generatedAt: String
)

class McpBoardClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    companion object {
        const val FEED_URL = "https://mcp-kantor-suki.vercel.app/feed"

        /**
         * Mapping id feed -> id aplikasi. Dipakai persis seperti yang ditetapkan;
         * id feed yang tidak dikenal dibiarkan apa adanya.
         */
        val FEED_ID_TO_APP_ID: Map<String, String> = mapOf(
            "komisaris" to "widia",
            "dirut" to "iqraa",
            "waskita" to "waskita",
            "direktur" to "dirga",
            "penasihat" to "laras",
            "manajer" to "bara",
            "koordinator" to "rani",
            "administrasi" to "tania",
            "galih" to "galih",
            "desainer" to "salsa",
            "ren" to "ren",
            "mario" to "mario",
            "security" to "bagas",
            "auditor" to "fajar",
            "analyst" to "intan",
            "editor" to "yoga",
            "dimas" to "dimas",
            "putri" to "putri",
            "humas" to "gibran"
        )

        fun mapFeedId(feedId: String): String =
            FEED_ID_TO_APP_ID[feedId] ?: feedId
    }

    suspend fun fetchBoard(): Result<BoardState> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(FEED_URL)
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val payload = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("HTTP ${response.code}: $payload")
                parseBoard(payload)
            }
        }
    }

    /**
     * Tetap tersedia untuk kompatibilitas: daftar item bacaan yang dibangun
     * di atas fetchBoard() — pengumuman dulu, lalu tugas.
     */
    suspend fun fetchFeedItems(): Result<List<FeedItem>> =
        fetchBoard().map { board ->
            val agentName = board.agents.associate { it.appId to it.name }
            val announcements = board.announcements.map { item ->
                FeedItem(
                    title = agentName[item.fromAgentId] ?: "Pengumuman",
                    body = item.text,
                    time = board.generatedAt
                )
            }
            val tasks = board.tasks.map { task ->
                FeedItem(
                    title = task.title,
                    body = listOf(
                        task.status,
                        agentName[task.agentId]?.let { "oleh $it" }.orEmpty()
                    ).filter { it.isNotBlank() }.joinToString(" • "),
                    time = task.updatedAt
                )
            }
            announcements + tasks
        }

    private fun parseBoard(raw: String): BoardState {
        val root = JSONObject(raw.trim())

        val agents = (0 until (root.optJSONArray("agents")?.length() ?: 0)).mapNotNull { i ->
            val obj = root.optJSONArray("agents")?.optJSONObject(i) ?: return@mapNotNull null
            val feedId = obj.optString("id")
            BoardAgent(
                appId = mapFeedId(feedId),
                name = obj.optString("name").ifBlank { feedId },
                role = obj.optString("role"),
                checkedIn = obj.optBoolean("checkedIn", false),
                lastCheckIn = obj.optString("lastCheckIn"),
                currentTask = obj.optString("currentTask")
            )
        }

        val tasks = (0 until (root.optJSONArray("tasks")?.length() ?: 0)).mapNotNull { i ->
            val obj = root.optJSONArray("tasks")?.optJSONObject(i) ?: return@mapNotNull null
            BoardTask(
                id = obj.optString("id"),
                title = obj.optString("title"),
                agentId = mapFeedId(obj.optString("agentId")),
                status = obj.optString("status"),
                priority = obj.optString("priority"),
                updatedAt = obj.optString("updatedAt")
            )
        }

        val announcements =
            (0 until (root.optJSONArray("announcements")?.length() ?: 0)).mapNotNull { i ->
                val obj = root.optJSONArray("announcements")?.optJSONObject(i)
                    ?: return@mapNotNull null
                val text = obj.optString("text")
                    .ifBlank { obj.optString("isi") }
                    .ifBlank { obj.optString("body") }
                val from = obj.optString("fromAgentId")
                    .ifBlank { obj.optString("from") }
                    .ifBlank { obj.optString("agentId") }
                if (text.isBlank()) return@mapNotNull null
                BoardAnnouncement(
                    fromAgentId = mapFeedId(from),
                    text = text
                )
            }

        return BoardState(
            agents = agents,
            tasks = tasks,
            announcements = announcements,
            generatedAt = root.optString("generatedAt")
        )
    }
}
