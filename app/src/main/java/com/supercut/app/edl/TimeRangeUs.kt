package com.supercut.app.edl

/**
 * Half-open microsecond interval `[startUs, endUs)`.
 *
 * All timeline and edit-decision math in SuperCut operates strictly in microseconds.
 */
data class TimeRangeUs(
    val startUs: Long,
    val endUs: Long
) {
    init {
        require(startUs >= 0L) { "startUs must be non-negative, got $startUs" }
        require(endUs > startUs) { "endUs ($endUs) must be strictly greater than startUs ($startUs)" }
    }

    val durationUs: Long
        get() = endUs - startUs

    operator fun contains(timeUs: Long): Boolean = timeUs in startUs until endUs

    fun overlapsOrTouches(other: TimeRangeUs): Boolean =
        startUs <= other.endUs && other.startUs <= endUs

    fun merge(other: TimeRangeUs): TimeRangeUs {
        require(overlapsOrTouches(other)) {
            "Cannot merge disjoint ranges: $this and $other"
        }
        return TimeRangeUs(
            startUs = minOf(startUs, other.startUs),
            endUs = maxOf(endUs, other.endUs)
        )
    }

    fun clamp(minUs: Long, maxUs: Long): TimeRangeUs? {
        val clampedStart = startUs.coerceIn(minUs, maxUs)
        val clampedEnd = endUs.coerceIn(minUs, maxUs)
        return if (clampedEnd > clampedStart) {
            TimeRangeUs(clampedStart, clampedEnd)
        } else {
            null
        }
    }
}
