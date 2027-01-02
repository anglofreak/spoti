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

package com.music.spotui.playcount

import com.music.spotui.ui.SpotifyAgain

/**
 * What the Spotify Catchup page says about the moment: why the plays wait, in a sentence, and the
 * one button that helps. A reason that only time or the listener's own doing ends has no button.
 * Kept free of Android so it can be unit tested.
 */
internal object CatchupWords {
    /** What the page's main button does; [label] and [icon] are what it shows. */
    enum class Action(val label: String, val icon: String) {
        LOG_IN("Log in", "account"),
        COUNT("Turn on", "spark"),
        TURN_ON("Turn on", "spark"),
        NOW("Catch up now", "upload"),
        STOP("Stop", "pause"),
    }

    /** The steps of a catch-up in their order; see [SpotifyCatchup.Snapshot.step]. */
    val STEPS = listOf("Check your other devices", "Open Spotify", "Start the song", "Play it for as long as you listened")

    /** The button for [state], or null when nothing the listener can press would help. */
    fun action(state: SpotifyCatchup.Snapshot, countingOn: Boolean): Action? = when {
        !state.enabled -> Action.TURN_ON
        !countingOn -> Action.COUNT
        state.status == SpotifyAgain.SIGNED_OUT || state.status == CatchupRules.SIGN_IN -> Action.LOG_IN
        state.active -> Action.STOP
        state.pending.isEmpty() -> null
        else -> when (state.status) {
            CatchupRules.WHILE_LISTENING -> Action.NOW.takeUnless { state.listening }
            CatchupRules.OFFLINE, CatchupRules.WEAK, CatchupRules.DATA_SAVER,
            CatchupRules.BATTERY_LOW, CatchupRules.OTHER_DEVICE, CatchupRules.NO_WEBVIEW, CatchupRules.GETTING_READY -> null
            else -> Action.NOW
        }
    }

    /** Why the waiting plays of [state] wait, and what ends the wait. */
    fun why(state: SpotifyCatchup.Snapshot, countingOn: Boolean): String = when {
        !state.enabled -> "Plays you miss offline are not kept"
        !countingOn -> "Turn on Count plays on Spotify, so plays can be sent."
        else -> when (state.status) {
            SpotifyAgain.SIGNED_OUT, CatchupRules.SIGN_IN -> "Log in again. Waiting plays are kept and sent afterwards."
            CatchupRules.WHILE_LISTENING -> "Starts when your music has been off for a moment. Spotify plays one song at a time."
            CatchupRules.OFFLINE -> "Starts by itself when you're online."
            CatchupRules.WEAK -> "Your connection is too weak to play songs on Spotify."
            CatchupRules.DATA_SAVER -> "Data saver is on. Starts by itself on Wi-Fi."
            CatchupRules.FOR_WIFI -> "Starts by itself on Wi-Fi. You can also send now with mobile data."
            CatchupRules.WAITS_FOR_BEDTIME -> "Starts by itself at your bedtime."
            CatchupRules.BATTERY_SAVER -> "Starts by itself when battery saver is off."
            CatchupRules.BATTERY_LOW -> "Starts by itself when the phone charges."
            CatchupRules.OTHER_DEVICE -> "Spotify plays on another of your devices. Starts when it stops."
            CatchupRules.NO_WEBVIEW -> "Update Android System WebView in the Play Store."
            CatchupRules.PAUSED -> "You stopped it. It goes on by itself later."
            "", CatchupRules.GETTING_READY -> "Starts by itself in a moment."
            // The line itself stands above this one.
            else -> "Spotify didn't play along. It tries again by itself."
        }
    }

    /** The time the waiting plays of [state] still take on Spotify. */
    fun leftMs(state: SpotifyCatchup.Snapshot): Long = (state.pendingMs - (state.running?.heardMs ?: 0L)).coerceAtLeast(0L)
}
