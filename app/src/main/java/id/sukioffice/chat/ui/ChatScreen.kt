package id.sukioffice.chat.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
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
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.AgentRegistry
import id.sukioffice.chat.data.ChatMessage
import id.sukioffice.chat.data.TtsHelper
import id.sukioffice.chat.data.VoiceHelper
import id.sukioffice.chat.ui.components.AutoModeBanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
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
    val providerIdentities by container.agentStore.providerIdentities.collectAsState(initial = emptyMap())
    val selectedAgent = AgentRegistry.agents.find { it.id == selectedAgentId }
        ?: AgentRegistry.agents.first { it.id == "mario" }
    // Mode chat aktif; default Ronde otomatis (feed obrolan seperti v2.2).
    var chatMode by remember { mutableStateOf(ChatMode.AUTO) }
    var modeMenuExpanded by remember { mutableStateOf(false) }
    var agentMenuExpanded by remember { mutableStateOf(false) }
    var autoChatEnabled by remember { mutableStateOf(true) }
    // Banner Mode Otomatis bisa ditutup; tetap terlihat sampai pengguna menutupnya.
    var showAutoBanner by rememberSaveable { mutableStateOf(true) }
    // Daftar pin (ala Telegram) — bar di paling atas; daftarnya baru muncul
    // saat pin diketuk.
    val pinned by container.chatRepository.pinned.collectAsState()
    var pinMenuExpanded by remember { mutableStateOf(false) }
    // Pemisah tanggal ala WhatsApp ("Hari ini" / "Kemarin" /
    // "3 Desember 2026") disisipkan tiap ganti hari. todayKey ikut jadi
    // kunci remember supaya label "Hari ini/Kemarin" tidak basi setelah
    // tengah malam.
    val todayKey = dayKey(System.currentTimeMillis())
    val chatItems = remember(messages, todayKey) { buildChatItems(messages) }
    // Draf jawaban yang sedang di-stream (messageId -> pesan parsial).
    val streaming by container.chatRepository.streaming.collectAsState()
    val streamingEntries = streaming.entries.toList()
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Kegagalan kirim (mis. DataStore/socket) tidak boleh
                // menutup aplikasi; tampilkan saja sebagai toast.
                Toast.makeText(
                    context,
                    "Gagal mengirim: ${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_SHORT
                ).show()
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

    LaunchedEffect(messages.size, streaming) {
        // Gulir ke item terakhir (termasuk bubble streaming dan placeholder
        // "Belum ada percakapan" bila riwayat kosong).
        val lastIndex = (if (messages.isEmpty()) 1 else 0) +
            chatItems.size + streaming.size - 1
        if (lastIndex >= 0) {
            listState.animateScrollToItem(lastIndex)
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
                            text = "20 agen Suki Office",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    // Bila banner ditutup, ikon info kecil ini menampilkannya lagi.
                    // Tombol 40dp: di bawah anjuran Material3 (48dp), tapi sesuai
                    // permintaan pemilik supaya tampilan lebih ringkas.
                    if (!showAutoBanner) {
                        IconButton(
                            onClick = { showAutoBanner = true },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = "Tentang Mode Otomatis",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            ttsEnabled = !ttsEnabled
                            if (!ttsEnabled) ttsHelper.stop()
                        },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = if (ttsEnabled) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                            contentDescription = if (ttsEnabled) "Matikan suara balasan" else "Bacakan balasan",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { container.chatRepository.clearHistory() },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Hapus riwayat",
                            modifier = Modifier.size(20.dp)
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
            // Bar pin ala Telegram di paling atas: satu baris ringkas; ketuk
            // untuk melihat daftar pesan yang di-pin (bernomor). Ketuk item
            // untuk lompat ke pesannya, X untuk lepas pin.
            val clipboard = LocalClipboardManager.current
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { pinMenuExpanded = true }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (pinned.isEmpty()) {
                            "Pesan yang di-pin"
                        } else {
                            "Pesan yang di-pin (${pinned.size})"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = "Lihat pesan yang di-pin",
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = pinMenuExpanded,
                    onDismissRequest = { pinMenuExpanded = false }
                ) {
                    if (pinned.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("Belum ada pesan yang di-pin") },
                            onClick = { pinMenuExpanded = false }
                        )
                    } else {
                        pinned.forEachIndexed { index, pinnedMsg ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = "${index + 1}. " +
                                                pinnedMsg.senderName.ifBlank { "Owner" } +
                                                " — " + pinnedMsg.text.take(60),
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2
                                        )
                                        Text(
                                            text = formatTime(pinnedMsg.time),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                onClick = {
                                    pinMenuExpanded = false
                                    val target = messages.indexOfFirst {
                                        it.time == pinnedMsg.time && it.text == pinnedMsg.text
                                    }
                                    if (target >= 0) {
                                        scope.launch { listState.animateScrollToItem(target) }
                                    }
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            container.chatRepository.unpinMessage(pinnedMsg)
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Lepas pin",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }

            if (showAutoBanner) {
                AutoModeBannerBox(onDismiss = { showAutoBanner = false })
            }

            // Daftar pesan: pemisah tanggal + bubble + draf streaming.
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
                items(chatItems) { item ->
                    when (item) {
                        is ChatListItem.DateSeparator -> DateSeparatorChip(item.label)
                        is ChatListItem.MessageItem -> MessageBubble(
                            message = item.message,
                            isPinned = container.chatRepository.isPinned(item.message),
                            onCopy = {
                                clipboard.setText(AnnotatedString(item.message.text))
                                Toast.makeText(context, "Pesan disalin", Toast.LENGTH_SHORT).show()
                            },
                            onTogglePin = {
                                if (container.chatRepository.isPinned(item.message)) {
                                    container.chatRepository.unpinMessage(item.message)
                                } else {
                                    container.chatRepository.pinMessage(item.message)
                                }
                            }
                        )
                    }
                }
                // Bubble "mengetik": draf jawaban streaming (belum final).
                items(streamingEntries, key = { it.key }) { (_, draft) ->
                    MessageBubble(
                        message = draft,
                        isPinned = false,
                        isStreaming = true,
                        onCopy = {
                            clipboard.setText(AnnotatedString(draft.text))
                            Toast.makeText(context, "Pesan disalin", Toast.LENGTH_SHORT).show()
                        },
                        onTogglePin = {}
                    )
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
                // JANGAN bungkus item dengan Column(verticalScroll) di sini:
                // DropdownMenu Material3 sudah menggulir isinya sendiri,
                // jadi scroll bersarang di dalamnya diukur dengan tinggi
                // tak hingga dan melempar IllegalStateException
                // ("Vertically scrollable component was measured with an
                // infinity maximum height constraints") — aplikasi force
                // close begitu pengguna memilih mode "Satu agen"
                // (dilaporkan Piras 2026-12-15). Item langsung saja;
                // menu yang menggulir daftar 20 agen ini.
                DropdownMenu(
                    expanded = agentMenuExpanded,
                    onDismissRequest = { agentMenuExpanded = false }
                ) {
                    AgentRegistry.agents.forEach { agent ->
                        DropdownMenuItem(
                            text = { Text("${agent.name} — ${agent.role} • ${providerIdentities[agent.id]?.provider ?: agent.provider}") },
                            onClick = {
                                selectedAgentId = agent.id
                                chatMode = ChatMode.SINGLE
                                agentMenuExpanded = false
                            }
                        )
                    }
                }
            }

            // Baris ketik: tombol 40dp (di bawah anjuran Material3 48dp, tapi
            // sesuai permintaan pemilik supaya ringkas) + jarak antar tombol
            // dipersempit, supaya kolom ketik dapat ruang lebih lebar.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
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
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = if (listening) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = if (listening) "Berhenti mendengarkan" else "Bicara (ubah jadi teks)",
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = {
                        if (!listening) {
                            if (recording) stopVoiceRecording() else requestMicOrRun("record")
                        }
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = if (recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                        contentDescription = if (recording) "Berhenti merekam" else "Rekam pesan suara",
                        modifier = Modifier.size(20.dp)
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
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "Kirim",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoModeBannerBox(onDismiss: () -> Unit) {
    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        AutoModeBanner(onDismiss = onDismiss)
    }
}

// combinedClickable masih @ExperimentalFoundationApi di Compose 1.7.0 —
// tanpa opt-in ini kompilasi gagal (penyebab run CI 74-105 gagal).
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    isPinned: Boolean,
    onCopy: () -> Unit,
    onTogglePin: () -> Unit,
    isStreaming: Boolean = false
) {
    val isUser = message.role.toString().equals("user", ignoreCase = true)
    // Tekan lama bubble: menu Salin pesan / Pin pesan (ala Telegram).
    var menuExpanded by remember { mutableStateOf(false) }
    // Gambar lampiran agen: ketuk untuk lihat besar.
    var fullImage by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Box {
            Card(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { menuExpanded = true }
                    ),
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
                    if (message.imageUrl.isNotBlank()) {
                        // Gambar lampiran agen (dari field imageUrl relay):
                        // tampil di bubble, ketuk untuk lihat besar.
                        NetworkImage(
                            url = message.imageUrl,
                            contentDescription = "Gambar dari " +
                                message.senderName.ifBlank { "agen" },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp),
                            contentScale = ContentScale.Crop,
                            onClick = { fullImage = true }
                        )
                        Spacer(modifier = Modifier.height(6.dp))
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
                        // Bubble Markdown: kode + tabel + salin (tekan lama / tombol).
                        MarkdownMessage(
                            text = message.text,
                            textColor = if (isUser) {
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
                        // Jam minimal 12sp (labelSmall bawaan 11sp) supaya
                        // tetap terbaca (review UI/UX Luna).
                        fontSize = 12.sp,
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        },
                        modifier = Modifier.align(Alignment.End)
                    )
                    if (isStreaming) {
                        Text(
                            text = "Mengetik...",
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
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Salin pesan") },
                    onClick = {
                        menuExpanded = false
                        onCopy()
                    }
                )
                // Draf streaming belum final — belum bisa di-pin.
                if (!isStreaming) {
                    DropdownMenuItem(
                        text = { Text(if (isPinned) "Lepas pin" else "Pin pesan") },
                        onClick = {
                            menuExpanded = false
                            onTogglePin()
                        }
                    )
                }
            }
        }
    }
    if (fullImage && message.imageUrl.isNotBlank()) {
        FullScreenImageDialog(
            url = message.imageUrl,
            onDismiss = { fullImage = false }
        )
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

// ---------------------------------------------------------------- pemisah tanggal
// Beranda chat ala grup WhatsApp: tiap ganti hari disisipi pil tanggal —
// "Hari ini", "Kemarin", atau tanggal ("3 Desember 2026"). Jam tiap pesan
// tetap tampil di bubble-nya (formatTime di atas).
private sealed interface ChatListItem {
    data class DateSeparator(val label: String) : ChatListItem
    data class MessageItem(val message: ChatMessage) : ChatListItem
}

private fun buildChatItems(messages: List<ChatMessage>): List<ChatListItem> {
    val out = ArrayList<ChatListItem>(messages.size + 4)
    var prevDay: String? = null
    for (m in messages) {
        // Pesan tanpa waktu (time 0, dari riwayat lama) dikelompokkan sendiri
        // di bawah pil "Pesan lama", bukan dicampur ke hari lain.
        val day = if (m.time <= 0L) "unknown" else dayKey(m.time)
        if (day != prevDay) {
            val label = if (day == "unknown") "Pesan lama" else dateSeparatorLabel(m.time)
            out.add(ChatListItem.DateSeparator(label))
            prevDay = day
        }
        out.add(ChatListItem.MessageItem(m))
    }
    return out
}

private fun dayKey(time: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))

private fun isSameDay(a: Long, b: Long): Boolean {
    val ca = Calendar.getInstance().apply { timeInMillis = a }
    val cb = Calendar.getInstance().apply { timeInMillis = b }
    return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
        ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
}

private fun dateSeparatorLabel(time: Long): String {
    if (time <= 0L) return "Hari ini"
    val now = Calendar.getInstance()
    if (isSameDay(time, now.timeInMillis)) return "Hari ini"
    now.add(Calendar.DAY_OF_YEAR, -1)
    if (isSameDay(time, now.timeInMillis)) return "Kemarin"
    return SimpleDateFormat("d MMMM yyyy", Locale("id", "ID")).format(Date(time))
}

/** Pil tanggal kecil di tengah daftar pesan, ala WhatsApp. */
@Composable
private fun DateSeparatorChip(label: String) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 1.dp
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}
