package com.supercut.app.media

import androidx.media3.common.Player

/** What the editor needs from the video player. [PlayerController] is the real one. */
interface PlayerBridge {
    /** The player to attach to a PlayerView, or null when there is none (tests). */
    val player: Player?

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

    /** Frees the player for good. Called when the owning ViewModel is cleared. */
    fun release()
}
