package com.supercut.app.export

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExportNamingTest {

    @Test
    fun `edited name appends the suffix and always ends in mp4`() {
        assertEquals("clip_edited.mp4", ExportNaming.editedName("clip.mp4"))
        assertEquals("holiday.2026_edited.mp4", ExportNaming.editedName("holiday.2026.mov"))
        assertEquals("noext_edited.mp4", ExportNaming.editedName("noext"))
    }

    @Test
    fun `edited name is not suffixed twice and falls back for missing names`() {
        assertEquals("clip_edited.mp4", ExportNaming.editedName("clip_edited.mp4"))
        assertEquals("video_edited.mp4", ExportNaming.editedName(null))
        assertEquals("video_edited.mp4", ExportNaming.editedName(".mp4"))
    }

    @Test
    fun `only mp4 family files can be replaced in place`() {
        assertTrue(ExportNaming.canReplaceInPlace("clip.mp4"))
        assertTrue(ExportNaming.canReplaceInPlace("CLIP.M4V"))
        assertFalse(ExportNaming.canReplaceInPlace("clip.mkv"))
        assertFalse(ExportNaming.canReplaceInPlace("clip"))
        assertFalse(ExportNaming.canReplaceInPlace(null))
    }

    @Test
    fun `edited name never contains a path separator`() {
        assertEquals("a_.._.._evil_edited.mp4", ExportNaming.editedName("a/../../evil.mp4"))
        assertEquals("video_edited.mp4", ExportNaming.editedName(".."))
    }
}
