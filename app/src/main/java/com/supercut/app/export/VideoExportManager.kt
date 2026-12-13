package com.supercut.app.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.media.VideoUris
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Coordinates export invariants:
 * 1. Always write to an app-cache temp file.
 * 2. Validate the temp file with an independent [MediaExtractor] re-open: readable video,
 *    and the source's audio still present (all of it when replacing the source).
 * 3. Only after validation succeeds, copy to the user's SAF destination [Uri].
 * 4. Cancellation or failure deletes the temp file and never touches the destination.
 * 5. The destination is truncated, flushed to disk and its size checked against the temp file.
 * 6. When replacing, the original's date is carried over (MP4 headers, MediaStore "date
 *    taken", file modified time) so the video stays at its place in the gallery.
 * 7. Once the copy to the destination starts it runs to completion (it is not cancellable),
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
        onProgress: (ExportProgress) -> Unit
    ): ExportResult {
        val tempFile = File(context.cacheDir, "$TEMP_PREFIX${UUID.randomUUID()}.mp4")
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
                val fraction = (p * ENCODING_SHARE).coerceIn(0f, ENCODING_SHARE - 0.01f)
                onProgress(ExportProgress(fraction, ExportPhase.ENCODING))
            }

            when (engineResult) {
                is ExportResult.Cancelled -> ExportResult.Cancelled
                is ExportResult.Error -> engineResult
                is ExportResult.Success -> {
                    // Stamped before validation, so the check below also covers the stamped file.
                    val originalDate = if (replacingSource) carryOverOriginalDate(sourceUri, tempFile) else null
                    val validationError = validateTempOutput(tempFile)
                        ?: checkAudioKept(tempFile, sourceUri, replacingSource)
                    if (validationError != null) {
                        return ExportResult.Error(validationError)
                    }
                    onProgress(ExportProgress(ENCODING_SHARE, ExportPhase.WRITING))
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
                    if (originalDate != null) {
                        withContext(NonCancellable) { restoreDateOnDestination(destinationUri, originalDate) }
                    }
                    onProgress(ExportProgress(1f, ExportPhase.WRITING))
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

    /**
     * The export must not lose sound. If the source has audio the result needs readable audio,
     * and when it is about to overwrite the source it must keep every audio track, because
     * the original can't be recovered afterwards. Null when fine, else the reason.
     */
    internal suspend fun checkAudioKept(file: File, sourceUri: Uri, replacingSource: Boolean): String? =
        withContext(ioDispatcher) {
            val sourceAudio = try {
                MediaExtractor().useExtractor { ex ->
                    ex.setDataSource(context, sourceUri, null)
                    ex.audioTrackIndices().size
                }
            } catch (_: Exception) {
                // The engine has just read the source, so this is unexpected. When the original
                // is about to be overwritten, don't do it without being able to check.
                return@withContext if (replacingSource) {
                    "Couldn't re-check the original's sound, so it was not replaced."
                } else {
                    null
                }
            }
            if (sourceAudio == 0) return@withContext null

            val readableOutputAudio = try {
                MediaExtractor().useExtractor { ex ->
                    ex.setDataSource(file.absolutePath)
                    ex.audioTrackIndices().count { track ->
                        ex.selectTrack(track)
                        ex.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        val readable = ex.sampleTime >= 0L
                        ex.unselectTrack(track)
                        readable
                    }
                }
            } catch (e: Exception) {
                return@withContext "Output validation failed: ${e.message ?: "unreadable audio"}"
            }

            when {
                readableOutputAudio == 0 ->
                    "The export lost the sound, so nothing was saved" +
                        (if (replacingSource) " and the original was not changed." else ".") +
                        " Try the other export mode."
                replacingSource && readableOutputAudio < sourceAudio ->
                    "The original has $sourceAudio audio tracks but the export kept " +
                        "$readableOutputAudio, so the original was not replaced. " +
                        "Use Fast (Copy) or save as a new file."
                else -> null
            }
        }

    private fun MediaExtractor.audioTrackIndices(): List<Int> =
        (0 until trackCount).filter { i ->
            getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }

    private inline fun <T> MediaExtractor.useExtractor(block: (MediaExtractor) -> T): T =
        try {
            block(this)
        } finally {
            try {
                release()
            } catch (_: RuntimeException) {
            }
        }

    /** The original's dates, captured before it is overwritten. */
    private data class OriginalDate(val takenMillis: Long, val fileModifiedMillis: Long?)

    /**
     * Copies the original's creation time into the export's MP4 headers (the muxers stamp
     * "now"), so the media scanner keeps the original "date taken". Best effort: if the date
     * can't be read, the export still goes ahead with the muxer's date.
     */
    private suspend fun carryOverOriginalDate(sourceUri: Uri, tempFile: File): OriginalDate? =
        withContext(ioDispatcher) {
            try {
                val times = readSourceMp4Times(sourceUri)
                    ?: sourceDateFallbackMillis(sourceUri)?.let { millis ->
                        val seconds = Mp4Timestamps.fromUnixMillis(millis)
                        Mp4Timestamps.Times(seconds, seconds)
                    }
                    ?: return@withContext null
                RandomAccessFile(tempFile, "rw").use { Mp4Timestamps.write(it.channel, times) }
                val fileModified = if (VideoUris.isFile(sourceUri)) {
                    sourceUri.path?.let { File(it).lastModified() }?.takeIf { it > 0L }
                } else {
                    null
                }
                OriginalDate(Mp4Timestamps.toUnixMillis(times.creation), fileModified)
            } catch (_: Exception) {
                null
            }
        }

    private fun readSourceMp4Times(sourceUri: Uri): Mp4Timestamps.Times? = try {
        context.contentResolver.openFileDescriptor(sourceUri, "r")?.let { pfd ->
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { Mp4Timestamps.read(it.channel) }
        }
    } catch (_: Exception) {
        null
    }

    /** For files whose MP4 header has no date: the gallery's date taken, or the file's date. */
    private fun sourceDateFallbackMillis(sourceUri: Uri): Long? {
        val resolver = context.contentResolver
        fun queryLong(uri: Uri, column: String): Long? = try {
            resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        } catch (_: Exception) {
            null
        }

        val millis = when {
            VideoUris.isFile(sourceUri) -> sourceUri.path?.let { File(it).lastModified() }
            else -> VideoUris.mediaStoreUriFor(sourceUri)
                ?.let { queryLong(it, MediaStore.MediaColumns.DATE_TAKEN) }
                ?: if (DocumentsContract.isDocumentUri(context, sourceUri)) {
                    queryLong(sourceUri, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                } else {
                    null
                }
        }
        return millis?.takeIf { it > 0L }
    }

    /**
     * After the overwrite: puts the original date back where Android keeps its own copy.
     * MediaStore rescans the file after the write and reads the (carried-over) MP4 date too.
     */
    private suspend fun restoreDateOnDestination(destinationUri: Uri, date: OriginalDate) =
        withContext(ioDispatcher) {
            try {
                when {
                    VideoUris.isFile(destinationUri) -> date.fileModifiedMillis?.let { millis ->
                        destinationUri.path?.let { File(it).setLastModified(millis) }
                    }
                    else -> VideoUris.mediaStoreUriFor(destinationUri)?.let { mediaUri ->
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DATE_TAKEN, date.takenMillis)
                        }
                        context.contentResolver.update(mediaUri, values, null, null)
                    }
                }
            } catch (_: Exception) {
                // Cosmetic only: the MP4 header already carries the original date.
            }
            Unit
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

    /**
     * Copies the finished export over [destinationUri]. The destination is cut to exactly the
     * new length (an overwritten, longer original must not keep its old tail, which can break
     * the MP4), flushed to disk, and its final size checked. Throws if any of that fails.
     */
    private suspend fun copyTempToDestination(tempFile: File, destinationUri: Uri) =
        withContext(ioDispatcher) {
            val expectedSize = tempFile.length()
            if (!writeThroughDescriptor(tempFile, destinationUri, expectedSize)) {
                writeThroughStream(tempFile, destinationUri, expectedSize)
            }

            val writtenSize = try {
                context.contentResolver.openFileDescriptor(destinationUri, "r")?.use { it.statSize } ?: -1L
            } catch (_: Exception) {
                -1L // Some providers can't report a size; the write itself succeeded.
            }
            if (writtenSize >= 0L && writtenSize != expectedSize) {
                throw IOException("saved file is $writtenSize bytes, expected $expectedSize")
            }
        }

    /** Preferred path: a read-write, truncating descriptor that can also be synced. */
    private fun writeThroughDescriptor(tempFile: File, destinationUri: Uri, expectedSize: Long): Boolean {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(destinationUri, "rwt")
        } catch (_: Exception) {
            null
        } ?: return false
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { out ->
            FileInputStream(tempFile).use { it.copyTo(out, bufferSize = 64 * 1024) }
            out.flush()
            out.channel.truncate(expectedSize)
            syncQuietly(out)
        }
        return true
    }

    /** Fallback for providers without "rwt": stream write, then trim any old tail. */
    private fun writeThroughStream(tempFile: File, destinationUri: Uri, expectedSize: Long) {
        val resolver = context.contentResolver
        val outputStream: OutputStream = try {
            resolver.openOutputStream(destinationUri, "wt")
        } catch (_: Exception) {
            null
        } ?: resolver.openOutputStream(destinationUri, "w")
            ?: throw IllegalStateException("Cannot open destination URI for writing")

        outputStream.use { out ->
            FileInputStream(tempFile).use { it.copyTo(out, bufferSize = 64 * 1024) }
            out.flush()
            if (out is FileOutputStream) syncQuietly(out)
        }

        // "w" does not truncate on every provider: cut off what is left of the old file.
        try {
            resolver.openFileDescriptor(destinationUri, "rw")?.let { pfd ->
                ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                    if (pfd.statSize > expectedSize) {
                        out.channel.truncate(expectedSize)
                        syncQuietly(out)
                    }
                }
            }
        } catch (_: Exception) {
            // Checked by the size comparison in copyTempToDestination.
        }
    }

    private fun syncQuietly(out: FileOutputStream) {
        try {
            out.fd.sync()
        } catch (_: Exception) {
            // Not supported by every provider (e.g. some FUSE / cloud backends).
        }
    }

    companion object {
        /** Share of the progress bar given to encoding; the rest covers writing the result out. */
        private const val ENCODING_SHARE = 0.9f
        private const val RECOVERY_RELATIVE_PATH = "Movies/SuperCut/"
        private const val TEMP_PREFIX = "export_tmp_"

        /**
         * Deletes temp exports left in [cacheDir] by a process that was killed mid-export.
         * Call once at process start, before any export can be running.
         */
        fun deleteStaleTempFiles(cacheDir: File) {
            cacheDir.listFiles { file -> file.isFile && file.name.startsWith(TEMP_PREFIX) }
                ?.forEach { it.delete() }
        }
    }
}