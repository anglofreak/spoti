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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.scrobble.ScrobbleSession
import com.music.spotui.scrobble.ScrobbleTrack
import com.music.spotui.stream.SleepTimer
import com.music.spotui.stream.SoundFx
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a repeated part of a song means for the app around the player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AbLoopsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val main = shadowOf(Looper.getMainLooper())
    private var listeners = mutableListOf<Player.Listener>()
    private var positionMs = 0L
    private var seekable = true
    private val seeks = mutableListOf<Long>()

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        AbLoops.clear()
        AbLoops.newPlay()
        SleepTimer.off(context)
        SongPlayer.appCtx = context
        state.updateQueue(listOf(song(1), song(2)))
        state.updateSongState("", "Song 1", "Artist", true, 1, 0, "Album")
        SongPlayer.bindState(state)
        SongPlayer.currentRequest = song(1).url
        val player = player()
        setPlayer(player)
        SongPlayer.identify(player, song(1).url, 1)
    }

    @After
    fun tearDown() {
        AbLoops.clear()
        AbLoops.newPlay()
        SleepTimer.off(context)
        setPlayer(null)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
        SongPlayer.appCtx = null
        main.idle()
    }

    @Test
    fun aPartIsRepeatedAndNothingBlendsOutOfIt() {
        assertEquals(12_000, SoundFx.fade(context, 12_000, state))
        loop(10_000, 20_000)
        assertEquals("marking the end goes back to the beginning", listOf(10_000L), seeks)
        assertEquals(0, SoundFx.fade(context, 12_000, state))
        // The check planned for the end of the part.
        positionMs = 20_000L
        main.idleFor(Duration.ofSeconds(11))
        assertEquals(listOf(10_000L, 10_000L), seeks)
        SongPlayer.seekTo(30_000)
        assertEquals("the listener went past the part", 12_000, SoundFx.fade(context, 12_000, state))
    }

    @Test
    fun withoutAPointNothingIsWatched() {
        assertTrue(AbLoops.possible())
        assertNull(AbLoops.markers())
        assertTrue(listeners.isEmpty())
        assertEquals(5_000L, AbLoops.heardPosition(5_000))
        assertTrue(AbLoops.markA())
        assertEquals(1, listeners.size)
        AbLoops.clear()
        assertTrue("the player is let go", listeners.isEmpty())
        assertFalse(AbLoops.markB())
    }

    @Test
    fun aSongThatCannotBeMovedInHasNoPoints() {
        seekable = false
        assertFalse(AbLoops.possible())
        assertFalse(AbLoops.markA())
        assertTrue(listeners.isEmpty())
        seekable = true
        SongPlayer.currentRequest = song(2).url
        assertFalse("the player still holds the song before", AbLoops.possible())
    }

    /** The last 20 seconds before the end fade out for the timer, which a part near the end would meet each time. */
    @Test
    fun theSleepTimerAtTheEndOfTheSongWaitsForTheLoop() {
        loop(190_000, 199_000)
        SleepTimer.endOfSong(context)
        positionMs = 198_000L
        assertEquals(-1L, SleepTimer.remainingMs())
        AbLoops.clearB()
        assertEquals(2_000L, SleepTimer.remainingMs())
    }

    @Test
    fun theSongCountsOnce() {
        val session = ScrobbleSession()
        val track = ScrobbleTrack(title = "Song 1", artist = "Artist", album = "Album", durationMs = 200_000L, startedAt = 0L)
        var clock = 1_000_000L
        val listens = mutableListOf<ScrobbleSession.Event>()
        fun hear(from: Long, to: Long) {
            for (at in from..to step 1_000L) {
                listens += session.onSample("1", { track }, AbLoops.heardPosition(at), 200_000L, clock)
                clock += 1_000L
            }
        }
        hear(0, 60_000)
        positionMs = 5_000L
        AbLoops.markA()
        positionMs = 60_000L
        AbLoops.markB()
        repeat(6) { hear(5_000, 60_000) }
        AbLoops.clear()
        hear(5_000, 199_000)
        assertEquals(1, listens.count { it is ScrobbleSession.Event.Listen })
        assertEquals("a play after it is another one", 0L, AbLoops.heardPosition(200_000L) - 200_000L)
        hear(0, 150_000)
        assertEquals(2, listens.count { it is ScrobbleSession.Event.Listen })
    }

    @Test
    fun anotherSongRequestedDoesNotKeepHoldingTheLoop() {
        loop(10_000, 20_000)
        assertTrue(AbLoops.holdsSong())
        SongPlayer.currentRequest = song(2).url
        assertFalse("loop belonged to song 1", AbLoops.holdsSong())
        assertEquals(12_000, SoundFx.fade(context, 12_000, state))
    }

    @Test
    fun reachingEndOfSongWhileLoopingJumpsBackToA() {
        loop(190_000, 199_750)
        seeks.clear()
        val endListener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
            .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }
            .newInstance(SongPlayer.exoPlayer) as Player.Listener
        var ended = 0
        SongPlayer.nativePlaybackEnded = { ended++ }
        try {
            endListener.onPlaybackStateChanged(Player.STATE_ENDED)
        } finally {
            SongPlayer.nativePlaybackEnded = null
        }
        assertEquals("does not advance past the looped song", 0, ended)
        assertEquals("jumps back to A", listOf(190_000L), seeks)
    }

    @Test
    fun newPlayResetsHeardWatermarkForRepeatCounts() {
        loop(5_000, 199_000)
        assertEquals(199_000L, AbLoops.heardPosition(10_000L))
        AbLoops.clear()
        AbLoops.newPlay()
        assertEquals("next repeat play counts from its real position", 10_000L, AbLoops.heardPosition(10_000L))
    }

    @Test
    fun aSavedEndTrimDoesNotInterruptAnActiveLoop() {
        val tune = com.music.spotui.stream.Tune::class.java
        val track = tune.getDeclaredMethod("key", Any::class.java).apply { isAccessible = true }.invoke(null, song(1)) as String
        val setTrim = tune.getDeclaredMethod(
            "setTrim", Context::class.java, String::class.java, Long::class.javaPrimitiveType, Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val tick = tune.getDeclaredMethod("tick", Context::class.java, CurrentSongState::class.java).apply { isAccessible = true }
        setTrim.invoke(null, context, track, 0L, 15_000L)
        var skipped = 0
        val commands = object : com.music.spotui.stream.PlaybackCommands {
            override fun skip(forward: Boolean) { skipped++ }
            override fun previousSong() {}
            override fun handleSystemLike() {}
            override fun handleSystemShuffle(smart: Boolean) {}
            override fun refreshSystemMediaButtons() {}
        }
        com.music.spotui.stream.Tune.service(commands)
        try {
            loop(10_000, 20_000)
            positionMs = 16_000L
            tick.invoke(null, context, state)
            assertEquals("active A-B loop is not skipped by Ends at trim", 0, skipped)
            AbLoops.clear()
            tick.invoke(null, context, state)
            assertEquals("once loop clears, Ends at trim applies again", 1, skipped)
        } finally {
            com.music.spotui.stream.Tune.detachService(commands)
            setTrim.invoke(null, context, track, 0L, 0L)
        }
    }

    private fun loop(from: Long, to: Long) {
        positionMs = from
        assertTrue(AbLoops.markA())
        positionMs = to
        assertTrue(AbLoops.markB())
    }

    private fun player(): ExoPlayer = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "addListener" -> { listeners += args[0] as Player.Listener; null }
            "removeListener" -> { listeners -= args[0] as Player.Listener; null }
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getPlaybackState" -> Player.STATE_READY
            "getMediaItemCount" -> 1
            "getDuration" -> 200_000L
            "getCurrentPosition" -> positionMs
            "seekTo" -> { positionMs = args.last() as Long; seeks += positionMs; null }
            "getPlayWhenReady", "isPlaying" -> true
            "isCurrentMediaItemSeekable" -> seekable
            "getApplicationLooper" -> Looper.getMainLooper()
            "equals" -> proxy === args[0]
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "player"
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 1f
                else -> null
            }
        }
    } as ExoPlayer

    private fun setPlayer(value: ExoPlayer?) =
        SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }.set(null, value)

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:${id.toString().padStart(22, '0')}",
        spotifyTrackId = id.toString().padStart(22, '0'),
        durationMs = 200_000,
    )
}
