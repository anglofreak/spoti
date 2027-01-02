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
import androidx.compose.runtime.Composable
import androidx.navigation.NavController

/** The TV build does not listen to the room; the phone build's Recognition does. */
@Suppress("UNUSED_PARAMETER")
object Recognition {
    const val ROUTE = "recognize"

    @JvmStatic
    fun available(context: Context): Boolean = false

    @JvmStatic
    fun ask() = Unit

    fun open(nav: NavController) = Unit

    @Composable
    fun Page(nav: NavController) = Unit
}
