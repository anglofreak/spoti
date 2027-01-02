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
package com.music.spotui.audio

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.audio.dac.DacOutput
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.SoundFx
import com.music.spotui.ui.notification.PlaybackService
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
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

/** The fade on pause and resume with everything that can happen to the player while it runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PauseFadeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val main = shadowOf(Looper.getMainLooper())

    private val listeners = mutableListOf<Player.Listener>()
    private val volumes = mutableListOf<Float>()
    private var volume = 1f
    private var wanted = true
    private var suppressed = false
    private var playbackState = Player.STATE_READY
    private var positionMs = 60_000L
    private var lengthMs = 200_000L
    private var stops = 0
    private var pauses = 0
    private var focus = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private val plays get() = wanted && !suppressed && playbackState == Player.STATE_READY

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        // The sound settings are read once in a process, on the main thread. A test that ran before in
        // this process can have asked for it with its own settings, which would end the choice made here.
        sound("app").set(null, context)
        sound("loaded").setBoolean(null, true)
        SongPlayer.stop()
        SongPlayer.appCtx = context
        state.updateQueue(listOf(song(1), song(2)))
        state.updateSongState("", "Song 1", "Artist", true, 1, 0, "Album")
        SongPlayer.bindState(state)
        SongPlayer.currentRequest = song(1).url
        field("userPausedRequestToken").setLong(null, -1L)
        val player = player()
        field("player").set(null, player)
        SongPlayer.identify(player, song(1).url, 1)
        listeners += Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
            .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }.newInstance(player) as Player.Listener
        choose(true)
        state.updatePlayingState(true)
    }

    @After
    fun tearDown() {
        PauseFade.finish()
        PauseFade.onPauseReported = null
        choose(false)
        dac(false)
        field("isCrossfading").setBoolean(null, false)
        field("player").set(null, null)
        field("boundState").set(null, null)
        SongPlayer.currentRequest = ""
        SongPlayer.appCtx = null
        main.idle()
    }

    @Test
    fun aPauseIsToldAtOnceAndFollowedByThePlayer() {
        SongPlayer.togglePlayback()
        assertFalse(state.playingState.value)
        assertFalse(SongPlayer.isPlaying())
        assertTrue("the player still plays", plays)
        later(250)
        assertTrue("the volume sinks: $volume", volume in 0.2f..0.8f)
        assertTrue(volumes.zipWithNext().all { (a, b) -> b <= a })
        later(400)
        assertFalse(plays)
        assertEquals(1f, volume, 0f)
        assertFalse(state.playingState.value)
        assertNothingRuns()

        volumes.clear()
        SongPlayer.togglePlayback()
        assertTrue(plays)
        assertTrue(state.playingState.value)
        assertEquals(0f, volume, 0f)
        later(700)
        assertTrue(volumes.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    @Test
    fun aSecondTapTurnsItRound() {
        SongPlayer.togglePlayback()
        later(250)
        val low = volume
        SongPlayer.togglePlayback()
        assertTrue(SongPlayer.isPlaying())
        assertTrue(state.playingState.value)
        assertEquals("it goes on from there", low, volume, 0f)
        later(200)
        SongPlayer.togglePlayback()
        assertFalse(SongPlayer.isPlaying())
        SongPlayer.togglePlayback()
        later(700)
        assertTrue(plays)
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    @Test
    fun switchedOffThePlayerPausesAndResumesAtOnce() {
        choose(false)
        SongPlayer.togglePlayback()
        assertFalse(plays)
        SongPlayer.togglePlayback()
        assertTrue(plays)
        assertTrue("no volume is set", volumes.isEmpty())
        assertNothingRuns()
    }

    /** The sleep timer, a call taken elsewhere, a preview: whatever is not the listener's tap. */
    @Test
    fun aPauseOfTheAppIsImmediate() {
        SongPlayer.pause()
        assertFalse(plays)
        SongPlayer.play()
        assertTrue(plays)
        assertTrue(volumes.isEmpty())
        SongPlayer.pauseByListener()
        later(100)
        SongPlayer.pause()
        assertFalse(plays)
        assertEquals(1f, volume, 0f)
        SongPlayer.playByListener()
        later(100)
        SongPlayer.pause()
        assertFalse(plays)
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    @Test
    fun whateverEndsTheFadeLeavesTheVolume() {
        val ways = mapOf<String, () -> Unit>(
            "stop" to { SongPlayer.stop() },
            "seek" to { SongPlayer.seekTo(20_000L) },
            "end of the list" to { SongPlayer.cueAfterListEnd(song(2).url) },
            "error" to {
                playbackState = Player.STATE_IDLE
                // Without a request nothing is started again, which would go on after the test.
                SongPlayer.currentRequest = ""
                val error = PlaybackException("cut", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
                listeners.toList().forEach { it.onPlayerError(error) }
            },
            // A tap on a song that is being started already, so the start itself does not run here.
            "another song" to {
                SongPlayer.currentRequest = song(2).url
                field("awaitingStart").setBoolean(null, true)
                field("pluginResolvingToken").setLong(null, field("currentRequestToken").getLong(null))
                field("currentRequestStartedAtMs").setLong(null, SystemClock.elapsedRealtime())
                SongPlayer.markNextPlayOrigin("user")
                SongPlayer.playSong(song(2).url, context)
                field("pluginResolvingToken").setLong(null, -1L)
            },
        )
        for ((name, way) in ways) {
            for (toPause in listOf(true, false)) {
                again(playing = toPause)
                if (toPause) SongPlayer.pauseByListener() else SongPlayer.playByListener()
                later(200)
                assertTrue("$name: fades", volume > 0f && volume < 1f)
                way()
                assertEquals("$name, to a pause: $toPause", 1f, volume, 0f)
                assertNothingRuns()
                val after = wanted
                later(1_000)
                assertEquals("$name: nothing follows", after, wanted)
                assertEquals(1f, volume, 0f)
            }
        }
    }

    /** ReplayGain, a crossfade that ends or a restored player set the volume while the fade runs. */
    @Test
    fun aVolumeSetMeanwhileIsWhereItEnds() {
        SongPlayer.pauseByListener()
        later(200)
        val low = volume
        PlayerVolume.exo(SongPlayer.exoPlayer, 0.7f)
        assertEquals("the fade goes on", low, volume, 0f)
        later(700)
        assertEquals(0.7f, volume, 0f)
        SongPlayer.playByListener()
        later(700)
        assertEquals(0.7f, volume, 0f)
    }

    /** Android takes the sound away while the pause fades: the player is silent at once and stays paused afterwards. */
    @Test
    fun aCallWithinTheFade() {
        SongPlayer.pauseByListener()
        later(100)
        suppressed = true
        listeners.toList().forEach { it.onIsPlayingChanged(false) }
        assertFalse(plays)
        later(700)
        suppressed = false
        listeners.toList().forEach { it.onIsPlayingChanged(plays) }
        assertFalse(plays)
        assertEquals(1f, volume, 0f)
        assertFalse(state.playingState.value)
    }

    @Test
    fun unpluggedHeadphonesWithinAFadeIn() {
        again(playing = false)
        SongPlayer.playByListener()
        later(100)
        focus = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        SongPlayer.exoPlayer!!.playWhenReady = false
        assertFalse(plays)
        later(700)
        assertFalse(plays)
        assertEquals(1f, volume, 0f)
        assertFalse(state.playingState.value)
    }

    @Test
    fun aSongThatWaitsForMoreWithinTheFadeStaysPaused() {
        SongPlayer.pauseByListener()
        playbackState = Player.STATE_BUFFERING
        listeners.toList().forEach { it.onIsPlayingChanged(false) }
        playbackState = Player.STATE_READY
        listeners.toList().forEach { it.onIsPlayingChanged(true) }
        assertFalse(state.playingState.value)
        later(700)
        assertFalse(plays)
        assertFalse(state.playingState.value)
    }

    @Test
    fun theEndOfASongIsNotReachedWithinAFade() {
        positionMs = 199_000L
        SongPlayer.pauseByListener()
        assertFalse("too close to the end", plays)
        // A file that is shorter than it says.
        again(playing = true)
        var ended = 0
        SongPlayer.nativePlaybackEnded = { ended++ }
        SongPlayer.pauseByListener()
        later(100)
        playbackState = Player.STATE_ENDED
        listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_ENDED) }
        SongPlayer.nativePlaybackEnded = null
        assertEquals("the queue does not go on", 0, ended)
        assertFalse(wanted)
        assertEquals(1f, volume, 0f)
        assertEquals(59_000L, positionMs)
    }

    /** A radio station has no length. */
    @Test
    fun aStationFades() {
        lengthMs = C.TIME_UNSET
        SongPlayer.pauseByListener()
        assertTrue(plays)
        later(700)
        assertFalse(plays)
    }

    @Test
    fun bitPerfectOutputAndABlendAreLeftAlone() {
        dac(true)
        SongPlayer.pauseByListener()
        assertFalse(plays)
        SongPlayer.playByListener()
        assertTrue(plays)
        dac(false)
        field("isCrossfading").setBoolean(null, true)
        SongPlayer.pauseByListener()
        assertFalse(plays)
        assertTrue(volumes.isEmpty())
        assertNothingRuns()
    }

    /** While a speaker plays, the pause goes there and the phone's player is not touched. */
    @Test
    fun aSpeakerIsPausedWithoutAFade() {
        val device = SpeakerCast::class.java.getDeclaredField("device").apply { isAccessible = true }
        device.set(SpeakerCast, CastDevice("speaker", "Speaker", "Model", "127.0.0.1", 1, false))
        try {
            SongPlayer.pauseByListener()
        } finally {
            device.set(SpeakerCast, null)
        }
        assertTrue(plays)
        assertTrue(volumes.isEmpty())
        assertNothingRuns()
    }

    @Test
    fun aBlendThatBeginsFindsTheWholeVolume() {
        again(playing = false)
        SongPlayer.playByListener()
        later(100)
        SongPlayer.beginBlend(SongPlayer.NativePlayerBundle(player(), CrossfadeFilterAudioProcessor(), BeatVisualizerAudioProcessor(1f)))
        field("secondaryPlayer").set(null, null)
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    /** What the notification, a headset, a watch and a car are told. */
    @Test
    fun theSessionReportsThePauseAtOnce() {
        val service = PlaybackService().apply { currentSongState = state }
        val session = PlaybackService::class.java.getDeclaredMethod("wrap", Player::class.java).apply { isAccessible = true }
            .invoke(service, SongPlayer.exoPlayer) as Player
        val told = mutableListOf<Pair<String, Boolean>>()
        session.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                told += "wanted" to playWhenReady
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                told += "plays" to isPlaying
            }
        })
        PauseFade.onPauseReported = { session.javaClass.getMethod("pauseReported").apply { isAccessible = true }.invoke(session) }
        session.pause()
        assertTrue(plays)
        assertFalse(session.isPlaying)
        assertFalse(session.playWhenReady)
        assertEquals(listOf("wanted" to false, "plays" to false), told)
        told.clear()
        session.play()
        assertTrue(session.isPlaying)
        assertEquals(listOf("wanted" to true, "plays" to true), told)
        told.clear()
        session.playWhenReady = false
        later(700)
        assertFalse(session.isPlaying)
        assertEquals("the session is told paused once, not again when the fade ends", listOf("wanted" to false, "plays" to false), told)
    }

    @Test
    fun unpluggedHeadphonesWithinAFadeEndItImmediately() {
        SongPlayer.pauseByListener()
        later(100)
        assertTrue(volume < 1f)
        focus = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        SongPlayer.exoPlayer!!.playWhenReady = false
        assertFalse(plays)
        assertEquals("volume is restored at once", 1f, volume, 0f)
        assertNothingRuns()

        again(playing = false)
        SongPlayer.playByListener()
        later(100)
        assertTrue(volume > 0f && volume < 1f)
        focus = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        SongPlayer.exoPlayer!!.playWhenReady = false
        assertEquals("fade-in ends at once on unplug", 1f, volume, 0f)
        assertNothingRuns()
    }

    @Test
    fun aCallSuppressingPlaybackEndsTheFadeImmediately() {
        SongPlayer.pauseByListener()
        later(100)
        assertTrue(volume < 1f)
        suppressed = true
        listeners.toList().forEach {
            it.onPlaybackSuppressionReasonChanged(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
            it.onIsPlayingChanged(false)
        }
        assertFalse("paused at once when focus is lost", wanted)
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    @Test
    fun anImmediatePlayDuringAPauseFadeDoesNotPauseThePlayer() {
        pauses = 0
        SongPlayer.pauseByListener()
        later(200)
        assertTrue(volume < 1f)
        SongPlayer.play()
        assertEquals("never pauses the player before resuming", 0, pauses)
        assertTrue("still playing without a pause glitch", wanted)
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    @Test
    fun aDacBecomingReadyEndsARunningFade() {
        SongPlayer.pauseByListener()
        later(100)
        assertTrue(volume < 1f)
        // Simulate DacOutput finishing PauseFade when bit-perfect output becomes ready.
        dac(true)
        PauseFade.finish()
        assertFalse(plays)
        assertEquals(1f, volume, 0f)
        assertNothingRuns()
    }

    /** Without a pause between two songs the next one is heard before the end of the last one is told. */
    @Test
    fun theLateEndOfTheLastSongDoesNotShowTheNextOneAsPaused() {
        val service = PlaybackService().apply { currentSongState = state }
        PlaybackService::class.java.getDeclaredMethod("followNativePlayer").apply { isAccessible = true }.invoke(service)
        try {
            SongPlayer.nativePlayingChanged!!(false)
            main.idle()
            assertTrue(state.playingState.value)

            wanted = false
            SongPlayer.nativePlayingChanged!!(false)
            main.idle()
            assertFalse(state.playingState.value)
        } finally {
            SongPlayer.setOnNativePlayingChanged(null)
            SongPlayer.setOnNativePlaybackEnded(null)
        }
    }

    @Test
    fun aPauseFadeOnlyTellsNativePlayingChangedOnce() {
        val reported = mutableListOf<Boolean>()
        SongPlayer.setOnNativePlayingChanged { reported += it }
        try {
            SongPlayer.pauseByListener()
            later(700)
            assertEquals("told paused once at the start of the fade", listOf(false), reported)
        } finally {
            SongPlayer.setOnNativePlayingChanged(null)
        }
    }

    private fun sound(name: String) = SoundFx::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun later(ms: Long) = main.idleFor(Duration.ofMillis(ms))

    private fun assertNothingRuns() = assertEquals(
        null, PauseFade::class.java.getDeclaredField("fading").apply { isAccessible = true }.get(null),
    )

    /** The song in the middle again, as if nothing had happened. */
    private fun again(playing: Boolean) {
        PauseFade.finish()
        SongPlayer.stop()
        SongPlayer.currentRequest = song(1).url
        SongPlayer.identify(SongPlayer.exoPlayer!!, song(1).url, 1)
        field("listEndCue").set(null, null)
        field("awaitingStart").setBoolean(null, false)
        field("holdingFailedTrack").setBoolean(null, false)
        playbackState = Player.STATE_READY
        positionMs = 60_000L
        wanted = playing
        focus = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        volume = 1f
        volumes.clear()
        state.updatePlayingState(playing)
    }

    private fun choose(on: Boolean) {
        context.getSharedPreferences("spotishit_sound", 0).edit().putBoolean(PauseFade.PREF, on).commit()
        PauseFade.load(context)
    }

    @Suppress("UNCHECKED_CAST")
    private fun dac(on: Boolean) {
        val ready = DacOutput::class.java.getDeclaredField("readiness").apply { isAccessible = true }.get(null) as MutableStateFlow<Boolean>
        ready.value = on
    }

    private fun want(on: Boolean) {
        if (wanted == on) return
        val before = plays
        wanted = on
        listeners.toList().forEach { it.onPlayWhenReadyChanged(on, focus) }
        if (plays != before) listeners.toList().forEach { it.onIsPlayingChanged(plays) }
    }

    /** A player that does what it is asked and tells its listeners. */
    private fun player(): ExoPlayer = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "addListener" -> { listeners += args[0] as Player.Listener; null }
            "removeListener" -> { listeners -= args[0] as Player.Listener; null }
            "getVolume" -> volume
            "setVolume" -> { volume = args[0] as Float; volumes += volume; null }
            "play" -> { want(true); null }
            "pause" -> { pauses++; want(false); null }
            "setPlayWhenReady" -> { want(args[0] as Boolean); null }
            "stop" -> { stops++; playbackState = Player.STATE_IDLE; null }
            "seekTo" -> { positionMs = args.last() as Long; playbackState = Player.STATE_READY; null }
            "getPlayWhenReady" -> wanted
            "isPlaying" -> plays
            "getPlaybackState" -> playbackState
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getMediaItemCount" -> 1
            "getDuration" -> lengthMs
            "getCurrentPosition" -> positionMs
            "getApplicationLooper" -> Looper.getMainLooper()
            "equals" -> proxy === args[0]
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "player"
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                else -> null
            }
        }
    } as ExoPlayer

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun song(id: Int) = SongsModel(
        id = id, title = "Song $id", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:${id.toString().padStart(22, '0')}",
        spotifyTrackId = id.toString().padStart(22, '0'), durationMs = 200_000,
    )
}
