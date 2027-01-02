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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.PlayerMotion
import com.music.spotui.ui.AppWindow
import com.music.spotui.ui.screens.PlayerPull
import com.music.spotui.ui.screens.beneathPlayer
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.tabBounce
import com.music.spotui.vibes.tabsUnderDecor

/** The height of a tab: less where a low window has many of them. */
private val TabHeight = 48.dp
private val LowestTab = 40.dp

/** The space around the mark of the open tab. */
private val MarkSide = 8.dp
private val MarkGap = 2.dp

/** How much higher the mini player is than at the bottom of an upright window, for its row of buttons, in dp. */
private const val BUTTONS_BELOW = 52f

/**
 * The tabs and the mini player of a low window with room for them at its side, such as a phone on its
 * side: each tab in one row with its icon and name, and the song in the lower corner. It is shown while
 * [tabBar] is true and Now Playing does not cover it, as the bars of an upright window are, and lies over
 * the pages, which leave its place free (see [PageSides]). A cutout or a system bar covers [inset] of its
 * [width] at the window's edge.
 */
@Composable
internal fun SidePanel(
    navController: NavHostController,
    tabBar: MutableState<Boolean>,
    miniPlayer: MutableState<Boolean>,
    width: Dp,
    inset: Dp,
    modifier: Modifier = Modifier,
    lastTab: MutableState<String?> = rememberLastTab(),
) {
    val tabs = rememberTabs()
    AppWindow.nav(navController)
    val navStack by navController.currentBackStackEntryAsState()
    val route = navStack?.destination?.route
    val current = currentTab(route, tabs, lastTab)
    val onPlayer = route == Routes.Player.route
    val shown = tabBar.value && (!onPlayer || PlayerPull.pulled)
    val below = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    // Nothing stands below the pages but the navigation bar.
    val chrome = LocalBottomChrome.current
    DisposableEffect(chrome, below) {
        chrome.report(below)
        onDispose { chrome.report(0.dp) }
    }
    SideEffect {
        LookUi.miniOverTabs(false)
        LookUi.chromeVisible(shown)
    }
    DisposableEffect(Unit) { onDispose { LookUi.chromeGone() } }

    AnimatedVisibility(
        visible = shown,
        modifier = modifier.beneathPlayer(),
        enter = PlayerMotion.enter(null, { it: Int -> it }, 1, null),
        exit = if (onPlayer) ExitTransition.None else PlayerMotion.exit(null, { it: Int -> it }, 1, null),
    ) {
        Column(
            Modifier
                .width(width)
                .fillMaxHeight()
                .sideBackground()
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = -1f
                }
                .statusBarsPadding()
                .padding(bottom = below),
        ) {
            SideTabs(navController, tabs, current, Modifier.weight(1f).fillMaxWidth().padding(start = inset, top = tabsUnderDecor()))
            SideSong(navController, songBarState(route, miniPlayer.value), inset, atEdge = below == 0.dp)
        }
    }
}

/** The tabs under each other, with the look's mark behind the [current] one. */
@Composable
private fun SideTabs(navController: NavHostController, tabs: List<Routes>, current: String?, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val tab = (maxHeight / tabs.size.coerceAtLeast(1)).coerceIn(LowestTab, TabHeight)
        val chosen = tabs.indexOfFirst { it.route == current }
        val place = animateFloatAsState(
            chosen.toFloat(),
            if (LookUi.navMarkJumps()) snap() else spring(dampingRatio = 0.78f, stiffness = 520f),
            label = "side tab",
        )
        val mark = LookUi.navMark()
        val colour = Color(LookUi.navMarkColor().toULong())
        val round = LookUi.round(12f)
        val scroll = rememberScrollState()
        Column(
            Modifier
                .fillMaxSize()
                // The mark is not part of what scrolls, which would cut off a glow around the first tab.
                .drawBehind {
                    if (chosen < 0) return@drawBehind
                    val corner = round.topStart.toPx(Size(size.width, tab.toPx()), this)
                    val top = place.value.coerceAtLeast(0f) * tab.toPx() - scroll.value
                    if (tab.toPx() * tabs.size <= size.height + 1f) {
                        drawMark(mark, colour, top, tab.toPx(), corner)
                    } else {
                        clipRect { drawMark(mark, colour, top, tab.toPx(), corner) }
                    }
                }
                .verticalScroll(scroll)
                .customizePart(Part.TABS),
        ) {
            tabs.forEach { route ->
                SideTab(route, selected = route.route == current, Modifier.height(tab)) { chooseTab(navController, route.route) }
            }
        }
    }
}

