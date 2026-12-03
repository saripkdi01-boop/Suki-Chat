package id.sukioffice.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.JerouterClient
import id.sukioffice.chat.bubble.BubbleService
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    container: AppContainer,
    onRequestOverlayPermission: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val bubbleEnabled by container.agentStore.bubbleEnabled.collectAsState(initial = false)
    val baseUrl by container.agentStore.baseUrl.collectAsState(initial = "")
    val selectedModel by container.agentStore.selectedModel.collectAsState(initial = "")

    var urlText by remember { mutableStateOf(baseUrl) }
    var keyText by remember { mutableStateOf(container.secureStore.getApiKey() ?: "") }
    var modelText by remember { mutableStateOf(selectedModel) }
    var checkResult by remember { mutableStateOf("") }

    // Stores emit asynchronously; fill the fields once the flows deliver a value.
    LaunchedEffect(baseUrl, selectedModel) {
        if (urlText.isBlank()) urlText = baseUrl
        if (modelText.isBlank()) modelText = selectedModel
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Koneksi Jerouter", style = MaterialTheme.typography.titleMedium)

        OutlinedTextField(
            value = urlText,
            onValueChange = { urlText = it },
            label = { Text("Base URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = keyText,
            onValueChange = { keyText = it },
            label = { Text("API Key") },
            placeholder = { Text("Tempel API key Jerouter") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = modelText,
            onValueChange = { modelText = it },
            label = { Text("Model") },
            placeholder = { Text("deepseek-unrestricted") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                val url = urlText.trim()
                val key = keyText.trim()
                val model = modelText.trim()
                scope.launch {
                    container.agentStore.setBaseUrl(url)
                    container.agentStore.setSelectedModel(model)
                    container.secureStore.saveApiKey(key)
                    checkResult = "Memeriksa koneksi…"
                    val result = JerouterClient(url, key).listModels()
                    checkResult = result.fold(
                        onSuccess = { models -> "Terhubung: ${models.size} model tersedia" },
                        onFailure = { error -> "Gagal: ${error.message ?: "tidak diketahui"}" }
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Simpan koneksi")
        }

        if (checkResult.isNotEmpty()) {
            Text(checkResult, style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(Modifier.height(8.dp))
        RelaySettingsSection(container)

        Spacer(Modifier.height(8.dp))
        Text("Bubble mengambang", style = MaterialTheme.typography.titleMedium)

        Button(
            onClick = onRequestOverlayPermission,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Izinkan tampil di atas aplikasi")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Tampilkan bubble")
            Switch(
                checked = bubbleEnabled,
                onCheckedChange = { checked ->
                    scope.launch {
                        container.agentStore.setBubbleEnabled(checked)
                        if (checked) {
                            BubbleService.start(context)
                        } else {
                            BubbleService.stop(context)
                        }
                    }
                }
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Di OPPO (ColorOS): izinkan autostart dan matikan optimasi baterai " +
                    "untuk Suki Chat agar bubble tidak dimatikan sistem.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        Spacer(Modifier.height(8.dp))
        Text("Tentang", style = MaterialTheme.typography.titleMedium)

        Text(
            text = "Suki Chat 1.0.0 — Otak chat di aplikasi ini adalah model yang kamu pilih " +
                "di Jerouter (bukan Muse Spark). Switch agen tidak menghidupkan server agen " +
                "lain — papan Suki Office bersifat asinkron.",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
