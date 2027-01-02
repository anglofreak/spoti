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
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** Checks when the sound depends on the app: not while paused, and not while the audio chip plays alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SoundSupplyTest {
    /** A player whose state the test sets, with the listeners that it was given. */
    private class FakePlayer {
        var plays = false
        var state = Player.STATE_READY
        var asleep = false
        var released = false
        lateinit var listener: Player.Listener
        lateinit var offload: ExoPlayer.AudioOffloadListener

        val player = Proxy.newProxyInstance(FakePlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
            when (method.name) {
                "addListener" -> { listener = args[0] as Player.Listener; null }
                "addAudioOffloadListener" -> { offload = args[0] as ExoPlayer.AudioOffloadListener; null }
                "getPlayWhenReady" -> plays
                "getPlaybackState" -> state
                "isSleepingForOffload" -> asleep
                "isReleased" -> released
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args[0]
                else -> error("Unexpected call: ${method.name}")
            }
        } as ExoPlayer

        fun play(on: Boolean) {
            plays = on
            listener.onPlayWhenReadyChanged(on, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }

        fun sleep(on: Boolean) {
            asleep = on
            offload.onSleepingForOffloadChanged(on)
        }
    }

    private val before = SoundSupply.onNeeded
    private var asked = 0
    private val made = ArrayList<FakePlayer>()

    private fun follow() = FakePlayer().also {
        SoundSupply.follow(it.player)
        made += it
    }

    @After
    fun tearDown() {
        made.forEach { it.released = true }
        SoundSupply.onNeeded = before
        SoundSupply.refresh()
    }

    @Test
    fun `a playing song needs the app until it is paused or over`() {
        SoundSupply.onNeeded = Runnable { asked++ }
        val song = follow()
        assertFalse(SoundSupply.needed)
        song.play(true)
        assertTrue(SoundSupply.needed)
        assertEquals("Work that would hold it up ends at once", 1, asked)
        song.state = Player.STATE_BUFFERING
        song.listener.onPlaybackStateChanged(song.state)
        assertTrue("It goes on as soon as it can", SoundSupply.needed)
        song.state = Player.STATE_ENDED
        song.listener.onPlaybackStateChanged(song.state)
        assertFalse(SoundSupply.needed)
        song.state = Player.STATE_READY
        song.listener.onPlaybackStateChanged(song.state)
        song.play(false)
        assertFalse(SoundSupply.needed)
    }

    @Test
    fun `the audio chip plays alone until it asks for more`() {
        SoundSupply.onNeeded = Runnable { asked++ }
        val song = follow()
        song.play(true)
        song.sleep(true)
        assertFalse(SoundSupply.needed)
        song.sleep(false)
        assertTrue(SoundSupply.needed)
        assertEquals(2, asked)
    }

    @Test
    fun `the next song counts while the one before still sleeps`() {
        val first = follow()
        first.play(true)
        first.sleep(true)
        val next = follow()
        assertFalse("Prepared, not heard", SoundSupply.needed)
        next.play(true)
        assertTrue(SoundSupply.needed)
        next.released = true
        SoundSupply.refresh()
        assertFalse("A released player says nothing", SoundSupply.needed)
    }
}