/** Draws the look's [mark] of the open tab, whose row begins at [top] and is [height] pixels high. */
private fun DrawScope.drawMark(mark: Int, colour: Color, top: Float, height: Float, corner: Float) {
    val side = MarkSide.toPx()
    val rtl = layoutDirection == LayoutDirection.Rtl
    val middle = top + height / 2
    fun fromStart(x: Float) = if (rtl) size.width - x else x
    when (mark) {
        Looks.CAPSULE -> {
            val gap = MarkGap.toPx()
            val box = Size(size.width - side * 2, height - gap * 2)
            drawRoundRect(colour, Offset(side, top + gap), box, CornerRadius(minOf(corner, box.height / 2)))
        }
        Looks.DOT -> drawCircle(colour.copy(alpha = 1f), 2.5.dp.toPx(), Offset(fromStart(side), middle))
        Looks.LINE -> drawLine(
            colour.copy(alpha = 1f),
            Offset(fromStart(side / 2), middle - 9.dp.toPx()),
            Offset(fromStart(side / 2), middle + 9.dp.toPx()),
            3.dp.toPx(),
            StrokeCap.Round,
        )
        Looks.GLOW -> {
            val centre = Offset(fromStart(side + 24.dp.toPx()), middle)
            val reach = height * 0.8f
            drawCircle(Brush.radialGradient(listOf(colour.copy(alpha = 0.42f), colour.copy(alpha = 0f)), centre, reach), reach, centre)
        }
    }
}

/** One tab: its icon and its name. */
@Composable
private fun SideTab(tab: Routes, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (selected) {
        Color(LookUi.navOn(ZiroTextPrimary.value.toLong()).toULong())
    } else {
        Color(LookUi.navOff(ZiroTextSecondary.value.toLong()).toULong())
    }
    Row(
        modifier
            .fillMaxWidth()
            .selectable(selected, interactionSource = NoRipple, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(if (selected) tab.openIcon else tab.icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp).tabBounce(selected),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = tab.label,
            color = tint,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The mini player or the Catchup bar in the lower corner. [atEdge] tells that no system bar lies below it. */
@Composable
private fun SideSong(navController: NavHostController, song: SongBarState, inset: Dp, atEdge: Boolean) {
    val height = LookUi.miniHeight(56f) + BUTTONS_BELOW
    // A docked mini player reaches the panel's edges, and only what it shows keeps clear of the cutout.
    val docked = LookUi.miniSide(13f) <= 0f
    val frame = if (docked) {
        MiniFrame(0f, 0f, height, tall = true, start = inset.value)
    } else {
        MiniFrame(MarkSide.value, if (atEdge) MarkSide.value else MarkSide.value / 2, height, tall = true)
    }
    Column(Modifier.fillMaxWidth().padding(start = if (docked) 0.dp else inset)) { SongBar(navController, song, frame) }
}

/** The panel's own surface, or an outline at the side of the pages in a look that is drawn with outlines. */
@Composable
private fun Modifier.sideBackground(): Modifier {
    val colour = Color(LookUi.sideColor().toULong())
    val line = if (LookUi.navOutlined()) ZiroOutline else ZiroOutline.copy(alpha = 0.35f)
    val hairline = with(LocalDensity.current) { 1.dp.toPx() }
    return background(colour).drawBehind {
        drawRect(line, Offset(if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - hairline, 0f), Size(hairline, size.height))
    }
}
