package com.supercut.app.session

import com.supercut.app.edl.TimeRangeUs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SessionCodecTest {

    @Test
    fun `encode and decode round-trips complete snapshot`() {
        val original = SessionSnapshot(
            sourceUriString = "content://media/external/video/media/42",
            treeUriString = "content://com.android.externalstorage.documents/tree/primary%3AMovies",
            durationUs = 15_000_000L,
            cuts = listOf(
                TimeRangeUs(1_000_000L, 2_500_000L),
                TimeRangeUs(8_000_000L, 10_000_000L)
            ),
            playheadUs = 3_200_000L,
            exportModeName = "PRECISE_REENCODE"
        )

        val encoded = SessionCodec.encode(original)
        val decoded = SessionCodec.decode(encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `decode returns null on blank or malformed input`() {
        assertNull(SessionCodec.decode(null))
        assertNull(SessionCodec.decode(""))
        assertNull(SessionCodec.decode("INVALID_HEADER\nsource=foo"))
    }
}
