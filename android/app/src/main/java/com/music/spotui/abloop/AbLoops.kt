/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.abloop

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import com.music.spotui.di.SongPlayer
import com.music.spotui.replay.PlaybackObserver
import com.music.spotui.stream.CrossfadeStart

/**
 * The part of a song that plays again and again, for the "This song" card and the playback code.
 * The [AbLoopController] that watches the player exists only while a point is set, so without one
 * every question here is answered by a look at one field. Main thread.
 */
object AbLoops {
    @Volatile
    private var controller: AbLoopController? = null

    /** How far the song was heard when the loop last jumped back, or 0 without a jump; [heardSong] names the song. */
    private var heardTo = 0L
    private var heardSong = ""

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The points set in the current song, or null. */
    @JvmStatic
    fun markers(): AbLoopMarkers? = controller?.markers?.value?.takeIf { it.mediaId == SongPlayer.currentRequest }

    /** Whether points can be set: the app's own player holds the song and can move in it. */
    @JvmStatic
    fun possible(): Boolean {
        if (com.music.spotui.room.RoomGate.suppressesAbLoop()) return false
        val player = SongPlayer.exoPlayer ?: return false
        return SongPlayer.loopableRequest() != null && player.isCurrentMediaItemSeekable && !player.isCurrentMediaItemLive
    }

    /** Lets the repeated part begin at the current position. */
    @JvmStatic
    fun markA(): Boolean {
        if (com.music.spotui.room.RoomGate.suppressesAbLoop()) return false
        val loop = controller ?: AbLoopController(
            Phone,
            { delay, check -> main.postDelayed(check, delay) },
            main::removeCallbacks,
        ).also {
            controller = it
            it.attach(PlaybackObserver::poke)
        }
        if (loop.markA()) return true
        if (loop.markers.value == null) loop.clear()
        return false
    }

    /** Lets it end at the current position, from where playback goes back to the beginning of the part. */
    @JvmStatic
    fun markB(): Boolean = controller?.markB() == true

    /** Lets the song go on past the end of the part; its beginning stays. */
    @JvmStatic
    fun clearB() {
        controller?.clearB()
    }

    /** Ends the loop. */
    @JvmStatic
    fun clear() {
        controller?.clear()
    }

    /** Whether the current song is kept from reaching its end, so nothing may blend into it. */
    @JvmStatic
    fun holdsSong(): Boolean =
        !com.music.spotui.room.RoomGate.suppressesAbLoop() &&
            controller?.let { it.holdsSong() && it.markers.value?.mediaId == SongPlayer.currentRequest } == true

    /** Jumps back to A if an active loop is holding the current song when playback reaches the end. */
    fun jumpBackIfHolding(): Boolean = holdsSong() && controller?.jumpBackIfHolding() == true

    /** Resets the loop's heard-position watermark when a new play of a song begins. */
    fun newPlay() {
        heardTo = 0L
        heardSong = ""
    }

    /** Whether the player only loads after the loop's own jump, which is no pause. */
    fun restarting(): Boolean = controller?.isRestarting == true

    /** The listener asked for [positionMs]. */
    fun sought(positionMs: Long) {
        controller?.noteSeek(positionMs)
    }

    /** Another player took over the current song. */
    fun playerChanged() {
        controller?.playerChanged()
    }

    /**
     * [positionMs] for the counting of plays, which takes a jump to the beginning for another play.
     * A song counts once however often a part of it is repeated, so until it goes on past the
     * repeated part it is said to stand at the end of that part.
     */
    fun heardPosition(positionMs: Long): Long {
        if (heardTo == 0L) return positionMs
        if (heardSong == SongPlayer.currentRequest && (positionMs < heardTo || holdsSong())) return maxOf(positionMs, heardTo)
        heardTo = 0L
        heardSong = ""
        return positionMs
    }

    /** The app's player as the loop sees it. */
    private object Phone : AbLoopPlayer {
        override val presentedPlayer: Player? get() = SongPlayer.exoPlayer

        override fun songOf(player: Player): String? =
            if (player === SongPlayer.exoPlayer) SongPlayer.loopableRequest() else null

        override fun positionOf(player: Player): Long = SongPlayer.getCurrentPosition()

        override fun durationOf(player: Player): Long =
            player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: SongPlayer.getDuration()

        override fun jump(player: Player, fromMs: Long, positionMs: Long) {
            heardTo = fromMs
            heardSong = SongPlayer.currentRequest
            SongPlayer.seekTo(positionMs)
        }

        override fun setLooping(active: Boolean) {
            // The audio chip plays on by itself, so the end of the part is met only with decoded sound.
            if (active) SongPlayer.holdOffloadForSeek()
            CrossfadeStart.watch()
        }

        override fun ended() {
            val loop = controller ?: return
            controller = null
            loop.detach()
        }
    }
}
