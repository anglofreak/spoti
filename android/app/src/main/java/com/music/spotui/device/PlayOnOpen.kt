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

import android.content.Context
import android.content.Intent
import com.music.spotui.di.PlaybackTransitionGuard

/**
 * The switch "Play when the app opens" (Settings, Playback), off at first. With it, what played last goes
 * on when the app is opened by its icon, by a routine of the phone or by an assistant. Coming back
 * through the recent apps does not count, nor does a tap that leads to a page, such as a widget, a
 * notification or a link.
 */
object PlayOnOpen {
    const val KEY = "play_on_open"

    /** Marks a start that the app gives itself, for example after the language was changed. */
    private const val EXTRA_AGAIN = "com.music.spotui.STARTED_AGAIN"

    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    @JvmStatic
    fun set(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY, on).apply()

    /** Marks [intent], with which the app starts itself, so that no music begins with it. */
    @JvmStatic
    fun startsAgain(intent: Intent): Intent = intent.putExtra(EXTRA_AGAIN, true)

    /** The main screen was started with [intent], or received it. Main thread. */
    fun opened(context: Context, intent: Intent?) {
        if (isOpening(intent) && enabled(context)) Autoplay.opened(context.applicationContext)
    }

    /**
     * Launchers, routines and assistants open an app with this action. What leads to a page of the app
     * has another one or none.
     */
    internal fun isOpening(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_MAIN && !intent.hasExtra(EXTRA_AGAIN)

    private fun prefs(context: Context) = context.getSharedPreferences(PlaybackTransitionGuard.PREFERENCES, Context.MODE_PRIVATE)
}
