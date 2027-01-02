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

import android.content.Context
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import com.music.spotui.ui.window.LocalPageEdges
import com.music.spotui.ui.window.LocalPageWidth
import com.music.spotui.ui.window.PageEdges
import com.music.spotui.ui.window.WindowLayout
import com.music.spotui.ui.window.windowLayout
import kotlin.math.roundToInt
import androidx.navigation.compose.composable as destination

/**
 * What the sides of a low window take from its pages: at the start [panel] (the [SidePanel], in which a
 * cutout and system bars lie) or, on a page without the tabs, only those [start]; and [end] at the other
 * side. In any other window all of them are zero.
 */
@Immutable
internal data class PageSides(val panel: Dp = 0.dp, val start: Dp = 0.dp, val end: Dp = 0.dp) {
    companion object {
        val None = PageSides()

        /** The sides now, in pixels, for what is built of views. */
        @Volatile
        private var now = None

        /** The width in pixels that the panel takes at the start of the window of [context]. */
        @JvmStatic
        fun startOf(context: Context): Int = px(context, now.panel)

        /** The width in pixels that a cutout or a system bar takes at the end of the window of [context]. */
        @JvmStatic
        fun endOf(context: Context): Int = px(context, now.end)

        private fun px(context: Context, width: Dp): Int = (width.value * context.resources.displayMetrics.density).roundToInt()

        /** The sides of the app's window, which is laid out as [layout]. */
        @Composable
        fun remember(layout: WindowLayout): PageSides {
            val sides = of(layout)
            SideEffect { now = sides }
            return sides
        }

        /** The sides of the window this is in, which is laid out as [layout]. */
        @Composable
        fun of(layout: WindowLayout): PageSides {
            val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal).asPaddingValues()
            val direction = LocalLayoutDirection.current
            return if (layout.lowLandscape) {
                val start = bars.calculateStartPadding(direction)
                PageSides(if (layout.sidePanel) layout.sidePanelWidth(start) else 0.dp, start, bars.calculateEndPadding(direction))
            } else {
                None
            }
        }
    }
}

internal val LocalPageSides = compositionLocalOf { PageSides.None }

/** Whether a page has the window for itself, without the tabs beside it. */
@Stable
internal class PagePlace {
    var alone by mutableStateOf(false)
}

/** The place of the page this is on; null on a page that lies over everything, such as Now Playing. */
internal val LocalPagePlace = compositionLocalOf<PagePlace?> { null }

/**
 * A page of the navigation graph as [androidx.navigation.compose.composable] adds it, which in a low window
 * stands beside the [SidePanel]. With [overAll] the page has the whole window and keeps clear of its sides
 * by itself.
 */
internal fun NavGraphBuilder.composable(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    overAll: Boolean = false,
    enterTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition?)? = null,
    exitTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition?)? = null,
    popEnterTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition?)? = enterTransition,
    popExitTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition?)? = exitTransition,
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    destination(
        route,
        arguments,
        enterTransition = enterTransition,
        exitTransition = exitTransition,
        popEnterTransition = popEnterTransition,
        popExitTransition = popExitTransition,
    ) { entry ->
        if (overAll) content(entry) else BesidePanel { content(entry) }
    }
}

/** Gives [page] the part of the window beside the side panel. */
@Composable
private fun BesidePanel(page: @Composable () -> Unit) {
    val sides = LocalPageSides.current
    val place = remember { PagePlace() }
    val layout = windowLayout()
    val width = if (sides.panel > 0.dp) layout.widthDp.dp - sides.panel - sides.end else LocalPageWidth.current
    val edges = remember(sides) {
        if (sides == PageSides.None) null else PageEdges({ if (place.alone) sides.start else 0.dp }, sides.end)
    }
    CompositionLocalProvider(LocalPagePlace provides place, LocalPageWidth provides width, LocalPageEdges provides edges) {
        // The place is read while the page is laid out, so a page that puts the tabs away has the
        // whole window from its first frame on.
        Box(Modifier.beside(sides) { place.alone }, propagateMinConstraints = true) { page() }
    }
}

/** Keeps [page], which is in a window of its own and has all of it, clear of a cutout and of system bars at the sides. */
@Composable
internal fun PageInOwnWindow(page: @Composable () -> Unit) {
    val sides = PageSides.of(windowLayout())
    val edges = remember(sides) { if (sides == PageSides.None) null else PageEdges({ sides.start }, sides.end) }
    CompositionLocalProvider(LocalPageEdges provides edges) {
        Box(Modifier.beside(sides) { true }, propagateMinConstraints = true) { page() }
    }
}

private fun Modifier.beside(sides: PageSides, alone: () -> Boolean): Modifier = this
    .layout { measurable, constraints ->
        val start = (if (alone()) sides.start else sides.panel).roundToPx()
        val both = start + sides.end.roundToPx()
        val page = measurable.measure(constraints.offset(horizontal = -both))
        layout(page.width + both, page.height) { page.placeRelative(start, 0) }
    }
    .then(if (sides == PageSides.None) Modifier else Modifier.consumeWindowInsets(PaddingValues(start = sides.start, end = sides.end)))
