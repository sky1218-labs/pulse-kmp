package dev.pulse.kmp.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Executors

/**
 * BitmapLoader for the media session (v1.0.5): MediaItems carry the
 * audio file's own URI as artworkUri, and this loader extracts the
 * embedded cover picture with [MediaMetadataRetriever] — the same
 * source the in-app artwork uses — so the notification / lock screen
 * shows real cover art instead of the app icon. Anything that is not
 * an audio file with embedded art falls back to Media3's default
 * [DataSourceBitmapLoader]. Decoding is capped at ~512px: notification
 * art never needs full resolution, and huge embedded images must not
 * blow up the service's memory.
 */
@OptIn(UnstableApi::class)
class EmbeddedArtworkBitmapLoader(context: Context) : BitmapLoader {

    private val appContext = context.applicationContext
    private val fallback = DataSourceBitmapLoader(appContext)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pulse-artwork-loader").apply { isDaemon = true }
    }

    override fun supportsMimeType(mimeType: String): Boolean = fallback.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        executor.execute { future.set(decodeCapped(data)) }
        return future
    }

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap> {
        val data = metadata.artworkData
        if (data != null) {
            val future = SettableFuture.create<Bitmap>()
            executor.execute { future.set(decodeCapped(data)) }
            return future
        }
        val uri = metadata.artworkUri ?: return Futures.immediateFuture(null)
        return loadBitmap(uri)
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        executor.execute {
            val bitmap = try {
                extractEmbedded(uri)
            } catch (t: Throwable) {
                null
            }
            if (bitmap != null) {
                future.set(bitmap)
            } else {
                // Not an audio file (or no embedded art): let the
                // default loader try (real image URIs, http, ...).
                try {
                    future.set(fallback.loadBitmap(uri).get())
                } catch (t: Throwable) {
                    future.set(null)
                }
            }
        }
        return future
    }

    private fun extractEmbedded(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(appContext, uri)
            val bytes = retriever.embeddedPicture ?: return null
            return decodeCapped(bytes)
        } finally {
            try { retriever.release() } catch (t: Throwable) { /* ignore */ }
        }
    }

    private fun decodeCapped(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > MAX_PX || bounds.outHeight / sample > MAX_PX) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private companion object {
        const val MAX_PX = 512
    }
}
