package com.supercut.app.edl

/**
 * Immutable Edit Decision List (EDL) state for a single media duration.
 *
 * Cuts are stored as normalized (sorted, non-overlapping, non-adjacent, clamped)
 * half-open microsecond intervals `[startUs, endUs)`.
 */
data class EdlState(
    val durationUs: Long,
    val cuts: List<TimeRangeUs> = emptyList()
) {
    init {
        require(durationUs >= 0L) { "durationUs must be non-negative, got $durationUs" }
    }

    val normalizedCuts: List<TimeRangeUs> = normalize(cuts, durationUs)

    /**
     * Returns the complement of [normalizedCuts] within `[0, durationUs)`.
     */
    fun keptSegments(): List<TimeRangeUs> {
        if (durationUs <= 0L) return emptyList()
        if (normalizedCuts.isEmpty()) return listOf(TimeRangeUs(0L, durationUs))

        val result = ArrayList<TimeRangeUs>(normalizedCuts.size + 1)
        var cursorUs = 0L
        for (cut in normalizedCuts) {
            if (cut.startUs > cursorUs) {
                result.add(TimeRangeUs(cursorUs, cut.startUs))
            }
            cursorUs = maxOf(cursorUs, cut.endUs)
        }
        if (cursorUs < durationUs) {
            result.add(TimeRangeUs(cursorUs, durationUs))
        }
        return result
    }

    val keptDurationUs: Long
        get() = keptSegments().sumOf { it.durationUs }

    val isEmptyAfterCuts: Boolean
        get() = keptDurationUs <= 0L

    fun withAddedCut(range: TimeRangeUs): EdlState {
        val clamped = range.clamp(0L, durationUs) ?: return this
        return copy(cuts = normalize(normalizedCuts + clamped, durationUs))
    }

    fun withRemovedCutAt(index: Int): EdlState {
        if (index !in normalizedCuts.indices) return this
        val updated = normalizedCuts.toMutableList().apply { removeAt(index) }
        return copy(cuts = updated)
    }

    fun withClearedCuts(): EdlState =
        if (normalizedCuts.isEmpty()) this else copy(cuts = emptyList())

    companion object {
        fun normalize(ranges: List<TimeRangeUs>, durationUs: Long): List<TimeRangeUs> {
            if (durationUs <= 0L || ranges.isEmpty()) return emptyList()
            val clampedSorted = ranges
                .mapNotNull { it.clamp(0L, durationUs) }
                .sortedWith(compareBy<TimeRangeUs> { it.startUs }.thenBy { it.endUs })

            if (clampedSorted.isEmpty()) return emptyList()

            val merged = ArrayList<TimeRangeUs>(clampedSorted.size)
            var current = clampedSorted.first()
            for (i in 1 until clampedSorted.size) {
                val next = clampedSorted[i]
                if (current.overlapsOrTouches(next)) {
                    current = current.merge(next)
                } else {
                    merged.add(current)
                    current = next
                }
            }
            merged.add(current)
            return merged
        }
    }
}
