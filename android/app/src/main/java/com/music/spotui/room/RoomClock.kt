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
 * Derived from Metrolist (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/network/ServerClock.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import kotlin.math.abs

/**
 * Estimates the server's clock from ping/pong round trips using only monotonic uptime so wall-clock
 * changes on the device never shift playback. Follows server/PROTOCOL.md section 6.4 by keeping
 * the shortest round trip among the last eight samples.
 */
class RoomClock(
    private val elapsedRealtime: () -> Long,
) {
    private data class Sample(
        val roundTripMs: Long,
        val offsetMs: Double,
    )

    private val lock = Any()
    private val samples = ArrayDeque<Sample>(KEEP_SAMPLES)
    private var totalSamples: Int = 0
    private var stale: Boolean = false

    /**
     * Records a pong sample. Returns true when this sample was the first valid sample since start
     * or reset (matching Metrolist's ServerClock contract).
     */
    fun recordSample(
        clientTime: Long,
        serverReceiveTime: Long,
        serverSendTime: Long,
        receivedAt: Long = elapsedRealtime(),
    ): Boolean {
        if (clientTime !in 0L..receivedAt || receivedAt - clientTime > MAX_SAMPLE_AGE_MS) return false
        if (serverReceiveTime !in 1L..serverSendTime) return false
        val elapsed = receivedAt - clientTime
        val processing = serverSendTime - serverReceiveTime
        if (processing > elapsed) return false
        val roundTrip = elapsed - processing
        if (roundTrip > MAX_ROUND_TRIP_MS) return false
        val offset = ((serverReceiveTime - clientTime) + (serverSendTime - receivedAt)) / 2.0
        synchronized(lock) {
            val firstSample = samples.isEmpty() && totalSamples == 0
            val best = bestSampleLocked()
            if (stale || (best != null && abs(best.offsetMs - offset) > (best.roundTripMs + roundTrip) / 2.0 + JUMP_MARGIN_MS)) {
                samples.clear()
            }
            stale = false
            samples.addLast(Sample(roundTrip, offset))
            if (samples.size > KEEP_SAMPLES) samples.removeFirst()
            totalSamples++
            return firstSample
        }
    }

    /** Marks the existing offset stale on reconnect; the first fresh answer replaces it. */
    fun renew() {
        synchronized(lock) {
            stale = true
        }
    }

    /** Whether at least one valid sample has been recorded. */
    val isReady: Boolean
        get() = synchronized(lock) { samples.isNotEmpty() }

    /** Whether at least one sample has arrived on the current connection. */
    val isFresh: Boolean
        get() = synchronized(lock) { samples.isNotEmpty() && !stale }

    /** Best round-trip time among retained samples, or 0 when not yet synchronized. */
    val bestRoundTripMs: Long
        get() = synchronized(lock) { bestSampleLocked()?.roundTripMs ?: 0L }

    fun serverTimeNow(): Long? {
        val offset = synchronized(lock) { bestSampleLocked()?.offsetMs } ?: return null
        return (elapsedRealtime() + offset).toLong()
    }

    fun sampleCount(): Int = synchronized(lock) { totalSamples }

    /** Computes the live playback position at the current server time. */
    fun positionAt(
        position: Long,
        effectiveAtServerTime: Long?,
        isPlaying: Boolean,
        duration: Long? = null,
    ): Long {
        if (!isPlaying || effectiveAtServerTime == null || effectiveAtServerTime <= 0L) {
            return clamp(position, duration)
        }
        val serverNow = serverTimeNow() ?: return clamp(position, duration)
        val base = clamp(position, duration)
        if (serverNow <= effectiveAtServerTime) return base
        val elapsed = serverNow - effectiveAtServerTime
        return clamp(base + minOf(elapsed, Long.MAX_VALUE - base), duration)
    }

    fun reset() {
        synchronized(lock) {
            samples.clear()
            totalSamples = 0
            stale = false
        }
    }

    private fun bestSampleLocked(): Sample? {
        var best: Sample? = null
        for (sample in samples) {
            if (best == null || sample.roundTripMs < best.roundTripMs) best = sample
        }
        return best
    }

    private fun clamp(
        position: Long,
        duration: Long?,
    ): Long = position.coerceIn(0L, duration?.takeIf { it > 0L } ?: Long.MAX_VALUE)

    private companion object {
        const val KEEP_SAMPLES = 8
        const val MAX_SAMPLE_AGE_MS = 5_000L
        const val MAX_ROUND_TRIP_MS = 2_000L
        const val JUMP_MARGIN_MS = 5.0
    }
}
