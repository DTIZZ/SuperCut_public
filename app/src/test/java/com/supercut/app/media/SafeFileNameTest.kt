package com.supercut.app.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SafeFileNameTest {

    @Test
    fun `ordinary names are kept`() {
        assertEquals("clip.mp4", SafeFileName.sanitize("clip.mp4"))
        assertEquals("Holiday 2026 (1).mov", SafeFileName.sanitize("Holiday 2026 (1).mov"))
        assertEquals(".hidden.mp4", SafeFileName.sanitize(".hidden.mp4"))
    }

    @Test
    fun `path separators can't escape the folder`() {
        val name = SafeFileName.sanitize("a/../../evil.mp4")
        assertFalse('/' in name)
        assertEquals("a_.._.._evil.mp4", name)
        assertEquals("_.._x.mp4", SafeFileName.sanitize("\\..\\x.mp4"))
    }

    @Test
    fun `dot-only, blank and missing names fall back`() {
        assertEquals(SafeFileName.FALLBACK, SafeFileName.sanitize(".."))
        assertEquals(SafeFileName.FALLBACK, SafeFileName.sanitize("."))
        assertEquals(SafeFileName.FALLBACK, SafeFileName.sanitize("   "))
        assertEquals(SafeFileName.FALLBACK, SafeFileName.sanitize(null))
    }

    @Test
    fun `control and reserved characters are replaced and length is capped`() {
        assertEquals("a_b_c.mp4", SafeFileName.sanitize("a\nb\u0000c.mp4"))
        assertEquals("what_.mp4", SafeFileName.sanitize("what?.mp4"))
        assertEquals(200, SafeFileName.sanitize("x".repeat(500)).length)
    }
}
