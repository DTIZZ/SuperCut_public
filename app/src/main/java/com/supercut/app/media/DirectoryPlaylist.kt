package com.supercut.app.media

/**
 * Represents a video entry within a directory playlist.
 * Pure Kotlin (no Android types) so directory navigation logic is JVM-testable.
 */
data class DirectoryVideoEntry(
    val uriString: String,
    val displayName: String,
    val sizeBytes: Long = 0L,
    val dateModifiedSec: Long = 0L
)

/**
 * Ordered list of videos in the current directory and the active cursor index.
 * Supports safe next/previous navigation with bounds clamping.
 */
data class DirectoryPlaylist(
    val entries: List<DirectoryVideoEntry> = emptyList(),
    val currentIndex: Int = -1
) {
    val size: Int get() = entries.size
    val isEmpty: Boolean get() = entries.isEmpty()

    val currentEntry: DirectoryVideoEntry?
        get() = entries.getOrNull(currentIndex)

    val hasPrevious: Boolean
        get() = currentIndex > 0 && entries.isNotEmpty()

    val hasNext: Boolean
        get() = currentIndex in 0 until (entries.size - 1)

    val positionLabel: String
        get() = if (currentIndex in entries.indices) {
            "${currentIndex + 1} / ${entries.size}"
        } else {
            ""
        }

    fun previousEntry(): DirectoryVideoEntry? =
        if (hasPrevious) entries[currentIndex - 1] else null

    fun nextEntry(): DirectoryVideoEntry? =
        if (hasNext) entries[currentIndex + 1] else null

    fun moveToPrevious(): DirectoryPlaylist =
        if (hasPrevious) copy(currentIndex = currentIndex - 1) else this

    fun moveToNext(): DirectoryPlaylist =
        if (hasNext) copy(currentIndex = currentIndex + 1) else this

    fun withCurrentUri(uriString: String): DirectoryPlaylist {
        val idx = entries.indexOfFirst { it.uriString == uriString }
        return if (idx >= 0) copy(currentIndex = idx) else this
    }

    companion object {
        fun single(uriString: String, displayName: String): DirectoryPlaylist =
            DirectoryPlaylist(
                entries = listOf(DirectoryVideoEntry(uriString = uriString, displayName = displayName)),
                currentIndex = 0
            )

        /**
         * Natural case-insensitive comparator so `VID_2.mp4` sorts before `VID_10.mp4`.
         */
        val naturalNameComparator: Comparator<DirectoryVideoEntry> = Comparator { a, b ->
            val cmp = compareNatural(a.displayName, b.displayName)
            if (cmp != 0) cmp else a.uriString.compareTo(b.uriString)
        }

        internal fun compareNatural(left: String, right: String): Int {
            var i = 0
            var j = 0
            while (i < left.length && j < right.length) {
                val c1 = left[i]
                val c2 = right[j]
                if (c1.isDigit() && c2.isDigit()) {
                    val start1 = i
                    while (i < left.length && left[i].isDigit()) i++
                    val start2 = j
                    while (j < right.length && right[j].isDigit()) j++

                    val num1 = left.substring(start1, i).trimStart('0')
                    val num2 = right.substring(start2, j).trimStart('0')
                    if (num1.length != num2.length) {
                        return num1.length.compareTo(num2.length)
                    }
                    val digitCmp = num1.compareTo(num2)
                    if (digitCmp != 0) return digitCmp
                } else {
                    val charCmp = c1.lowercaseChar().compareTo(c2.lowercaseChar())
                    if (charCmp != 0) return charCmp
                    i++
                    j++
                }
            }
            return (left.length - i).compareTo(right.length - j)
        }
    }
}
