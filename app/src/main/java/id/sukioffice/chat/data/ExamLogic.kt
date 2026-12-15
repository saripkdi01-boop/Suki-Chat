package id.sukioffice.chat.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Satu sesi Ujian Agen untuk satu agen. Jawaban pilihan ganda disimpan
 * sebagai huruf "A".."E", isian sebagai teks bebas. Skor pilihan ganda
 * hanya skor bantu dari kunci jawaban; penilaian final oleh oyen +
 * Iqraa + Owner di luar aplikasi.
 */
data class ExamSession(
    val id: String,
    val agentId: String,
    val agentName: String,
    val provider: String,
    val startedAt: Long,
    val answers: Map<Int, String> = emptyMap(),
    val finishedAt: Long = 0L
) {
    val answeredCount: Int get() = answers.count { it.value.isNotBlank() }
    val isFinished: Boolean get() = finishedAt > 0L

    fun answer(questionId: Int, value: String): ExamSession =
        copy(answers = answers + (questionId to value))

    /** Indeks soal pertama yang belum dijawab, atau soal terakhir bila semua terisi. */
    fun firstUnansweredIndex(questions: List<ExamQuestion> = ExamData.questions): Int {
        val idx = questions.indexOfFirst { answers[it.id].isNullOrBlank() }
        return if (idx >= 0) idx else questions.lastIndex
    }

    /** Skor bantu pilihan ganda: benar dari 50. */
    fun multipleChoiceScore(questions: List<ExamQuestion> = ExamData.questions): Int =
        questions.count { q ->
            q.type == ExamType.MULTIPLE_CHOICE && q.answerKey in 0..4 &&
                answers[q.id] == ('A' + q.answerKey).toString()
        }

    fun sectionScore(section: String, questions: List<ExamQuestion> = ExamData.questions): Pair<Int, Int> {
        val inSection = questions.filter { it.section == section && it.type == ExamType.MULTIPLE_CHOICE }
        val correct = inSection.count { q ->
            q.answerKey in 0..4 && answers[q.id] == ('A' + q.answerKey).toString()
        }
        return correct to inSection.size
    }
}

object ExamExport {
    private fun esc(s: String): String = s
        .replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")

    fun toJson(session: ExamSession, questions: List<ExamQuestion> = ExamData.questions): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"sessionId\": \"${esc(session.id)}\",\n")
        sb.append("  \"agentId\": \"${esc(session.agentId)}\",\n")
        sb.append("  \"agentName\": \"${esc(session.agentName)}\",\n")
        sb.append("  \"provider\": \"${esc(session.provider)}\",\n")
        sb.append("  \"startedAt\": ${session.startedAt},\n")
        sb.append("  \"finishedAt\": ${session.finishedAt},\n")
        sb.append("  \"answered\": ${session.answeredCount},\n")
        sb.append("  \"multipleChoiceScore\": ${session.multipleChoiceScore(questions)},\n")
        sb.append("  \"answers\": [\n")
        questions.forEachIndexed { i, q ->
            val a = session.answers[q.id].orEmpty()
            sb.append("    {\"id\": ${q.id}, \"section\": \"${q.section}\", \"type\": \"${q.type}\", ")
            sb.append("\"question\": \"${esc(q.text)}\", \"answer\": \"${esc(a)}\"}")
            if (i < questions.lastIndex) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]\n}")
        return sb.toString()
    }

    fun toText(session: ExamSession, questions: List<ExamQuestion> = ExamData.questions): String {
        val sb = StringBuilder()
        sb.append("UJIAN AGEN — ${session.agentName} (${session.agentId}, penyedia ${session.provider})\n")
        sb.append("Terjawab ${session.answeredCount}/100 • Skor bantu pilihan ganda ")
        sb.append("${session.multipleChoiceScore(questions)}/50\n")
        sb.append("Penilaian final: oyen + Iqraa + Owner.\n\n")
        questions.forEach { q ->
            sb.append("${q.id}. [${q.section}] ${q.text}\n")
            if (q.type == ExamType.MULTIPLE_CHOICE) {
                q.options.forEachIndexed { i, opt -> sb.append("   ${'A' + i}. $opt\n") }
            }
            sb.append("   Jawaban: ${session.answers[q.id].orEmpty().ifBlank { "(kosong)" }}\n\n")
        }
        return sb.toString()
    }

    /** Teks batch pertanyaan untuk dikirim ke agen lewat chat/relay. */
    fun batchText(agentName: String, fromId: Int, count: Int = 10): String {
        val batch = ExamData.questions.filter { it.id in fromId until fromId + count }
        val sb = StringBuilder()
        sb.append("UJIAN AGEN untuk $agentName — soal ${batch.first().id}-${batch.last().id} dari 100.\n")
        sb.append("Jawab jujur sesuai kemampuanmu. Pilihan ganda jawab hurufnya (A-E), ")
        sb.append("isian jawab detail dengan bukti (nama tugas, jam, tautan).\n\n")
        batch.forEach { q ->
            sb.append("${q.id}. ${q.text}\n")
            q.options.forEachIndexed { i, opt -> sb.append("   ${'A' + i}. $opt\n") }
        }
        return sb.toString()
    }
}

/** Penyimpanan sesi ujian lokal (file JSON di filesDir, seperti riwayat chat). */
class ExamStore(context: Context) {
    private val file = File(context.filesDir, "exam_sessions.json")
    private val _sessions = MutableStateFlow<List<ExamSession>>(load())
    val sessions: StateFlow<List<ExamSession>> = _sessions.asStateFlow()

    fun start(agent: Agent, provider: String): ExamSession {
        val session = ExamSession(
            id = "ujian-${agent.id}-${System.currentTimeMillis()}",
            agentId = agent.id,
            agentName = agent.name,
            provider = provider,
            startedAt = System.currentTimeMillis()
        )
        _sessions.value = _sessions.value + session
        save()
        return session
    }

    fun update(session: ExamSession) {
        _sessions.value = _sessions.value.map { if (it.id == session.id) session else it }
        save()
    }

    fun delete(sessionId: String) {
        _sessions.value = _sessions.value.filterNot { it.id == sessionId }
        save()
    }

    private fun save() {
        runCatching {
            val array = JSONArray()
            _sessions.value.forEach { s ->
                val answers = JSONObject()
                s.answers.forEach { (k, v) -> answers.put(k.toString(), v) }
                array.put(
                    JSONObject()
                        .put("id", s.id).put("agentId", s.agentId)
                        .put("agentName", s.agentName).put("provider", s.provider)
                        .put("startedAt", s.startedAt).put("finishedAt", s.finishedAt)
                        .put("answers", answers)
                )
            }
            file.writeText(array.toString())
        }
    }

    private fun load(): List<ExamSession> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { o ->
                    val answersObj = o.optJSONObject("answers") ?: JSONObject()
                    val answers = mutableMapOf<Int, String>()
                    answersObj.keys().forEach { k ->
                        k.toIntOrNull()?.let { answers[it] = answersObj.optString(k) }
                    }
                    ExamSession(
                        id = o.optString("id"),
                        agentId = o.optString("agentId"),
                        agentName = o.optString("agentName"),
                        provider = o.optString("provider", Providers.MUSE),
                        startedAt = o.optLong("startedAt"),
                        answers = answers,
                        finishedAt = o.optLong("finishedAt")
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
