package id.sukioffice.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import id.sukioffice.chat.data.RelayState
import kotlinx.coroutines.launch

/**
 * Bagian Pengaturan untuk Suki Relay.
 *
 * ASUMSI INTEGRASI (parent yang memasang): AppContainer harus menyediakan
 * `val relayStore: RelayStore` dan `val relayClient: RelayClient`.
 * Composable ini HANYA memakai keduanya — SettingsScreen.kt dan file lain
 * tidak disentuh di sini.
 */
@Composable
fun RelaySettingsSection(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val relayUrl by container.relayStore.relayUrl.collectAsState(initial = "")
    val relayState by container.relayClient.state.collectAsState(initial = RelayState.Disconnected)
    // A2A (beta): saklar + status task terakhir dari ChatRepository.
    val a2aEnabled by container.agentStore.a2aEnabled.collectAsState(initial = false)
    val lastA2aStatus by container.chatRepository.lastA2aStatus.collectAsState(initial = "belum pernah dipakai")

    // URL kartu hub A2A — turunan dari RELAY_URL (ws:// → http://).
    val a2aHubCardUrl = remember(relayUrl) {
        val base = relayUrl.trim()
            .removePrefix("ws://").removePrefix("wss://")
            .let { if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it" }
            .trimEnd('/')
        if (base.isBlank() || base == "http://") "" else "$base/.well-known/agent-card.json"
    }

    var urlText by remember { mutableStateOf(relayUrl) }
    var notice by remember { mutableStateOf("") }

    LaunchedEffect(relayUrl) {
        if (urlText.isBlank()) urlText = relayUrl
    }

    val statusText = when (val s = relayState) {
        RelayState.Disconnected -> "Terputus"
        RelayState.Connecting -> "Menghubungkan…"
        RelayState.Connected -> "Terhubung ke relay"
        is RelayState.Failed -> "Gagal: ${s.message}"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Suki Relay (chat 20 agen via relay)", style = MaterialTheme.typography.titleMedium)

        OutlinedTextField(
            value = urlText,
            onValueChange = { urlText = it },
            label = { Text("RELAY_URL") },
            placeholder = { Text("ws://<host-vps>:8787") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                val url = urlText.trim()
                scope.launch {
                    container.relayStore.setRelayUrl(url)
                    notice = if (url.isBlank()) {
                        container.relayClient.disconnect()
                        "URL relay dikosongkan — relay nonaktif."
                    } else {
                        container.relayClient.connect(url)
                        "Menyimpan & menghubungkan…"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Simpan & hubungkan")
        }

        Button(
            onClick = {
                container.relayClient.disconnect()
                notice = "Relay diputuskan."
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Putuskan")
        }

        Text("Status: $statusText", style = MaterialTheme.typography.bodyMedium)
        if (notice.isNotEmpty()) {
            Text(notice, style = MaterialTheme.typography.bodyMedium)
        }

        // A2A (Agent2Agent v1.0.1, beta): jalur HTTP JSON-RPC + SSE tambahan
        // di samping WebSocket. Default MATI. Relay juga harus A2A_ENABLED=true.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Pakai A2A (beta)", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = a2aEnabled,
                onCheckedChange = { v -> scope.launch { container.agentStore.setA2aEnabled(v) } }
            )
        }
        if (a2aHubCardUrl.isNotBlank()) {
            Text("Kartu hub A2A: $a2aHubCardUrl", style = MaterialTheme.typography.bodySmall)
        }
        Text("Status A2A terakhir: $lastA2aStatus", style = MaterialTheme.typography.bodySmall)

        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Relay adalah server perantara di VPS. Tanpa relay, " +
                    "chat tetap jalan langsung ke Dahono.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}
