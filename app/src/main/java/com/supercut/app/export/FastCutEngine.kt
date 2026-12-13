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
        val audioLanes = mutableListOf<AudioLane>()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(context, request.sourceUri, null)

            var srcVideoTrack = -1
            var videoFormat: MediaFormat? = null
            // Every audio track is kept (not just the first), so nothing is lost on replace.
            val srcAudioTracks = mutableListOf<Pair<Int, MediaFormat>>()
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
                } else if (mime.startsWith("audio/")) {
                    srcAudioTracks += i to fmt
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
            for ((srcTrack, format) in srcAudioTracks) {
                val dstTrack = muxer.addTrack(format)
                val extractor = MediaExtractor()
                audioLanes += AudioLane(extractor, dstTrack)
                extractor.setDataSource(context, request.sourceUri, null)
                extractor.selectTrack(srcTrack)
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

                // Video in natural decode order, then audio re-aligned to the snapped video start.
                copySamples(
                    videoExtractor, muxer, dstVideoTrack, buffer, bufferInfo,
                    fromUs = snappedStartUs, untilUs = segment.endUs, outputOffsetUs = outputOffsetUs,
                    skipEarlierSamples = false
                )
                for (lane in audioLanes) {
                    lane.extractor.seekTo(snappedStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    copySamples(
                        lane.extractor, muxer, lane.dstTrack, buffer, bufferInfo,
                        fromUs = snappedStartUs, untilUs = segment.endUs, outputOffsetUs = outputOffsetUs,
                        skipEarlierSamples = true
                    )
                }

                val segmentActualSpanUs = (segment.endUs - snappedStartUs).coerceAtLeast(0L)
                outputOffsetUs += segmentActualSpanUs
                processedDurationUs += segment.durationUs
                onProgress((processedDurationUs.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 1f))
            }

            // stop() writes the index (moov). If it fails the file is unplayable, so it must be
            // reported as an error here rather than swallowed in finally.
            muxerStarted = false
            muxer.stop()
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
            for (lane in audioLanes) {
                try {
                    lane.extractor.release()
                } catch (_: RuntimeException) {
                }
            }
        }
    }

    /**
     * Writes the samples of [extractor]'s selected track with time in `[fromUs, untilUs)` to
     * [track], in the order the extractor yields them, re-timed so [fromUs] lands on
     * [outputOffsetUs].
     *
     * Samples timed before [fromUs] are dropped when [skipEarlierSamples] is set (audio after a
     * sync seek). Otherwise they are kept with their time clamped to [fromUs], so B-frames that
     * follow the keyframe in decode order are never dropped or reordered (video).
     */
    private suspend fun copySamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        track: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        fromUs: Long,
        untilUs: Long,
        outputOffsetUs: Long,
        skipEarlierSamples: Boolean
    ) {
        while (true) {
            coroutineContext.ensureActive()
            val sampleTimeUs = extractor.sampleTime
            if (sampleTimeUs < 0L || sampleTimeUs >= untilUs) return

            if (sampleTimeUs >= fromUs || !skipEarlierSamples) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) return
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = outputOffsetUs + (sampleTimeUs - fromUs).coerceAtLeast(0L)
                info.flags = muxerFlags(extractor.sampleFlags)
                muxer.writeSampleData(track, buffer, info)
            }

            if (!extractor.advance()) return
        }
    }

    /**
     * Translates [MediaExtractor] sample flags to the [MediaCodec] buffer flags the muxer
     * expects. The two sets don't share values (extractor ENCRYPTED == codec CODEC_CONFIG),
     * so passing them through unchanged would mislabel samples.
     */
    private fun muxerFlags(sampleFlags: Int): Int =
        if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0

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

    private class AudioLane(val extractor: MediaExtractor, val dstTrack: Int)

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 1024 * 1024
        private const val MAX_BUFFER_SIZE = 8 * 1024 * 1024
    }
}
