package id.sukioffice.chat.ui

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.AgentRegistry
import id.sukioffice.chat.data.BoardState
import id.sukioffice.chat.ui.components.AgentAvatar
import id.sukioffice.chat.ui.components.StatusChip
import id.sukioffice.chat.ui.components.relativeTimeLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentsScreen(container: AppContainer) {
    val masterEnabled by container.agentStore.masterEnabled.collectAsState(initial = false)
    val agentStates by container.agentStore.allAgentStates.collectAsState(initial = emptyMap())
    val scope = rememberCoroutineScope()
    var selectedGroup by remember { mutableStateOf<String?>(null) }

    var board by remember { mutableStateOf<BoardState?>(null) }
    var boardError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    suspend fun loadBoard() {
        refreshing = true
        container.mcpBoardClient.fetchBoard()
            .onSuccess {
                board = it
                boardError = null
            }
            .onFailure { failure ->
                boardError = failure.message ?: "Gagal memuat papan"
            }
        refreshing = false
    }

    // Auto-refresh papan tiap 60 detik + muat pertama kali.
    LaunchedEffect(Unit) {
        while (true) {
            loadBoard()
            delay(60_000L)
        }
    }

    val boardById = board?.agents?.associateBy { it.appId }.orEmpty()
    val activeCount = AgentRegistry.agents.count { agentStates[it.id] == true }
    val checkedInCount = board?.agents?.count { it.checkedIn } ?: 0
    val filtered = AgentRegistry.agents.filter { selectedGroup == null || it.group == selectedGroup }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Agen",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "Status papan (diperbarui berkala)" +
                        (board?.generatedAt?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = { scope.launch { loadBoard() } },
                enabled = !refreshing
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Muat ulang papan")
            }
        }

        boardError?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedGroup == null,
                onClick = { selectedGroup = null },
                label = { Text("Semua") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
            AgentRegistry.groups.forEach { group ->
                FilterChip(
                    selected = selectedGroup == group,
                    onClick = {
                        selectedGroup = if (selectedGroup == group) null else group
                    },
                    label = { Text(group) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            )
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Hidupkan semua 19 agen",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Switch hanya mengatur status aktif di aplikasi ini, " +
                                "bukan menghidupkan server agen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = masterEnabled,
                        onCheckedChange = { value ->
                            scope.launch { container.agentStore.setAllAgentsEnabled(value) }
                        }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "$activeCount / 19 agen aktif di aplikasi" +
                        (board?.let { " • $checkedInCount / ${it.agents.size} Masuk di papan" }.orEmpty()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(filtered, key = { it.id }) { agent ->
                val boardAgent = boardById[agent.id]
                AgentCard(
                    name = agent.name,
                    role = agent.role,
                    color = agent.color,
                    enabled = agentStates[agent.id] == true,
                    boardCheckedIn = boardAgent?.checkedIn,
                    lastCheckIn = boardAgent?.lastCheckIn.orEmpty(),
                    currentTask = boardAgent?.currentTask.orEmpty(),
                    onToggle = { value ->
                        scope.launch { container.agentStore.setAgentEnabled(agent.id, value) }
                    }
                )
            }
        }
    }
}

@Composable
private fun AgentCard(
    name: String,
    role: String,
    color: Long,
    enabled: Boolean,
    boardCheckedIn: Boolean?,
    lastCheckIn: String,
    currentTask: String,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AgentAvatar(
                name = name,
                color = color,
                size = 48.dp,
                showDot = boardCheckedIn != null,
                online = boardCheckedIn == true
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (boardCheckedIn != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusChip(
                            text = if (boardCheckedIn) "Masuk" else "Keluar",
                            online = boardCheckedIn
                        )
                    }
                }
                Text(
                    text = role,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (boardCheckedIn != null) {
                    Text(
                        text = "Terakhir aktif: " +
                            if (lastCheckIn.isBlank()) "—" else relativeTimeLabel(lastCheckIn),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (currentTask.isNotBlank()) {
                    Text(
                        text = "Tugas: $currentTask",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onToggle
            )
        }
    }
}
