package com.supercut.app.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import com.supercut.app.edl.TimeRangeUs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/**
 * Coordinates export invariants:
 * 1. Always write to an app-cache temp file.
 * 2. Validate the temp file with an independent [MediaExtractor] re-open.
 * 3. Only after validation succeeds, copy to the user's SAF destination [Uri].
 * 4. Cancellation or failure deletes the temp file and never touches the destination.
 * 5. Once the copy to the destination starts it runs to completion (it is not cancellable),
 *    so an overwritten original is never left half-written by a late cancel.
 */
class VideoExportManager(
    private val context: Context,
    private val fastCutEngine: CutEngine,
    private val preciseCutEngine: CutEngine,
    private val ioDispatcher: CoroutineDispatcher
) {

    suspend fun exportToSaf(
        sourceUri: Uri,
        destinationUri: Uri,
        keptSegments: List<TimeRangeUs>,
        rotationDegrees: Int,
        mode: ExportMode,
        replacingSource: Boolean = false,
        recoveryName: String = "recovered.mp4",
        onProgress: (Float) -> Unit
    ): ExportResult {
        val tempFile = File(context.cacheDir, "export_tmp_${UUID.randomUUID()}.mp4")
        val engine = when (mode) {
            ExportMode.FAST_STREAM_COPY -> fastCutEngine
            ExportMode.PRECISE_REENCODE -> preciseCutEngine
        }

        return try {
            val request = ExportRequest(
                sourceUri = sourceUri,
                keptSegments = keptSegments,
                outputFile = tempFile,
                rotationDegrees = rotationDegrees
            )
            val engineResult = engine.export(request) { p ->
                onProgress((p * FINALIZING_PROGRESS).coerceIn(0f, FINALIZING_PROGRESS - 0.01f))
            }

            when (engineResult) {
                is ExportResult.Cancelled -> ExportResult.Cancelled
                is ExportResult.Error -> engineResult
                is ExportResult.Success -> {
                    val validationError = validateTempOutput(tempFile)
                    if (validationError != null) {
                        return ExportResult.Error(validationError)
                    }
                    onProgress(FINALIZING_PROGRESS)
                    try {
                        withContext(NonCancellable) {
                            copyTempToDestination(tempFile, destinationUri)
                        }
                    } catch (e: Exception) {
                        if (!replacingSource) throw e
                        // The original may now be damaged; keep the finished export somewhere safe.
                        val rescued = withContext(NonCancellable) { rescueTempFile(tempFile, recoveryName) }
                        return ExportResult.Error(
                            "Could not overwrite the original (${e.message ?: "write failed"}). " +
                                if (rescued != null) "The edited video was saved to $rescued instead."
                                else "The edited video could not be saved elsewhere either.",
                            e
                        )
                    }
                    onProgress(1f)
                    ExportResult.Success(tempFile)
                }
            }
        } catch (ce: CancellationException) {
            ExportResult.Cancelled
        } catch (se: SecurityException) {
            ExportResult.Error("Destination URI permission denied", se)
        } catch (e: Exception) {
            ExportResult.Error("Export failed: ${e.message ?: "unknown error"}", e)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    internal suspend fun validateTempOutput(file: File): String? = withContext(ioDispatcher) {
        if (!file.exists() || file.length() <= 0L) {
            return@withContext "Exported temp file is empty or missing"
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackCount = extractor.trackCount
            if (trackCount <= 0) {
                return@withContext "Validated output has zero tracks"
            }

            var videoTrack = -1
            var durationUs = 0L
            for (i in 0 until trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrack == -1) {
                    videoTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = fmt.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
                    }
                }
            }

            if (videoTrack == -1) {
                return@withContext "Validated output has no video track"
            }
            if (durationUs <= 0L) {
                return@withContext "Validated output has zero duration"
            }

            extractor.selectTrack(videoTrack)
            if (extractor.sampleTime < 0L) {
                return@withContext "Validated output contains no readable video frames"
            }
            null
        } catch (e: Exception) {
            "Output validation failed: ${e.message ?: "corrupt container"}"
        } finally {
            try {
                extractor.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    /** Saves a finished export to Movies/SuperCut when the intended destination failed. */
    private suspend fun rescueTempFile(tempFile: File, displayName: String): String? =
        withContext(ioDispatcher) {
            try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, RECOVERY_RELATIVE_PATH)
                }
                val uri = resolver.insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    values
                ) ?: return@withContext null
                resolver.openOutputStream(uri, "w")?.use { out ->
                    FileInputStream(tempFile).use { it.copyTo(out, bufferSize = 64 * 1024) }
                } ?: return@withContext null
                RECOVERY_RELATIVE_PATH + displayName
            } catch (_: Exception) {
                null
            }
        }

    private suspend fun copyTempToDestination(tempFile: File, destinationUri: Uri) =
        withContext(ioDispatcher) {
            val resolver = context.contentResolver
            val outputStream = try {
                resolver.openOutputStream(destinationUri, "wt")
            } catch (_: Exception) {
                null
            } ?: resolver.openOutputStream(destinationUri, "w")
                ?: throw IllegalStateException("Cannot open destination URI for writing")

            outputStream.use { out ->
                FileInputStream(tempFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
                out.flush()
            }
        }

    companion object {
        /** Progress value reported once encoding is done and the result is being written out. */
        const val FINALIZING_PROGRESS = 0.9f
        private const val RECOVERY_RELATIVE_PATH = "Movies/SuperCut/"
    }
}