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
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.PcmAudioUtil
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val RATE = 48_000
private const val FRAME = 4

/** How a song goes on in the output of the one before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SeamlessOutputTest {
    /** An output that holds [room] bytes that were not heard yet; [hear] plays them. */
    private class Output(private val room: Int = Int.MAX_VALUE) : AudioOutput {
        val sound = ByteArrayOutputStream()
        val calls = mutableListOf<String>()
        var heardBytes = 0
        var level = 1f
        private val listeners = mutableListOf<AudioOutput.Listener>()

        fun hear(frames: Int) { heardBytes = minOf(heardBytes + frames * FRAME, sound.size()) }

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            val taken = ByteArray(minOf(buffer.remaining(), room - (sound.size() - heardBytes)))
            buffer.get(taken)
            sound.write(taken)
            return !buffer.hasRemaining()
        }

        override fun getPositionUs() = Util.sampleCountToDurationUs((heardBytes / FRAME).toLong(), RATE)
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun stop() { calls += "stop" }
        override fun release() {
            calls += "release"
            listeners.forEach { it.onReleased() }
        }
        override fun setVolume(volume: Float) { level = volume }
        override fun addListener(listener: AudioOutput.Listener) { listeners += listener }
        override fun removeListener(listener: AudioOutput.Listener) { listeners -= listener }
        override fun flush() = error("not used")
        override fun isOffloadedPlayback() = false
        override fun getAudioSessionId() = 1
        override fun getSampleRate() = RATE
        override fun getBufferSizeInFrames() = 24_000L
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun isStalled() = false
        override fun setPlaybackParameters(playbackParams: PlaybackParameters) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun attachAuxEffect(effectId: Int) = Unit
        override fun setAuxEffectSendLevel(level: Float) = Unit
        override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) = Unit
    }

    /** A player: what its sink does with an output. */
    private class Song(val own: Output, rate: Int = RATE) {
        val outputs = SeamlessOutput()
        var released = 0
        val output: AudioOutput = outputs.wrap(object : ForwardingAudioOutputProvider(
            AudioTrackAudioOutputProvider.Builder(RuntimeEnvironment.getApplication()).build(),
        ) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = own
        }).getAudioOutput(
            AudioOutputProvider.OutputConfig.Builder().setEncoding(C.ENCODING_PCM_16BIT).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setBufferSize(96_000).build(),
        ).also {
            it.addListener(object : AudioOutput.Listener {
                override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) = Unit
                override fun onOffloadDataRequest() = Unit
                override fun onOffloadPresentationEnded() = Unit
                override fun onUnderrun() = Unit
                override fun onReleased() { released++ }
            })
        }

        fun positionFrames() = Util.durationUsToSampleCount(output.positionUs, RATE).toInt()

        fun write(sound: ByteArray, isFirst: Boolean) {
            val buffer = ByteBuffer.allocateDirect(sound.size).order(ByteOrder.nativeOrder())
            buffer.put(sound).flip()
            val given = if (isFirst) PcmAudioUtil.rampUpVolume(buffer, C.ENCODING_PCM_16BIT, FRAME, 0, RATE / 50) else buffer
            output.write(given, 1, 0L)
        }
    }

    /** One tone that goes on over both songs. */
    private val tone = ByteBuffer.allocate(2 * RATE * FRAME).order(ByteOrder.LITTLE_ENDIAN).apply {
        for (frame in 0 until 2 * RATE) {
            val sample = (12_000 * sin(2 * PI * 220 * frame / RATE)).toInt().toShort()
            putShort(sample)
            putShort((-sample).toShort())
        }
    }.array()
    private val first = tone.copyOfRange(0, RATE * FRAME)
    private val second = tone.copyOfRange(RATE * FRAME, RATE * FRAME + RATE / 2 * FRAME)

    private val a = Song(Output())
    private val b = Song(Output(room = 9_600 * FRAME))

    private fun playToTheLastWrite(wanted: Boolean = true) {
        a.output.setVolume(1f)
        a.output.play()
        a.write(first, isFirst = false)
        b.output.setVolume(0f)
        b.write(second, isFirst = true)
        a.outputs.join(b.outputs) { wanted }
        a.output.stop()
    }

    private fun hearAll() {
        a.own.hear(RATE)
        assertEquals(RATE, a.positionFrames())
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun theNextSongBeginsWithTheNextSample() {
        playToTheLastWrite()
        val heard = a.own.sound.toByteArray()
        assertEquals(first.size + second.size, heard.size)
        val shorts = ByteBuffer.wrap(heard).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val wanted = ByteBuffer.wrap(tone).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        // The restored fade is a little less exact; a hole would be off by up to 12,000.
        val worst = (0 until heard.size / 2).maxOf { abs(shorts[it] - wanted[it]) }
        assertTrue("off by $worst", worst < 250)
        assertArrayEquals(second.copyOfRange(4_000, second.size), heard.copyOfRange(first.size + 4_000, heard.size))
        assertFalse("stop" in a.own.calls)

        assertFalse(b.outputs.isHeard())
        hearAll()
        assertTrue(b.outputs.isHeard())
        a.own.hear(RATE / 10)
        assertEquals("the song before stays at its end", RATE, a.positionFrames())

        b.output.setVolume(0.5f)
        b.output.play()
        assertEquals(0.5f, a.own.level)
        assertEquals(RATE / 10, b.positionFrames())
        assertTrue("release" in b.own.calls)

        // The player of the song before is silenced, paused and released, and the output goes on.
        a.output.setVolume(0f)
        a.output.pause()
        a.output.release()
        pass(100)
        assertEquals(0.5f, a.own.level)
        assertEquals(listOf("play"), a.own.calls)
        assertEquals(1, a.released)
        assertEquals(0, b.released)

        b.write(tone.copyOfRange(0, 4_000), isFirst = false)
        assertEquals(first.size + second.size + 4_000, a.own.sound.size())
        b.output.stop()
        b.output.release()
        pass(100)
        assertEquals(listOf("play", "stop", "release"), a.own.calls)
        assertEquals(1, b.released)
    }

    @Test
    fun aSongThatIsNoLongerNextStaysOut() {
        playToTheLastWrite(wanted = false)
        assertEquals(first.size, a.own.sound.size())
        assertTrue("stop" in a.own.calls)
        b.output.play()
        assertEquals(listOf("play"), b.own.calls)
        assertEquals(second.size, b.own.sound.size() + 14_400 * FRAME)
    }

    @Test
    fun aSkipBeforeTheEndPlaysTheNextSongFromItsStart() {
        playToTheLastWrite()
        a.own.hear(RATE - 4_800)
        assertEquals(RATE - 4_800, a.positionFrames())
        b.output.play()
        assertEquals(listOf("play"), b.own.calls)
        assertEquals(0, b.positionFrames())
        b.own.hear(9_600)
        b.positionFrames()
        b.write(ByteArray(0), isFirst = false)
        assertEquals(19_200 * FRAME, b.own.sound.size())
        // What was written behind the song before is not heard.
        a.own.hear(9_600)
        assertEquals(RATE, a.positionFrames())
        assertEquals("pause", a.own.calls.last())
    }

    @Test
    fun aJumpBackInTheSongBeforeLeavesTheNextOneWaiting() {
        playToTheLastWrite()
        a.output.release()
        assertEquals("release", a.own.calls.last())
        assertFalse(b.outputs.isHeard())
        b.output.play()
        assertEquals(listOf("play"), b.own.calls)
    }

    @Test
    fun theOutputRestsWhenTheNextSongIsNotStarted() {
        playToTheLastWrite()
        hearAll()
        pass(900)
        assertEquals(listOf("play"), a.own.calls)
        pass(300)
        assertEquals("pause", a.own.calls.last())
        b.output.play()
        assertEquals("play", a.own.calls.last())
    }

    @Test
    fun aNextSongThatIsGivenUpIsSilent() {
        playToTheLastWrite()
        hearAll()
        b.output.release()
        pass(100)
        assertEquals("release", a.own.calls.last())
        assertEquals(1, b.released)
        a.output.release()
        pass(100)
        assertEquals(1, a.released)
        assertEquals(1, a.own.calls.count { it == "release" })
    }

    @Test
    fun aSongOfAnotherKindHasItsOwnOutput() {
        val other = Song(Output(), rate = 44_100)
        a.output.play()
        a.write(first, isFirst = false)
        other.write(second, isFirst = true)
        a.outputs.join(other.outputs) { true }
        a.output.stop()
        assertEquals(first.size, a.own.sound.size())
        assertTrue("stop" in a.own.calls)
    }
}
