package id.sukioffice.chat.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.AgentRegistry
import id.sukioffice.chat.data.ChatMessage
import id.sukioffice.chat.data.TtsHelper
import id.sukioffice.chat.data.VoiceHelper
import id.sukioffice.chat.ui.components.AutoModeBanner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Mode chat di layar utama: satu agen, ronde otomatis, atau semua agen. */
private enum class ChatMode { SINGLE, AUTO, ALL }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(container: AppContainer) {
    val messages by container.chatRepository.messages.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var selectedAgentId by remember { mutableStateOf("mario") }
    val selectedAgent = AgentRegistry.agents.find { it.id == selectedAgentId }
        ?: AgentRegistry.agents.first { it.id == "mario" }
    // Mode chat aktif; default Ronde otomatis (feed obrolan seperti v2.2).
    var chatMode by remember { mutableStateOf(ChatMode.AUTO) }
    var modeMenuExpanded by remember { mutableStateOf(false) }
    var agentMenuExpanded by remember { mutableStateOf(false) }
    var autoChatEnabled by remember { mutableStateOf(true) }
    var listening by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var ttsEnabled by remember { mutableStateOf(false) }
    var spokenUpTo by remember { mutableStateOf(-1) }
    var pendingVoiceText by remember { mutableStateOf("") }
    var pendingVoiceAction by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val voiceHelper = remember { VoiceHelper(context.applicationContext) }
    val ttsHelper = remember { TtsHelper(context.applicationContext) }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** Kirim pesan owner sesuai mode aktif: satu agen, atau semua agen. */
    fun sendCurrent(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || sending) return
        sending = true
        scope.launch {
            try {
                when (chatMode) {
                    ChatMode.ALL -> container.chatRepository.sendAll(clean)
                    else -> container.chatRepository.send(clean, selectedAgentId)
                }
            } finally {
                sending = false
            }
        }
    }

    fun sendVoiceText(text: String) {
        sendCurrent(text)
    }

    fun startSttListening() {
        if (voiceHelper.isRecording) {
            Toast.makeText(context, "Berhenti merekam dulu.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!voiceHelper.isSttAvailable()) {
            Toast.makeText(context, "Pengenalan suara tidak tersedia di perangkat ini.", Toast.LENGTH_SHORT).show()
            return
        }
        voiceHelper.onPartial = { partial -> input = partial }
        voiceHelper.onFinal = { finalText ->
            input = ""
            sendVoiceText(finalText)
        }
        voiceHelper.onSttError = { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
        voiceHelper.onStopped = { listening = false }
        voiceHelper.startListening()
        listening = true
    }

    fun stopSttListening() {
        voiceHelper.stopListening()
    }

    fun startVoiceRecording() {
        if (voiceHelper.isListening) voiceHelper.stopListening()
        val path = voiceHelper.startRecording()
        if (path == null) {
            Toast.makeText(context, "Gagal merekam suara.", Toast.LENGTH_SHORT).show()
            return
        }
        pendingVoiceText = ""
        voiceHelper.onPartial = { }
        voiceHelper.onFinal = { finalText -> pendingVoiceText = finalText }
        voiceHelper.onSttError = { }
        voiceHelper.onStopped = { }
        voiceHelper.startListening()
        recording = true
    }

    fun stopVoiceRecording() {
        voiceHelper.stopListening()
        val path = voiceHelper.stopRecording()
        recording = false
        if (path != null) {
            container.chatRepository.addVoiceMessage(path)
            // stopListening() mengirim hasil akhir STT secara asinkron;
            // beri jeda singkat supaya hasil yang datang terlambat tetap terkirim.
            scope.launch {
                delay(800)
                val text = pendingVoiceText.trim()
                pendingVoiceText = ""
                if (text.isNotEmpty()) sendVoiceText(text)
            }
        } else {
            Toast.makeText(context, "Rekaman terlalu pendek atau gagal.", Toast.LENGTH_SHORT).show()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            when (pendingVoiceAction) {
                "stt" -> startSttListening()
                "record" -> startVoiceRecording()
            }
        } else {
            Toast.makeText(context, "Izin mikrofon dibutuhkan untuk suara.", Toast.LENGTH_SHORT).show()
        }
        pendingVoiceAction = null
    }

    fun requestMicOrRun(action: String) {
        if (hasMicPermission()) {
            if (action == "stt") startSttListening() else startVoiceRecording()
        } else {
            pendingVoiceAction = action
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
        // TTS: bacakan balasan agen yang baru masuk, bila speaker hidup.
        if (spokenUpTo == -1) {
            spokenUpTo = messages.size
        } else {
            if (ttsEnabled && messages.size > spokenUpTo) {
                messages.subList(spokenUpTo, messages.size)
                    .filter { it.role == "assistant" && it.text.isNotBlank() }
                    .forEach { ttsHelper.speak(it.text) }
            }
            spokenUpTo = messages.size
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            voiceHelper.destroy()
            ttsHelper.shutdown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Suki Chat", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "19 agen Suki Office",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = {
                        ttsEnabled = !ttsEnabled
                        if (!ttsEnabled) ttsHelper.stop()
                    }) {
                        Icon(
                            imageVector = if (ttsEnabled) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                            contentDescription = if (ttsEnabled) "Matikan suara balasan" else "Bacakan balasan"
                        )
                    }
                    IconButton(onClick = { container.chatRepository.clearHistory() }) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Hapus riwayat"
                        )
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
            AutoModeBannerBox()

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (messages.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Belum ada percakapan.\nTulis perintah untuk agen di bawah.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                items(messages) { message ->
                    MessageBubble(message)
                }
            }

            if (sending) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Obrolan otomatis: agen-agen ngobrol sendiri di layar ini lewat
            // relay; matikan bila hanya mau chat satu-satu.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Obrolan otomatis", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = autoChatEnabled,
                    onCheckedChange = { checked ->
                        autoChatEnabled = checked
                        scope.launch { container.chatRepository.setAutoChat(checked) }
                    }
                )
            }

            // Pemilih mode: tersembunyi di balik satu tombol yang menampilkan
            // mode aktif; ketuk untuk memilih "Satu agen" (lalu pilih agen),
            // "Ronde otomatis", atau "Semua agen". Tidak ada lagi deretan
            // chip yang di-scroll ke samping.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                OutlinedButton(
                    onClick = { modeMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = when (chatMode) {
                            ChatMode.SINGLE -> "Mode: Satu agen — ${selectedAgent.name}"
                            ChatMode.AUTO -> "Mode: Ronde otomatis"
                            ChatMode.ALL -> "Mode: Semua agen"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = "Pilih mode chat"
                    )
                }
                DropdownMenu(
                    expanded = modeMenuExpanded,
                    onDismissRequest = { modeMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Satu agen") },
                        onClick = {
                            modeMenuExpanded = false
                            agentMenuExpanded = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Ronde otomatis") },
                        onClick = {
                            chatMode = ChatMode.AUTO
                            modeMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Semua agen") },
                        onClick = {
                            chatMode = ChatMode.ALL
                            modeMenuExpanded = false
                        }
                    )
                }
                DropdownMenu(
                    expanded = agentMenuExpanded,
                    onDismissRequest = { agentMenuExpanded = false }
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .heightIn(max = 420.dp)
                    ) {
                        AgentRegistry.agents.forEach { agent ->
                            DropdownMenuItem(
                                text = { Text("${agent.name} — ${agent.role}") },
                                onClick = {
                                    selectedAgentId = agent.id
                                    chatMode = ChatMode.SINGLE
                                    agentMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            if (listening) "Mendengarkan..."
                            else if (chatMode == ChatMode.ALL) "Tulis perintah untuk semua agen..."
                            else "Tulis perintah untuk ${selectedAgent.name}..."
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    )
                )
                IconButton(
                    onClick = {
                        if (!recording) {
                            if (listening) stopSttListening() else requestMicOrRun("stt")
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (listening) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = if (listening) "Berhenti mendengarkan" else "Bicara (ubah jadi teks)"
                    )
                }
                IconButton(
                    onClick = {
                        if (!listening) {
                            if (recording) stopVoiceRecording() else requestMicOrRun("record")
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                        contentDescription = if (recording) "Berhenti merekam" else "Rekam pesan suara"
                    )
                }
                FilledIconButton(
                    onClick = {
                        val text = input.trim()
                        if (text.isNotEmpty() && !sending) {
                            sendCurrent(text)
                            input = ""
                        }
                    },
                    enabled = input.isNotBlank() && !sending,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "Kirim"
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoModeBannerBox() {
    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        AutoModeBanner()
    }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    val isUser = message.role.toString().equals("user", ignoreCase = true)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Card(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            colors = CardDefaults.cardColors(
                containerColor = if (isUser) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (message.senderName.isNotBlank()) {
                    Text(
                        text = message.senderName,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                if (message.audioPath.isNotBlank()) {
                    VoiceBubbleRow(
                        message.audioPath,
                        contentColor = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                } else {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = formatTime(message.time),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    },
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}

@Composable
private fun VoiceBubbleRow(audioPath: String, contentColor: Color) {
    val context = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(player) {
        onDispose {
            try {
                player?.release()
            } catch (e: Exception) {
                // Abaikan.
            }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            if (playing) {
                player = null
                playing = false
            } else {
                val file = File(audioPath)
                if (file.exists()) {
                    var mp: MediaPlayer? = null
                    try {
                        mp = MediaPlayer().apply {
                            setDataSource(audioPath)
                            setOnCompletionListener {
                                playing = false
                                player = null
                            }
                            setOnErrorListener { _, _, _ ->
                                playing = false
                                player = null
                                true
                            }
                            prepare()
                            start()
                        }
                        player = mp
                        playing = true
                    } catch (e: Exception) {
                        try {
                            mp?.release()
                        } catch (e2: Exception) {
                            // Abaikan.
                        }
                        Toast.makeText(context, "Tidak bisa memutar pesan suara.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }) {
            Icon(
                imageVector = if (playing) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                contentDescription = if (playing) "Berhenti" else "Putar pesan suara",
                tint = contentColor
            )
        }
        Text(
            text = if (playing) "Memutar..." else "Pesan suara",
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor
        )
    }
}

private fun formatTime(raw: Any?): String = when (raw) {
    null -> ""
    is Long -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(raw))
    is Number -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(raw.toLong()))
    else -> raw.toString()
}
