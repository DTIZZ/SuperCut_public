package com.supercut.app.media

/**
 * Immutable metadata for a loaded video file.
 *
 * All time values are in microseconds.
 */
data class VideoMetadata(
    val uriString: String,
    val displayName: String,
    val durationUs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val mimeType: String?,
    val hasVideoTrack: Boolean,
    val hasAudioTrack: Boolean,
    val frameRate: Float?,
    val isHdr: Boolean
)

sealed interface MediaLoadError {
    data class PermissionDenied(val message: String) : MediaLoadError
    data class UnsupportedOrCorrupt(val message: String) : MediaLoadError
    data class IoFailure(val message: String) : MediaLoadError
}
