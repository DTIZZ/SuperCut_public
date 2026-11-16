package com.supercut.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.InputChip
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.supercut.app.export.ExportMode
import com.supercut.app.timeline.TimelineMath
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(
    uiState: EditorUiState,
    player: ExoPlayer?,
    onEvent: (EditorEvent) -> Unit,
    onPickVideo: () -> Unit,
    onPickFolder: () -> Unit,
    onPickExportDestination: (suggestedName: String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TopNavigationBar(
                title = uiState.video?.displayName ?: "SuperCut",
                positionLabel = uiState.directoryPositionLabel,
                canNavigatePrevious = uiState.canNavigatePrevious,
                canNavigateNext = uiState.canNavigateNext,
                onPrevious = { onEvent(EditorEvent.NavigatePreviousVideo) },
                onNext = { onEvent(EditorEvent.NavigateNextVideo) },
                onPickVideo = onPickVideo,
                onPickFolder = onPickFolder
            )

            // Video preview area
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color.Black, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (player != null && uiState.video != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                this.player = player
                            }
                        },
                        update = { view ->
                            if (view.player !== player) {
                                view.player = player
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = "Open a video or folder to begin",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (uiState.isLoading) {
                    CircularProgressIndicator()
                }
            }

            // Timecode & kept duration summary
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatUs(uiState.playheadUs),
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    text = "Kept: ${formatUs(uiState.edl.keptDurationUs)} / ${formatUs(uiState.edl.durationUs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            // Timeline strip
            TimelineStrip(
                uiState = uiState,
                onScrubStart = { onEvent(EditorEvent.ScrubStart) },
                onScrubTo = { us -> onEvent(EditorEvent.ScrubTo(us)) },
                onScrubEnd = { us -> onEvent(EditorEvent.ScrubEnd(us)) }
            )

            // Transport + Edit controls (FlowRow so 1.5x/2.0x font scale wraps cleanly without clipping)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = { onEvent(EditorEvent.TogglePlayPause) },
                    enabled = uiState.video != null && !uiState.isExporting
                ) {
                    Icon(
                        imageVector = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (uiState.isPlaying) "Pause" else "Play"
                    )
                }

                OutlinedButton(
                    onClick = { onEvent(EditorEvent.SetMarkIn(uiState.playheadUs)) },
                    enabled = uiState.video != null && !uiState.isExporting
                ) {
                    Text(
                        text = if (uiState.markInUs != null) {
                            "Start: ${formatUs(uiState.markInUs)}"
                        } else {
                            "Cut start"
                        }
                    )
                }

                Button(
                    onClick = { onEvent(EditorEvent.CutMarkInToPlayhead) },
                    enabled = uiState.markInUs != null && !uiState.isExporting
                ) {
                    Icon(Icons.Default.ContentCut, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Cut end")
                }

                IconButton(
                    onClick = { onEvent(EditorEvent.Undo) },
                    enabled = uiState.canUndo && !uiState.isExporting
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                }

                IconButton(
                    onClick = { onEvent(EditorEvent.Redo) },
                    enabled = uiState.canRedo && !uiState.isExporting
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
                }
            }

            // How to cut, and the cuts made so far (each can be removed individually)
            if (uiState.video != null && !uiState.isExporting) {
                val cuts = uiState.edl.normalizedCuts
                Text(
                    text = when {
                        uiState.markInUs != null ->
                            "Now move to where the unwanted part ends and tap Cut end."
                        cuts.isEmpty() ->
                            "To remove a part: move to where it starts, tap Cut start, " +
                                "move to where it ends, tap Cut end. Repeat for as many cuts as you like."
                        else ->
                            "${cuts.size} ${if (cuts.size == 1) "cut" else "cuts"} so far. " +
                                "Tap Cut start to add another, or Export when done."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (cuts.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        cuts.forEachIndexed { index, cut ->
                            InputChip(
                                selected = false,
                                onClick = {
                                    onEvent(EditorEvent.ScrubStart)
                                    onEvent(EditorEvent.ScrubTo(cut.startUs))
                                    onEvent(EditorEvent.ScrubEnd(cut.startUs))
                                },
                                label = {
                                    Text("${index + 1}: ${formatUs(cut.startUs)} – ${formatUs(cut.endUs)}")
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = { onEvent(EditorEvent.RemoveCutAt(index)) },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Remove cut ${index + 1}",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // Export mode & Export action
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = uiState.exportMode == ExportMode.FAST_STREAM_COPY,
                    onClick = { onEvent(EditorEvent.SetExportMode(ExportMode.FAST_STREAM_COPY)) },
                    label = { Text("Fast (Copy)") },
                    enabled = !uiState.isExporting
                )
                FilterChip(
                    selected = uiState.exportMode == ExportMode.PRECISE_REENCODE,
                    onClick = { onEvent(EditorEvent.SetExportMode(ExportMode.PRECISE_REENCODE)) },
                    label = { Text("Precise") },
                    enabled = !uiState.isExporting
                )

                Spacer(Modifier.weight(1f))

                if (uiState.isExporting) {
                    OutlinedButton(
                        onClick = { onEvent(EditorEvent.CancelExport) },
                        enabled = !uiState.isFinalizingExport
                    ) {
                        Text(
                            if (uiState.isFinalizingExport) {
                                "Saving…"
                            } else {
                                "Cancel (${(uiState.exportProgress * 100).toInt()}%)"
                            }
                        )
                    }
                } else {
                    Button(
                        onClick = { onEvent(EditorEvent.RequestExport) },
                        enabled = uiState.canExport
                    ) {
                        Text("Export")
                    }
                }
            }

            if (uiState.isExporting) {
                LinearProgressIndicator(
                    progress = { uiState.exportProgress },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            uiState.statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            uiState.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    // "Choose location…" (or a folder we can't write to directly) opens the system file picker.
    LaunchedEffect(uiState.pendingExportPickerName) {
        val suggestedName = uiState.pendingExportPickerName
        if (suggestedName != null) {
            onEvent(EditorEvent.ExportPickerLaunched)
            onPickExportDestination(suggestedName)
        }
    }

    if (uiState.isExportDialogVisible) {
        ExportDialog(
            sourceName = uiState.video?.displayName ?: "this video",
            editedName = uiState.editedFileName,
            canReplaceOriginal = uiState.canReplaceOriginal,
            onEvent = onEvent
        )
    }

    if (uiState.pendingNavigationTarget != null) {
        AlertDialog(
            onDismissRequest = { onEvent(EditorEvent.DismissDiscardNavigation) },
            title = { Text("Discard unsaved cuts?") },
            text = {
                Text(
                    "Switching to \"${uiState.pendingNavigationTarget.displayName}\" will discard the current cuts."
                )
            },
            confirmButton = {
                TextButton(onClick = { onEvent(EditorEvent.ConfirmDiscardAndNavigate) }) {
                    Text("Switch")
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(EditorEvent.DismissDiscardNavigation) }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ExportDialog(
    sourceName: String,
    editedName: String,
    canReplaceOriginal: Boolean,
    onEvent: (EditorEvent) -> Unit
) {
    AlertDialog(
        onDismissRequest = { onEvent(EditorEvent.DismissExportDialog) },
        title = { Text("Export video") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onEvent(EditorEvent.ExportSaveAsNew) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save as new file")
                }
                Text(
                    text = "Saves \"$editedName\" in the same folder.",
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    onClick = { onEvent(EditorEvent.ExportReplaceOriginal) },
                    enabled = canReplaceOriginal,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Replace existing file")
                }
                Text(
                    text = if (canReplaceOriginal) {
                        "Overwrites \"$sourceName\". This can't be undone."
                    } else {
                        "Not available: exports are MP4 and \"$sourceName\" is a different format."
                    },
                    style = MaterialTheme.typography.bodySmall
                )

                TextButton(
                    onClick = { onEvent(EditorEvent.ExportChooseLocation) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Choose name and location…")
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { onEvent(EditorEvent.DismissExportDialog) }) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun TopNavigationBar(
    title: String,
    positionLabel: String,
    canNavigatePrevious: Boolean,
    canNavigateNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPickVideo: () -> Unit,
    onPickFolder: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        IconButton(
            onClick = onPrevious,
            enabled = canNavigatePrevious,
            modifier = Modifier.semantics { contentDescription = "Previous video" }
        ) {
            Icon(Icons.Default.SkipPrevious, contentDescription = "Previous video")
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (positionLabel.isNotEmpty()) {
                Text(
                    text = positionLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        IconButton(
            onClick = onNext,
            enabled = canNavigateNext,
            modifier = Modifier.semantics { contentDescription = "Next video" }
        ) {
            Icon(Icons.Default.SkipNext, contentDescription = "Next video")
        }

        IconButton(onClick = onPickVideo) {
            Icon(Icons.Default.VideoFile, contentDescription = "Open video")
        }

        IconButton(onClick = onPickFolder) {
            Icon(Icons.Default.FolderOpen, contentDescription = "Open folder")
        }
    }
}

@Composable
private fun TimelineStrip(
    uiState: EditorUiState,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: (Long) -> Unit
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val durationUs = uiState.edl.durationUs
    val primaryColor = MaterialTheme.colorScheme.primary
    val cutColor = MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val markInColor = MaterialTheme.colorScheme.secondary

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(durationUs, uiState.zoom, uiState.scrollOffsetPx) {
                detectTapGestures { offset ->
                    val targetUs = TimelineMath.pxToUs(
                        xPx = offset.x,
                        durationUs = durationUs,
                        viewportWidthPx = widthPx,
                        zoom = uiState.zoom,
                        scrollOffsetPx = uiState.scrollOffsetPx
                    )
                    onScrubStart()
                    onScrubTo(targetUs)
                    onScrubEnd(targetUs)
                }
            }
            .pointerInput(durationUs, uiState.zoom, uiState.scrollOffsetPx) {
                var lastX = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        lastX = offset.x
                        onScrubStart()
                        val targetUs = TimelineMath.pxToUs(
                            xPx = lastX,
                            durationUs = durationUs,
                            viewportWidthPx = widthPx,
                            zoom = uiState.zoom,
                            scrollOffsetPx = uiState.scrollOffsetPx
                        )
                        onScrubTo(targetUs)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        lastX = (lastX + dragAmount.x).coerceIn(0f, widthPx)
                        val targetUs = TimelineMath.pxToUs(
                            xPx = lastX,
                            durationUs = durationUs,
                            viewportWidthPx = widthPx,
                            zoom = uiState.zoom,
                            scrollOffsetPx = uiState.scrollOffsetPx
                        )
                        onScrubTo(targetUs)
                    },
                    onDragEnd = {
                        val targetUs = TimelineMath.pxToUs(
                            xPx = lastX,
                            durationUs = durationUs,
                            viewportWidthPx = widthPx,
                            zoom = uiState.zoom,
                            scrollOffsetPx = uiState.scrollOffsetPx
                        )
                        onScrubEnd(targetUs)
                    },
                    onDragCancel = {
                        val targetUs = TimelineMath.pxToUs(
                            xPx = lastX,
                            durationUs = durationUs,
                            viewportWidthPx = widthPx,
                            zoom = uiState.zoom,
                            scrollOffsetPx = uiState.scrollOffsetPx
                        )
                        onScrubEnd(targetUs)
                    }
                )
            }
    ) {
        drawRect(color = trackColor, size = size)

        if (durationUs > 0L) {
            for (cut in uiState.edl.normalizedCuts) {
                val x1 = TimelineMath.usToPx(
                    cut.startUs,
                    durationUs,
                    size.width,
                    uiState.zoom,
                    uiState.scrollOffsetPx
                )
                val x2 = TimelineMath.usToPx(
                    cut.endUs,
                    durationUs,
                    size.width,
                    uiState.zoom,
                    uiState.scrollOffsetPx
                )
                drawRect(
                    color = cutColor,
                    topLeft = Offset(x1, 0f),
                    size = Size((x2 - x1).coerceAtLeast(2f), size.height)
                )
            }

            uiState.markInUs?.let { markIn ->
                val mx = TimelineMath.usToPx(
                    markIn,
                    durationUs,
                    size.width,
                    uiState.zoom,
                    uiState.scrollOffsetPx
                )
                drawLine(
                    color = markInColor,
                    start = Offset(mx, 0f),
                    end = Offset(mx, size.height),
                    strokeWidth = 3.dp.toPx()
                )
            }

            val px = TimelineMath.usToPx(
                uiState.playheadUs,
                durationUs,
                size.width,
                uiState.zoom,
                uiState.scrollOffsetPx
            )
            drawLine(
                color = primaryColor,
                start = Offset(px, 0f),
                end = Offset(px, size.height),
                strokeWidth = 3.dp.toPx()
            )
        }
    }
}

private fun formatUs(us: Long): String {
    val totalMs = (us.coerceAtLeast(0L)) / 1_000L
    val totalSec = totalMs / 1_000L
    val tenths = (totalMs % 1_000L) / 100L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
}
