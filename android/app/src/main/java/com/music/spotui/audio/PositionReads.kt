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

import android.os.SystemClock
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs

/**
 * The position of a player at an exact moment.
 *
 * To save power the playback thread works only a few times in a second, and the position a player
 * reports is the one of its last work. It stands still in between and lies up to 200 ms behind what is
 * heard. Every position comes from the audio output, so the moment at which that was asked says since
 * when the reported position holds, and it is counted on from there.
 *
 * On a busy device the player can still report an earlier position than the last one that was read. While
 * a song plays its position is always as far from the output's, so each one is found among the last reads.
 */
internal class PositionReads {
    /** When the output was asked, and where it was then, for the last [KEPT] times. The newest is at [newest]. */
    private val times = LongArray(KEPT)
    private val places = LongArray(KEPT)
    private var newest = 0
    private var count = 0

    /** How far the player's position is from the output's, or [NOWHERE]. */
    private var apartUs = NOWHERE

    /** The read that did not fit to [apartUs] although the player must have taken it over. */
    private var misfit = 0L

    /** The output, which plays, is at [positionUs]. It stands still until its first sound is heard. Playback thread. */
    @Synchronized
    fun read(positionUs: Long) {
        val now = SystemClock.elapsedRealtimeNanos()
        when {
            count == 0 -> keep(0L, positionUs)
            positionUs > places[newest] -> keep(now, positionUs)
            // Asked twice within a moment, the output gives the same position, which holds since the first time.
            now - times[newest] > STILL_NS -> keep(0L, places[newest])
        }
    }

    private fun keep(ns: Long, us: Long) {
        newest = (newest + 1) % KEPT
        times[newest] = ns
        places[newest] = us
        count = if (ns == 0L) 1 else minOf(count + 1, KEPT)
    }

    /** The output stands still, so what is reported holds as it is. Playback thread. */
    @Synchronized
    fun stopped() {
        count = 0
        apartUs = NOWHERE
    }

    /**
     * The position at [atNs] of [SystemClock.elapsedRealtimeNanos], a moment around now, in milliseconds.
     * [reported] gives the player's own position, and [rate] how fast it moves.
     */
    fun positionAt(atNs: Long, rate: Float, reported: () -> Long): Double {
        val until = System.nanoTime() + WAIT_NS
        while (true) {
            val position = reported()
            val isLastLook = System.nanoTime() >= until
            val since = since(position, isLastLook)
            if (since == 0L) return position.toDouble()
            if (since > 0L) return position + (atNs - since).coerceAtMost(LONGEST_NS) / 1e6 * rate
            LockSupport.parkNanos(LOOK_NS)
        }
    }

    /** Since when [position] holds: 0 for one that stands still, and -1 when that cannot be said yet. */
    @Synchronized
    private fun since(position: Long, isLastLook: Boolean): Long {
        if (count == 0 || times[newest] == 0L) return 0L
        val isSettled = SystemClock.elapsedRealtimeNanos() - times[newest] > SETTLED_NS
        if (apartUs != NOWHERE) {
            val found = find(position * 1_000 - apartUs)
            if (found == newest) {
                misfit = 0L
                return times[newest]
            }
            // An earlier position is right once. Twice it is the distance that has changed.
            if (found >= 0 && (!isSettled || misfit == 0L || misfit == times[newest])) {
                if (isSettled) misfit = times[newest]
                return times[found]
            }
        }
        if (isSettled) {
            apartUs = position * 1_000 - places[newest]
            misfit = 0L
        } else if (!isLastLook) {
            return -1L
        }
        return times[newest]
    }

    /** The read at which the output was at [us], or -1. */
    private fun find(us: Long): Int {
        var best = -1
        for (back in 0 until count) {
            val at = (newest - back + KEPT) % KEPT
            if (times[at] == 0L) break
            val off = abs(places[at] - us)
            if (off < SAME_US && (best < 0 || off < abs(places[best] - us))) best = at
        }
        return best
    }

    private companion object {
        const val NOWHERE = Long.MIN_VALUE

        /** The reads of at least the last moments: the player asks twice each time it works. */
        const val KEPT = 32

        /** After this time the player has certainly taken over what was read. */
        const val SETTLED_NS = 20_000_000L

        /** How long to wait for that when a position fits to nothing, as after a seek or with the next song. */
        const val WAIT_NS = 5_000_000L
        const val LOOK_NS = 200_000L

        /** Positions are reported in whole milliseconds. */
        const val SAME_US = 1_500L

        /** An output that has not moved for this long stands still. */
        const val STILL_NS = 50_000_000L

        /** The playback thread works at least this often. */
        const val LONGEST_NS = 2_000_000_000L
    }
}
