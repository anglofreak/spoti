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
package com.music.spotui.device

/** What is going on when a device connects, or when the app is opened. Each of these is a reason for a device to start nothing. */
internal data class Moment(
    /** Somebody talks on the phone, or it rings. */
    val inCall: Boolean = false,
    /** This or another app plays something on the phone. */
    val soundPlays: Boolean = false,
    /** The app plays, here or on a TV, a speaker or a computer. */
    val playing: Boolean = false,
    /** The phone shows Android Auto, which starts music by its own settings. */
    val inCar: Boolean = false,
    /** It is the listener's bedtime. */
    val night: Boolean = false,
    /** The alarm rings. */
    val alarm: Boolean = false,
    /** The phone has just started, and what is around it connects by itself. */
    val justStarted: Boolean = false,
) {
    val isWrong: Boolean get() = inCall || soundPlays || playing || inCar || night || alarm || justStarted

    /** Whether the app starts nothing when it is opened. The listener opens it, or has a routine open it, in the car and at night as well. */
    val isWrongToOpen: Boolean get() = inCall || soundPlays || playing || alarm
}

/** What happens when a device connects. */
internal enum class Start { NOTHING, RESUME, LIST }

/** Decides whether music starts for a device that has just connected. */
internal object AutoplayRules {
    /**
     * A device that comes back within this time has not been put away: its connection dropped, or it
     * looks for its phone again and again.
     */
    const val REST_MS = 10 * 60_000L

    /** Music that stopped this near to the end of a connection stopped because of it. */
    private const val CUT_MS = 15_000L

    /**
     * [goneAt] is the moment the device was last lost and [cutAt] that at which Android stopped the
     * music because an output went away; 0 when there was none, or when music has played since.
     */
    fun decide(choice: OnConnect?, moment: Moment, now: Long, goneAt: Long, cutAt: Long): Start = when {
        choice == null || moment.isWrong -> Start.NOTHING
        // Music goes on where the lost connection stopped it. What the listener paused stays paused.
        goneAt != 0L && now - goneAt in 0 until REST_MS ->
            if (cutAt != 0L && cutAt - goneAt in -CUT_MS..CUT_MS) Start.RESUME else Start.NOTHING
        choice.list == null -> Start.RESUME
        else -> Start.LIST
    }
}
