package com.supercut.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException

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

            val displayName = VideoUris.displayName(context.contentResolver, uri)
            val sizeBytes = VideoUris.sizeBytes(context.contentResolver, uri)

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
                    isHdr = isHdr,
                    sizeBytes = sizeBytes
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            // MediaExtractor throws this checked exception for unreadable or corrupt files;
            // it used to escape and crash the app.
            Result.failure(IOException(UNREADABLE_MESSAGE, e))
        } catch (e: Exception) {
            Result.failure(e)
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

    private companion object {
        const val UNREADABLE_MESSAGE =
            "Can't read this video. It may be damaged, or SuperCut wasn't given access to it."
    }
}
