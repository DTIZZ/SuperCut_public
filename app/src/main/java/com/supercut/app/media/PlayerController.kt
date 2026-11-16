package com.supercut.app.media

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters

/**
 * Manages the single [ExoPlayer] instance for the editor, enforcing:
 * - ~20/sec seek throttling during timeline scrubbing
 * - [SeekParameters.CLOSEST_SYNC] while dragging -> [SeekParameters.EXACT] on release
 * - Clean release on teardown (no leaked instances across configuration changes)
 */
@OptIn(UnstableApi::class)
class PlayerController(context: Context) {

    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build()

    private var lastScrubSeekElapsedMs: Long = 0L

    fun load(uri: Uri) {
        player.stop()
        player.clearMediaItems()
        player.setSeekParameters(SeekParameters.EXACT)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.playWhenReady = false
    }

    /** Stops playback and closes the current file so it can be overwritten. */
    fun unload() {
        player.stop()
        player.clearMediaItems()
    }

    fun play() {
        player.setSeekParameters(SeekParameters.EXACT)
        player.play()
    }

    fun pause() {
        player.pause()
    }

    fun togglePlayPause() {
        if (player.isPlaying) pause() else play()
    }

    fun seekScrubbing(positionUs: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastScrubSeekElapsedMs < MIN_SCRUB_SEEK_INTERVAL_MS) return
        lastScrubSeekElapsedMs = now
        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        player.seekTo((positionUs.coerceAtLeast(0L)) / 1_000L)
    }

    fun seekExact(positionUs: Long) {
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo((positionUs.coerceAtLeast(0L)) / 1_000L)
    }

    fun currentPositionUs(): Long =
        player.currentPosition.coerceAtLeast(0L) * 1_000L

    fun addListener(listener: Player.Listener) {
        player.addListener(listener)
    }

    fun removeListener(listener: Player.Listener) {
        player.removeListener(listener)
    }

    fun release() {
        player.release()
    }

    companion object {
        private const val MIN_SCRUB_SEEK_INTERVAL_MS: Long = 50L // ~20 seeks/sec
    }
}
