package id.sukioffice.chat.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.AgentRegistry
import id.sukioffice.chat.data.ExamData
import id.sukioffice.chat.data.ExamExport
import id.sukioffice.chat.data.ExamSession
import id.sukioffice.chat.data.ExamType
import kotlinx.coroutines.launch

/**
 * Ujian Agen: Owner memulai sesi per agen (penyedia apa pun), mengirim
 * soal per batch 10 lewat chat/relay, mencatat jawaban di aplikasi
 * (pilihan ganda gaya polling, isian bebas), lalu mengekspor hasil
 * untuk dinilai oyen + Iqraa. Jawaban tersimpan lokal di perangkat.
 */
@Composable
fun ExamScreen(container: AppContainer) {
    val sessions by container.examStore.sessions.collectAsState()
    val identities by container.agentStore.providerIdentities.collectAsState(initial = emptyMap())
    var activeId by remember { mutableStateOf<String?>(null) }
    var pickingAgent by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val active = sessions.find { it.id == activeId }
    if (active != null) {
        ExamSessionView(
            container = container,
            session = active,
            onBack = { activeId = null },
            onShare = { text ->
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                context.startActivity(Intent.createChooser(intent, "Bagikan hasil ujian"))
            },
            onCopy = { text -> clipboard.setText(AnnotatedString(text)) }
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Ujian Agen", style = MaterialTheme.typography.titleLarge)
        Text(
            "100 pertanyaan per agen: 50 pilihan ganda A-E, 50 isian detail. " +
                "Jawaban terekam di aplikasi ini dan bisa diekspor untuk dinilai oyen + Iqraa.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pickingAgent = true }) { Text("Mulai ujian satu agen") }
            OutlinedButton(onClick = {
                AgentRegistry.agents.forEach { agent ->
                    val provider = identities[agent.id]?.provider ?: agent.provider
                    if (sessions.none { it.agentId == agent.id && !it.isFinished }) {
                        container.examStore.start(agent, provider)
                    }
                }
            }) { Text("Semua agen") }
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (sessions.isEmpty()) {
            Text("Belum ada sesi ujian. Mulai dari satu agen dulu.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sessions.sortedByDescending { it.startedAt }, key = { it.id }) { session ->
                Card(modifier = Modifier.fillMaxWidth().clickable { activeId = session.id }) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            "${session.agentName} • ${session.provider}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            "Terjawab ${session.answeredCount}/100 • Skor bantu PG " +
                                "${session.multipleChoiceScore()}/50" +
                                if (session.isFinished) " • Selesai" else " • Berjalan",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LinearProgressIndicator(
                            progress = { session.answeredCount / 100f },
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                        )
                    }
                }
            }
        }
    }

    if (pickingAgent) {
        AlertDialog(
            onDismissRequest = { pickingAgent = false },
            title = { Text("Pilih agen sasaran ujian") },
            text = {
                LazyColumn {
                    items(AgentRegistry.agents, key = { it.id }) { agent ->
                        val provider = identities[agent.id]?.provider ?: agent.provider
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable {
                                val session = container.examStore.start(agent, provider)
                                pickingAgent = false
                                activeId = session.id
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("${agent.name} — ${agent.role}")
                                Text(
                                    "${agent.group} • Penyedia: $provider",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickingAgent = false }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun ExamSessionView(
    container: AppContainer,
    session: ExamSession,
    onBack: () -> Unit,
    onShare: (String) -> Unit,
    onCopy: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var index by remember(session.id) { mutableStateOf(session.firstUnansweredIndex()) }
    val question = ExamData.questions[index]
    var essayDraft by remember(session.id, question.id) {
        mutableStateOf(session.answers[question.id].orEmpty())
    }

    fun saveAnswer(value: String) {
        container.examStore.update(session.answer(question.id, value))
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Sesi") }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Ujian ${session.agentName} • ${session.provider}",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    "Soal ${question.id}/100 • ${ExamData.sectionNames[question.section].orEmpty()} • " +
                        "Terjawab ${session.answeredCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        LinearProgressIndicator(
            progress = { session.answeredCount / 100f },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        )
        Text(question.text, style = MaterialTheme.typography.titleSmall)
        Spacer(modifier = Modifier.height(12.dp))

        if (question.type == ExamType.MULTIPLE_CHOICE) {
            // Gaya polling: ketuk opsi untuk mencatat jawaban agen.
            question.options.forEachIndexed { i, option ->
                val letter = ('A' + i).toString()
                val selected = session.answers[question.id] == letter
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .clickable { saveAnswer(letter) }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = { saveAnswer(letter) })
                        Text("$letter. $option")
                    }
                }
            }
        } else {
            OutlinedTextField(
                value = essayDraft,
                onValueChange = { essayDraft = it },
                label = { Text("Jawaban agen (detail, dengan bukti)") },
                modifier = Modifier.fillMaxWidth().height(160.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(onClick = { saveAnswer(essayDraft.trim()) }) { Text("Simpan jawaban") }
        }

        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { if (index > 0) index-- },
                enabled = index > 0
            ) { Text("Sebelumnya") }
            Button(
                onClick = { if (index < ExamData.questions.lastIndex) index++ },
                enabled = index < ExamData.questions.lastIndex
            ) { Text("Berikutnya") }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text("Kirim soal ke agen", style = MaterialTheme.typography.titleSmall)
        Text(
            "Batch 10 soal dikirim lewat chat ke ${session.agentName}. Jawaban agen " +
                "dicatat di layar ini (ketuk opsi / isi teks), lalu diekspor untuk dinilai.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val from = (question.id - 1) / 10 * 10 + 1
                scope.launch {
                    container.chatRepository.send(
                        ExamExport.batchText(session.agentName, from),
                        session.agentId
                    )
                }
            }) { Text("Kirim batch ini") }
            OutlinedButton(onClick = {
                onCopy(ExamExport.batchText(session.agentName, (question.id - 1) / 10 * 10 + 1))
            }) { Text("Salin batch") }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            "Skor bantu pilihan ganda: ${session.multipleChoiceScore()}/50 " +
                "(A ${session.sectionScore("A").first}/20, B ${session.sectionScore("B").first}/10, " +
                "C ${session.sectionScore("C").first}/10, D ${session.sectionScore("D").first}/10). " +
                "Penilaian final oleh oyen + Iqraa + Owner.",
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onShare(ExamExport.toText(session)) }) { Text("Bagikan teks") }
            OutlinedButton(onClick = { onCopy(ExamExport.toJson(session)) }) { Text("Salin JSON") }
            if (!session.isFinished) {
                OutlinedButton(onClick = {
                    container.examStore.update(session.copy(finishedAt = System.currentTimeMillis()))
                }) { Text("Tandai selesai") }
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        TextButton(onClick = {
            container.examStore.delete(session.id)
            onBack()
        }) { Text("Hapus sesi ini", color = MaterialTheme.colorScheme.error) }
    }
}
