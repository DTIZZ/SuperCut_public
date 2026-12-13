package com.supercut.app.export

import android.content.Context
import android.content.IntentSender
import android.net.Uri
import com.supercut.app.edl.TimeRangeUs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Runs one export end to end on behalf of the editor. */
interface ExportCoordinator {
    suspend fun export(
        sourceUriString: String,
        treeUriString: String?,
        sourceDisplayName: String,
        target: ExportTarget,
        keptSegments: List<TimeRangeUs>,
        rotationDegrees: Int,
        mode: ExportMode,
        onProgress: (ExportProgress) -> Unit
    ): ExportOutcome

    /**
     * Deletes the original video after its edit was saved as a separate file,
     * asking the user through the system prompt when Android requires it.
     */
    suspend fun deleteOriginal(sourceUriString: String): DeleteOutcome
}

/**
 * Settles where the result goes (asking for write consent when needed), runs the export
 * under the foreground service, then publishes or cleans up the destination.
 *
 * Holds only the application [Context]; the consent prompt goes through [writeConsent],
 * so nothing here keeps an Activity alive.
 */
class DefaultExportCoordinator(
    private val context: Context,
    private val destinations: ExportDestinationResolver,
    private val exportManager: VideoExportManager,
    private val writeConsent: ConsentGate<IntentSender>
) : ExportCoordinator {

    override suspend fun export(
        sourceUriString: String,
        treeUriString: String?,
        sourceDisplayName: String,
        target: ExportTarget,
        keptSegments: List<TimeRangeUs>,
        rotationDegrees: Int,
        mode: ExportMode,
        onProgress: (ExportProgress) -> Unit
    ): ExportOutcome {
        val sourceUri = Uri.parse(sourceUriString)
        val replacing = target is ExportTarget.ReplaceSource

        val destinationUri = when (val resolved = resolveDestination(sourceUri, treeUriString, target)) {
            is Destination.Ready -> resolved.uri
            is Destination.Unavailable -> return resolved.outcome
        }

        ExportForegroundService.start(context)
        val result = try {
            exportManager.exportToSaf(
                sourceUri = sourceUri,
                destinationUri = destinationUri,
                keptSegments = keptSegments,
                rotationDegrees = rotationDegrees,
                mode = mode,
                replacingSource = replacing,
                recoveryName = ExportNaming.editedName(sourceDisplayName),
                onProgress = { progress ->
                    ExportForegroundService.updateProgress(context, progress.fraction)
                    onProgress(progress)
                }
            )
        } finally {
            ExportForegroundService.stop(context)
        }

        return when (result) {
            is ExportResult.Success -> {
                destinations.publish(destinationUri)
                ExportOutcome.Saved(
                    uriString = if (replacing) sourceUriString else destinationUri.toString(),
                    replacedSource = replacing
                )
            }
            ExportResult.Cancelled -> {
                discardCreatedDestination(destinationUri, replacing)
                ExportOutcome.Cancelled
            }
            is ExportResult.Error -> {
                discardCreatedDestination(destinationUri, replacing)
                ExportOutcome.Failed(result.message)
            }
        }
    }

    override suspend fun deleteOriginal(sourceUriString: String): DeleteOutcome {
        return when (val access = destinations.deleteSource(Uri.parse(sourceUriString))) {
            DeleteAccess.Deleted -> DeleteOutcome.Deleted
            is DeleteAccess.NeedsConsent -> when {
                !writeConsent.request(access.intentSender) -> DeleteOutcome.Declined
                // Android 11+: approving the system prompt deletes the file itself.
                access.deletesOnApproval -> DeleteOutcome.Deleted
                destinations.deleteAfterConsent(access.uri) -> DeleteOutcome.Deleted
                else -> DeleteOutcome.Failed(DELETE_FAILED)
            }
            DeleteAccess.Denied -> DeleteOutcome.Failed(DELETE_FAILED)
        }
    }

    private sealed interface Destination {
        data class Ready(val uri: Uri) : Destination
        data class Unavailable(val outcome: ExportOutcome) : Destination
    }

    private suspend fun resolveDestination(
        sourceUri: Uri,
        treeUriString: String?,
        target: ExportTarget
    ): Destination = when (target) {
        ExportTarget.ReplaceSource -> when (val access = destinations.resolveWritable(sourceUri)) {
            is WriteAccess.Writable -> Destination.Ready(access.uri)
            is WriteAccess.NeedsConsent ->
                if (writeConsent.request(access.intentSender)) {
                    Destination.Ready(access.uri)
                } else {
                    Destination.Unavailable(
                        ExportOutcome.Failed("Permission to replace the original was not given. Nothing was changed.")
                    )
                }
            WriteAccess.Denied -> Destination.Unavailable(
                ExportOutcome.Failed("This file can't be overwritten from here. Save as a new file instead.")
            )
        }
        is ExportTarget.NewSibling ->
            destinations.createSibling(
                source = sourceUri,
                treeUri = treeUriString?.let { Uri.parse(it) },
                displayName = target.displayName
            )?.let { Destination.Ready(it) }
                ?: Destination.Unavailable(ExportOutcome.NeedsPicker(target.displayName))
        is ExportTarget.Picked -> Destination.Ready(Uri.parse(target.uriString))
    }

    /** Don't leave an empty file behind. The original is never deleted. */
    private suspend fun discardCreatedDestination(uri: Uri, replacing: Boolean) {
        if (!replacing) withContext(NonCancellable) { destinations.deleteQuietly(uri) }
    }

    private companion object {
        const val DELETE_FAILED =
            "SuperCut couldn't delete the original. You can delete it in your Gallery or Files app."
    }
}
