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
 * Copied from
 * PixelPlayer (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/test/java/com/pixel/player/data/service/player/FadingPlayerTest.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt), written for JUnit 4 and without a mocking library.
 */
package com.music.spotui.audio

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The play/pause fades ramp the engine player's own volume, so a fade cut short by another
 * play or pause must not leave that volume at a mid-ramp level: playback would go on silent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FadingPlayerTest {
    private val main = shadowOf(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main)

    private class InnerState(
        var volume: Float,
        var isPlaying: Boolean,
        var playWhenReady: Boolean = isPlaying,
        var stopped: Boolean = false,
        var plays: Int = 0,
        var pauses: Int = 0,
    )

    private class Told : Player.Listener {
        val playWhenReady = mutableListOf<Boolean>()
        val isPlaying = mutableListOf<Boolean>()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            assertEquals(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST, reason)
            this.playWhenReady += playWhenReady
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this.isPlaying += isPlaying
        }
    }

    private fun innerPlayer(state: InnerState): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader, arrayOf(Player::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "getVolume" -> state.volume
            "setVolume" -> { state.volume = args[0] as Float; null }
            "isPlaying" -> state.isPlaying
            "getPlayWhenReady" -> state.playWhenReady
            "setPlayWhenReady" -> {
                state.playWhenReady = args[0] as Boolean
                if (!state.playWhenReady) state.isPlaying = false
                null
            }
            "play" -> { state.plays++; null }
            "pause" -> { state.pauses++; state.isPlaying = false; state.playWhenReady = false; null }
            "stop" -> { state.isPlaying = false; state.playWhenReady = false; state.stopped = true; null }
            "equals" -> proxy === args[0]
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "player"
            else -> null
        }
    } as Player

    @Test
    fun `pause once the play fade is audible ramps down from there and keeps the full volume`() {
        val state = InnerState(volume = 0.8f, isPlaying = false)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.play()
        main.idleFor(Duration.ofMillis(200))
        state.isPlaying = true
        val partialVolume = state.volume
        assertTrue(partialVolume > 0f && partialVolume < 0.8f)

        player.pause()
        main.idle()
        // The ramp down starts below the partial level instead of jumping up first.
        assertTrue(state.volume <= partialVolume)

        main.idleFor(Duration.ofSeconds(5))
        assertFalse(state.isPlaying)
        assertEquals(0.8f, state.volume, 0f)

        player.play()
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0.8f, state.volume, 0f)
    }

    @Test
    fun `second play while the player is still buffering keeps the full volume`() {
        val state = InnerState(volume = 1f, isPlaying = false)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.play()
        player.play()
        main.idleFor(Duration.ofSeconds(5))

        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `pause while the play fade is still buffering puts the volume back`() {
        val state = InnerState(volume = 0.7f, isPlaying = false)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.play()
        player.pause()
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0.7f, state.volume, 0f)

        player.play()
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0.7f, state.volume, 0f)
    }

    @Test
    fun `volume set during the play fade is where the fade ends`() {
        val state = InnerState(volume = 1f, isPlaying = false)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.play()
        main.idleFor(Duration.ofMillis(100))
        player.volume = 0.4f
        main.idleFor(Duration.ofSeconds(5))

        assertEquals(0.4f, state.volume, 0f)
    }

    @Test
    fun `play during the pause fade puts the volume back`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        player.play()
        main.idleFor(Duration.ofSeconds(5))

        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `pause is reported when its fade starts, before the engine player stops`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)
        val listener = Told()
        player.addListener(listener)

        player.pause()
        main.idle()

        assertFalse(player.isPlaying)
        assertFalse(player.playWhenReady)
        assertTrue(state.isPlaying)
        assertEquals(1, listener.playWhenReady.count { it == false })
        assertEquals(1, listener.isPlaying.count { it == false })
        assertEquals(0, state.pauses)

        main.idleFor(Duration.ofSeconds(5))

        assertEquals(1, state.pauses)
        assertFalse(player.isPlaying)
        // The end of the fade changes nothing a listener has not already been told.
        assertEquals(1, listener.isPlaying.size)
        assertEquals(1, listener.playWhenReady.size)
    }

    @Test
    fun `play during the pause fade reports playing again and never pauses the engine player`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)
        val listener = Told()
        player.addListener(listener)

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        player.play()

        assertTrue(player.isPlaying)
        assertTrue(player.playWhenReady)
        assertEquals(1, listener.playWhenReady.count { it == true })
        assertEquals(1, listener.isPlaying.count { it == true })

        main.idleFor(Duration.ofSeconds(5))

        assertEquals(0, state.pauses)
        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `setting play when ready during the pause fade resumes instead of letting it pause`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        player.playWhenReady = true
        main.idleFor(Duration.ofSeconds(5))

        assertTrue(player.isPlaying)
        assertEquals(0, state.pauses)
        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `second pause during the pause fade keeps ramping down and is reported once`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)
        val listener = Told()
        player.addListener(listener)

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        val midFadeVolume = state.volume
        player.pause()
        main.idle()

        // Still fading rather than cut off, and not back up to full volume.
        assertTrue(state.isPlaying)
        assertTrue(state.volume > 0f && state.volume <= midFadeVolume)
        assertEquals(0, state.pauses)

        main.idleFor(Duration.ofSeconds(5))

        assertEquals(1, state.pauses)
        assertEquals(1, listener.isPlaying.count { it == false })
        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `pause stop and clearing play when ready warn the engine first`() {
        // During a crossfade the session presents only one engine player; the warning is
        // what lets the engine cancel the transition and silence the other one. It must
        // run before the fade captures the volume, so a volume the cancellation restores
        // is the one the fade ramps down from and returns to.
        val state = InnerState(volume = 0.3f, isPlaying = true)
        var warnings = 0
        val player = FadingPlayer(
            innerPlayer(state),
            scope,
            onPauseOrStopRequested = {
                warnings++
                state.volume = 0.8f
            }
        )

        player.play()
        player.playWhenReady = true
        assertEquals(0, warnings)

        player.pause()
        assertEquals(1, warnings)
        main.idleFor(Duration.ofSeconds(5))
        assertFalse(state.isPlaying)
        assertEquals(0.8f, state.volume, 0f)

        player.playWhenReady = false
        assertEquals(2, warnings)
        assertFalse(state.playWhenReady)

        player.stop()
        assertEquals(3, warnings)
        assertTrue(state.stopped)
    }

    @Test
    fun `a song started within the pause fade is not paused by it`() {
        val state = InnerState(volume = 0.8f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)
        player.pause()
        main.idleFor(Duration.ofMillis(100))
        assertTrue(state.volume < 0.8f)

        player.cancelPauseFade()
        main.idleFor(Duration.ofSeconds(5))

        assertTrue(state.playWhenReady)
        assertEquals(0.8f, state.volume, 0f)
        assertEquals(0, state.pauses)
    }

    @Test
    fun `stop during the pause fade restores the volume and never pauses after`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        assertTrue(state.volume < 1f)

        player.stop()
        assertTrue(state.stopped)
        assertEquals(1f, state.volume, 0f)

        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0, state.pauses)
        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `play with the fade disabled starts at full volume at once`() {
        val state = InnerState(volume = 0.8f, isPlaying = false)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope, fadeDurationMsProvider = { 0 })

        player.play()

        // No dip to silence and no ramp: the engine player keeps its settled volume.
        assertEquals(0.8f, state.volume, 0f)
        assertEquals(1, state.plays)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0.8f, state.volume, 0f)
    }

    @Test
    fun `pause with the fade disabled stops the engine player at once`() {
        val state = InnerState(volume = 0.8f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope, fadeDurationMsProvider = { 0 })
        val listener = Told()
        player.addListener(listener)

        player.pause()

        assertFalse(state.isPlaying)
        assertFalse(player.isPlaying)
        assertFalse(player.playWhenReady)
        assertEquals(0.8f, state.volume, 0f)
        assertEquals(1, state.pauses)
        // Nothing is reported synthetically: the engine player emits the pause itself.
        assertEquals(0, listener.isPlaying.size)
        assertEquals(0, listener.playWhenReady.size)

        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0.8f, state.volume, 0f)
    }

    @Test
    fun `play fades in while a pause without a fade cuts at once`() {
        val state = InnerState(volume = 0.8f, isPlaying = false)
        val player = FadingPlayer(
            innerPlayer(state),
            scope,
            fadeDurationMsProvider = { toPause -> if (toPause) 0 else 500 }
        )

        player.play()
        main.idleFor(Duration.ofMillis(250))
        state.isPlaying = true
        assertTrue(state.volume > 0f && state.volume < 0.8f)

        player.pause()
        assertFalse(state.isPlaying)
        assertEquals(0.8f, state.volume, 0f)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(0.8f, state.volume, 0f)
    }

    @Test
    fun `play fade runs for the configured duration`() {
        val state = InnerState(volume = 1f, isPlaying = false)
        val player = FadingPlayer(
            innerPlayer(state),
            scope,
            fadeDurationMsProvider = { 1000 }
        )

        player.play()
        main.idleFor(Duration.ofMillis(500))
        // Halfway through a one-second fade the volume is still on its way up; the old
        // fixed half-second fade would already have finished.
        assertTrue(state.volume > 0f && state.volume < 1f)

        main.idleFor(Duration.ofSeconds(5))
        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `disabling the fade mid pause fade makes the next pause cut at once`() {
        var fadeDurationMs = 500
        val state = InnerState(volume = 1f, isPlaying = true)
        val player = FadingPlayer(
            innerPlayer(state),
            scope,
            fadeDurationMsProvider = { fadeDurationMs }
        )

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        assertTrue(state.isPlaying)
        assertTrue(state.volume < 1f)

        fadeDurationMs = 0
        player.pause()

        assertFalse(state.isPlaying)
        assertEquals(1f, state.volume, 0f)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `removed listener is not told about a pause fade`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val player = FadingPlayer(innerPlayer(state), scope)
        val listener = Told()
        player.addListener(listener)
        player.removeListener(listener)

        player.pause()
        main.idleFor(Duration.ofSeconds(5))

        assertEquals(0, listener.isPlaying.size)
    }

    @Test
    fun `play while playback is already requested leaves the volume alone`() {
        // Buffering after a skip during a crossfade, whose fade owns the volume right now.
        val state = InnerState(volume = 0.3f, isPlaying = false, playWhenReady = true)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.play()
        assertEquals(0.3f, state.volume, 0f)
        state.volume = 1f
        main.idleFor(Duration.ofSeconds(5))

        assertEquals(1f, state.volume, 0f)
    }

    @Test
    fun `an abandoned fade no longer touches the player`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val inner = innerPlayer(state)
        val player = FadingPlayer(inner, scope)

        player.pause()
        main.idleFor(Duration.ofMillis(250))
        val volume = state.volume
        player.abandonFade()
        main.idleFor(Duration.ofSeconds(5))

        assertEquals(volume, state.volume, 0f)
        assertEquals(0, state.pauses)
    }

    @Test
    fun `stop without a fade keeps the volume the engine set on the inner player`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val player = FadingPlayer(innerPlayer(state), scope)

        // A crossfade writes directly to the inner player, bypassing the wrapper.
        state.volume = 0.4f
        player.stop()
        main.idleFor(Duration.ofSeconds(5))

        assertTrue(state.stopped)
        assertEquals(0.4f, state.volume, 0f)
    }

    @Test
    fun `a pause taken back rises from where the fade stood`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.pause()
        main.idleFor(Duration.ofMillis(400))
        val low = state.volume
        assertTrue(low > 0f && low < 0.5f)
        player.play()
        assertEquals(low, state.volume, 0f)
        main.idleFor(Duration.ofMillis(100))
        assertTrue(state.volume > low && state.volume < 1f)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(1f, state.volume, 0f)
        assertEquals(0, state.pauses)
    }

    @Test
    fun `finish does at once what the fade was to end in`() {
        val state = InnerState(volume = 0.6f, isPlaying = true)
        val player = FadingPlayer(innerPlayer(state), scope)

        player.finish()
        assertEquals(0, state.pauses)
        player.pause()
        main.idleFor(Duration.ofMillis(250))
        player.volume = 0.3f
        player.finish()
        assertFalse(state.isPlaying)
        assertEquals(0.3f, state.volume, 0f)

        player.play()
        main.idleFor(Duration.ofMillis(100))
        player.finish()
        assertEquals(0.3f, state.volume, 0f)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(1, state.pauses)
    }

    @Test
    fun `a cancelled scope still pauses and restores the volume`() {
        val state = InnerState(volume = 0.8f, isPlaying = true)
        val dead = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
        val player = FadingPlayer(innerPlayer(state), dead)

        player.pause()
        main.idleFor(Duration.ofMillis(100))
        assertTrue(state.volume < 0.8f)
        dead.cancel()
        main.idle()

        assertFalse("the player is paused although the scope died", state.isPlaying)
        assertEquals(0.8f, state.volume, 0f)
        assertFalse(player.isFadingToPause)

        // Starting a pause fade on an already cancelled scope also completes immediately.
        state.isPlaying = true
        state.playWhenReady = true
        player.pause()
        assertFalse(state.isPlaying)
        assertEquals(0.8f, state.volume, 0f)
        assertFalse(player.isFadingToPause)
    }

    @Test
    fun `a throwing inner player still clears the fade`() {
        var throwOnSet = false
        val state = InnerState(volume = 0.9f, isPlaying = true)
        val inner = Proxy.newProxyInstance(
            Player::class.java.classLoader, arrayOf(Player::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getVolume" -> state.volume
                "setVolume" -> {
                    if (throwOnSet) throw IllegalStateException("released")
                    state.volume = args[0] as Float
                    null
                }
                "isPlaying" -> state.isPlaying
                "getPlayWhenReady" -> state.playWhenReady
                "pause" -> { state.pauses++; state.isPlaying = false; state.playWhenReady = false; null }
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                else -> null
            }
        } as Player
        var activeFade: PlayPauseFade? = null
        val player = FadingPlayer(inner, scope, onFadeChanged = { activeFade = it })

        player.pause()
        main.idleFor(Duration.ofMillis(100))
        throwOnSet = true
        player.finish()
        assertEquals(null, activeFade)
        assertFalse(player.isFadingToPause)
    }

    @Test
    fun `a busy main thread still finishes the fade on time`() {
        val state = InnerState(volume = 1f, isPlaying = true)
        var clock = 1_000L
        val player = FadingPlayer(innerPlayer(state), scope, nowMs = { clock })

        player.pause()
        main.idle()
        assertTrue(state.isPlaying)
        assertTrue(state.volume < 1f)

        // Simulate the main thread being stalled for 600 ms before the next coroutine step runs.
        clock += 600L
        main.idleFor(Duration.ofMillis(25))

        assertFalse("finished on the very next step after wall-clock deadline", state.isPlaying)
        assertEquals(1f, state.volume, 0f)
        assertFalse(player.isFadingToPause)
    }
}
