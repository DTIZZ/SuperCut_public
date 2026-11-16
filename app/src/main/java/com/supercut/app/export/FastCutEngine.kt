package com.supercut.app.export

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.supercut.app.edl.TimeRangeUs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/**
 * Stream-copy (remux) cut engine.
 *
 * Enforces Fast Mode invariants:
 * 1. Segment starts snap *forward* to the next sync frame (`SEEK_TO_NEXT_SYNC`), never backward.
 * 2. Segment ends stay exact (`sampleTime < segment.endUs`).
 * 3. Audio is re-aligned to the *actual snapped* video start.
 * 4. Samples are written in their natural decode order with their real timestamps; never reordered.
 */
class FastCutEngine(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher
) : CutEngine {

    override suspend fun export(
        request: ExportRequest,
        onProgress: (Float) -> Unit
    ): ExportResult = withContext(ioDispatcher) {
        if (request.keptSegments.isEmpty()) {
            return@withContext ExportResult.Error("No kept segments to export")
        }

        val videoExtractor = MediaExtractor()
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(context, request.sourceUri, null)

            var srcVideoTrack = -1
            var srcAudioTrack = -1
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null
            var maxBufferSize = DEFAULT_BUFFER_SIZE

            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && srcVideoTrack == -1) {
                    srcVideoTrack = i
                    videoFormat = fmt
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufferSize = maxOf(maxBufferSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                } else if (mime.startsWith("audio/") && srcAudioTrack == -1) {
                    srcAudioTrack = i
                    audioFormat = fmt
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufferSize = maxOf(maxBufferSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }

            if (srcVideoTrack == -1 || videoFormat == null) {
                return@withContext ExportResult.Error("Source file has no video track")
            }

            muxer = MediaMuxer(request.outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (request.rotationDegrees != 0) {
                muxer.setOrientationHint(request.rotationDegrees)
            }

            val dstVideoTrack = muxer.addTrack(videoFormat)
            var dstAudioTrack = -1
            if (srcAudioTrack != -1 && audioFormat != null) {
                dstAudioTrack = muxer.addTrack(audioFormat)
                audioExtractor = MediaExtractor().apply {
                    setDataSource(context, request.sourceUri, null)
                    selectTrack(srcAudioTrack)
                }
            }

            videoExtractor.selectTrack(srcVideoTrack)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(maxBufferSize.coerceIn(DEFAULT_BUFFER_SIZE, MAX_BUFFER_SIZE))
            val bufferInfo = MediaCodec.BufferInfo()
            val totalDurationUs = request.keptSegments.sumOf { it.durationUs }.coerceAtLeast(1L)
            var processedDurationUs = 0L
            var outputOffsetUs = 0L

            for (segment in request.keptSegments) {
                coroutineContext.ensureActive()

                val snappedStartUs = seekForwardToSync(videoExtractor, segment)
                    ?: continue

                if (snappedStartUs >= segment.endUs) {
                    processedDurationUs += segment.durationUs
                    onProgress((processedDurationUs.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 1f))
                    continue
                }

                // Write video samples in natural decode order
                var maxVideoPtsInSegmentUs = snappedStartUs
                while (true) {
                    coroutineContext.ensureActive()
                    val sampleTimeUs = videoExtractor.sampleTime
                    if (sampleTimeUs < 0L || sampleTimeUs >= segment.endUs) break

                    buffer.clear()
                    val sampleSize = videoExtractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break

                    val relativePtsUs = (sampleTimeUs - snappedStartUs).coerceAtLeast(0L)
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = outputOffsetUs + relativePtsUs
                    bufferInfo.flags = videoExtractor.sampleFlags

                    muxer.writeSampleData(dstVideoTrack, buffer, bufferInfo)
                    if (sampleTimeUs > maxVideoPtsInSegmentUs) {
                        maxVideoPtsInSegmentUs = sampleTimeUs
                    }

                    if (!videoExtractor.advance()) break
                }

                // Re-align audio to the actual snapped video start
                if (audioExtractor != null && dstAudioTrack != -1) {
                    audioExtractor.seekTo(snappedStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    while (true) {
                        coroutineContext.ensureActive()
                        val audioTimeUs = audioExtractor.sampleTime
                        if (audioTimeUs < 0L || audioTimeUs >= segment.endUs) break

                        if (audioTimeUs < snappedStartUs) {
                            if (!audioExtractor.advance()) break
                            continue
                        }

                        buffer.clear()
                        val sampleSize = audioExtractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val relativePtsUs = (audioTimeUs - snappedStartUs).coerceAtLeast(0L)
                        bufferInfo.offset = 0
                        bufferInfo.size = sampleSize
                        bufferInfo.presentationTimeUs = outputOffsetUs + relativePtsUs
                        bufferInfo.flags = audioExtractor.sampleFlags

                        muxer.writeSampleData(dstAudioTrack, buffer, bufferInfo)
                        if (!audioExtractor.advance()) break
                    }
                }

                val segmentActualSpanUs = (segment.endUs - snappedStartUs).coerceAtLeast(0L)
                outputOffsetUs += segmentActualSpanUs
                processedDurationUs += segment.durationUs
                onProgress((processedDurationUs.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 1f))
            }

            onProgress(1f)
            ExportResult.Success(request.outputFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ExportResult.Error("Permission denied reading source video", se)
        } catch (e: Exception) {
            ExportResult.Error("Fast export failed: ${e.message ?: "unknown error"}", e)
        } finally {
            try {
                if (muxerStarted) {
                    muxer?.stop()
                }
            } catch (_: RuntimeException) {
            }
            try {
                muxer?.release()
            } catch (_: RuntimeException) {
            }
            try {
                videoExtractor.release()
            } catch (_: RuntimeException) {
            }
            try {
                audioExtractor?.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    /**
     * Seeks strictly forward to the next sync frame at or after [segment.startUs].
     */
    private fun seekForwardToSync(extractor: MediaExtractor, segment: TimeRangeUs): Long? {
        extractor.seekTo(segment.startUs, MediaExtractor.SEEK_TO_NEXT_SYNC)
        var t = extractor.sampleTime
        while (t >= 0L && t < segment.startUs) {
            if (!extractor.advance()) return null
            t = extractor.sampleTime
        }
        return if (t >= 0L) t else null
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 1024 * 1024
        private const val MAX_BUFFER_SIZE = 8 * 1024 * 1024
    }
}
