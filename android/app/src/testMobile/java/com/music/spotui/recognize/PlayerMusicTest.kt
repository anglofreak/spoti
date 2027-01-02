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
package com.music.spotui.recognize

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.SleepTimer
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.TvCast
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app's player while the microphone listens: it is paused only when it plays here, and goes on only when nothing else happened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerMusicTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val state = CurrentSongState()
    private val music = PlayerMusic(context)
    private val said = ArrayList<String>()
    private var playing = true

    /** A player that notes what it is told. */
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { proxy, method, args ->
        when (method.name) {
            "isPlaying", "getPlayWhenReady" -> playing
            "getPlaybackState" -> Player.STATE_READY
            "pause" -> { said += "pause"; playing = false; null }
            "play" -> { said += "play"; playing = true; null }
            "getApplicationLooper" -> Looper.getMainLooper()
            "getMediaItemCount" -> 1
            "getCurrentPosition" -> 30_000L
            "getDuration" -> 200_000L
            "getCurrentMediaItem" -> MediaItem.Builder().setUri(Uri.parse(QUERY)).build()
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 1f
                else -> null
            }
        }
    } as ExoPlayer

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        // With what another test of this process left, such as the end of a list, a song that could not
        // be played or a lost connection, Play begins the song anew, which pauses the player first.
        field("player").set(null, null)
        SongPlayer.stopAndForget()
        field("holdingFailedTrack").setBoolean(null, false)
        field("deferredStartToken").setLong(null, -1L)
        field("player").set(null, player)
        field("currentRequest").set(null, QUERY)
        field("currentRequestToken").setLong(null, 8_200_000_000L)
        field("userPausedRequestToken").setLong(null, -1L)
        field("awaitingStart").setBoolean(null, false)
        state.updateSongState("", "Song", "Artist", true, 1, 0, "")
        SongPlayer.bindState(state)
        SleepTimer.off(context)
    }

    @After
    fun tearDown() {
        audio.mode = AudioManager.MODE_NORMAL
        SleepTimer.off(context)
        set(SpeakerCast, "device", null)
        set(TvCast, "target", null)
        idle(3_000)
        SongPlayer.stop()
        field("player").set(null, null)
        field("currentRequest").set(null, "")
        field("userPausedRequestToken").setLong(null, -1L)
        field("boundState").set(null, null)
        SongPlayer.appCtx = null
    }

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun set(owner: Any, name: String, value: Any?) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun `music here is paused and goes on`() {
        assertTrue(music.plays())
        assertTrue(music.pause())
        assertFalse("nothing plays or waits", music.plays())
        music.goOn()
        idle(100)
        assertEquals(listOf("pause", "play"), said)
    }

    @Test
    fun `music that was paused already stays so`() {
        playing = false
        assertFalse(music.pause())
        assertEquals(emptyList<String>(), said)
    }

    @Test
    fun `music on a speaker or a TV goes on`() {
        set(SpeakerCast, "device", CastDevice("speaker", "Speaker", "Model", "127.0.0.1", 1, false))
        assertFalse(music.pause())
        set(SpeakerCast, "device", null)
        set(TvCast, "target", PairedTv("pair", "tv", "TV", "127.0.0.1", 1, "a2V5", 0L))
        assertFalse(music.pause())
        assertEquals(emptyList<String>(), said)
    }

    @Test
    fun `music that moved to a speaker meanwhile is not started here`() {
        music.pause()
        set(SpeakerCast, "device", CastDevice("speaker", "Speaker", "Model", "127.0.0.1", 1, false))
        music.goOn()
        idle(5_000)
        assertEquals(listOf("pause"), said)
    }

    @Test
    fun `another song that was chosen meanwhile is left as it is`() {
        music.pause()
        state.updateSongState("", "Other", "Artist", false, 2, 0, "")
        music.goOn()
        idle(5_000)
        assertEquals(listOf("pause"), said)
    }

    @Test
    fun `after a call the music goes on, not during it`() {
        assertFalse(music.inCall())
        music.pause()
        audio.mode = AudioManager.MODE_RINGTONE
        assertTrue(music.inCall())
        music.goOn()
        idle(30_000)
        audio.mode = AudioManager.MODE_IN_CALL
        idle(30_000)
        assertEquals(listOf("pause"), said)
        audio.mode = AudioManager.MODE_NORMAL
        idle(3_000)
        assertEquals(listOf("pause", "play"), said)
    }

    @Test
    fun `music that a sleep timer would have ended does not go on`() {
        SleepTimer.start(context, 30)
        music.pause()
        SleepTimer.off(context)
        music.goOn()
        idle(5_000)
        assertEquals(listOf("pause"), said)
    }

    private companion object {
        const val QUERY = "https://example.test/song"
    }
}
