package com.supercut.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.supercut.app.edl.EdlHistory
import com.supercut.app.edl.EdlState
import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.export.ExportMode
import com.supercut.app.export.ExportOutcome
import com.supercut.app.export.ExportTarget
import com.supercut.app.media.DirectoryPlaylist
import com.supercut.app.media.DirectoryScanner
import com.supercut.app.media.DirectoryVideoEntry
import com.supercut.app.media.MetadataReader
import com.supercut.app.session.SessionRepository
import com.supercut.app.session.SessionSnapshot
import com.supercut.app.timeline.TimelineMath
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

interface PlayerBridge {
    fun load(uriString: String)
    /** Stops playback and lets go of the current file (it is about to be overwritten). */
    fun unload()
    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekScrubbing(positionUs: Long)
    fun seekExact(positionUs: Long)
    fun isPlaying(): Boolean
    fun currentPositionUs(): Long
}

interface ExportCoordinator {
    suspend fun export(
        sourceUriString: String,
        treeUriString: String?,
        sourceDisplayName: String,
        target: ExportTarget,
        keptSegments: List<TimeRangeUs>,
        rotationDegrees: Int,
        mode: ExportMode,
        onProgress: (Float) -> Unit
    ): ExportOutcome
}

/**
 * Single source of truth for the SuperCut editor UI.
 *
 * Constructor-injected with explicit [CoroutineDispatcher]s so it is Hilt-ready
 * and fully testable on JVM with `StandardTestDispatcher`.
 */
