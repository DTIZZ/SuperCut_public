package com.supercut.app.ui

import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.export.ExportMode

sealed interface EditorEvent {
    data class OpenVideo(val uriString: String, val treeUriString: String? = null) : EditorEvent
    data class OpenDirectoryTree(val treeUriString: String) : EditorEvent
    data object NavigatePreviousVideo : EditorEvent
    data object NavigateNextVideo : EditorEvent
    data object ConfirmDiscardAndNavigate : EditorEvent
    data object DismissDiscardNavigation : EditorEvent
    data class SetMarkIn(val timeUs: Long) : EditorEvent
    data object ClearMarkIn : EditorEvent
    data object CutMarkInToPlayhead : EditorEvent
    data class AddCut(val range: TimeRangeUs) : EditorEvent
    data class RemoveCutAt(val index: Int) : EditorEvent
    data object ClearAllCuts : EditorEvent
    data object Undo : EditorEvent
    data object Redo : EditorEvent
    data object TogglePlayPause : EditorEvent
    data object ScrubStart : EditorEvent
    data class ScrubTo(val timeUs: Long) : EditorEvent
    data class ScrubEnd(val timeUs: Long) : EditorEvent
    data class SetZoom(val zoom: Float, val scrollOffsetPx: Float) : EditorEvent
    data class SetExportMode(val mode: ExportMode) : EditorEvent
    /** Export button: opens the "replace or save as new" dialog. */
    data object RequestExport : EditorEvent
    data object DismissExportDialog : EditorEvent
    data object ExportReplaceOriginal : EditorEvent
    data object ExportSaveAsNew : EditorEvent
    data object ExportChooseLocation : EditorEvent
    data object ExportPickerLaunched : EditorEvent
    /** A destination picked in the system file picker. */
    data class StartExport(val destinationUriString: String) : EditorEvent
    data object CancelExport : EditorEvent
    /** "Delete original" after a save as new file: asks for confirmation first. */
    data object RequestDeleteOriginal : EditorEvent
    data object ConfirmDeleteOriginal : EditorEvent
    data object DismissDeleteOriginalDialog : EditorEvent
    /** Hides the "Delete original" offer and leaves the original alone. */
    data object KeepOriginal : EditorEvent
    data object DismissError : EditorEvent
    data object DismissStatus : EditorEvent
}
