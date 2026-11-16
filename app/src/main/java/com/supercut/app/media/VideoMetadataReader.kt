package com.supercut.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

interface MetadataReader {
    suspend fun read(uri: Uri): Result<VideoMetadata>
}

/**
 * Reads video track metadata defensively from untrusted URIs.
 * Always releases [MediaExtractor] and [MediaMetadataRetriever] in `finally`.
 */
class VideoMetadataReader(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher
) : MetadataReader {

    override suspend fun read(uri: Uri): Result<VideoMetadata> = withContext(ioDispatcher) {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            extractor.setDataSource(context, uri, null)
            retriever.setDataSource(context, uri)

            val trackCount = extractor.trackCount
            if (trackCount <= 0) {
                return@withContext Result.failure(
                    IllegalArgumentException("No media tracks found in $uri")
                )
            }

            var hasVideo = false
            var hasAudio = false
            var videoMime: String? = null
            var width = 0
            var height = 0
            var durationUs = 0L
            var frameRate: Float? = null
            var isHdr = false

            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && !hasVideo) {
                    hasVideo = true
                    videoMime = mime
                    width = if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                        format.getInteger(MediaFormat.KEY_WIDTH).coerceIn(0, 16384)
                    } else 0
                    height = if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                        format.getInteger(MediaFormat.KEY_HEIGHT).coerceIn(0, 16384)
                    } else 0
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
                    }
                    if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        frameRate = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrNull()
                            ?: runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                                .getOrNull()
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)
                    ) {
                        val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                        isHdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                            transfer == MediaFormat.COLOR_TRANSFER_HLG
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }

            if (!hasVideo) {
                return@withContext Result.failure(
                    IllegalArgumentException("File does not contain a video track")
                )
            }

            if (durationUs <= 0L) {
                val durationMsStr = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )
                val durationMs = durationMsStr?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                durationUs = durationMs * 1_000L
            }

            if (durationUs <= 0L) {
                return@withContext Result.failure(
                    IllegalArgumentException("Video has zero or unreadable duration")
                )
            }

            val rotation = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?.let { ((it % 360) + 360) % 360 }
                ?: 0

            val displayName = resolveDisplayName(uri)

            Result.success(
                VideoMetadata(
                    uriString = uri.toString(),
                    displayName = displayName,
                    durationUs = durationUs,
                    width = width,
                    height = height,
                    rotationDegrees = rotation,
                    mimeType = videoMime,
                    hasVideoTrack = true,
                    hasAudioTrack = hasAudio,
                    frameRate = frameRate,
                    isHdr = isHdr
                )
            )
        } catch (se: SecurityException) {
            Result.failure(se)
        } catch (iae: IllegalArgumentException) {
            Result.failure(iae)
        } catch (re: RuntimeException) {
            Result.failure(re)
        } finally {
            try {
                extractor.release()
            } catch (_: RuntimeException) {
            }
            try {
                retriever.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.lastPathSegment ?: "video.mp4"
        }
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (col >= 0) cursor.getString(col) else null
                } else null
            } ?: uri.lastPathSegment ?: "video.mp4"
        } catch (_: SecurityException) {
            uri.lastPathSegment ?: "video.mp4"
        } catch (_: IllegalArgumentException) {
            uri.lastPathSegment ?: "video.mp4"
        }
    }
}
