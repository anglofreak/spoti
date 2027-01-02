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

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp

/** The widest a list, a sheet or a page of text gets, in the middle of a wide window. */
val ReadingWidth = 640.dp

/** The gap between two cards that stand beside each other, and between them and the window's edge. */
val PaneGap = 8.dp

internal const val WIDE_DP = 600
private const val LOW_LANDSCAPE_MIN_WIDTH_DP = 480
private val PaneMin = 320.dp

/** The part of a low window that the side panel takes, and the least and the most its tabs and song get. */
private const val SIDE_PANEL_SHARE = 0.25f
private val SidePanelMin = 176.dp
private val SidePanelMax = 300.dp

/** The widest the Now Playing pane and the profile panel get. */
val PaneMax = 420.dp

private const val PANE_SHARE = 0.45f

/** The least width of the page beside the Now Playing pane: that of a narrow phone. */
private val PageBesidePane = 336.dp

/**
 * How the app is laid out in a window of [widthDp] by [heightDp]. The size of the window decides,
 * not the kind of device, so split screen, freeform windows and foldables follow the same rules.
 */
data class WindowLayout(val widthDp: Int, val heightDp: Int) {
    /** Tablets, unfolded phones and large freeform windows. */
    val wide: Boolean get() = widthDp >= WIDE_DP && heightDp >= WIDE_DP

    /**
     * Short landscape windows, such as a phone on its side and car head units. The tabs move to the
     * side, and Now Playing puts the artwork beside its controls.
     */
    val lowLandscape: Boolean
        get() = widthDp > heightDp && heightDp < WIDE_DP && widthDp >= LOW_LANDSCAPE_MIN_WIDTH_DP

    /**
     * Whether a low window has room for the panel at its side with the tabs and the mini player. In a
     * narrower one the tabs are a rail, and the mini player stays at the bottom.
     */
    val sidePanel: Boolean get() = lowLandscape && widthDp >= WIDE_DP

    /** The width of the side panel, of which a cutout or a system bar at the window's start takes [inset]. */
    fun sidePanelWidth(inset: Dp): Dp = (widthDp.dp * SIDE_PANEL_SHARE).coerceIn(SidePanelMin + inset, SidePanelMax + inset)

    /** The width of Now Playing as a pane. */
    val paneWidth: Dp get() = (widthDp.dp * PANE_SHARE).coerceIn(PaneMin, PaneMax)

    /** Whether Now Playing opens as a pane beside the page. A page needs a phone's width for itself. */
    val hasPane: Boolean get() = wide && widthDp.dp - paneWidth - PaneGap * 2 >= PageBesidePane

    /** The width of the mini player beside the tab bar: that of the pane, or less where the tabs need the room. */
    val songBarWidth: Dp get() = if (hasPane) paneWidth else widthDp.dp * PANE_SHARE
}

/** The [WindowLayout] of the window this is shown in. */
@Composable
fun windowLayout(): WindowLayout {
    val configuration = LocalConfiguration.current
    return WindowLayout(configuration.screenWidthDp, configuration.screenHeightDp)
}
