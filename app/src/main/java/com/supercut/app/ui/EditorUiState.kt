package com.supercut.app.ui

import androidx.compose.runtime.Immutable
import com.supercut.app.edl.EdlState
import com.supercut.app.export.ExportMode
import com.supercut.app.export.ExportNaming
import com.supercut.app.export.VideoExportManager
import com.supercut.app.media.DirectoryPlaylist
import com.supercut.app.media.DirectoryVideoEntry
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
    val isExportDialogVisible: Boolean = false,
    /** Non-null when the system file picker should be opened with this suggested name. */
    val pendingExportPickerName: String? = null,
    val directoryPlaylist: DirectoryPlaylist = DirectoryPlaylist(),
    val treeUriString: String? = null,
    val pendingNavigationTarget: DirectoryVideoEntry? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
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

    /** True once the export is being written to its destination and can no longer be cancelled. */
    val isFinalizingExport: Boolean
        get() = isExporting && exportProgress >= VideoExportManager.FINALIZING_PROGRESS
}
