package id.sukioffice.chat.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Gambar dari URL di dalam bubble chat (tanpa dependensi baru — OkHttp
 * sudah dipakai aplikasi untuk Jerouter + relay). Di-cache di memori
 * (maks 10 gambar, sisi maks 1600px) supaya scroll tidak mengunduh ulang
 * dan memori tetap aman (grok-4.7: 20 bitmap 2048px bisa ~300MB).
 */
private object ImageCache {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val cache = object : LinkedHashMap<String, ImageBitmap>(10, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ImageBitmap>?
        ): Boolean = size > 10
    }

    @Synchronized
    fun get(url: String): ImageBitmap? = cache[url]

    @Synchronized
    private fun put(url: String, bitmap: ImageBitmap) {
        cache[url] = bitmap
    }

    /** Unduh + decode di thread IO; null bila gagal. */
    fun load(url: String): ImageBitmap? {
        get(url)?.let { return it }
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val bytes = response.body?.bytes() ?: return null
            // Batasi ukuran decode (sisi maks 1600) supaya gambar besar
            // tidak menghabiskan memori saat decode.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while ((bounds.outWidth / sample) > 1600 ||
                (bounds.outHeight / sample) > 1600
            ) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?: return null
            val bitmap = decoded.asImageBitmap()
            put(url, bitmap)
            return bitmap
        }
    }
}

sealed interface ImageLoadState {
    data object Loading : ImageLoadState
    data class Ready(val bitmap: ImageBitmap) : ImageLoadState
    data object Failed : ImageLoadState
}

/** Muat gambar dari URL; Loading dulu, lalu Ready atau Failed. */
@Composable
fun rememberNetworkImage(url: String): ImageLoadState {
    var state by remember(url) { mutableStateOf<ImageLoadState>(ImageLoadState.Loading) }
    LaunchedEffect(url) {
        state = ImageLoadState.Loading
        state = withContext(Dispatchers.IO) {
            runCatching { ImageCache.load(url) }.getOrNull()
                ?.let { ImageLoadState.Ready(it) }
                ?: ImageLoadState.Failed
        }
    }
    return state
}

/**
 * Gambar jaringan di dalam bubble: saat memuat tampil placeholder,
 * saat gagal tampil pesan — tidak pernah crash. Ketuk untuk lihat besar
 * (lewat [onClick], mis. membuka dialog layar penuh).
 */
@Composable
fun NetworkImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    onClick: (() -> Unit)? = null
) {
    val state = rememberNetworkImage(url)
    val shape = RoundedCornerShape(12.dp)
    when (state) {
        is ImageLoadState.Loading -> {
            Box(
                modifier = modifier
                    .height(160.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Memuat gambar...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        is ImageLoadState.Failed -> {
            Box(
                modifier = modifier
                    .height(80.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Gambar gagal dimuat",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        is ImageLoadState.Ready -> {
            Image(
                bitmap = state.bitmap,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = modifier
                    .clip(shape)
                    .then(
                        if (onClick != null) Modifier.clickable { onClick() }
                        else Modifier
                    )
            )
        }
    }
}

/** Gambar layar penuh (latar hitam, tombol X di kanan atas). */
// DialogProperties masih @ExperimentalComposeUiApi di Compose 1.7.0 —
// tanpa opt-in ini kompilasi gagal (penyebab run CI 74-105 gagal).
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FullScreenImageDialog(url: String, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            NetworkImage(
                url = url,
                contentDescription = "Gambar besar",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Tutup gambar",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}
