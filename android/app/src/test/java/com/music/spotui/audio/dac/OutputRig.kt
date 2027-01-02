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

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One frame that came out of an output: the left sample at the upper end of 32 bits, its rate and where. */
internal data class Heard(val sample: Int, val rate: Int, val throughDac: Boolean)

/**
 * [heard] without what Android played of the padding of [songs], which are heard one after the other. It
 * is the start of the padding, as Media3 cuts it only when another song follows in the same output.
 * The first song is heard from the frame [from] on.
 */
internal fun withoutPadding(heard: List<Heard>, songs: List<Song>, from: Int = 0): List<Int> {
    val samples = heard.map { it.sample }.toMutableList()
    var at = 0
    for (song in songs) {
        at += song.samples(if (song === songs.first()) from else 0).size
        val follows = if (song === songs.last()) null else songs[songs.indexOf(song) + 1].samples().first()
        for (sample in song.paddingSamples()) {
            if (at >= samples.size || samples[at] != sample || samples[at] == follows) break
            samples.removeAt(at)
        }
    }
    check(heard.size == samples.size || heard.any { !it.throughDac }) { "the DAC played padding" }
    return samples
}

/** A song whose frames can be told apart: [number] and the place in the song make the sample. */
internal class Song(
    val number: Int,
    val frames: Int,
    val rate: Int = 48_000,
    val encoding: Int = C.ENCODING_PCM_16BIT,
    val delay: Int = 0,
    val padding: Int = 0,
) {
    val format: Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
        .setSampleRate(rate).setChannelCount(2).setEncoderDelay(delay).setEncoderPadding(padding).build()

    /** The left sample of [frame], as 16 bits; the right one is its opposite. */
    private fun value(frame: Int): Int = ((number * 7_919 + frame * 3) % 60_000) - 30_000

    /** What is to be heard of the song from [frame] on. */
    fun samples(frame: Int = 0): List<Int> = (maxOf(frame, delay) until frames - padding).map { value(it) shl 16 }

    /** The silence an encoder added at the end; Android plays it when no song follows there. */
    fun paddingSamples(): List<Int> = (frames - padding until frames).map { value(it) shl 16 }

    fun buffer(from: Int, count: Int): ByteBuffer {
        val size = DacPcm.bytesPerSample(encoding) * 2 * count
        val buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        for (frame in from until from + count) {
            for (sample in intArrayOf(value(frame), -value(frame))) {
                if (encoding == C.ENCODING_PCM_FLOAT) buffer.putFloat(sample / 32_768f) else DacPcm.putSample(buffer, sample shl 16, size * 4 / count)
            }
        }
        buffer.flip()
        return buffer
    }
}

/** A DAC with room for [bufferFrames] that plays when [advance] is called. */
internal class FakeDac(
    override val sampleRate: Int,
    override val channelCount: Int,
    override val containerBits: Int,
    override val validBits: Int = containerBits,
    override val driver: DacDriver = DacDriver.USB_DIRECT,
    override val bufferFrames: Long = 2_000,
    private val heard: MutableList<Heard>,
) : DacTransport {
    override val deviceName = "Fake DAC"
    private val queue = ArrayDeque<Int>()
    private var played = 0L
    var playing = false
        private set
    var stops = 0
    var isReleased = false

    /** Once this many more frames were taken, the DAC is gone. */
    var failsAfter = -1

    private fun check() {
        check(!isReleased) { "used after its release" }
        if (failsAfter == 0) throw DacException("gone")
    }

    override fun write(buffer: ByteBuffer) {
        check()
        val frameBytes = channelCount * containerBits / 8
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        while (buffer.remaining() >= frameBytes && queue.size < bufferFrames) {
            if (failsAfter == 0) throw DacException("gone")
            val left = read(buffer)
            val right = read(buffer)
            // The scaled sound of a volume below full is dithered.
            check(left == -right || (left + right) shr 16 in -2..2) { "the channels are mixed up: $left and $right" }
            queue += left
            if (failsAfter > 0) failsAfter--
        }
    }

    private fun read(buffer: ByteBuffer): Int = when (containerBits) {
        16 -> buffer.short.toInt() shl 16
        24 -> ((buffer.get().toInt() and 255) or ((buffer.get().toInt() and 255) shl 8) or (buffer.get().toInt() shl 16)) shl 8
        else -> buffer.int
    }

    override fun play() {
        check()
        playing = true
    }

    override fun pause() {
        check()
        playing = false
    }

    override fun flush() {
        check()
        queue.clear()
        played = 0
        playing = false
    }

    override fun stop() {
        check()
        stops++
    }

    override fun playedFrames() = played

    override fun release() {
        isReleased = true
    }

    fun advance(frames: Int) {
        if (!playing || isReleased || failsAfter == 0) return
        repeat(minOf(frames, queue.size)) {
            heard += Heard(queue.removeFirst(), sampleRate, throughDac = true)
            played++
        }
    }
}