class EditorViewModel(
    private val metadataReader: MetadataReader,
    private val directoryScanner: DirectoryScanner,
    private val sessionRepository: SessionRepository,
    private val exportCoordinator: ExportCoordinator,
    private val playerBridge: PlayerBridge,
    private val mainDispatcher: CoroutineDispatcher,
    private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private var edlHistory: EdlHistory = EdlHistory(EdlState(0L))
    private var loadJob: Job? = null
    private var exportJob: Job? = null
    private var playerUnloadedForExport = false

    fun restoreLastSessionIfAvailable() {
        val snapshot = sessionRepository.load() ?: return
        viewModelScope.launch(mainDispatcher) {
            val uri = Uri.parse(snapshot.sourceUriString)
            val metaResult = metadataReader.read(uri)
            val meta = metaResult.getOrNull()
            if (meta == null) {
                // Stored URI may have expired or been revoked (Knox / Secure Folder); clear quietly.
                sessionRepository.clear()
                return@launch
            }

            val restoredEdl = EdlState(meta.durationUs, snapshot.cuts)
            edlHistory = EdlHistory(restoredEdl)
            val mode = runCatching { ExportMode.valueOf(snapshot.exportModeName) }
                .getOrDefault(ExportMode.FAST_STREAM_COPY)

            val treeUri = snapshot.treeUriString?.let { Uri.parse(it) }
            val playlist = directoryScanner.scanSiblings(uri, treeUri)

            _uiState.update {
                it.copy(
                    isLoading = false,
                    video = meta,
                    edl = restoredEdl,
                    canUndo = false,
                    canRedo = false,
                    playheadUs = snapshot.playheadUs.coerceIn(0L, meta.durationUs),
                    exportMode = mode,
                    directoryPlaylist = playlist,
                    treeUriString = snapshot.treeUriString
                )
            }
            playerBridge.load(meta.uriString)
            if (snapshot.playheadUs > 0L) {
                playerBridge.seekExact(snapshot.playheadUs.coerceIn(0L, meta.durationUs))
            }
        }
    }

    fun onEvent(event: EditorEvent) {
        when (event) {
            is EditorEvent.OpenVideo -> loadVideo(
                uriString = event.uriString,
                treeUriString = event.treeUriString ?: _uiState.value.treeUriString,
                rescanDirectory = true
            )
            is EditorEvent.OpenDirectoryTree -> openDirectoryTree(event.treeUriString)
            EditorEvent.NavigatePreviousVideo -> requestNavigate(isNext = false)
            EditorEvent.NavigateNextVideo -> requestNavigate(isNext = true)
            EditorEvent.ConfirmDiscardAndNavigate -> confirmDiscardNavigation()
            EditorEvent.DismissDiscardNavigation -> _uiState.update {
                it.copy(pendingNavigationTarget = null)
            }
            is EditorEvent.SetMarkIn -> setMarkIn(event.timeUs)
            EditorEvent.ClearMarkIn -> _uiState.update { it.copy(markInUs = null) }
            EditorEvent.CutMarkInToPlayhead -> cutMarkInToPlayhead()
            is EditorEvent.AddCut -> applyEdlChange(edlHistory.current.withAddedCut(event.range))
            is EditorEvent.RemoveCutAt -> applyEdlChange(edlHistory.current.withRemovedCutAt(event.index))
            EditorEvent.ClearAllCuts -> applyEdlChange(edlHistory.current.withClearedCuts())
            EditorEvent.Undo -> performUndo()
            EditorEvent.Redo -> performRedo()
            EditorEvent.TogglePlayPause -> togglePlayPause()
            EditorEvent.ScrubStart -> {
                playerBridge.pause()
                _uiState.update { it.copy(isScrubbing = true, isPlaying = false) }
            }
            is EditorEvent.ScrubTo -> {
                val duration = _uiState.value.edl.durationUs
                val clamped = event.timeUs.coerceIn(0L, duration)
                playerBridge.seekScrubbing(clamped)
                _uiState.update { it.copy(playheadUs = clamped) }
            }
            is EditorEvent.ScrubEnd -> {
                val duration = _uiState.value.edl.durationUs
                val clamped = event.timeUs.coerceIn(0L, duration)
                playerBridge.seekExact(clamped)
                _uiState.update { it.copy(isScrubbing = false, playheadUs = clamped) }
                persistSession()
            }
            is EditorEvent.SetZoom -> {
                _uiState.update {
                    it.copy(
                        zoom = TimelineMath.clampZoom(event.zoom),
                        scrollOffsetPx = event.scrollOffsetPx.coerceAtLeast(0f)
                    )
                }
            }
            is EditorEvent.SetExportMode -> {
                _uiState.update { it.copy(exportMode = event.mode) }
                persistSession()
            }
            EditorEvent.RequestExport -> {
                if (_uiState.value.canExport) {
                    playerBridge.pause()
                    _uiState.update { it.copy(isPlaying = false, isExportDialogVisible = true) }
                }
            }
            EditorEvent.DismissExportDialog -> _uiState.update { it.copy(isExportDialogVisible = false) }
            EditorEvent.ExportReplaceOriginal -> startExport(ExportTarget.ReplaceSource)
            EditorEvent.ExportSaveAsNew ->
                startExport(ExportTarget.NewSibling(_uiState.value.editedFileName))
            EditorEvent.ExportChooseLocation -> _uiState.update {
                it.copy(isExportDialogVisible = false, pendingExportPickerName = it.editedFileName)
            }
            EditorEvent.ExportPickerLaunched -> _uiState.update { it.copy(pendingExportPickerName = null) }
            is EditorEvent.StartExport -> startExport(ExportTarget.Picked(event.destinationUriString))
            EditorEvent.CancelExport -> cancelExport()
            EditorEvent.DismissError -> _uiState.update { it.copy(errorMessage = null) }
            EditorEvent.DismissStatus -> _uiState.update { it.copy(statusMessage = null) }
        }
    }

    fun onPlayerPositionTick(positionUs: Long, isPlaying: Boolean) {
        if (_uiState.value.isScrubbing) return
        val edl = _uiState.value.edl
        val duration = edl.durationUs
        var clamped = positionUs.coerceIn(0L, duration)
        var playing = isPlaying

        // Preview the result: playback jumps over ranges that have been cut out.
        if (playing) {
            val cut = edl.normalizedCuts.firstOrNull { clamped >= it.startUs && clamped < it.endUs }
            if (cut != null) {
                if (cut.endUs >= duration) {
                    playerBridge.pause()
                    playing = false
                    clamped = cut.startUs
                } else {
                    clamped = cut.endUs
                }
                playerBridge.seekExact(clamped)
            }
        }

        _uiState.update {
            if (it.playheadUs == clamped && it.isPlaying == playing) it
            else it.copy(playheadUs = clamped, isPlaying = playing)
        }
    }

    private fun openDirectoryTree(treeUriString: String) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch(mainDispatcher) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val playlist = directoryScanner.scanDirectoryTree(Uri.parse(treeUriString))
            val first = playlist.currentEntry
            if (first == null) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        treeUriString = treeUriString,
                        directoryPlaylist = DirectoryPlaylist(),
                        errorMessage = "No supported videos found in selected folder"
                    )
                }
                return@launch
            }
            loadVideoInternal(
                uriString = first.uriString,
                treeUriString = treeUriString,
                existingPlaylist = playlist
            )
        }
    }

    private fun requestNavigate(isNext: Boolean) {
        val state = _uiState.value
        if (state.isLoading || state.isExporting) return

        val target = if (isNext) {
            state.directoryPlaylist.nextEntry()
        } else {
            state.directoryPlaylist.previousEntry()
        } ?: return

        if (state.edl.normalizedCuts.isNotEmpty()) {
            _uiState.update { it.copy(pendingNavigationTarget = target) }
        } else {
            navigateToEntry(target)
        }
    }

    private fun confirmDiscardNavigation() {
        val target = _uiState.value.pendingNavigationTarget ?: return
        _uiState.update { it.copy(pendingNavigationTarget = null) }
        navigateToEntry(target)
    }

    private fun navigateToEntry(entry: DirectoryVideoEntry) {
        val updatedPlaylist = _uiState.value.directoryPlaylist.withCurrentUri(entry.uriString)
        loadJob?.cancel()
        loadJob = viewModelScope.launch(mainDispatcher) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            loadVideoInternal(
                uriString = entry.uriString,
                treeUriString = _uiState.value.treeUriString,
                existingPlaylist = updatedPlaylist
            )
        }
    }

    private fun loadVideo(
        uriString: String,
        treeUriString: String?,
        rescanDirectory: Boolean
    ) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch(mainDispatcher) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val existing = if (rescanDirectory) null else _uiState.value.directoryPlaylist
            loadVideoInternal(uriString, treeUriString, existing)
        }
    }

    private suspend fun loadVideoInternal(
        uriString: String,
        treeUriString: String?,
        existingPlaylist: DirectoryPlaylist?
    ) {
        val uri = Uri.parse(uriString)
        val result = metadataReader.read(uri)
        val meta = result.getOrElse { err ->
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = err.message ?: "Unable to open video"
                )
            }
            return
        }

        val playlist = existingPlaylist
            ?: directoryScanner.scanSiblings(uri, treeUriString?.let { Uri.parse(it) })

        val freshEdl = EdlState(meta.durationUs)
        edlHistory = EdlHistory(freshEdl)

        _uiState.update {
            it.copy(
                isLoading = false,
                video = meta,
                edl = freshEdl,
                canUndo = false,
                canRedo = false,
                playheadUs = 0L,
                markInUs = null,
                isPlaying = false,
                isScrubbing = false,
                zoom = 1f,
                scrollOffsetPx = 0f,
                directoryPlaylist = playlist.withCurrentUri(meta.uriString),
                treeUriString = treeUriString,
                pendingNavigationTarget = null,
                errorMessage = null
            )
        }
        playerBridge.load(meta.uriString)
        persistSession()
    }

    private fun setMarkIn(timeUs: Long) {
        val duration = _uiState.value.edl.durationUs
        if (duration <= 0L) return
        _uiState.update { it.copy(markInUs = timeUs.coerceIn(0L, duration)) }
    }

    private fun cutMarkInToPlayhead() {
        val state = _uiState.value
        val markIn = state.markInUs ?: return
        val playhead = state.playheadUs
        val start = minOf(markIn, playhead)
        val end = maxOf(markIn, playhead)
        if (end <= start) {
            _uiState.update { it.copy(errorMessage = "Cut range must be non-empty") }
            return
        }
        val nextEdl = edlHistory.current.withAddedCut(TimeRangeUs(start, end))
        _uiState.update { it.copy(markInUs = null) }
        applyEdlChange(nextEdl)
    }

    private fun applyEdlChange(nextEdl: EdlState) {
        edlHistory = edlHistory.push(nextEdl)
        _uiState.update {
            it.copy(
                edl = edlHistory.current,
                canUndo = edlHistory.canUndo,
                canRedo = edlHistory.canRedo
            )
        }
        persistSession()
    }

    private fun performUndo() {
        if (!edlHistory.canUndo) return
        edlHistory = edlHistory.undo()
        _uiState.update {
            it.copy(
                edl = edlHistory.current,
                canUndo = edlHistory.canUndo,
                canRedo = edlHistory.canRedo
            )
        }
        persistSession()
    }

    private fun performRedo() {
        if (!edlHistory.canRedo) return
        edlHistory = edlHistory.redo()
        _uiState.update {
            it.copy(
                edl = edlHistory.current,
                canUndo = edlHistory.canUndo,
                canRedo = edlHistory.canRedo
            )
        }
        persistSession()
    }

    private fun togglePlayPause() {
        if (_uiState.value.video == null) return
        playerBridge.togglePlayPause()
        _uiState.update { it.copy(isPlaying = playerBridge.isPlaying()) }
    }

    private fun startExport(target: ExportTarget) {
        val state = _uiState.value
        val video = state.video ?: return
        if (state.isExporting) return
        val kept = state.edl.keptSegments()
        if (kept.isEmpty()) {
            _uiState.update {
                it.copy(isExportDialogVisible = false, errorMessage = "Nothing left to export after cuts")
            }
            return
        }
        val replacing = target is ExportTarget.ReplaceSource
        if (replacing && !state.canReplaceOriginal) {
            _uiState.update {
                it.copy(
                    isExportDialogVisible = false,
                    errorMessage = "Only MP4 files can be replaced. Save as a new file instead."
                )
            }
            return
        }

        playerBridge.pause()
        // The player must not hold the file open while it is being overwritten.
        if (replacing) playerBridge.unload()
        playerUnloadedForExport = replacing

        exportJob?.cancel()
        exportJob = viewModelScope.launch(mainDispatcher) {
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    isExporting = true,
                    isExportDialogVisible = false,
                    exportProgress = 0f,
                    errorMessage = null,
                    statusMessage = null
                )
            }

            val outcome = exportCoordinator.export(
                sourceUriString = video.uriString,
                treeUriString = state.treeUriString,
                sourceDisplayName = video.displayName,
                target = target,
                keptSegments = kept,
                rotationDegrees = video.rotationDegrees,
                mode = state.exportMode,
                onProgress = { progress ->
                    _uiState.update { it.copy(exportProgress = progress.coerceIn(0f, 1f)) }
                }
            )

            when (outcome) {
                is ExportOutcome.Saved -> {
                    playerUnloadedForExport = false
                    _uiState.update { it.copy(isExporting = false, exportProgress = 1f) }
                    continueEditingExportedVideo(outcome, state.treeUriString)
                }
                ExportOutcome.Cancelled -> {
                    restorePlayerAfterAbortedExport()
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            exportProgress = 0f,
                            statusMessage = "Export cancelled"
                        )
                    }
                }
                is ExportOutcome.NeedsPicker -> {
                    restorePlayerAfterAbortedExport()
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            exportProgress = 0f,
                            pendingExportPickerName = outcome.suggestedName,
                            statusMessage = "Can't save into this folder directly. Choose where to save."
                        )
                    }
                }
                is ExportOutcome.Failed -> {
                    restorePlayerAfterAbortedExport()
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            exportProgress = 0f,
                            errorMessage = outcome.message
                        )
                    }
                }
            }
        }
    }

    /**
     * After a successful export the editor switches to the exported file, so the user can
     * keep cutting the result without leaving the editor.
     */
    private suspend fun continueEditingExportedVideo(
        outcome: ExportOutcome.Saved,
        treeUriString: String?
    ) {
        loadVideoInternal(
            uriString = outcome.uriString,
            treeUriString = treeUriString,
            existingPlaylist = null
        )
        val current = _uiState.value
        val reopened = current.video?.takeIf { it.uriString == outcome.uriString }
        if (reopened != null && current.errorMessage == null) {
            val name = reopened.displayName
            _uiState.update {
                it.copy(
                    statusMessage = if (outcome.replacedSource) {
                        "Replaced $name. You can keep cutting."
                    } else {
                        "Saved as $name. You can keep cutting."
                    }
                )
            }
        } else {
            _uiState.update {
                it.copy(statusMessage = "Export complete, but the saved file could not be reopened here.")
            }
        }
    }

    private fun restorePlayerAfterAbortedExport() {
        if (!playerUnloadedForExport) return
        playerUnloadedForExport = false
        val state = _uiState.value
        val video = state.video ?: return
        playerBridge.load(video.uriString)
        if (state.playheadUs > 0L) playerBridge.seekExact(state.playheadUs)
    }

    private fun cancelExport() {
        val state = _uiState.value
        // Once the result is being written to its destination it has to finish.
        if (!state.isExporting || state.isFinalizingExport) return
        exportJob?.cancel()
        exportJob = null
        restorePlayerAfterAbortedExport()
        _uiState.update {
            it.copy(
                isExporting = false,
                exportProgress = 0f,
                statusMessage = "Export cancelled"
            )
        }
    }

    private fun persistSession() {
        val state = _uiState.value
        val video = state.video ?: return
        sessionRepository.save(
            SessionSnapshot(
                sourceUriString = video.uriString,
                treeUriString = state.treeUriString,
                durationUs = video.durationUs,
                cuts = state.edl.normalizedCuts,
                playheadUs = state.playheadUs,
                exportModeName = state.exportMode.name
            )
        )
    }
}
