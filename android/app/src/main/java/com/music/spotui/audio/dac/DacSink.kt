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
 * Adapted from BitChord's BitPerfectAudioSink (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Writes the decoded sound of one player to a [DacTransport] unchanged.
 *
 * The output is opened when the player is heard, not when a song is prepared, and is given back when
 * another player is heard, at the end of the song and after a pause of [IDLE_MS]. What the output had been
 * given and not yet played is kept in the song's own format, so playback goes on from exactly there, on
 * the same output, on another one or through Android ([takeRest]).
 *
 * Samples are changed only when the volume of the player is not full, and when the listener lets songs be
 * converted for a DAC that cannot take them.
 *
 * All calls come from the playback thread, except [yieldDac]. Those that say so throw [DacException] when
 * the output is gone or refused; what was not played is still there then.
 */
internal class DacSink(
    private val outputs: DacOutputs,
    private val taps: SoundTaps,
    private val later: Later,
    /** The volume of the sleep timer, which fades the music out. */
    private val fade: () -> Double = { 1.0 },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val silence: (rate: Int, channels: Int) -> DacTransport = { rate, channels -> SilentTransport(rate, channels) },
) : DacOwner {
    /** Runs something on the playback thread. */
    interface Later {
        /** Called on the playback thread before anything is posted. */
        fun bind() = Unit

        /** Runs [task] there after [delayMs]; the result takes it back. */
        fun post(delayMs: Long, task: () -> Unit): () -> Unit
    }

    /** What is left of a song when it leaves the DAC. */
    class Rest(
        /** The song's format, with what is still to be cut at its edges. */
        val format: Format,
        val sound: ByteBuffer,
        /** Where [sound] starts, and where what follows it does; not set when nothing of the song came yet. */
        val startUs: Long,
        val endUs: Long,
        /** It is the end of the song before the one that was set up last. */
        val isSongBefore: Boolean,
    )

    private class Stream(val format: Format) {
        val encoding = format.pcmEncoding
        val rate = format.sampleRate
        val channels = format.channelCount
        val bits = DacPcm.sourceBits(encoding) ?: 0
        val frameBytes = DacPcm.bytesPerSample(encoding) * channels

        fun sameAs(other: Stream?) = other != null && encoding == other.encoding && rate == other.rate && channels == other.channels

        fun timeOf(frames: Long): Long = Util.sampleCountToDurationUs(frames, rate)
    }

    var listener: AudioSink.Listener? = null

    @Volatile
    override var demand = 0L
        private set

    /** The song that comes next, and the one that plays. */
    private var configured: Stream? = null
    private var stream: Stream? = null
    private var trim = EdgeTrim(1, 0, 0)

    private var output: DacTransport? = null
    private var started = false

    /** Set while the output plays at another rate than the song. */
    private var resampler: DacFormatConverter? = null

    /** Made for the first sound that has to be scaled or rounded. */
    private var scaler: DacFormatConverter? = null

    /** The song has samples that do not fit into the DAC's. */
    private var rounds = false

    /** Sound in the format of the output that it had no room for yet. */
    private var wire: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var wireFrameBytes = 1

    /** The latest sound that was converted, in the song's format. */
    private var history = RecentBytes(0)

    /** Sound in the song's format that comes before anything new. */
    private var waiting: ByteBuffer? = null

    // Frames of the song since the last jump: taken in, converted, and converted before [output] was opened.
    private var received = 0L
    private var handed = 0L
    private var base = 0L

    private var startUs = C.TIME_UNSET
    private var jumped = false
    private var input: ByteBuffer? = null

    private var playing = false
    private var ended = false
    private var finished = false
    private var advancing = false
    private var volume = 1f
    private var failure: DacException? = null
    private var pausedAt = 0L
    private var cancelIdle: (() -> Unit)? = null

    @Volatile
    private var yieldAsked = false

    /** Whether a song in [format] would go to the DAC now. */
    fun accepts(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW && format.channelCount in 1..2 && format.sampleRate > 0 &&
            DacPcm.sourceBits(format.pcmEncoding).let { it != null && outputs.accepts(format.sampleRate, format.channelCount, it) }

    /** The next sound is in [format]. */
    fun configure(format: Format) {
        received -= trim.drop()
        val next = Stream(format)
        configured = next
        if (!ended && next.sameAs(stream)) play(next)
    }

    /** Takes the sound of [buffer] that starts at [timeUs]; false when not all of it fitted yet. Throws. */
    fun handleBuffer(buffer: ByteBuffer, timeUs: Long): Boolean {
        attend()
        val next = configured ?: return true
        if (stream != null && (ended || !next.sameAs(stream))) {
            if (!playOut()) return false
            giveBack()
            stream = null
        }
        if (stream == null) {
            forget()
            ended = false
            taps.configure(next.rate, next.channels, next.encoding)
            play(next)
        }
        if (output == null && !openOutput(next)) return false
        if (buffer !== input) {
            input = buffer
            follow(next, timeUs)
        }
        if (!feedWaiting()) return false
        if (trim.idle) {
            if (!feed(buffer, fresh = true)) return false
        } else if (buffer.hasRemaining()) {
            val before = trim.heldFrames
            val sound = trim.take(buffer)
            received += sound.remaining() / next.frameBytes + trim.heldFrames - before
            taps.feed(sound, 0, sound.remaining())
            waiting = sound
            if (!feedWaiting()) return false
        }
        input = null
        return true
    }

    private fun play(next: Stream) {
        stream = next
        trim = EdgeTrim(next.frameBytes, next.format.encoderDelay, next.format.encoderPadding)
        rounds = false
    }

    fun play() {
        later.bind()
        playing = true
        demand = outputs.nextDemand()
        cancelIdle?.invoke()
        cancelIdle = null
        startOutput()
    }

    fun pause() {
        playing = false
        started = false
        pausedAt = clock()
        runCatching { output?.pause() }
        cancelIdle?.invoke()
        cancelIdle = if (output?.driver?.holdsDevice == true) later.post(IDLE_MS, ::attend) else null
    }

    fun setVolume(value: Float) {
        val wasMuted = volume <= 0f
        volume = value
        if (wasMuted == (value <= 0f)) return
        if (wasMuted) demand = outputs.nextDemand()
        // The other output opens with the next sound.
        suspend()
    }

    fun handleDiscontinuity() {
        jumped = true
    }

    /** No more sound follows. Throws. */
    fun end() {
        received -= trim.drop()
        ended = true
        attend()
        handOver()
    }

    /** Whether everything was heard. Called again and again after [end]. Throws. */
    fun isEnded(): Boolean {
        if (stream == null) return true
        if (!ended) return false
        attend()
        if (!playOut()) return false
        // The next song may play in another player.
        giveBack()
        return true
    }

    fun hasPendingData(): Boolean =
        stream != null && (waiting != null || wire.hasRemaining() || (output != null && playedFrames() < handed))

    /** What is heard now, in microseconds, or [AudioSink.CURRENT_POSITION_NOT_SET] while there is no output. */
    fun positionUs(): Long {
        val now = stream
        if (output == null || now == null || startUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val played = playedFrames()
        if (!advancing && playing && played > 0) {
            advancing = true
            listener?.onPositionAdvancing(System.currentTimeMillis() - Util.usToMs(now.timeOf(played)))
        }
        return startUs + now.timeOf(played)
    }

    fun bufferUs(): Long = output?.let { Util.sampleCountToDurationUs(it.bufferFrames, it.sampleRate) } ?: C.TIME_UNSET

    /** Drops everything that was not heard, for a jump. */
    fun flush() {
        try {
            output?.flush()
        } catch (error: DacException) {
            suspend(failed = true)
        }
        started = false
        ended = false
        trim.flush()
        forget()
        taps.flush()
    }

    /** Drops everything and gives the output back. */
    fun close() {
        flush()
        giveBack()
        stream = null
        configured = null
        failure = null
        taps.reset()
    }

    /** Another output may be chosen now; the present one stays only when it is still the right one. */
    fun reconsider() {
        val now = stream ?: return
        if (output != null && output?.driver != DacDriver.SILENT && !outputs.isCurrent(this, now.rate, now.channels, now.bits)) suspend()
    }

    /** Gives the output back and hands out what was not heard, for playback through Android. Null when no song is set up. */
    fun takeRest(failed: Boolean): Rest? {
        suspend(failed)
        val now = stream ?: return null
        val held = trim.heldBytes()
        val sound = ByteBuffer.allocateDirect((waiting?.remaining() ?: 0) + held.size).order(ByteOrder.nativeOrder())
        waiting?.let(sound::put)
        sound.put(held)
        sound.flip()
        val rest = Rest(
            now.format.buildUpon().setEncoderDelay(trim.startFrames).setEncoderPadding(trim.endFrames).build(),
            sound,
            if (startUs == C.TIME_UNSET) startUs else startUs + now.timeOf(handed),
            if (startUs == C.TIME_UNSET) startUs else startUs + now.timeOf(received),
            isSongBefore = configured !== now,
        )
        if (sound.hasRemaining()) taps.repeats()
        ended = false
        forget()
        stream = null
        configured = null
        return rest
    }

    override fun yieldDac() {
        if (yieldAsked) return
        yieldAsked = true
        later.post(0L, ::attend)
    }

    /** Does what became due: gives the output back that another player wants, or that a long pause does not need. Throws nothing. */
    private fun attend() {
        val open = output
        if (yieldAsked && open != null && open.driver != DacDriver.SILENT) {
            // The end of a song is still played; the next player starts with it.
            if (ended && playing) return
            suspend()
        }
        yieldAsked = false
        if (open?.driver?.holdsDevice == true && !playing && clock() - pausedAt >= IDLE_MS) suspend()
    }

    /** Opens the output, or returns false while that has to wait. Throws. */
    private fun openOutput(now: Stream): Boolean {
        if (!playing) return false
        val open = if (volume <= 0f) silence(now.rate, now.channels) else outputs.acquire(this, now.rate, now.channels, now.bits) ?: return false
        output = open
        started = false
        finished = false
        base = handed
        wireFrameBytes = open.channelCount * open.containerBits / 8
        val size = CHUNK_FRAMES * wireFrameBytes
        if (wire.capacity() < size) wire = ByteBuffer.allocateDirect(size)
        wire.clear().limit(0)
        // Twice what the output holds, in the song's own rate, and what is on its way there.
        val kept = (open.bufferFrames * now.rate / open.sampleRate + CHUNK_FRAMES) * 2 * now.frameBytes
        history = history.takeIf { it.capacity.toLong() == kept }?.apply { clear() } ?: RecentBytes(kept.toInt())
        scaler = null
        resampler = if (open.sampleRate == now.rate) null else converter(now, open).apply { startAt(level()) }
        outputs.playing(this, now.rate, converted = resampler != null || open.validBits < now.bits && rounds)
        return true
    }

    private fun converter(now: Stream, open: DacTransport) =
        DacFormatConverter(now.encoding, now.channels, now.rate, open.sampleRate, open.validBits, open.containerBits)

    private fun level(): Double = volume * fade()

    /** Gives the output what waits for it; true once nothing does. */
    private fun feedWaiting(): Boolean {
        val sound = waiting ?: return writeWire()
        if (!feed(sound, fresh = false)) return false
        waiting = null
        return true
    }

    /** Converts and writes [source]; true once all of it was taken. [fresh] sound is new to the taps. */
    private fun feed(source: ByteBuffer, fresh: Boolean): Boolean {
        val now = stream ?: return true
        val open = output ?: return false
        while (true) {
            if (!writeWire()) return false
            if (source.remaining() < now.frameBytes) {
                // Part of a frame cannot be played.
                source.position(source.limit())
                return true
            }
            val from = source.position()
            wire.clear()
            convert(now, open, source)
            wire.flip()
            val count = source.position() - from
            if (count == 0) continue
            history.record(source, from, count)
            handed += count / now.frameBytes
            if (fresh) {
                received += count / now.frameBytes
                taps.feed(source, from, count)
            }
        }
    }

    /** Converts what fits into [wire]. */
    private fun convert(now: Stream, open: DacTransport, source: ByteBuffer) {
        if (open.driver == DacDriver.SILENT) {
            val frames = minOf(source.remaining() / now.frameBytes, wire.remaining() / wireFrameBytes)
            source.position(source.position() + frames * now.frameBytes)
            wire.position(frames * wireFrameBytes)
            return
        }
        val level = level()
        resampler?.let {
            it.volume = level
            it.process(source, wire)
            return
        }
        if (level == 1.0 && !rounds && scaler?.atFullVolume != false) {
            if (!DacPcm.convert(source, now.encoding, now.channels, open.containerBits, open.validBits, wire)) {
                rounds = true
                outputs.playing(this, now.rate, converted = true)
            }
            return
        }
        val scale = scaler ?: converter(now, open).also {
            it.startAt(if (handed == base) level else 1.0)
            scaler = it
        }
        scale.volume = level
        scale.process(source, wire)
    }

    /** Gives the output what it had no room for; true once that is all in. */
    private fun writeWire(): Boolean {
        if (!wire.hasRemaining()) return true
        val open = output ?: return false
        open.write(wire)
        startOutput()
        return !wire.hasRemaining()
    }

    /** Starts the output once it is wanted and has something to play. */
    private fun startOutput() {
        val open = output ?: return
        if (!playing || started || handed == base) return
        try {
            open.play()
            started = true
        } catch (error: DacException) {
            failure = error
        }
    }

    /** Gives the output everything of the song that is left; true once it has all of it. */
    private fun handOver(): Boolean {
        failure?.let {
            failure = null
            throw it
        }
        if (finished) return true
        val now = stream ?: return true
        if (output == null && (waiting == null || !openOutput(now))) return waiting == null
        if (!feedWaiting()) return false
        val rates = resampler
        while (rates != null) {
            wire.clear()
            val done = rates.drain(wire)
            wire.flip()
            val rest = wire.hasRemaining()
            if (!writeWire()) return false
            if (done && !rest) break
        }
        output?.stop()
        finished = true
        return true
    }

    /** Whether everything of the song was heard, after giving the output what is left of it. */
    private fun playOut(): Boolean = handOver() && playedFrames() >= handed

    /** The frames of the song that were heard since the last jump. */
    private fun playedFrames(): Long {
        val open = output ?: return handed
        val now = stream ?: return handed
        return minOf(base + open.playedFrames() * now.rate / open.sampleRate, handed)
    }

    /** Gives the output back and keeps what it had not played for the next one. */
    private fun suspend(failed: Boolean = false) {
        val open = output ?: return
        val now = stream
        if (now != null) {
            val kept = (minOf(handed - playedFrames(), (history.size / now.frameBytes).toLong())).toInt()
            val rest = ByteBuffer.allocateDirect(kept * now.frameBytes + (waiting?.remaining() ?: 0)).order(ByteOrder.nativeOrder())
            history.copyLast(kept * now.frameBytes, rest)
            waiting?.let(rest::put)
            rest.flip()
            waiting = rest.takeIf { it.hasRemaining() }
            handed -= kept
        }
        letGo(open, failed)
    }

    private fun giveBack() {
        output?.let { letGo(it, failed = false) }
    }

    private fun letGo(open: DacTransport, failed: Boolean) {
        base = handed
        output = null
        started = false
        finished = false
        resampler = null
        scaler = null
        wire.clear().limit(0)
        history.clear()
        cancelIdle?.invoke()
        cancelIdle = null
        yieldAsked = false
        if (open.driver == DacDriver.SILENT) open.release() else outputs.release(this, failed)
    }

    /** Forgets the sound that was taken in and starts to count again. */
    private fun forget() {
        waiting = null
        wire.clear().limit(0)
        history.clear()
        resampler?.reset()
        received = 0L
        handed = 0L
        base = 0L
        startUs = C.TIME_UNSET
        jumped = false
        input = null
        finished = false
        advancing = false
    }

    /**
     * Keeps the clock with the times the renderer gives, as Media3's own output does: the first buffer sets
     * it, and a later one moves it when it is more than [MAX_DRIFT_US] from where it should be.
     */
    private fun follow(now: Stream, timeUs: Long) {
        if (startUs == C.TIME_UNSET) {
            startUs = timeUs
            jumped = false
            return
        }
        val expected = startUs + now.timeOf(received)
        if (jumped || abs(expected - timeUs) > MAX_DRIFT_US) {
            if (expected != timeUs) {
                startUs += timeUs - expected
                listener?.onPositionDiscontinuity()
            }
            jumped = false
        }
    }

    companion object {
        private const val CHUNK_FRAMES = 4096
        private const val MAX_DRIFT_US = 200_000L

        /** A pause of this length gives a DAC back that nothing else can use meanwhile. */
        const val IDLE_MS = 30_000L
    }
}
