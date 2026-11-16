package com.supercut.app

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.supercut.app.media.VideoDirectoryScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class VideoDirectoryScannerTest {

    @Test
    fun scanSiblings_findsAndNaturallySortsVideosInDirectory() = runTest {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "dir_nav_test").apply { mkdirs() }
        val f1 = File(dir, "clip_1.mp4")
        val f2 = File(dir, "clip_2.mp4")
        val f10 = File(dir, "clip_10.mp4")
        val txt = File(dir, "notes.txt")

        try {
            f1.writeBytes(byteArrayOf(1, 2, 3))
            f2.writeBytes(byteArrayOf(1, 2, 3))
            f10.writeBytes(byteArrayOf(1, 2, 3))
            txt.writeText("ignore me")

            val scanner = VideoDirectoryScanner(context, Dispatchers.IO)
            val playlist = scanner.scanSiblings(Uri.fromFile(f2))

            assertEquals(3, playlist.size)
            assertEquals(
                listOf("clip_1.mp4", "clip_2.mp4", "clip_10.mp4"),
                playlist.entries.map { it.displayName }
            )
            assertEquals(1, playlist.currentIndex)
            assertTrue(playlist.hasPrevious)
            assertTrue(playlist.hasNext)
            assertEquals("clip_1.mp4", playlist.previousEntry()?.displayName)
            assertEquals("clip_10.mp4", playlist.nextEntry()?.displayName)

            val atEnd = playlist.moveToNext()
            assertFalse(atEnd.hasNext)
            assertEquals("3 / 3", atEnd.positionLabel)
        } finally {
            dir.deleteRecursively()
        }
    }
}
