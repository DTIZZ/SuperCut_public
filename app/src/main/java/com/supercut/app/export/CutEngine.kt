package com.supercut.app.export

import android.net.Uri
import com.supercut.app.edl.TimeRangeUs
import java.io.File

enum class ExportMode {
    FAST_STREAM_COPY,
    PRECISE_REENCODE
}

/** What an export is doing right now. */
enum class ExportPhase {
    /** Cutting/encoding into a temp file. Can be cancelled. */
    ENCODING,

    /** Copying the finished file to its destination. Must not be interrupted. */
    WRITING
}

data class ExportProgress(val fraction: Float, val phase: ExportPhase)

data class ExportRequest(
    val sourceUri: Uri,
    val keptSegments: List<TimeRangeUs>,
    val outputFile: File,
    val rotationDegrees: Int = 0
)

sealed interface ExportResult {
    data class Success(val outputFile: File) : ExportResult
    data object Cancelled : ExportResult
    data class Error(val message: String, val cause: Throwable? = null) : ExportResult
}

interface CutEngine {
    suspend fun export(
        request: ExportRequest,
        onProgress: (Float) -> Unit
    ): ExportResult
}
