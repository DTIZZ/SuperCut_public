package com.supercut.app.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DirectoryPlaylistTest {

    @Test
    fun `next and previous navigation respect bounds`() {
        val entries = listOf(
            DirectoryVideoEntry("uri://1", "a.mp4"),
            DirectoryVideoEntry("uri://2", "b.mp4"),
            DirectoryVideoEntry("uri://3", "c.mp4")
        )
        var playlist = DirectoryPlaylist(entries, currentIndex = 0)

        assertFalse(playlist.hasPrevious)
        assertTrue(playlist.hasNext)
        assertNull(playlist.previousEntry())
        assertEquals("uri://2", playlist.nextEntry()?.uriString)
        assertEquals("1 / 3", playlist.positionLabel)

        playlist = playlist.moveToNext()
        assertTrue(playlist.hasPrevious)
        assertTrue(playlist.hasNext)
        assertEquals("uri://1", playlist.previousEntry()?.uriString)
        assertEquals("uri://3", playlist.nextEntry()?.uriString)
        assertEquals("2 / 3", playlist.positionLabel)

        playlist = playlist.moveToNext()
        assertTrue(playlist.hasPrevious)
        assertFalse(playlist.hasNext)
        assertNull(playlist.nextEntry())
        assertEquals("3 / 3", playlist.positionLabel)

        // Moving past end is a no-op
        assertEquals(playlist, playlist.moveToNext())

        playlist = playlist.moveToPrevious()
        assertEquals("uri://2", playlist.currentEntry?.uriString)
    }

    @Test
    fun `single-item playlist disables both previous and next`() {
        val playlist = DirectoryPlaylist.single("uri://only", "only.mp4")
        assertFalse(playlist.hasPrevious)
        assertFalse(playlist.hasNext)
        assertEquals("1 / 1", playlist.positionLabel)
    }

    @Test
    fun `naturalNameComparator orders numeric suffixes naturally`() {
        val unsorted = listOf(
            DirectoryVideoEntry("u10", "VID_10.mp4"),
            DirectoryVideoEntry("u2", "VID_2.mp4"),
            DirectoryVideoEntry("u1", "vid_1.mp4"),
            DirectoryVideoEntry("u20", "VID_20.mp4")
        )
        val sorted = unsorted.sortedWith(DirectoryPlaylist.naturalNameComparator)
        assertEquals(listOf("vid_1.mp4", "VID_2.mp4", "VID_10.mp4", "VID_20.mp4"), sorted.map { it.displayName })
    }
}
