package com.supercut.app.edl

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EdlStateTest {

    @Test
    fun `zero-length or inverted TimeRangeUs throws IllegalArgumentException`() {
        assertThrows(IllegalArgumentException::class.java) {
            TimeRangeUs(1_000_000L, 1_000_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TimeRangeUs(2_000_000L, 1_000_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TimeRangeUs(-1L, 1_000_000L)
        }
    }

    @Test
    fun `no cuts keeps full duration`() {
        val edl = EdlState(durationUs = 10_000_000L)
        assertEquals(listOf(TimeRangeUs(0L, 10_000_000L)), edl.keptSegments())
        assertEquals(10_000_000L, edl.keptDurationUs)
        assertFalse(edl.isEmptyAfterCuts)
    }

    @Test
    fun `cut at frame 0 and cut at last frame produce middle kept segment`() {
        val edl = EdlState(durationUs = 10_000_000L)
            .withAddedCut(TimeRangeUs(0L, 2_000_000L))
            .withAddedCut(TimeRangeUs(8_000_000L, 10_000_000L))

        assertEquals(listOf(TimeRangeUs(2_000_000L, 8_000_000L)), edl.keptSegments())
        assertEquals(6_000_000L, edl.keptDurationUs)
    }

    @Test
    fun `adjacent and overlapping cuts merge automatically`() {
        val edl = EdlState(
            durationUs = 10_000_000L,
            cuts = listOf(
                TimeRangeUs(1_000_000L, 3_000_000L),
                TimeRangeUs(3_000_000L, 5_000_000L),
                TimeRangeUs(4_000_000L, 6_000_000L)
            )
        )

        assertEquals(listOf(TimeRangeUs(1_000_000L, 6_000_000L)), edl.normalizedCuts)
        assertEquals(
            listOf(
                TimeRangeUs(0L, 1_000_000L),
                TimeRangeUs(6_000_000L, 10_000_000L)
            ),
            edl.keptSegments()
        )
    }

    @Test
    fun `removing everything results in empty keptSegments and isEmptyAfterCuts true`() {
        val edl = EdlState(durationUs = 5_000_000L)
            .withAddedCut(TimeRangeUs(0L, 5_000_000L))

        assertTrue(edl.keptSegments().isEmpty())
        assertEquals(0L, edl.keptDurationUs)
        assertTrue(edl.isEmptyAfterCuts)
    }

    @Test
    fun `undo and redo restore exact EDL states`() {
        val s0 = EdlState(durationUs = 10_000_000L)
        val s1 = s0.withAddedCut(TimeRangeUs(1_000_000L, 2_000_000L))
        val s2 = s1.withAddedCut(TimeRangeUs(4_000_000L, 5_000_000L))

        var history = EdlHistory(s0).push(s1).push(s2)
        assertEquals(2, history.current.normalizedCuts.size)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        history = history.undo()
        assertEquals(1, history.current.normalizedCuts.size)
        assertTrue(history.canRedo)

        history = history.undo()
        assertEquals(0, history.current.normalizedCuts.size)
        assertFalse(history.canUndo)

        history = history.redo()
        assertEquals(1, history.current.normalizedCuts.size)
    }
}
