package com.supercut.app.media

/**
 * Pure rules for turning an untrusted display name (from a content provider, or decoded
 * from a URI path) into a single safe file name. JVM-testable.
 *
 * Display names come from other apps, so they may contain path separators
 * (`a/../../x.mp4`, including `%2F` decoded by [android.net.Uri]), control characters,
 * or names like `..` that would escape the target folder when used with `File(parent, name)`.
 */
object SafeFileName {
    const val FALLBACK = "video"
    private const val MAX_LENGTH = 200
    private val FORBIDDEN = Regex("""[/\\:*?"<>|\p{Cntrl}]""")

    fun sanitize(name: String?): String {
        if (name == null) return FALLBACK
        val cleaned = name
            .replace(FORBIDDEN, "_")
            .trim()
            .take(MAX_LENGTH)
        // With separators gone, only "." and ".." can still mean "this/parent folder".
        return if (cleaned.isEmpty() || cleaned.all { it == '.' }) FALLBACK else cleaned
    }
}
