package com.supercut.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Generates real MP4 files on-device using [MediaCodec] and [MediaMuxer]
 * for instrumented media pipeline tests.
 */
object TestVideoFactory {

    fun createMp4(
        outputFile: File,
        durationSec: Int = 3,
        fps: Int = 30,
        width: Int = 320,
        height: Int = 240,
        maxBFrames: Int = 2,
        includeAudio: Boolean = true
    ): File {
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (maxBFrames > 0) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, maxBFrames)
            }
        }

        val videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var audioCodec: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            videoCodec.start()

            if (includeAudio) {
                val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var videoTrack = -1
            var audioTrack = -1
            var muxerStarted = false

            val totalFrames = durationSec * fps
            val frameDurationUs = 1_000_000L / fps
            val yuvSize = width * height * 3 / 2
            val dummyFrame = ByteArray(yuvSize) { 128.toByte() }
            val videoInfo = MediaCodec.BufferInfo()
            var frameIndex = 0
            var videoDone = false

            // Encode video frames first (or interleave once muxer starts)
            while (!videoDone) {
                if (frameIndex < totalFrames) {
                    val inIdx = videoCodec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = videoCodec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        inBuf.put(dummyFrame, 0, minOf(dummyFrame.size, inBuf.remaining()))
                        val ptsUs = frameIndex * frameDurationUs
                        videoCodec.queueInputBuffer(inIdx, 0, dummyFrame.size, ptsUs, 0)
                        frameIndex++
                    }
                } else if (frameIndex == totalFrames) {
                    val inIdx = videoCodec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        videoCodec.queueInputBuffer(
                            inIdx,
                            0,
                            0,
                            totalFrames * frameDurationUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        frameIndex++
                    }
                }

                val outIdx = videoCodec.dequeueOutputBuffer(videoInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(videoCodec.outputFormat)
                        if (audioCodec == null) {
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = videoCodec.getOutputBuffer(outIdx)!!
                        if ((videoInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && videoInfo.size > 0) {
                            if (!muxerStarted && videoTrack >= 0) {
                                // Start muxer with video + optional audio if audio format not yet ready
                                if (audioCodec != null && audioTrack == -1) {
                                    audioTrack = primeAudioTrack(audioCodec, muxer)
                                }
                                muxer.start()
                                muxerStarted = true
                            }
                            if (muxerStarted) {
                                outBuf.position(videoInfo.offset)
                                outBuf.limit(videoInfo.offset + videoInfo.size)
                                muxer.writeSampleData(videoTrack, outBuf, videoInfo)
                            }
                        }
                        videoCodec.releaseOutputBuffer(outIdx, false)
                        if ((videoInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            videoDone = true
                        }
                    }
                }
            }

            if (audioCodec != null && audioTrack >= 0 && muxerStarted) {
                drainAudio(audioCodec, muxer, audioTrack, durationSec)
            }

            if (muxerStarted) {
                muxer.stop()
            }
            return outputFile
        } finally {
            runCatching { videoCodec.stop() }
            runCatching { videoCodec.release() }
            runCatching { audioCodec?.stop() }
            runCatching { audioCodec?.release() }
            runCatching { muxer?.release() }
        }
    }

    private fun primeAudioTrack(audioCodec: MediaCodec, muxer: MediaMuxer): Int {
        val info = MediaCodec.BufferInfo()
        val inIdx = audioCodec.dequeueInputBuffer(10_000L)
        if (inIdx >= 0) {
            val buf = audioCodec.getInputBuffer(inIdx)!!
            buf.clear()
            audioCodec.queueInputBuffer(inIdx, 0, minOf(2048, buf.remaining()), 0L, 0)
        }
        repeat(20) {
            val outIdx = audioCodec.dequeueOutputBuffer(info, 10_000L)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                return muxer.addTrack(audioCodec.outputFormat)
            } else if (outIdx >= 0) {
                audioCodec.releaseOutputBuffer(outIdx, false)
            }
        }
        return -1
    }

    private fun drainAudio(
        audioCodec: MediaCodec,
        muxer: MediaMuxer,
        audioTrack: Int,
        durationSec: Int
    ) {
        val sampleRate = 44100
        val samplesPerFrame = 1024
        val frameDurationUs = (samplesPerFrame * 1_000_000L) / sampleRate
        val totalAudioFrames = (durationSec * sampleRate) / samplesPerFrame
        val pcmSilence = ByteArray(samplesPerFrame * 2)
        val info = MediaCodec.BufferInfo()

        var frame = 1 // 0 already queued in primeAudioTrack
        var done = false
        while (!done) {
            if (frame < totalAudioFrames) {
                val inIdx = audioCodec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val buf = audioCodec.getInputBuffer(inIdx)!!
                    buf.clear()
                    buf.put(pcmSilence, 0, minOf(pcmSilence.size, buf.remaining()))
                    audioCodec.queueInputBuffer(inIdx, 0, pcmSilence.size, frame * frameDurationUs, 0)
                    frame++
                }
            } else if (frame == totalAudioFrames) {
                val inIdx = audioCodec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    audioCodec.queueInputBuffer(
                        inIdx,
                        0,
                        0,
                        totalAudioFrames * frameDurationUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    frame++
                }
            }

            val outIdx = audioCodec.dequeueOutputBuffer(info, 10_000L)
            if (outIdx >= 0) {
                val buf = audioCodec.getOutputBuffer(outIdx)!!
                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    muxer.writeSampleData(audioTrack, buf, info)
                }
                audioCodec.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    done = true
                }
            } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && frame > totalAudioFrames) {
                done = true
            }
        }
    }
}
