package id.sukioffice.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.sukioffice.chat.data.AgentRegistry
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.JerouterClient
import kotlinx.coroutines.launch

data class BenchRow(
    val agentId: String,
    val status: String,
    val ms: Long
)

@Composable
fun BenchmarkScreen(container: AppContainer) {
    val baseUrl by container.agentStore.baseUrl.collectAsState(initial = "")
    val selectedModel by container.agentStore.selectedModel.collectAsState(initial = "")

    var apiKey by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        apiKey = container.secureStore.getApiKey().orEmpty()
    }

    val results = remember { mutableStateOf<Map<String, BenchRow>>(emptyMap()) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var cancelled by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val total = AgentRegistry.agents.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            )
        ) {
            Text(
                text = "Benchmark ini mengukur endpoint chat yang dikonfigurasi di Pengaturan, bukan papan Suki Office yang asinkron.",
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }

        if (apiKey.isBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Text(
                    text = "Atur API key dulu di Pengaturan.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        running = true
                        cancelled = false
                        progress = 0
                        results.value = emptyMap()

                        val client = JerouterClient(baseUrl, apiKey)
                        val accumulated = LinkedHashMap<String, BenchRow>()

                        for (agent in AgentRegistry.agents) {
                            if (cancelled) break

                            val start = System.currentTimeMillis()
                            val response = client.chat(
                                model = selectedModel,
                                system = "Jawab dalam satu kalimat singkat.",
                                messages = listOf("user" to "Apa tugas utamamu di Suki Office?"),
                                maxTokens = 200
                            )
                            val elapsed = System.currentTimeMillis() - start

                            accumulated[agent.id] = BenchRow(
                                agentId = agent.id,
                                status = if (response.isSuccess) "OK" else "Gagal",
                                ms = elapsed
                            )
                            results.value = accumulated.toMap()
                            progress += 1
                        }

                        running = false
                    }
                },
                enabled = !running && apiKey.isNotBlank()
            ) {
                Text("Mulai Benchmark")
            }

            OutlinedButton(
                onClick = { cancelled = true },
                enabled = running
            ) {
                Text("Batalkan")
            }
        }

        Text(
            text = "Selesai $progress / $total",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(AgentRegistry.agents) { agent ->
                val row = results.value[agent.id]
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = agent.name,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = row?.status ?: "—",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = when (row?.status) {
                                "OK" -> Color(0xFF2E7D32)
                                "Gagal" -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = row?.let { "${it.ms} ms" } ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
