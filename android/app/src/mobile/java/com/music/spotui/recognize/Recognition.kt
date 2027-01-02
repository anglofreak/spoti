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
package com.music.spotui.recognize

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavController

/** The way to the page that listens to the music in the room. The TV build has an empty one. */
object Recognition {
    const val ROUTE = "recognize"

    private var pending = false

    /** Grows when the listener asks for it, for a page that is open already. */
    internal var asked by mutableIntStateOf(0)
        private set

    /** Whether this device can listen. */
    @JvmStatic
    fun available(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    /** The page that is opened next listens at once, because the listener tapped on something that says so. */
    @JvmStatic
    fun ask() {
        pending = true
        asked++
    }

    /** Whether the page should listen by itself now; true once for each [ask]. */
    internal fun take(): Boolean = pending.also { pending = false }

    /** Opens the page, or uses the one that is open, and listens. */
    fun open(nav: NavController) {
        ask()
        if (nav.currentDestination?.route != ROUTE) nav.navigate(ROUTE)
    }

    @Composable
    fun Page(nav: NavController) = RecognizeScreen(nav)
}
