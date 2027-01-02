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
 * Adapted from BitChord's BitPerfectTransport and FailedOpenCache (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import android.os.SystemClock
import java.nio.ByteBuffer

/**
 * One output that Android's mixer does not touch, opened at a song's own rate and channel count, or at
 * the nearest format of a DAC that cannot take these. [DacSink] drives it from the playback thread.
 *
 * Every call but [release] may throw [DacException] once the output is gone.
 */
interface DacTransport {
    val driver: DacDriver
    val deviceName: String
    val sampleRate: Int
    val channelCount: Int

    /** The size of one sample as it is written: 16, 24 or 32 bits. */
    val containerBits: Int

    /** How many of [containerBits] the DAC plays, such as 24 of 32. */
    val validBits: Int get() = containerBits

    /** How much sound the output itself holds, in frames. */
    val bufferFrames: Long

    /** Takes as much of [buffer] as fits, without waiting. */
    fun write(buffer: ByteBuffer)

    fun play()

    fun pause()

    /** Drops what was written and not played, and sets [playedFrames] back to 0. */
    fun flush()

    /** Nothing more follows for now: plays what was written. */
    fun stop()

    /** The frames of the song that were played since the last [flush], without silence put in between. */
    fun playedFrames(): Long

    fun release()
}

/**
 * The ways to the DAC. [holdsDevice]: whether the DAC is taken away from everything else for as long as
 * the output is open, so that it is given back during a long pause.
 */
enum class DacDriver(val holdsDevice: Boolean) {
    USB_DIRECT(true),
    BUILT_IN(true),
    ANDROID_MIXER(false),

    /** No device at all; see [SilentTransport]. */
    SILENT(false),
}

/** Why a song does not go to the DAC, as far as the listener can do something about it. */
enum class DacProblem {
    /** Android has not given the app access to the DAC. */
    PERMISSION,

    /** The DAC has no volume control of its own. */
    VOLUME,

    /** The DAC does not take the song's rate or sample size. */
    FORMAT,

    /** Android or the DAC refused the output, or it stopped. */
    REFUSED,
}

class DacException(message: String, cause: Throwable? = null, val problem: DacProblem = DacProblem.REFUSED) :
    Exception(message, cause)

/**
 * The output of a player whose volume is 0, such as one that is only prepared: time passes as on a real
 * device, and nothing is heard. The DAC stays with the player that is heard.
 */
internal class SilentTransport(
    override val sampleRate: Int,
    override val channelCount: Int,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
) : DacTransport {
    override val driver = DacDriver.SILENT
    override val deviceName = ""
    override val containerBits = 16
    override val bufferFrames = sampleRate / 5L

    private var written = 0L
    private var played = 0L
    private var startedAt = 0L
    private var running = false

    override fun write(buffer: ByteBuffer) {
        val frameBytes = channelCount * containerBits / 8
        val frames = minOf(bufferFrames - (written - playedFrames()), (buffer.remaining() / frameBytes).toLong()).coerceAtLeast(0L)
        written += frames
        buffer.position(buffer.position() + frames.toInt() * frameBytes)
    }

    override fun play() {
        if (running) return
        running = true
        startedAt = clock()
    }

    override fun pause() {
        playedFrames()
        running = false
    }

    override fun flush() {
        written = 0L
        played = 0L
        startedAt = clock()
    }

    override fun stop() = Unit

    override fun playedFrames(): Long {
        if (!running) return played
        val now = clock()
        val passed = (now - startedAt) * sampleRate / 1_000_000_000L
        if (passed <= 0L) return played
        startedAt += passed * 1_000_000_000L / sampleRate
        played = minOf(written, played + passed)
        return played
    }

    override fun release() = Unit
}

/**
 * Remembers for half a minute what an output refused, so that the same song is not tried again at every
 * buffer, while a DAC that was busy or was plugged in again gets another chance soon.
 */
internal class FailedOpens(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private val failedAt = HashMap<Any, Long>()

    @Synchronized
    fun contains(request: Any): Boolean {
        val at = failedAt[request] ?: return false
        if (clock() - at < KEPT_MS) return true
        failedAt.remove(request)
        return false
    }

    @Synchronized
    fun mark(request: Any) {
        failedAt[request] = clock()
    }

    @Synchronized
    fun clear() = failedAt.clear()

    private companion object {
        const val KEPT_MS = 30_000L
    }
}
