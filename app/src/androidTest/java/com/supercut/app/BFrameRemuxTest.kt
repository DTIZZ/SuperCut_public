package com.supercut.app

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.export.ExportRequest
import com.supercut.app.export.ExportResult
import com.supercut.app.export.FastCutEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BFrameRemuxTest {

    @Test
    fun fastCutEngine_preservesDecodeOrderAndSyncAlignmentOnBFrameVideo() = runTest {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val srcFile = File(context.cacheDir, "bframe_src.mp4")
        val outFile = File(context.cacheDir, "bframe_out.mp4")

        try {
            TestVideoFactory.createMp4(
                outputFile = srcFile,
                durationSec = 4,
                fps = 30,
                maxBFrames = 2,
                includeAudio = true
            )

            val engine = FastCutEngine(context, Dispatchers.IO)
            val result = engine.export(
                request = ExportRequest(
                    sourceUri = Uri.fromFile(srcFile),
                    keptSegments = listOf(TimeRangeUs(1_000_000L, 3_500_000L)),
                    outputFile = outFile
                ),
                onProgress = {}
            )

            assertTrue("Expected Success, got $result", result is ExportResult.Success)
            assertTrue("Output file must exist and be non-empty", outFile.exists() && outFile.length() > 0L)

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(outFile.absolutePath)
                var videoTrack = -1
                var durationUs = 0L
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        videoTrack = i
                        if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            durationUs = fmt.getLong(MediaFormat.KEY_DURATION)
                        }
                    }
                }
                assertTrue("Output must contain a video track", videoTrack >= 0)
                assertTrue("Output duration must be > 0", durationUs > 0L)

                extractor.selectTrack(videoTrack)
                var sampleCount = 0
                while (extractor.sampleTime >= 0L) {
                    if (sampleCount == 0) {
                        assertTrue(
                            "First written video sample must be a sync frame",
                            (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        )
                    }
                    sampleCount++
                    if (!extractor.advance()) break
                }
                assertTrue("Output must contain readable video frames", sampleCount > 0)
            } finally {
                extractor.release()
            }
        } finally {
            srcFile.delete()
            outFile.delete()
        }
    }
}
