package com.supercut.app.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FileSizesTest {

    @Test
    fun `formats sizes with decimal units like the Files app`() {
        assertEquals("950 B", FileSizes.format(950L))
        assertEquals("1.00 KB", FileSizes.format(1_000L))
        assertEquals("456 KB", FileSizes.format(456_000L))
        assertEquals("12.3 MB", FileSizes.format(12_345_678L))
        assertEquals("1.00 MB", FileSizes.format(999_999L))
        assertEquals("1.24 GB", FileSizes.format(1_240_000_000L))
    }

    @Test
    fun `estimate is the kept share of the file`() {
        assertEquals(25_000_000L, FileSizes.estimateKept(100_000_000L, 2_500_000L, 10_000_000L))
        assertEquals(0L, FileSizes.estimateKept(100_000_000L, 0L, 10_000_000L))
        assertEquals(0L, FileSizes.estimateKept(100_000_000L, 5L, 0L))
        assertEquals(100_000_000L, FileSizes.estimateKept(100_000_000L, 20_000_000L, 10_000_000L))
    }

    @Test
    fun `describes the change from the original`() {
        assertEquals("33.3 MB smaller (-73%)", FileSizes.describeChange(45_600_000L, 12_300_000L))
        assertEquals("2.00 MB larger (+5%)", FileSizes.describeChange(40_000_000L, 42_000_000L))
        assertEquals("same size", FileSizes.describeChange(5_000L, 5_000L))
        assertEquals("100 B smaller (<1%)", FileSizes.describeChange(40_000_000L, 39_999_900L))
    }
}
