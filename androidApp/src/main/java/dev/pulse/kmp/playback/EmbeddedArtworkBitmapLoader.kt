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
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Media-session artwork from embedded pictures only. The artwork URI is
 * the audio file itself, so a generic image fallback would read the whole
 * file into memory trying to decode it; no embedded picture, no artwork.
 */
@OptIn(UnstableApi::class)
class EmbeddedArtworkBitmapLoader(context: Context) : BitmapLoader {

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pulse-artwork-loader").apply { isDaemon = true }
    }

    // Latest wins: fast track switches queue stale extractions ahead
    // of the current cover on the single thread; superseded requests
    // complete with null instead of running.
    private val latestRequestId = AtomicLong(0L)

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        loadAsync { decodeCapped(data) }

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap> {
        val data = metadata.artworkData
        if (data != null) return loadAsync { decodeCapped(data) }
        val uri = metadata.artworkUri ?: return Futures.immediateFuture(null)
        return loadBitmap(uri)
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = loadAsync {
        try {
            extractEmbedded(uri)
        } catch (ignored: Throwable) {
            null
        }
    }

    private fun loadAsync(load: () -> Bitmap?): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        val requestId = latestRequestId.incrementAndGet()
        try {
            executor.execute {
                if (requestId != latestRequestId.get()) {
                    future.set(null)
                    return@execute
                }
                // A decode failure must still complete the future, or
                // the session waits on artwork that will never arrive.
                val bitmap = try {
                    load()
                } catch (ignored: Throwable) {
                    null
                }
                future.set(bitmap)
            }
        } catch (ignored: Throwable) {
            // Executor already shut down with the service.
            future.set(null)
        }
        return future
    }

    fun shutdown() {
        executor.shutdown()
    }

    private fun extractEmbedded(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(appContext, uri)
            val bytes = retriever.embeddedPicture ?: return null
            return decodeCapped(bytes)
        } finally {
            try {
                retriever.release()
            } catch (ignored: Throwable) {
                // Nothing useful to do if release fails.
            }
        }
    }

    // Cap dimensions so huge embedded images cannot blow up service memory.
    private fun decodeCapped(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_DIMENSION_PX ||
            bounds.outHeight / sampleSize > MAX_DIMENSION_PX
        ) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private companion object {
        const val MAX_DIMENSION_PX = 512
    }
}
