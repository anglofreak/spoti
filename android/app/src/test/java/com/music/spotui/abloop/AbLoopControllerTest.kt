/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/test/java/com/pixel/player/data/abloop/AbLoopControllerTest.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt).
 */
package com.music.spotui.abloop

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.music.spotui.radio.RadioDirectory
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AbLoopControllerTest {

    /** A player whose answers a test sets; everything else does nothing. */
    private class FakePlayer {
        var listener: Player.Listener? = null
        var song: String? = "track-1"
        var positionMs = 0L
        var playbackState = Player.STATE_READY
        var playWhenReady = true
        var seekable = true
        var live = false
        var onSeek: (Long) -> Unit = {}
        val isPlaying get() = playWhenReady && playbackState == Player.STATE_READY

        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
            when (method.name) {
                "addListener" -> listener = args[0] as Player.Listener
                "removeListener" -> listener = null
                "isCurrentMediaItemSeekable" -> seekable
                "isCurrentMediaItemLive" -> live
                "getDuration" -> 60_000L
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getCurrentPosition" -> positionMs
                "isPlaying" -> isPlaying
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "player"
                else -> null
            }.takeUnless { it == Unit }
        } as Player
    }

    private class FakeEngine(val fake: FakePlayer, val onLooping: () -> Unit = {}) : AbLoopPlayer {
        var ended = 0
        override var presentedPlayer: Player? = fake.player
        override fun songOf(player: Player) = fake.song
        override fun positionOf(player: Player) = player.currentPosition
        override fun jump(player: Player, fromMs: Long, positionMs: Long) = fake.onSeek(positionMs)
        override fun setLooping(active: Boolean) {
            if (active) onLooping()
        }
        override fun ended() {
            ended++
        }
    }

    /** A playing song looped from 10 to 20 s, on a player that buffers after each seek. */
    private class LoopedSong(leavesOffloadAtB: Boolean = false) {
        val fake = FakePlayer().also { it.onSeek = ::seekTo }
        private val scheduled = mutableListOf<Runnable>()
        val delays = mutableListOf<Long>()

        /** Whether each seek event was the loop's own, as other listeners learn it. */
        val loopSeeks = mutableListOf<Boolean>()
        var interruptions = 0
        val positionMs get() = fake.positionMs
        val checks get() = scheduled.size

        // The song has moved on a little since B was marked.
        val engine = FakeEngine(fake) { if (leavesOffloadAtB) seekTo(positionMs + 5) }
        val controller = AbLoopController(
            engine = engine,
            scheduleDelayed = { delay, runnable -> scheduled += runnable; delays += delay },
            cancelScheduled = { scheduled.remove(it) },
        )

        init {
            controller.attach(onRestartInterrupted = { interruptions++ })
            fake.positionMs = 10_000L
            controller.markA()
            fake.positionMs = 20_000L
            controller.markB()
            finishBuffering()
            loopSeeks.clear()
        }

        fun seekTo(targetMs: Long) {
            val wasPlaying = fake.isPlaying
            fake.playbackState = Player.STATE_BUFFERING
            moveTo(targetMs, Player.DISCONTINUITY_REASON_SEEK)
            if (wasPlaying) fake.listener?.onIsPlayingChanged(false)
        }

        fun repeatFromStart() = moveTo(0L, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)

        private fun moveTo(targetMs: Long, reason: Int) {
            val from = positionInfo(positionMs)
            val to = positionInfo(targetMs)
            fake.positionMs = targetMs
            if (reason == Player.DISCONTINUITY_REASON_SEEK) loopSeeks += controller.isLoopSeek(from, to)
            fake.listener?.onPositionDiscontinuity(from, to, reason)
        }

        /** Plays on to [targetMs] and runs the check that is due there, if any. */
        fun playTo(targetMs: Long) {
            fake.positionMs = targetMs
            scheduled.removeLastOrNull()?.run()
            finishEvents()
        }

        fun finishBuffering() {
            fake.playbackState = Player.STATE_READY
            if (fake.isPlaying) fake.listener?.onIsPlayingChanged(true)
            finishEvents()
        }

        fun pause() {
            fake.playWhenReady = false
            finishEvents()
        }

        fun finishEvents() = fake.listener?.onEvents(fake.player, NO_EVENTS) ?: Unit
    }

    @Test
    fun `a repeated song loops again after a seek past B`() {
        val song = LoopedSong()
        song.seekTo(40_000L)
        song.finishBuffering()
        song.playTo(50_000L)
        assertEquals(50_000L, song.positionMs)

        song.repeatFromStart()
        song.playTo(20_000L)

        assertEquals(10_000L, song.positionMs)
    }

    @Test
    fun `marking B jumps back to A although leaving audio offload seeks just past it`() {
        val song = LoopedSong(leavesOffloadAtB = true)

        assertEquals(10_000L, song.positionMs)
    }

    @Test
    fun `the loop's own jump counts as one play until playback goes on`() {
        val song = LoopedSong()

        song.playTo(20_000L)
        assertEquals(listOf(true), song.loopSeeks)
        assertTrue(song.controller.isRestarting)

        song.finishBuffering()
        assertFalse(song.controller.isRestarting)
        assertEquals(0, song.interruptions)
    }

    @Test
    fun `a pause while the loop buffers at A is passed on`() {
        val song = LoopedSong()
        song.playTo(20_000L)

        song.pause()

        assertFalse(song.controller.isRestarting)
        assertEquals(1, song.interruptions)
    }

    @Test
    fun `a seek by the user while the loop buffers at A is not the loop's`() {
        val song = LoopedSong()
        song.playTo(20_000L)

        song.seekTo(15_000L)

        assertEquals(listOf(true, false), song.loopSeeks)
        assertFalse(song.controller.isRestarting)

        // Pausing before the player is ready again raises no other sign that it stopped.
        song.finishEvents()
        song.pause()
        assertEquals(1, song.interruptions)
    }

    @Test
    fun `refuses to set markers on live, radio, or unseekable streams`() {
        val fake = FakePlayer()
        val controller = AbLoopController(FakeEngine(fake), scheduleDelayed = { _, _ -> }, cancelScheduled = {})
        controller.attach()

        // Radio station
        fake.song = RadioDirectory.PREFIX + "st-1"
        assertFalse(controller.markA())
        assertNull(controller.markers.value)

        // Live stream
        fake.song = "track-1"
        fake.live = true
        assertFalse(controller.markA())

        // Unseekable stream
        fake.live = false
        fake.seekable = false
        assertFalse(controller.markA())
    }

    @Test
    fun `guards against synchronous seek recursion and clears stuck loops`() {
        val fake = FakePlayer().apply { positionMs = 10_000L }
        val scheduled = mutableListOf<Runnable>()

        // Simulate a stubborn/coarse stream where seekTo synchronously fires onPositionDiscontinuity
        // without moving position before B.
        var seekCalls = 0
        fake.onSeek = {
            seekCalls++
            val pos = positionInfo(fake.positionMs)
            fake.listener?.onPositionDiscontinuity(pos, pos, Player.DISCONTINUITY_REASON_SEEK)
        }

        val controller = AbLoopController(
            engine = FakeEngine(fake),
            scheduleDelayed = { _, runnable -> scheduled += runnable },
            cancelScheduled = { scheduled.remove(it) },
        )
        controller.attach()

        assertTrue(controller.markA())
        fake.positionMs = 20_000L
        assertTrue(controller.markB())

        // Run scheduled retries until the stuck loop auto-clears (must never StackOverflow).
        var guard = 0
        while (scheduled.isNotEmpty() && guard++ < 10) {
            scheduled.removeAt(0).run()
        }

        assertEquals(3, seekCalls)
        assertNull(controller.markers.value)
    }

    // Tests of what Spotishit adds.

    @Test
    fun `one check is planned, for the moment B is reached`() {
        val song = LoopedSong()
        assertEquals(1, song.checks)
        assertEquals("from A at 10 s to B at 20 s", 10_000L, song.delays.last())
        song.pause()
        song.fake.listener?.onIsPlayingChanged(false)
        assertEquals("nothing is planned while the song is paused", 0, song.checks)
    }

    @Test
    fun `another song ends the loop, a song that is loaded again does not`() {
        val song = LoopedSong()
        song.fake.song = null
        song.fake.listener?.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        assertTrue(song.controller.holdsSong())
        song.fake.song = "track-2"
        song.fake.listener?.onMediaItemTransition(MediaItem.EMPTY, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        assertNull(song.controller.markers.value)
        assertEquals(1, song.engine.ended)
        assertEquals(0, song.checks)
    }

    @Test
    fun `a player that takes over the song goes on with the loop`() {
        val song = LoopedSong()
        val next = FakePlayer().apply { positionMs = 12_000L }
        song.engine.presentedPlayer = next.player
        song.controller.playerChanged()
        assertNull("the player before is let go", song.fake.listener)
        assertEquals(1, song.checks)
        assertEquals(8_000L, song.delays.last())
    }

    @Test
    fun `the song ends as usual once the listener went past B or took it away`() {
        val song = LoopedSong()
        assertTrue(song.controller.holdsSong())
        song.controller.noteSeek(30_000L)
        assertFalse(song.controller.holdsSong())
        song.controller.noteSeek(5_000L)
        assertTrue(song.controller.holdsSong())
        song.controller.clearB()
        assertFalse(song.controller.holdsSong())
        assertEquals(AbLoopMarkers("track-1", 10_000L), song.controller.markers.value)
    }

    private companion object {
        val NO_EVENTS = Player.Events(androidx.media3.common.FlagSet.Builder().build())

        fun positionInfo(positionMs: Long) = Player.PositionInfo(null, 0, null, null, 0, positionMs, positionMs, -1, -1)
    }
}
