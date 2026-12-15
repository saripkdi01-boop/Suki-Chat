package id.sukioffice.chat.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.RadioButton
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
    onRequestOverlayPermission: () -> Unit,
    onLogout: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val bubbleEnabled by container.agentStore.bubbleEnabled.collectAsState(initial = false)
    val baseUrl by container.agentStore.baseUrl.collectAsState(initial = "")
    val selectedModel by container.agentStore.selectedModel.collectAsState(initial = "")
    val cachedModels by container.agentStore.cachedModels.collectAsState(initial = emptyList())

    var urlText by remember { mutableStateOf(baseUrl) }
    var keyText by remember { mutableStateOf(container.secureStore.getApiKey() ?: "") }
    var modelText by remember { mutableStateOf(selectedModel) }
    var checkResult by remember { mutableStateOf("") }
    var probeResult by remember { mutableStateOf("") }
    var modelsLoading by remember { mutableStateOf(false) }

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
        Text("Akun Owner", style = MaterialTheme.typography.titleMedium)
        Text(
            "Masuk sebagai ${container.ownerStore.ownerName} (pengendali agen). " +
                "Login PIN lokal perangkat, bukan akun server.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = {
            container.ownerStore.logout()
            onLogout()
        }) { Text("Keluar (logout)") }

        Text("Koneksi Dahono", style = MaterialTheme.typography.titleMedium)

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
            placeholder = { Text("Tempel API key Dahono") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = modelText,
            onValueChange = { modelText = it },
            label = { Text("Model") },
            placeholder = { Text("dahono/auto") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val url = urlText.trim()
                    val key = keyText.trim()
                    scope.launch {
                        modelsLoading = true
                        probeResult = ""
                        val result = JerouterClient(url, key).listModels()
                        modelsLoading = false
                        result.fold(
                            onSuccess = { models ->
                                container.agentStore.setCachedModels(models)
                                checkResult = "Daftar model dimuat: ${models.size} model"
                            },
                            onFailure = { error ->
                                checkResult = "Gagal memuat daftar: ${error.message ?: "tidak diketahui"}"
                            }
                        )
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !modelsLoading
            ) {
                Text(if (modelsLoading) "Memuat…" else "Muat daftar model")
            }

            Button(
                onClick = {
                    val url = urlText.trim()
                    val key = keyText.trim()
                    val model = modelText.trim()
                    scope.launch {
                        probeResult = "Mengetes $model…"
                        val t0 = System.currentTimeMillis()
                        val result = JerouterClient(url, key).chat(
                            model = model,
                            system = "Kamu pemeriksa koneksi. Jawab sangat singkat.",
                            messages = listOf("user" to "Jawab dengan satu kata: ok"),
                            maxTokens = 5
                        )
                        val dt = (System.currentTimeMillis() - t0) / 1000.0
                        probeResult = result.fold(
                            onSuccess = { text ->
                                "ON — $model menjawab dalam ${"%.1f".format(dt)} dtk: \"$text\""
                            },
                            onFailure = { error ->
                                "OFF — $model gagal: ${error.message ?: "tidak diketahui"}"
                            }
                        )
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Tes model")
            }
        }

        if (probeResult.isNotEmpty()) {
            Text(probeResult, style = MaterialTheme.typography.bodyMedium)
        }

        if (cachedModels.isNotEmpty()) {
            Text(
                "Pilih model (${cachedModels.size}) — ketuk untuk memakai",
                style = MaterialTheme.typography.titleSmall
            )
            cachedModels.forEach { m ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            modelText = m
                            scope.launch { container.agentStore.setSelectedModel(m) }
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = (modelText == m),
                        onClick = {
                            modelText = m
                            scope.launch { container.agentStore.setSelectedModel(m) }
                        }
                    )
                    Text(m, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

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
            text = "Suki Chat 2.5.0 — Otak chat di aplikasi ini adalah model yang kamu pilih " +
                "di Dahono (bukan Muse Spark). Switch agen tidak menghidupkan server agen " +
                "lain — papan Suki Office bersifat asinkron.",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
