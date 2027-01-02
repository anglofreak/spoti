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
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Looper
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import com.music.spotui.audio.dac.DacSink
import com.music.spotui.audio.dac.FakeLater
import com.music.spotui.audio.dac.FakeOutputs
import com.music.spotui.audio.dac.OutputSink
import com.music.spotui.audio.dac.SoundTaps
import com.music.spotui.stream.DeviceLevel
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** How loud the music is beside another app, with "Play alongside other audio". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OtherSoundTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val music = sound(AudioAttributes.USAGE_MEDIA)
    private val player = Any()
    private val song = track()

    @Before
    fun begin() {
        OtherSound.prepare(context)
        PlayAlongside.set(context, true)
        PlayAlongside.setLevel(context, 50)
        OtherSound.own(song)
        pass(3_000)
        assertEquals(1f, DeviceLevel.now, 0f)
    }

    @After
    fun end() {
        OtherSound.plays(player, false)
        PlayAlongside.set(context, false)
        PlayAlongside.setLevel(context, PlayAlongside.NORMAL)
        song.release()
        pass(3_000)
        assertEquals("nothing is left of it", 1f, DeviceLevel.now, 0f)
    }

    private fun pass(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))

    private fun sound(usage: Int, content: Int = AudioAttributes.CONTENT_TYPE_UNKNOWN) =
        AudioAttributes.Builder().setUsage(usage).setContentType(content).build()

    private fun track(): AudioTrack = AudioTrack.Builder()
        .setAudioFormat(AudioFormat.Builder().setSampleRate(44_100).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setBufferSizeInBytes(8_192)
        .build()

    /** What Android's list of active players holds from now on, the app's own among them. */
    private fun active(vararg sounds: AudioAttributes) =
        shadowOf(context.getSystemService(AudioManager::class.java)).setActivePlaybackConfigurationsFor(sounds.toList(), true)

    private fun play() {
        song.play()
        active(music)
        OtherSound.plays(player, true)
        pass(2_000)
    }

    /** An output of the app; [onVolume] gets every volume that Android is given, and NaN when the output starts. */
    private fun output(onVolume: (Float) -> Unit): OutputSink {
        val outputs = FakeOutputs().apply { isConnected = false }
        val delegate = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            if (method.name == "setVolume") onVolume(args[0] as Float)
            if (method.name == "play") onVolume(Float.NaN)
            when (method.returnType) {
                Boolean::class.java -> false
                Int::class.java -> 0
                Long::class.java -> 0L
                else -> PlaybackParameters.DEFAULT.takeIf { method.name == "getPlaybackParameters" }
            }
        } as AudioSink
        return OutputSink(delegate, DacSink(outputs, SoundTaps(emptyList()), FakeLater()), outputs).also(DeviceLevel::watch)
    }

    @Test
    fun `the music goes down while another app plays and comes back after it`() {
        play()
        assertEquals("its own song is no other app", 1f, DeviceLevel.now, 0f)
        active(music, music)
        pass(200)
        assertEquals("not for a sound of a moment", 1f, DeviceLevel.now, 0f)
        pass(1_000)
        assertEquals(0.125f, DeviceLevel.now, 0.0001f)
        active(music)
        pass(900)
        assertEquals("the next clip may follow", 0.125f, DeviceLevel.now, 0.0001f)
        pass(1_000)
        assertEquals(1f, DeviceLevel.now, 0f)
    }

    @Test
    fun `it goes down and up without a jump, also to silence`() {
        PlayAlongside.setLevel(context, 0)
        play()
        active(music, music)
        var before = 1f
        var steps = 0
        while (DeviceLevel.now > OtherSound.SILENT && steps++ < 100) {
            pass(20)
            assertTrue("$before to ${DeviceLevel.now}", DeviceLevel.now >= before / 1.2f || before < 0.013f)
            before = DeviceLevel.now
        }
        assertEquals(OtherSound.SILENT, DeviceLevel.now, 0f)
        pass(5_000)
        assertEquals("as long as it is heard", OtherSound.SILENT, DeviceLevel.now, 0f)
        active(music)
        pass(1_000)
        assertTrue("${DeviceLevel.now}", DeviceLevel.now < 0.02f)
        pass(1_000)
        assertEquals(1f, DeviceLevel.now, 0f)
    }

    @Test
    fun `a short sound and clips that follow each other do not move it`() {
        play()
        active(music, music)
        pass(100)
        active(music)
        pass(2_000)
        assertEquals(1f, DeviceLevel.now, 0f)
        active(music, music)
        pass(1_000)
        repeat(4) {
            active(music)
            pass(500)
            active(music, music)
            pass(500)
            assertEquals(0.125f, DeviceLevel.now, 0.0001f)
        }
    }

    @Test
    fun `signals do not count, voices do`() {
        play()
        val sonification = AudioAttributes.CONTENT_TYPE_SONIFICATION
        for (usage in listOf(AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_NOTIFICATION_EVENT, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)) {
            active(music, sound(usage))
            pass(1_000)
            assertEquals("$usage", 1f, DeviceLevel.now, 0f)
        }
        active(music, sound(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY, sonification))
        pass(1_000)
        assertEquals("keys", 1f, DeviceLevel.now, 0f)
        active(music, sound(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE))
        pass(1_000)
        assertEquals("the way", 0.125f, DeviceLevel.now, 0.0001f)
    }

    @Test
    fun `two songs that blend into each other are both its own`() {
        play()
        val next = track()
        OtherSound.own(next)
        next.play()
        active(music, music)
        pass(2_000)
        assertEquals(1f, DeviceLevel.now, 0f)
        active(music, music, music)
        pass(1_000)
        assertEquals("a third one is not", 0.125f, DeviceLevel.now, 0.0001f)
        next.release()
    }

    @Test
    fun `a song that begins while another app plays begins quietly`() {
        active(music)
        OtherSound.plays(player, true)
        pass(0)
        assertEquals(0.125f, DeviceLevel.now, 0.0001f)
    }

    /** The main thread may be busy when a song starts, and must not be waited for with the volume of a song alone. */
    @Test
    fun `an output has the right volume before it starts`() {
        val given = mutableListOf<Float>()
        val sink = output { given += it }
        sink.setVolume(1f)
        active(music)
        sink.play()
        assertEquals("before it starts", 0.125f, given[given.indexOfFirst(Float::isNaN) - 1], 0.0001f)
        song.play()
        active(music, music)
        pass(2_000)
        assertEquals(0.125f, given.last(), 0.0001f)
        active(music)
        pass(2_500)
        assertEquals("the other app has ended", 1f, given.last(), 0f)
        sink.pause()
        song.pause()
        active()
        pass(3_000)
        given.clear()
        sink.play()
        song.play()
        active(music)
        pass(3_000)
        assertTrue("alone it never goes down: $given", given.all { it.isNaN() || it == 1f })
        sink.pause()
    }

    @Test
    fun `an output that began quietly is not left so`() {
        val given = mutableListOf<Float>()
        val sink = output { given += it }
        sink.setVolume(1f)
        active(music)
        sink.play()
        // The other app has ended before the main thread looked.
        song.play()
        active(music)
        pass(3_000)
        assertEquals(1f, given.last(), 0f)
        sink.pause()
        song.pause()
        pass(3_000)
        active(music)
        sink.play()
        assertEquals(0.125f, given[given.size - 2], 0.0001f)
        PlayAlongside.set(context, false)
        pass(3_000)
        assertEquals("switched off in that moment", 1f, given.last(), 0f)
        sink.pause()
    }

    @Test
    fun `a pause ends it, and the list is not followed meanwhile`() {
        play()
        active(music, music)
        pass(1_000)
        song.pause()
        OtherSound.plays(player, false)
        pass(500)
        assertEquals(0.125f, DeviceLevel.now, 0.0001f)
        pass(2_000)
        assertEquals(1f, DeviceLevel.now, 0f)
        active(music, music, music)
        pass(2_000)
        assertEquals(1f, DeviceLevel.now, 0f)
    }

    /** Newer versions of Android do not list a player with the volume zero, and the count would be wrong. */
    @Test
    fun `no player of the app has the volume zero while the others are counted`() {
        val given = mutableListOf<Float>()
        val sink = output { given += it }
        sink.setVolume(0f)
        assertEquals("nobody counts yet", 0f, given.last(), 0f)
        play()
        sink.setVolume(0f)
        assertEquals(OtherSound.SILENT, given.last(), 0f)
        PlayAlongside.set(context, false)
        pass(1_000)
        sink.setVolume(0f)
        assertEquals(0f, given.last(), 0f)
    }

    @Test
    fun `the music comes back also when the slider or the next song moves in that moment`() {
        val next = Any()
        play()
        for (move in listOf({ PlayAlongside.setLevel(context, 80) }, { OtherSound.plays(next, true) }, { OtherSound.plays(next, false) })) {
            active(music, music)
            pass(2_000)
            assertTrue("${DeviceLevel.now}", DeviceLevel.now < 1f)
            active(music)
            pass(500)
            // Android's list stays as it is, so nothing else asks again.
            move()
            pass(2_500)
            assertEquals(1f, DeviceLevel.now, 0f)
        }
    }

    @Test
    fun `the slider and the switch count at once`() {
        play()
        active(music, music)
        pass(1_000)
        PlayAlongside.setLevel(context, 80)
        pass(1_000)
        assertEquals(0.512f, DeviceLevel.now, 0.0001f)
        PlayAlongside.setLevel(context, PlayAlongside.NORMAL)
        pass(1_000)
        assertEquals(1f, DeviceLevel.now, 0f)
        PlayAlongside.setLevel(context, 20)
        pass(1_000)
        assertEquals("the music plays on, so it is followed again", 0.008f, DeviceLevel.now, 0.0001f)
        PlayAlongside.set(context, false)
        pass(1_000)
        assertEquals(1f, DeviceLevel.now, 0f)
    }

    @Test
    fun `a backup with a wrong value is read as unchanged`() {
        val prefs = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
        prefs.edit().putInt(PlayAlongside.LEVEL_KEY, 4_000).commit()
        assertEquals(100, PlayAlongside.level(context))
        prefs.edit().putInt(PlayAlongside.LEVEL_KEY, -3).commit()
        assertEquals(0, PlayAlongside.level(context))
        prefs.edit().putString(PlayAlongside.LEVEL_KEY, "loud").commit()
        assertEquals(100, PlayAlongside.level(context))
    }
}
