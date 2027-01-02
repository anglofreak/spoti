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
package com.music.spotui.ui.navigation

import android.app.Application
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The album page receives the album's name as the caller knows it, whatever characters it has. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumRouteTest {

    private val nav = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(startDestination = "home") {
            composable("home") {}
            composable(
                "${Routes.Album.route}/{uString}?artist={artist}&date={date}&id={id}",
                arguments = listOf(
                    navArgument("artist") { defaultValue = "" },
                    navArgument("date") { defaultValue = "" },
                    navArgument("id") { defaultValue = "" },
                ),
            ) {}
        }
    }

    private fun shownAlbum() = nav.currentBackStackEntry?.arguments?.getString("uString")

    @Test
    fun theNameArrivesUnchanged() {
        for (name in listOf("Random Access Memories", "Either/Or", "100% Hits", "What's Going On?", "#1's", "A+B & C")) {
            nav.navigate(albumRoute(name, "An artist"))
            assertEquals(name, shownAlbum())
        }
    }
}
