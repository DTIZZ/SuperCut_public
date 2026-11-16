package com.supercut.app.timeline

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class ThumbnailKey(
    val uriString: String,
    val timeUs: Long,
    val targetWidthPx: Int
)

/**
 * Byte-bounded thumbnail cache and frame extractor.
 *
 * Uses [MediaMetadataRetriever.OPTION_CLOSEST_SYNC] for fast timeline strip extraction
 * and always releases the retriever in a `finally` block.
 */
class ThumbnailLoader(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    maxCacheBytes: Int = DEFAULT_CACHE_BYTES
) {
    private val cache = object : LruCache<ThumbnailKey, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: ThumbnailKey, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    fun getCached(key: ThumbnailKey): Bitmap? = cache.get(key)

    fun clear() {
        cache.evictAll()
    }

    suspend fun loadThumbnail(
        uri: Uri,
        timeUs: Long,
        targetWidthPx: Int,
        targetHeightPx: Int
    ): Bitmap? {
        val safeWidth = targetWidthPx.coerceIn(32, 512)
        val safeHeight = targetHeightPx.coerceIn(32, 512)
        val key = ThumbnailKey(uri.toString(), timeUs, safeWidth)
        cache.get(key)?.let { return it }

        return withContext(ioDispatcher) {
            coroutineContext.ensureActive()
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val raw = retriever.getFrameAtTime(
                    timeUs.coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: return@withContext null

                val scaled = scaleDownIfNeeded(raw, safeWidth, safeHeight)
                if (scaled !== raw && !raw.isRecycled) {
                    raw.recycle()
                }
                cache.put(key, scaled)
                scaled
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: RuntimeException) {
                null
            } finally {
                try {
                    retriever.release()
                } catch (_: RuntimeException) {
                    // Best-effort release
                }
            }
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        if (bitmap.width <= maxWidth && bitmap.height <= maxHeight) return bitmap
        val ratio = minOf(
            maxWidth.toFloat() / bitmap.width.coerceAtLeast(1),
            maxHeight.toFloat() / bitmap.height.coerceAtLeast(1)
        )
        val outW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val outH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, outW, outH, true)
    }

    companion object {
        const val DEFAULT_CACHE_BYTES: Int = 16 * 1024 * 1024
    }
}