/** What [DacOutput] is to the players, with a DAC that the test sets up. */
internal class FakeOutputs(private val heard: MutableList<Heard> = ArrayList()) : DacOutputs {
    var isConnected = true
    var rates = setOf(44_100, 48_000, 96_000)
    var bits = 24
    var driver = DacDriver.USB_DIRECT
    var refuses = false
    val opened = ArrayList<FakeDac>()
    val open: FakeDac? get() = opened.lastOrNull()?.takeIf { !it.isReleased }
    val conversions = ArrayList<Boolean>()
    val passed = ArrayList<Int>()
    var failures = 0

    /** Android has the DAC again only after this many questions. */
    var handbackTakes = 0
    var changeCount = 0

    private var owner: DacOwner? = null
    private var demands = 0L
    private var failedFormats = HashSet<Int>()

    override fun accepts(rate: Int, channels: Int, bits: Int) = isConnected && rate in rates && rate !in failedFormats

    override fun acquire(owner: DacOwner, rate: Int, channels: Int, bits: Int): DacTransport? {
        this.owner?.let { current ->
            if (current === owner) return open
            if (owner.demand > current.demand) current.yieldDac()
            return null
        }
        if (refuses || !isConnected) {
            failures++
            failedFormats += rate
            throw DacException("refused")
        }
        val now = open?.takeIf { it.sampleRate == rate } ?: run {
            open?.release()
            FakeDac(rate, channels, this.bits, driver = driver, heard = heard).also(opened::add)
        }
        this.owner = owner
        return now
    }

    override fun isCurrent(owner: DacOwner, rate: Int, channels: Int, bits: Int) = isConnected && open?.sampleRate == rate

    override fun release(owner: DacOwner, failed: Boolean) {
        if (this.owner !== owner) return
        this.owner = null
        if (failed) {
            failures++
            open?.let { failedFormats += it.sampleRate }
            open?.release()
        } else {
            open?.flush()
        }
    }

    override fun playing(owner: DacOwner, sourceRate: Int, converted: Boolean) {
        conversions += converted
    }

    override fun passedOver(rate: Int) {
        passed += rate
    }

    override fun changes() = changeCount

    override fun nextDemand() = ++demands

    override fun ordinaryOutputWaits(demand: Long): Boolean {
        owner?.let { current ->
            if (demand <= current.demand) return false
            current.yieldDac()
            return true
        }
        if (open != null) {
            open?.release()
            return true
        }
        return handbackTakes-- > 0
    }

    /** The DAC, a setting or something else changed. */
    fun change(connected: Boolean) {
        isConnected = connected
        failedFormats.clear()
        changeCount++
    }
}

/** Android's output as Media3 drives it: it cuts the edges of a song, and plays one format after the other. */
internal class FakeAndroid(private val heard: MutableList<Heard>, private val bufferFrames: Int = 3_000) : AudioSink {
    private class Setup(val format: Format) {
        val trim = EdgeTrim(DacPcm.bytesPerSample(format.pcmEncoding) * 2, format.encoderDelay, format.encoderPadding)
    }

