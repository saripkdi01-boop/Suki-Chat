package id.sukioffice.chat.data

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.io.File
import java.util.Locale

/**
 * Bantuan suara on-device (tanpa server tambahan):
 * - STT lewat [SpeechRecognizer] (bahasa Indonesia),
 * - rekam pesan suara lewat [MediaRecorder] (AAC .m4a di filesDir),
 * - TTS lewat [TextToSpeech] (lihat [TtsHelper]).
 * Semua dibuat/dilepas eksplisit lewat [destroy]; jangan dipakai setelah itu.
 */
class VoiceHelper(private val context: Context) {

    var onPartial: ((String) -> Unit)? = null
    var onFinal: ((String) -> Unit)? = null
    var onSttError: ((String) -> Unit)? = null
    var onStopped: (() -> Unit)? = null

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var finalDelivered = false

    private var recorder: MediaRecorder? = null
    private var recordingPath: String? = null

    val isListening: Boolean get() = listening
    val isRecording: Boolean get() = recorder != null

    fun isSttAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(context)

    /** Mulai mendengarkan (STT). Callback final hanya dikirim sekali per sesi. */
    fun startListening() {
        if (listening) return
        if (!isSttAvailable()) {
            onSttError?.invoke("Pengenalan suara tidak tersedia di perangkat ini.")
            return
        }
        finalDelivered = false
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        try {
            val rec = SpeechRecognizer.createSpeechRecognizer(context)
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    listening = false
                    onSttError?.invoke("Pengenalan suara gagal (kode $error).")
                    onStopped?.invoke()
                }

                override fun onResults(results: Bundle?) {
                    listening = false
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (text.isNotBlank() && !finalDelivered) {
                        finalDelivered = true
                        onFinal?.invoke(text)
                    }
                    onStopped?.invoke()
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) onPartial?.invoke(text)
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            recognizer = rec
            listening = true
            rec.startListening(intent)
        } catch (e: Exception) {
            listening = false
            recognizer = null
            onSttError?.invoke("Tidak bisa memulai pengenalan suara: ${e.message}")
            onStopped?.invoke()
        }
    }

    fun stopListening() {
        try {
            recognizer?.stopListening()
        } catch (e: Exception) {
            // Abaikan: recognizer sudah berhenti / rusak.
        }
    }

    /** Mulai merekam pesan suara. Mengembalikan path file, atau null bila gagal. */
    fun startRecording(): String? {
        if (recorder != null) return recordingPath
        val dir = File(context.filesDir, "voice_notes").apply { mkdirs() }
        val path = File(dir, "vn-${System.currentTimeMillis()}.m4a").absolutePath
        return try {
            val rec = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(path)
                prepare()
                start()
            }
            recorder = rec
            recordingPath = path
            path
        } catch (e: Exception) {
            recorder = null
            recordingPath = null
            null
        }
    }

    /** Berhenti merekam. Mengembalikan path file, atau null bila rekaman gagal/terlalu pendek. */
    fun stopRecording(): String? {
        val rec = recorder ?: return null
        recorder = null
        val path = recordingPath
        recordingPath = null
        return try {
            rec.stop()
            rec.release()
            if (path != null && File(path).length() > 0) path else null
        } catch (e: Exception) {
            try {
                rec.release()
            } catch (e2: Exception) {
                // Abaikan: release kedua kalinya.
            }
            if (path != null) File(path).delete()
            null
        }
    }

    /** Lepas STT + perekam. Panggil saat layar ditinggalkan. */
    fun destroy() {
        try {
            recorder?.release()
        } catch (e: Exception) {
            // Abaikan.
        }
        recorder = null
        recordingPath = null
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
            // Abaikan.
        }
        recognizer = null
        listening = false
    }
}

/**
 * Bacakan balasan agen dengan TTS bawaan Android (on-device, tanpa server).
 * Default tidak bicara — layar Chat yang menghidupkan lewat [speak].
 */
class TtsHelper(context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("id", "ID"))
                if (result == TextToSpeech.LANG_MISSING_DATA ||
                    result == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    tts?.setLanguage(Locale.getDefault())
                }
                ready = true
            }
        }
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "suki-${System.currentTimeMillis()}")
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            // Abaikan.
        }
        tts = null
        ready = false
    }
}
