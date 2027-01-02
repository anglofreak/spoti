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
package com.music.spotui.audio.dac

import android.os.Looper
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The volume limit of a device: without one Android gets exactly what it got before, and with one the same samples. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutputLimitTest {
    /** Everything Android's output is told, in order, with every byte and every bit of the volumes. */
    private val calls = ArrayList<String>()
    private val android = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
        val told = args.orEmpty().joinToString { value: Any? ->
            when (value) {
                null -> "none"
                is ByteBuffer -> ByteArray(value.remaining()).also { value.duplicate().get(it) }.contentHashCode().toString() + "/" + value.remaining()
                is Float -> "%08x".format(value.toRawBits())
                is AudioSink.Listener -> "listener"
                else -> value.toString()
            }
        }
        calls += method.name + "(" + told + ")"
        when (method.name) {
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "handleBuffer" -> {
                (args!![0] as ByteBuffer).run { position(limit()) }
                true
            }
            "supportsFormat" -> true
            "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            "isEnded", "hasPendingData", "getSkipSilenceEnabled" -> false
            "getCurrentPositionUs", "getAudioTrackBufferSizeUs" -> 0L
            else -> null
        }
    } as AudioSink

    /** What a blend, a pause that fades and a lowered player do. */
    private val volumes = listOf(1f, 0.7071068f, 0.1f, 1e-7f, 0f, 0.33333334f, 1f)

    private fun play(sink: OutputSink, between: () -> Unit = {}) {
        val songs = listOf(Song(1, 4_800), Song(2, 4_800, rate = 44_100))
        for (song in songs) {
            sink.configure(song.format, 0, null)
            between()
            sink.play()
            for ((at, volume) in volumes.withIndex()) {
                sink.setVolume(volume)
                between()
                assertTrue(sink.handleBuffer(song.buffer(at * 480, 480), at * 10_000L, 1))
            }
            sink.playToEndOfStream()
        }
        sink.pause()
        sink.flush()
        sink.reset()
    }

    private fun sink(outputs: FakeOutputs = FakeOutputs().apply { isConnected = false }) =
        OutputSink(android, DacSink(outputs, SoundTaps(emptyList()), FakeLater()), outputs)

    private fun callsOf(run: () -> Unit): List<String> {
        calls.clear()
        run()
        return calls.toList()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `without a limit nothing differs in a single bit`() {
        val untouched = callsOf { play(sink()) }
        val none = callsOf { play(sink().apply { limit(1f) }) { idle() } }
        assertEquals(untouched, none)
        // The volumes arrive as they were set, and none is added.
        val given = untouched.filter { it.startsWith("setVolume") }
        assertEquals((volumes + volumes).map { "setVolume(%08x)".format(it.toRawBits()) }, given)
    }

    @Test
    fun `after a limit was taken away nothing differs either`() {
        val untouched = callsOf { play(sink()) }
        val sink = sink()
        sink.configure(Song(3, 10).format, 0, null)
        sink.limit(0.25f)
        idle()
        sink.limit(1f)
        idle()
        sink.reset()
        assertEquals(untouched, callsOf { play(sink) { idle() } })
    }

    @Test
    fun `a limit changes the volume and no sample`() {
        val untouched = callsOf { play(sink()) }
        val limited = callsOf { play(sink().apply { limit(0.25f) }) { idle() } }
        fun others(of: List<String>) = of.filterNot { it.startsWith("setVolume") }
        assertEquals(others(untouched), others(limited))
        val given = limited.filter { it.startsWith("setVolume") }.map { Float.fromBits(it.substringAfter('(').dropLast(1).toLong(16).toInt()) }
        assertEquals("turned down before the first sound", 0.25f, given.first(), 0f)
        assertTrue(given.all { it <= 0.25f })
        assertEquals((volumes + volumes).map { it * 0.25f }, given.drop(1))
    }

    @Test
    fun `a DAC gets the songs unchanged`() {
        fun heard(limit: Float): List<Heard> {
            val heard = ArrayList<Heard>()
            val outputs = FakeOutputs(heard)
            val sink = OutputSink(FakeAndroid(heard), DacSink(outputs, SoundTaps(emptyList()), FakeLater()), outputs).apply { limit(limit) }
            val song = Song(1, 1_000)
            sink.configure(song.format, 0, null)
            idle()
            sink.play()
            sink.handleBuffer(song.buffer(0, 1_000), 0, 1)
            outputs.open?.advance(1_000)
            return heard
        }
        val whole = heard(1f)
        assertTrue(whole.isNotEmpty() && whole.all { it.throughDac })
        assertEquals(whole, heard(0.1f))
    }
}
