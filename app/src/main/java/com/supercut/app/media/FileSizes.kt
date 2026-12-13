package com.supercut.app.media

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure file-size wording for the editor (JVM-testable).
 *
 * Uses decimal units (1 MB = 1,000,000 bytes), the same as the Android Files and Gallery apps,
 * so the numbers match what the user sees there.
 */
object FileSizes {

    private val UNITS = listOf("KB", "MB", "GB", "TB")

    /** `950` -> "950 B", `12_345_678` -> "12.3 MB", `1_240_000_000` -> "1.24 GB". */
    fun format(bytes: Long): String {
        val absBytes = abs(bytes)
        if (absBytes < 1_000L) return "$bytes B"
        var value = bytes.toDouble()
        var unit = 0
        value /= 1_000.0
        while (abs(value) >= 999.5 && unit < UNITS.lastIndex) {
            value /= 1_000.0
            unit++
        }
        val decimals = when {
            abs(value) < 9.995 -> 2
            abs(value) < 99.95 -> 1
            else -> 0
        }
        return String.format(Locale.US, "%.${decimals}f %s", value, UNITS[unit])
    }

    /**
     * Rough size of a fast (stream-copy) export that keeps [keptUs] of [durationUs]: the
     * kept share of the file. Real exports differ a little, because cuts snap to key frames.
     */
    fun estimateKept(totalBytes: Long, keptUs: Long, durationUs: Long): Long {
        if (totalBytes <= 0L || durationUs <= 0L) return 0L
        val share = keptUs.coerceIn(0L, durationUs).toDouble() / durationUs.toDouble()
        return (totalBytes * share).roundToLong()
    }

    /** "33.3 MB smaller (-73%)", "1.20 MB larger (+5%)" or "same size". */
    fun describeChange(beforeBytes: Long, afterBytes: Long): String {
        val diff = afterBytes - beforeBytes
        if (diff == 0L) return "same size"
        val word = if (diff < 0L) "smaller" else "larger"
        val sign = if (diff < 0L) "-" else "+"
        val percent = if (beforeBytes > 0L) {
            (abs(diff).toDouble() * 100.0 / beforeBytes.toDouble()).roundToLong()
        } else {
            null
        }
        val percentText = when {
            percent == null -> ""
            percent == 0L -> " (<1%)"
            else -> " ($sign$percent%)"
        }
        return "${format(abs(diff))} $word$percentText"
    }
}
