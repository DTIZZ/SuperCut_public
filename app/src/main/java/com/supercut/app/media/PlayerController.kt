package com.supercut.app.media

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters

/**
 * Manages the single [ExoPlayer] instance for the editor, enforcing:
 * - ~20/sec seek throttling during timeline scrubbing
 * - [SeekParameters.CLOSEST_SYNC] while dragging -> [SeekParameters.EXACT] on release
 * - Clean release on teardown
 *
 * Owned by the editor ViewModel (not the Activity), so it survives configuration changes and
 * is released exactly once, when the ViewModel is cleared.
 */
@OptIn(UnstableApi::class)
class PlayerController(context: Context) : PlayerBridge {

    override val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build()

    private var lastScrubSeekElapsedMs: Long = 0L

    override fun load(uriString: String) {
        player.stop()
        player.clearMediaItems()
        player.setSeekParameters(SeekParameters.EXACT)
        player.setMediaItem(MediaItem.fromUri(Uri.parse(uriString)))
        player.prepare()
        player.playWhenReady = false
    }

    /** Stops playback and closes the current file so it can be overwritten. */
    override fun unload() {
        player.stop()
        player.clearMediaItems()
    }

    override fun play() {
        player.setSeekParameters(SeekParameters.EXACT)
        player.play()
    }

    override fun pause() {
        player.pause()
    }

    override fun togglePlayPause() {
        if (player.isPlaying) pause() else play()
    }

    override fun seekScrubbing(positionUs: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastScrubSeekElapsedMs < MIN_SCRUB_SEEK_INTERVAL_MS) return
        lastScrubSeekElapsedMs = now
        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        player.seekTo((positionUs.coerceAtLeast(0L)) / 1_000L)
    }

    override fun seekExact(positionUs: Long) {
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo((positionUs.coerceAtLeast(0L)) / 1_000L)
    }

    override fun isPlaying(): Boolean = player.isPlaying

    override fun currentPositionUs(): Long =
        player.currentPosition.coerceAtLeast(0L) * 1_000L

    override fun release() {
        player.release()
    }

    companion object {
        private const val MIN_SCRUB_SEEK_INTERVAL_MS: Long = 50L // ~20 seeks/sec
    }
}