    private val queue = ArrayDeque<Int>()
    private var next: Setup? = null
    private var now: Setup? = null
    private var ending = false
    private var startUs = C.TIME_UNSET
    private var written = 0L
    private var played = 0L
    var isPlaying = false
        private set
    private var parameters = PlaybackParameters.DEFAULT
    var resets = 0

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        next = Setup(inputFormat)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        next?.let {
            if (it.format.sampleRate != now?.format?.sampleRate && queue.isNotEmpty()) return false
            if (it.format.sampleRate != now?.format?.sampleRate) startUs = C.TIME_UNSET
            now?.trim?.drop()
            now = it
            next = null
        }
        val setup = checkNotNull(now) { "a buffer before the format" }
        ending = false
        if (startUs == C.TIME_UNSET) {
            startUs = presentationTimeUs
            written = 0
            played = 0
        }
        if (queue.size >= bufferFrames) return false
        val sound = setup.trim.take(buffer).order(ByteOrder.nativeOrder())
        while (sound.hasRemaining()) {
            queue += (DacPcm.readNormalized(sound, setup.format.pcmEncoding) * 32_768).toInt() shl 16
            DacPcm.readNormalized(sound, setup.format.pcmEncoding)
            written++
        }
        return true
    }

    fun advance(frames: Int) {
        if (!isPlaying) return
        repeat(minOf(frames, queue.size)) {
            heard += Heard(queue.removeFirst(), now!!.format.sampleRate, throughDac = false)
            played++
        }
    }

    /** Media3 cuts the end of a song only when another one follows in the same output. */
    override fun playToEndOfStream() {
        now?.let { setup ->
            val held = ByteBuffer.wrap(setup.trim.heldBytes()).order(ByteOrder.nativeOrder())
            while (held.hasRemaining()) {
                queue += (DacPcm.readNormalized(held, setup.format.pcmEncoding) * 32_768).toInt() shl 16
                DacPcm.readNormalized(held, setup.format.pcmEncoding)
            }
            setup.trim.drop()
        }
        ending = true
    }

    override fun isEnded() = now == null || (ending && queue.isEmpty())
    override fun hasPendingData() = queue.isNotEmpty()
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        if (startUs == C.TIME_UNSET) AudioSink.CURRENT_POSITION_NOT_SET else startUs + Util.sampleCountToDurationUs(played, now!!.format.sampleRate)

    override fun play() {
        isPlaying = true
    }

    override fun pause() {
        isPlaying = false
    }

    override fun flush() {
        queue.clear()
        startUs = C.TIME_UNSET
        written = 0
        played = 0
        ending = false
        // The start of a song is still cut when the jump comes before its first sound.
        val waiting = next
        if (waiting != null) now = waiting else now?.trim?.flush()
        next = null
    }

    override fun reset() {
        flush()
        now = null
        isPlaying = false
        resets++
    }

    override fun setListener(listener: AudioSink.Listener) = Unit
    override fun supportsFormat(format: Format) = true
    override fun getFormatSupport(format: Format) = AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
    override fun handleDiscontinuity() = Unit
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        parameters = playbackParameters
    }

    override fun getPlaybackParameters() = parameters
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
    override fun getSkipSilenceEnabled() = false
    override fun setAudioAttributes(audioAttributes: AudioAttributes) = Unit
    override fun getAudioAttributes(): AudioAttributes? = null
    override fun setAudioSessionId(audioSessionId: Int) = Unit
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
    override fun getAudioTrackBufferSizeUs() = C.TIME_UNSET
    override fun enableTunnelingV21() = Unit
    override fun disableTunneling() = Unit
    override fun setVolume(volume: Float) = Unit
}

/** The playback thread of a test: what was posted runs when the test says so. */
internal class FakeLater : DacSink.Later {
    private val tasks = ArrayList<Pair<Long, () -> Unit>>()

    override fun post(delayMs: Long, task: () -> Unit): () -> Unit {
        val entry = delayMs to task
        tasks += entry
        return { tasks -= entry }
    }

    /** Runs what is due after [delayMs]. */
    fun run(delayMs: Long = 0) {
        val due = tasks.filter { it.first <= delayMs }
        tasks -= due.toSet()
        due.forEach { it.second() }
    }
}

/**
 * A player that gives its output the buffers of [songs] as Media3's renderer does: a refused buffer is
 * offered again until all of it was taken, and a new format is set just before its first buffer.
 */
internal class FakePlayer(val sink: AudioSink, private val later: FakeLater, private val bufferFrames: Int = 480) {
    private val songs = ArrayList<Song>()
    private var song = 0
    private var frame = 0
    private var songStartUs = 0L
    private var configured = -1
    private var buffer: ByteBuffer? = null
    private var bufferUs = 0L
    private var bufferSize = 0
    var isPlaying = false
        private set

    fun add(vararg more: Song) {
        songs += more
    }

    fun play() {
        isPlaying = true
        sink.play()
    }

    fun pause() {
        isPlaying = false
        sink.pause()
    }

    /** Jumps to [target] in the song that is being written; its number in the list is returned. */
    fun seek(target: Int): Int {
        sink.flush()
        buffer = null
        song = minOf(song, songs.size - 1)
        frame = target
        return song
    }

    /** Whether the output took something of the song that is being written. */
    val isSongBegun: Boolean get() = song < songs.size && (frame > 0 || (buffer?.position() ?: 0) > 0)

    val currentSong: Song get() = songs[minOf(song, songs.size - 1)]

    /** One turn of the playback thread. Returns whether everything was heard. */
    fun work(): Boolean {
        later.run()
        while (song < songs.size) {
            val now = songs[song]
            val waiting = buffer ?: run {
                if (frame >= now.frames) {
                    songStartUs += Util.sampleCountToDurationUs(now.frames.toLong(), now.rate)
                    song++
                    frame = 0
                    return@run null
                }
                if (configured != song) {
                    sink.configure(now.format, 0, null)
                    configured = song
                }
                bufferSize = minOf(bufferFrames, now.frames - frame)
                bufferUs = songStartUs + Util.sampleCountToDurationUs(frame.toLong(), now.rate)
                now.buffer(frame, bufferSize).also { buffer = it }
            } ?: continue
            if (!sink.handleBuffer(waiting, bufferUs, 1)) return false
            check(!waiting.hasRemaining()) { "a buffer was taken but not used" }
            frame += bufferSize
            buffer = null
        }
        sink.playToEndOfStream()
        return sink.isEnded()
    }
}
