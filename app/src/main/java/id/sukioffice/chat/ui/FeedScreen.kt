package id.sukioffice.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.AgentRegistry
import id.sukioffice.chat.data.BoardState
import id.sukioffice.chat.ui.components.AgentAvatar
import id.sukioffice.chat.ui.components.SectionHeader
import id.sukioffice.chat.ui.components.StatusChip
import id.sukioffice.chat.ui.components.relativeTimeLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(container: AppContainer) {
    var board by remember { mutableStateOf<BoardState?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        loading = true
        error = null
        container.mcpBoardClient.fetchBoard()
            .onSuccess { fetched ->
                board = fetched
            }
            .onFailure { failure ->
                error = failure.message ?: "Gagal memuat papan"
            }
        loading = false
    }

    // Muat pertama kali + auto-refresh tiap 60 detik.
    LaunchedEffect(Unit) {
        while (true) {
            load()
            delay(60_000L)
        }
    }

    val agentById = AgentRegistry.agents.associateBy { it.id }
    val boardAgentById = board?.agents?.associateBy { it.appId }.orEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Status Papan", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "Status papan (diperbarui berkala)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { load() } }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Muat ulang")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Text(
                    text = "Hanya baca — aplikasi tidak bisa menulis ke papan Suki Office." +
                        (board?.generatedAt?.takeIf { it.isNotBlank() }?.let {
                            "\nDiperbarui: ${relativeTimeLabel(it)}"
                        }.orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(14.dp)
                )
            }

            if (loading && board == null) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(16.dp)
                        .align(Alignment.CenterHorizontally)
                )
            }

            error?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if ((board?.announcements?.size ?: 0) > 0) {
                    item { SectionHeader("Pengumuman") }
                    items(board!!.announcements, key = { it.fromAgentId + it.text.hashCode() }) { item ->
                        val agent = agentById[item.fromAgentId]
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                if (agent != null) {
                                    AgentAvatar(
                                        name = agent.name,
                                        color = agent.color,
                                        size = 40.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                }
                                Column {
                                    Text(
                                        text = agent?.name ?: "Pengumuman",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (agent != null) {
                                        Text(
                                            text = agent.role,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = item.text,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                }

                if ((board?.tasks?.size ?: 0) > 0) {
                    item {
                        Spacer(modifier = Modifier.height(4.dp))
                        SectionHeader("Tugas")
                    }
                    items(board!!.tasks, key = { it.id.ifBlank { it.title + it.updatedAt } }) { task ->
                        val agent = agentById[task.agentId]
                        val boardAgent = boardAgentById[task.agentId]
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = task.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    StatusChip(
                                        text = task.status.ifBlank { "—" },
                                        online = task.status.equals("selesai", ignoreCase = true) ||
                                            task.status.equals("done", ignoreCase = true)
                                    )
                                }
                                Text(
                                    text = "Agen: ${agent?.name ?: task.agentId}" +
                                        (boardAgent?.let {
                                            if (it.checkedIn) " • Masuk" else " • Keluar"
                                        }.orEmpty()) +
                                        (task.priority.takeIf { it.isNotBlank() }?.let {
                                            " • Prioritas: $it"
                                        }.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (task.updatedAt.isNotBlank()) {
                                    Text(
                                        text = "Diperbarui: ${relativeTimeLabel(task.updatedAt)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                if (board != null && board!!.announcements.isEmpty() && board!!.tasks.isEmpty()) {
                    item {
                        Text(
                            text = "Papan kosong — belum ada pengumuman atau tugas.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
