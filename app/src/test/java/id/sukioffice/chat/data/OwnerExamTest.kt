package id.sukioffice.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerExamTest {

    @Test
    fun pinHashVerifyAndValidation() {
        val salt = PinHasher.newSalt()
        val hash = PinHasher.hash("1234", salt)
        assertTrue(PinHasher.verify("1234", salt, hash))
        assertFalse(PinHasher.verify("9999", salt, hash))
        assertTrue(PinHasher.isValidPin("1234"))
        assertFalse(PinHasher.isValidPin("123"))
        assertFalse(PinHasher.isValidPin("12a4"))
    }

    @Test
    fun examDataHas100Questions() {
        assertEquals(100, ExamData.questions.size)
        assertEquals(50, ExamData.questions.count { it.type == ExamType.MULTIPLE_CHOICE })
        assertEquals(50, ExamData.questions.count { it.type == ExamType.ESSAY })
        ExamData.questions.filter { it.type == ExamType.MULTIPLE_CHOICE }.forEach {
            assertEquals(5, it.options.size)
            assertTrue(it.answerKey in 0..4)
        }
        assertEquals((1..100).toList(), ExamData.questions.map { it.id })
    }

    @Test
    fun examSessionRecordingScoreAndExport() {
        var session = ExamSession("s1", "oyen", "Oyen", Providers.MUSE, 1L)
        assertEquals(0, session.firstUnansweredIndex())
        // Jawab semua PG dengan kunci yang benar.
        ExamData.questions.filter { it.type == ExamType.MULTIPLE_CHOICE }.forEach { q ->
            session = session.answer(q.id, ('A' + q.answerKey).toString())
        }
        session = session.answer(51, "Jawaban detail dengan bukti.")
        assertEquals(51, session.answeredCount)
        assertEquals(50, session.multipleChoiceScore())
        assertEquals(20 to 20, session.sectionScore("A"))
        assertEquals(50, session.firstUnansweredIndex())
        val json = ExamExport.toJson(session)
        assertTrue(json.contains("\"agentId\": \"oyen\""))
        assertTrue(json.contains("\"multipleChoiceScore\": 50"))
        assertTrue(ExamExport.toText(session).contains("UJIAN AGEN"))
        assertTrue(ExamExport.batchText("Oyen", 1).contains("soal 1-10"))
    }

    @Test
    fun providersHonestIntegration() {
        assertEquals("https://manus.im/app", Providers.loginUrl(Providers.MANUS))
        assertEquals(null, Providers.loginUrl(Providers.MUSE))
        assertTrue(Providers.integrationNote(Providers.MANUS).contains("manual"))
        assertTrue(AgentRegistry.agents.all { it.provider == Providers.MUSE })
    }
}
