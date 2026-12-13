package com.supercut.app.ui

import androidx.compose.runtime.Immutable
import com.supercut.app.edl.EdlState
import com.supercut.app.export.ExportMode
import com.supercut.app.export.ExportNaming
import com.supercut.app.export.ExportPhase
import com.supercut.app.media.DirectoryPlaylist
import com.supercut.app.media.DirectoryVideoEntry
import com.supercut.app.media.FileSizes
import com.supercut.app.media.VideoMetadata

@Immutable
data class EditorUiState(
    val isLoading: Boolean = false,
    val video: VideoMetadata? = null,
    val edl: EdlState = EdlState(0L),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val playheadUs: Long = 0L,
    val markInUs: Long? = null,
    val isPlaying: Boolean = false,
    val isScrubbing: Boolean = false,
    val zoom: Float = 1f,
    val scrollOffsetPx: Float = 0f,
    val exportMode: ExportMode = ExportMode.FAST_STREAM_COPY,
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
    val exportPhase: ExportPhase = ExportPhase.ENCODING,
    val isExportDialogVisible: Boolean = false,
    /** Non-null when the system file picker should be opened with this suggested name. */
    val pendingExportPickerName: String? = null,
    val directoryPlaylist: DirectoryPlaylist = DirectoryPlaylist(),
    val treeUriString: String? = null,
    val pendingNavigationTarget: DirectoryVideoEntry? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    /**
     * The original video, still on disk, after its edit was saved as a separate file.
     * Non-null while the editor shows that saved file and offers "Delete original".
     */
    val originalAfterSave: OriginalVideo? = null,
    val isDeleteOriginalDialogVisible: Boolean = false,
    val isDeletingOriginal: Boolean = false,
    /** Size before and after the last export, shown while its result is open. */
    val exportSizeChange: ExportSizeChange? = null
) {
    val canNavigatePrevious: Boolean
        get() = !isLoading && !isExporting && directoryPlaylist.hasPrevious

    val canNavigateNext: Boolean
        get() = !isLoading && !isExporting && directoryPlaylist.hasNext

    val directoryPositionLabel: String
        get() = directoryPlaylist.positionLabel

    val canExport: Boolean
        get() = video != null && !isLoading && !isExporting && !edl.isEmptyAfterCuts

    /** Default name for "save as new": the source name with an `_edited` suffix. */
    val editedFileName: String
        get() = ExportNaming.editedName(video?.displayName)

    /** Exports are MP4, so only MP4 sources can be overwritten in place. */
    val canReplaceOriginal: Boolean
        get() = ExportNaming.canReplaceInPlace(video?.displayName)

    val canDeleteOriginal: Boolean
        get() = originalAfterSave != null && !isLoading && !isExporting && !isDeletingOriginal

    /**
     * Rough size of a fast export of the current cuts, or null when there are no cuts, the
     * size is unknown, or Precise mode is chosen (re-encoding changes the bitrate, so the kept
     * share of the file says little about the result).
     */
    val estimatedExportBytes: Long?
        get() {
            val size = video?.sizeBytes ?: return null
            if (exportMode != ExportMode.FAST_STREAM_COPY) return null
            if (edl.normalizedCuts.isEmpty() || edl.isEmptyAfterCuts) return null
            return FileSizes.estimateKept(size, edl.keptDurationUs, edl.durationUs)
        }

    /** True once the export is being written to its destination and can no longer be cancelled. */
    val isFinalizingExport: Boolean
        get() = isExporting && exportPhase == ExportPhase.WRITING
}

/** A video file the editor knows about but no longer has open. */
@Immutable
data class OriginalVideo(val uriString: String, val displayName: String)

/** File size before an export and of the file it produced. */
@Immutable
data class ExportSizeChange(val beforeBytes: Long, val afterBytes: Long)
