package id.sukioffice.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import id.sukioffice.chat.ui.components.StatusChip
import id.sukioffice.chat.ui.components.relativeTimeLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun GroupsScreen(container: AppContainer) {
    val agentStates by container.agentStore.allAgentStates.collectAsState(initial = emptyMap())
    val scope = rememberCoroutineScope()
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val groups = remember { AgentRegistry.groups.filter { it != "Semua Agen" } }

    var board by remember { mutableStateOf<BoardState?>(null) }
    var boardError by remember { mutableStateOf<String?>(null) }

    // Auto-refresh papan tiap 60 detik.
    LaunchedEffect(Unit) {
        while (true) {
            container.mcpBoardClient.fetchBoard()
                .onSuccess {
                    board = it
                    boardError = null
                }
                .onFailure { failure ->
                    boardError = failure.message ?: "Gagal memuat papan"
                }
            delay(60_000L)
        }
    }

    val boardById = board?.agents?.associateBy { it.appId }.orEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Grup",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "Status papan (diperbarui berkala)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Text(
                    text = "Grup adalah tampilan lokal dari 19 agen yang sama — switch di sini sama dengan switch di layar Agen.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        boardError?.let { message ->
            item {
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        items(groups) { group ->
            val members = AgentRegistry.byGroup(group)
            val activeCount = members.count { agentStates[it.id] == true }
            val checkedInCount = members.count { boardById[it.id]?.checkedIn == true }
            val isExpanded = expanded[group] == true

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded[group] = !isExpanded }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = group,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "$activeCount / ${members.size} agen aktif" +
                                    (board?.let { " • $checkedInCount Masuk di papan" }.orEmpty()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (isExpanded) {
                                Icons.Filled.KeyboardArrowUp
                            } else {
                                Icons.Filled.KeyboardArrowDown
                            },
                            contentDescription = if (isExpanded) "Tutup" else "Buka",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (isExpanded) {
                        HorizontalDivider()
                        members.forEach { agent ->
                            val boardAgent = boardById[agent.id]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AgentAvatar(
                                    name = agent.name,
                                    color = agent.color,
                                    size = 40.dp,
                                    showDot = boardAgent != null,
                                    online = boardAgent?.checkedIn == true
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = agent.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (boardAgent != null) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            StatusChip(
                                                text = if (boardAgent.checkedIn) "Masuk" else "Keluar",
                                                online = boardAgent.checkedIn
                                            )
                                        }
                                    }
                                    Text(
                                        text = agent.role,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (boardAgent != null) {
                                        Text(
                                            text = "Terakhir aktif: " +
                                                if (boardAgent.lastCheckIn.isBlank()) {
                                                    "—"
                                                } else {
                                                    relativeTimeLabel(boardAgent.lastCheckIn)
                                                },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = agentStates[agent.id] == true,
                                    onCheckedChange = { value ->
                                        scope.launch {
                                            container.agentStore.setAgentEnabled(agent.id, value)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
