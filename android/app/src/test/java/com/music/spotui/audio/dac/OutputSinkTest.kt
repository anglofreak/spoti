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

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The choice between a DAC and Android's output: every sample is heard once, in order, whatever happens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutputSinkTest {
    private val heard = ArrayList<Heard>()
    private val outputs = FakeOutputs(heard)
    private val android = FakeAndroid(heard)
    private val later = FakeLater()
    private var now = 0L
    private var effect = false
    private val dac = DacSink(outputs, SoundTaps(emptyList()), later, clock = { now })
    private val sink = OutputSink(android, dac, outputs, needsEffects = { effect })
    private val player = FakePlayer(sink, later)

    /** Lets everything play that is left. */
    private fun finish(turns: Int = 3_000) {
        repeat(turns) {
            if (player.work()) return
            advance(240)
        }
        fail("the player is stuck: ${heard.size} frames heard")
    }

    private fun advance(frames: Int) {
        outputs.open?.advance(frames)
        android.advance(frames)
        now += frames / 48L
    }

    private fun turns(count: Int, frames: Int = 240) = repeat(count) {
        player.work()
        advance(frames)
    }

    private fun assertHeard(vararg songs: Song) {
        val expected = songs.flatMap { it.samples() }
        val actual = withoutPadding(heard, songs.toList())
        val wrong = expected.indices.firstOrNull { it >= actual.size || actual[it] != expected[it] }
        assertEquals("first difference at", null, wrong)
        assertEquals(expected.size, actual.size)
    }

    @Test
    fun `without a DAC every song plays through Android`() {
        outputs.isConnected = false
        val song = Song(1, 20_000)
        player.add(song)
        player.play()
        finish()
        assertHeard(song)
        assertTrue(heard.none { it.throughDac })
        assertTrue(outputs.opened.isEmpty())
    }

    @Test
    fun `a song goes to the DAC unchanged in every sample format`() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)) {
            outputs.bits = if (encoding == C.ENCODING_PCM_16BIT) 16 else 32
            heard.clear()
            val song = Song(2, 20_000, encoding = encoding)
            player.add(song)
            player.play()
            finish()
            assertHeard(song)
            assertTrue(heard.all { it.throughDac && it.rate == 48_000 })
            outputs.change(true)
        }
        assertTrue(outputs.conversions.none { it })
    }

    /** Media3 starts a player only when its output has something to play, and the DAC is opened at the start. */
    @Test
    fun `a song that waits for the start is ready`() {
        player.add(Song(3, 5_000))
        player.work()
        assertTrue(outputs.opened.isEmpty())
        assertTrue(sink.hasPendingData())
        assertFalse(sink.isEnded())
        player.play()
        finish()
        assertEquals(5_000, heard.size)
    }

    @Test
    fun `songs in one format follow each other on the same output without the encoder's edges`() {
        val first = Song(4, 9_000, delay = 576, padding = 700)
        val second = Song(5, 9_000, delay = 1_105, padding = 300)
        player.add(first, second)
        player.play()
        finish()
        assertHeard(first, second)
        assertEquals(1, outputs.opened.size)
    }

    @Test
    fun `another rate opens another output after the song before was heard`() {
        val first = Song(6, 9_000)
        val second = Song(7, 9_000, rate = 44_100)
        player.add(first, second)
        player.play()
        finish()
        assertHeard(first, second)
        assertEquals(listOf(48_000, 44_100), outputs.opened.map { it.sampleRate })
        assertEquals(9_000, heard.count { it.rate == 44_100 })
    }

    @Test
    fun `a song the DAC does not take plays through Android, and the next one on the DAC again`() {
        val songs = arrayOf(Song(8, 9_000), Song(9, 9_000, rate = 88_200, delay = 200, padding = 100), Song(10, 9_000))
        outputs.handbackTakes = 5
        player.add(*songs)
        player.play()
        finish()
        assertHeard(*songs)
        assertEquals(listOf(true, false, true), listOf(100, 12_000, heard.size - 1).map { heard[it].throughDac })
        assertEquals(listOf(88_200), outputs.passed.distinct())
    }

    @Test
    fun `an unplugged DAC leaves the rest of the song to Android from the next sample on`() {
        val song = Song(11, 40_000, delay = 500, padding = 400)
        player.add(song)
        player.play()
        turns(20)
        val before = heard.size
        outputs.open!!.failsAfter = 0
        finish()
        assertHeard(song)
        assertTrue(heard.take(before).all { it.throughDac })
        assertTrue(heard.drop(before).none { it.throughDac })
    }

    @Test
    fun `a DAC that fails within a buffer loses nothing of it`() {
        for (after in listOf(1, 100, 479, 480, 481, 1_900)) {
            heard.clear()
            outputs.change(true)
            val song = Song(12, 30_000)
            player.add(song)
            player.play()
            turns(8)
            outputs.open!!.failsAfter = after
            finish()
            assertHeard(song)
            assertTrue(heard.any { it.throughDac } && heard.any { !it.throughDac })
        }
    }

    @Test
    fun `a DAC plugged in during a song takes it over after what Android has`() {
        outputs.isConnected = false
        val song = Song(13, 40_000, delay = 300, padding = 200)
        player.add(song)
        player.play()
        turns(20)
        outputs.change(connected = true)
        finish()
        assertHeard(song)
        assertTrue(heard.last().throughDac)
        assertFalse(heard.first().throughDac)
    }

    @Test
    fun `an effect that is switched on moves the song to Android and back`() {
        val song = Song(14, 60_000)
        player.add(song)
        player.play()
        turns(20)
        effect = true
        turns(60)
        assertFalse(heard.last().throughDac)
        effect = false
        finish()
        assertHeard(song)
        assertTrue(heard.last().throughDac)
    }

    @Test
    fun `another speed is played through Android`() {
        android.setPlaybackParameters(PlaybackParameters(1.5f))
        player.add(Song(15, 5_000))
        player.play()
        finish()
        assertTrue(heard.none { it.throughDac })
    }

    @Test
    fun `a jump is heard at once and does not open the DAC again`() {
        val song = Song(16, 60_000, delay = 576, padding = 100)
        player.add(song)
        player.play()
        turns(20)
        val before = heard.size
        player.seek(30_000)
        assertFalse("nothing is ready right after the jump", sink.hasPendingData())
        player.play()
        finish()
        assertEquals(song.samples().take(before), heard.take(before).map { it.sample })
        assertEquals(song.samples(30_000), heard.drop(before).map { it.sample })
        assertEquals(1, outputs.opened.size)
    }

    @Test
    fun `a DAC that is refused after a jump costs nothing of the song`() {
        val song = Song(16, 60_000, delay = 576)
        player.add(song)
        player.play()
        turns(20)
        outputs.open!!.release()
        outputs.refuses = true
        val before = heard.size
        player.pause()
        now += DacSink.IDLE_MS
        later.run(DacSink.IDLE_MS)
        player.seek(30_000)
        player.play()
        finish()
        assertEquals(song.samples(30_000), heard.drop(before).map { it.sample })
        assertFalse(heard.last().throughDac)
    }

    @Test
    fun `the position is where the listener is`() {
        val song = Song(17, 60_000)
        player.add(song)
        player.play()
        repeat(200) {
            player.work()
            advance(240)
            if (heard.isNotEmpty()) assertEquals(heard.size / 48.0, sink.getCurrentPositionUs(false) / 1_000.0, 0.03)
            if (it == 60) outputs.open!!.failsAfter = 0
        }
        assertFalse(heard.last().throughDac)
    }

    @Test
    fun `a long pause gives the DAC back and playback goes on at the same sample`() {
        val song = Song(18, 60_000)
        player.add(song)
        player.play()
        turns(20)
        player.pause()
        turns(5)
        now += DacSink.IDLE_MS
        later.run(DacSink.IDLE_MS)
        assertEquals(null, outputs.open?.takeIf { it.playing })
        assertTrue("it is still ready to go on", sink.hasPendingData())
        val used = outputs.opened.size
        outputs.open?.release()
        player.play()
        finish()
        assertHeard(song)
        assertEquals(used + 1, outputs.opened.size)
    }

    @Test
    fun `the player that starts last gets the DAC, and the one before goes on when it is asked to`() {
        val otherDac = DacSink(outputs, SoundTaps(emptyList()), later, clock = { now })
        val otherAndroid = FakeAndroid(heard)
        val other = FakePlayer(OutputSink(otherAndroid, otherDac, outputs), later)
        val first = Song(19, 20_000)
        val second = Song(20, 20_000)
        player.add(first)
        other.add(second)
        player.play()
        other.work()
        turns(20)
        assertEquals("a prepared player does not touch the DAC", 1, outputs.opened.size)
        val before = heard.size
        player.pause()
        other.play()
        repeat(30) {
            player.work()
            other.work()
            advance(240)
        }
        assertEquals(second.samples().take(200), heard.drop(before).take(200).map { it.sample })
        other.pause()
        val between = heard.size
        player.play()
        repeat(200) {
            other.work()
            player.work()
            advance(240)
        }
        assertEquals(first.samples().drop(before), heard.drop(between).map { it.sample })
    }

    @Test
    fun `a muted player leaves the DAC to the one that is heard`() {
        player.add(Song(21, 20_000))
        sink.setVolume(0f)
        player.play()
        turns(20)
        assertTrue(outputs.opened.isEmpty())
        assertTrue(heard.isEmpty())
        sink.setVolume(1f)
        turns(20)
        assertEquals(1, outputs.opened.size)
        assertTrue(heard.isNotEmpty())
    }

    @Test
    fun `a jump while the end of the song before waits for Android is heard in the song's own format`() {
        val next = Song(24, 9_000, rate = 88_200)
        player.add(Song(23, 9_000), next)
        player.play()
        while (player.currentSong !== next) turns(1)
        player.pause()
        now += DacSink.IDLE_MS
        later.run(DacSink.IDLE_MS)
        outputs.refuses = true
        outputs.handbackTakes = 100
        player.play()
        turns(3)
        val before = heard.size
        player.seek(0)
        finish()
        assertEquals(next.samples(), heard.drop(before).map { it.sample })
        assertTrue(heard.drop(before).all { it.rate == 88_200 })
    }

    /** Everything at once, in an order that chance decides. */
    @Test
    fun `nothing is lost or heard twice whatever happens`() {
        repeat(400) { seed -> playByChance(seed, jumps = false) }
    }

    @Test
    fun `after a jump the music goes on from there whatever happens`() {
        repeat(400) { seed -> playByChance(seed, jumps = true) }
    }

    /** What is heard between two jumps: [songs], the first of them from the frame [from] on. */
    private class Part(val songs: List<Song>, val from: Int, val start: Int)

    private fun playByChance(seed: Int, jumps: Boolean) {
        val random = Random(seed)
        val heard = ArrayList<Heard>()
        val outputs = FakeOutputs(heard).apply {
            isConnected = random.nextBoolean()
            bits = listOf(16, 24, 32).random(random)
            driver = listOf(DacDriver.USB_DIRECT, DacDriver.ANDROID_MIXER).random(random)
        }
        val android = FakeAndroid(heard, bufferFrames = random.nextInt(500, 5_000))
        val later = FakeLater()
        var effect = false
        var clock = 0L
        val sink = OutputSink(android, DacSink(outputs, SoundTaps(emptyList()), later, clock = { clock }), outputs, needsEffects = { effect })
        val player = FakePlayer(sink, later, bufferFrames = random.nextInt(50, 3_000))
        val songs = List(random.nextInt(1, 5)) {
            Song(
                it + seed,
                random.nextInt(2_000, 25_000),
                rate = listOf(44_100, 48_000, 88_200).random(random),
                encoding = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT).random(random),
                delay = listOf(0, 0, 576).random(random),
                padding = listOf(0, 0, 900).random(random),
            )
        }
        val parts = arrayListOf(Part(songs, 0, 0))
        player.add(*songs.toTypedArray())
        player.play()
        var turn = 0
        var log = ""
        while (!player.work()) {
            check(turn++ < 20_000) { "seed $seed is stuck after ${heard.size} frames: $log" }
            val frames = random.nextInt(0, 1_500)
            outputs.open?.advance(frames)
            android.advance(frames)
            clock += 10
            if (!player.isPlaying) {
                if (random.nextInt(4) == 0) player.play()
                continue
            }
            val event = random.nextInt(60)
            when (event) {
                0 -> outputs.open?.failsAfter = random.nextInt(0, 3_000)
                1 -> outputs.change(connected = true)
                2 -> outputs.change(connected = false)
                3 -> effect = !effect
                4 -> {
                    player.pause()
                    if (random.nextBoolean()) {
                        clock += DacSink.IDLE_MS
                        later.run(DacSink.IDLE_MS)
                    }
                }
                5 -> outputs.handbackTakes = random.nextInt(0, 5)
                6 -> outputs.refuses = !outputs.refuses
                7 -> {
                    if (!jumps || !player.isSongBegun) continue
                    val target = random.nextInt(player.currentSong.delay, player.currentSong.frames - player.currentSong.padding)
                    parts += Part(songs.drop(player.seek(target)), target, heard.size)
                }
                else -> continue
            }
            log += " $event:$turn@${heard.size}"
        }
        parts.forEachIndexed { index, part ->
            val isLast = index == parts.size - 1
            val expected = part.songs.flatMapIndexed { at, song -> song.samples(if (at == 0) part.from else 0) }
            val actual = withoutPadding(heard.subList(part.start, if (isLast) heard.size else parts[index + 1].start), part.songs, part.from)
            val wrong = expected.indices.firstOrNull { if (it < actual.size) actual[it] != expected[it] else isLast }
            assertEquals("seed $seed part $index from ${part.from}: ${songs.map { "${it.frames}@${it.rate}/${it.encoding}+${it.delay}-${it.padding}" }}$log; heard ${wrong?.let { at -> actual.drop(at).take(3).map { v -> expected.indexOf(v) } + heard.drop(part.start + at).take(1) }} of ${actual.size}, wanted ${expected.size}", null, wrong)
            if (isLast) assertEquals("seed $seed", expected.size, actual.size)
        }
    }

    @Test
    fun `an empty buffer does no harm`() {
        player.add(Song(22, 3_000))
        player.play()
        sink.configure(Song(22, 3_000).format, 0, null)
        assertTrue(sink.handleBuffer(ByteBuffer.allocateDirect(0), 0, 1))
    }
}
