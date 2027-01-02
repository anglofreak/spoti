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

package com.music.spotui.ui.window

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.navigation.LocalPagePlace
import com.music.spotui.ui.navigation.LocalPageSides
import com.music.spotui.ui.navigation.PageSides
import com.music.spotui.ui.navigation.composable
import com.music.spotui.ui.open
import com.music.spotui.ui.screens.PlaylistTopBar
import com.music.spotui.ui.screens.collapseHeader
import com.music.spotui.ui.screens.collapsePlayAnchor
import com.music.spotui.ui.screens.rememberPlaylistCollapse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The backgrounds and lists of a page that lies beside a cutout: they reach the window's edge, and the rows do not. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PageEdgesTest {
    /** From where to where the parts of a page in [window] reach, in dp from the left. */
    private fun parts(window: PhoneWindow, alone: Boolean = false): Map<String, Pair<Int, Int>> {
        val places = mutableMapOf<String, Rect>()
        fun Modifier.named(name: String) = onGloballyPositioned { places[name] = it.boundsInRoot() }
        window.open({
            val controller = rememberNavController()
            CompositionLocalProvider(LocalPageSides provides PageSides.remember(windowLayout())) {
                NavHost(controller, startDestination = "page", Modifier.fillMaxSize()) {
                    composable("page") {
                        LocalPagePlace.current?.alone = alone
                        Box(Modifier.fillMaxSize().named("page")) {
                            Box(Modifier.toWindowEdge().fillMaxSize().named("background"))
                            PageSurface(Color.Black) {
                                Box(Modifier.fillMaxSize().named("on a surface")) { Box(Modifier.toWindowEdge().fillMaxSize().named("bar")) }
                            }
                            LazyColumn(Modifier.toWindowEdge().fillMaxSize().named("list"), contentPadding = pagePadding(toEdge = true)) {
                                item {
                                    Box(Modifier.acrossPage(toEdge = true).fillMaxWidth().height(40.dp).named("header")) {
                                        Box(Modifier.insidePage(toEdge = true).fillMaxSize().named("title"))
                                    }
                                }
                                item { Box(Modifier.fillMaxWidth().height(40.dp).named("row")) }
                            }
                        }
                    }
                }
            }
        }) { settle() }
        return places.mapValues { (_, place) -> place.left.toInt() to place.right.toInt() }
    }

    @Test
    fun aPageBesideTheTabsReachesTheEdgeAtItsEnd() {
        // From right to left the cutout at the left is at the end of the page, and the tabs are at the right.
        val panel = 914 - WindowLayout(914, 411).sidePanelWidth(0.dp).value.toInt()
        val parts = parts(PhoneWindow(914, 411, rightToLeft = true, cutout = 45))
        for (wide in listOf("background", "bar", "list", "header")) assertEquals(wide, 0, parts.getValue(wide).first)
        for (clear in listOf("page", "on a surface", "title", "row")) assertEquals(clear, 45, parts.getValue(clear).first)
        for ((name, place) in parts) assertEquals(name, panel.toFloat(), place.second.toFloat(), 1f)
    }

    @Test
    fun aPageWithoutTheTabsReachesBothEdges() {
        for (rightToLeft in listOf(false, true)) {
            val parts = parts(PhoneWindow(914, 411, rightToLeft = rightToLeft, cutout = 45), alone = true)
            for (wide in listOf("background", "bar", "list", "header")) assertEquals(wide, 0 to 914, parts[wide])
            for (clear in listOf("page", "on a surface", "title", "row")) assertEquals(clear, 45 to 914, parts[clear])
        }
    }

    @Test
    fun thePlayControlOfAListDocksWhereItStoodBesideTheCutout() {
        for (window in listOf(PhoneWindow(914, 411, rightToLeft = true, cutout = 45), PhoneWindow(914, 411), PhoneWindow(411, 914))) {
            var inHeader = 0f
            window.open({
                val controller = rememberNavController()
                CompositionLocalProvider(LocalPageSides provides PageSides.remember(windowLayout())) {
                    NavHost(controller, startDestination = "page", Modifier.fillMaxSize()) {
                        composable("page") {
                            val list = rememberLazyListState()
                            val collapse = rememberPlaylistCollapse(list, "header")
                            Box(Modifier.fillMaxSize()) {
                                LazyColumn(Modifier.toWindowEdge().fillMaxSize(), list, contentPadding = pagePadding(toEdge = true)) {
                                    item(key = "header") {
                                        Column(Modifier.acrossPage(toEdge = true).fillMaxWidth().collapseHeader(collapse), horizontalAlignment = Alignment.End) {
                                            Spacer(Modifier.height(220.dp))
                                            Row(Modifier.insidePage(toEdge = true).fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                                Spacer(
                                                    Modifier.padding(end = 16.dp).size(56.dp).collapsePlayAnchor(collapse)
                                                        .onGloballyPositioned { if (it.isAttached) inHeader = it.boundsInRoot().center.x },
                                                )
                                            }
                                        }
                                    }
                                    items(40) { Spacer(Modifier.height(60.dp)) }
                                }
                                val grey = CoverPaletteColors(Color.Gray, Color.Gray, Color.Gray)
                                PlaylistTopBar(collapse, "A list", grey, playing = false, onBack = {}, onPlay = {})
                            }
                        }
                    }
                }
            }) {
                val stood = inHeader
                scroll(900f)
                assertEquals("$window", stood, controls().single { it.name == "Play" }.whole.center.x, 1f)
            }
        }
    }

    @Test
    fun nothingChangesInAnUprightWindow() {
        for ((name, place) in parts(PhoneWindow(411, 914))) assertEquals(name, 0 to 411, place)
    }
}
