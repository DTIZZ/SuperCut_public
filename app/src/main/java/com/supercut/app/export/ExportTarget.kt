package com.supercut.app.export

import com.supercut.app.media.SafeFileName
import java.util.Locale

/** Where the user asked the exported video to go. */
sealed interface ExportTarget {
    /** Overwrite the file that is currently open in the editor. */
    data object ReplaceSource : ExportTarget

    /** Create [displayName] next to the source file, without showing a picker. */
    data class NewSibling(val displayName: String) : ExportTarget

    /** A destination the user picked in the system file picker. */
    data class Picked(val uriString: String) : ExportTarget
}

sealed interface ExportOutcome {
    data class Saved(val uriString: String, val replacedSource: Boolean) : ExportOutcome
    data object Cancelled : ExportOutcome

    /** The source folder can't be written to directly; the user has to pick a location. */
    data class NeedsPicker(val suggestedName: String) : ExportOutcome
    data class Failed(val message: String) : ExportOutcome
}

/** Result of deleting the original after the edit was saved as a new file. */
sealed interface DeleteOutcome {
    data object Deleted : DeleteOutcome

    /** The user said no to the system "allow SuperCut to delete?" prompt. */
    data object Declined : DeleteOutcome
    data class Failed(val message: String) : DeleteOutcome
}

/** Pure naming rules for exported files (JVM-testable). */
object ExportNaming {
    const val EDITED_SUFFIX = "_edited"

    /** Exports are always MP4, so only MP4-family files may be overwritten in place. */
    private val REPLACEABLE_EXTENSIONS = setOf("mp4", "m4v")

    /** `clip.mov` -> `clip_edited.mp4`; an already-edited name is not suffixed twice. */
    fun editedName(sourceDisplayName: String?): String {
        val base = sourceDisplayName
            ?.let { SafeFileName.sanitize(it) }
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: SafeFileName.FALLBACK
        val withSuffix = if (base.endsWith(EDITED_SUFFIX)) base else base + EDITED_SUFFIX
        return "$withSuffix.mp4"
    }

    fun canReplaceInPlace(sourceDisplayName: String?): Boolean {
        val ext = sourceDisplayName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        return ext in REPLACEABLE_EXTENSIONS
    }
}
