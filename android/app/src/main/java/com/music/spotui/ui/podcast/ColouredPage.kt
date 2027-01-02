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

package com.music.spotui.ui.podcast

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.keepsTaps
import com.music.spotui.ui.artist.readFirst
import com.music.spotui.ui.components.BarTitle
import com.music.spotui.ui.components.FAR
import com.music.spotui.ui.components.PAGE_HEAD
import com.music.spotui.ui.components.height
import com.music.spotui.ui.components.passed
import com.music.spotui.ui.components.scrolled
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.window.LocalPageEdges
import com.music.spotui.ui.window.drawToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding

/** The height of the bar of such a page, below the status bar. */
internal val PAGE_BAR = 48.dp

/** The bar and the status bar together. */
@Composable
internal fun pageTop(): Dp = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() } + PAGE_BAR

/**
 * A page whose [color] runs out below its heading, which is the row [PAGE_HEAD] of the [rows]. When the heading has
 * scrolled away, the bar has the colour, and the [title] in small. With [picture] the heading has a picture that
 * begins at the upper edge of the window; it stands in place of the colour. [actions] stand at the end of the bar.
 */
@Composable
internal fun ColouredPage(
    title: String,
    color: Color,
    listState: LazyListState,
    onBack: () -> Unit,
    picture: Boolean = false,
    fade: Dp = 170.dp,
    actions: @Composable BoxScope.() -> Unit = {},
    rows: LazyListScope.() -> Unit,
) {
    val top = pageTop()
    val back = AppBackground
    val edges = LocalPageEdges.current
    // A picture is seen up to the bar, so the heading has gone when its lower edge meets that one.
    val under = if (picture) with(LocalDensity.current) { top.toPx() } else 0f
    Box(
        Modifier.fillMaxSize().background(back).drawBehind {
            val gone = listState.scrolled().takeIf { it != FAR && !picture } ?: return@drawBehind
            val end = top.toPx() + fade.toPx() - gone
            drawToEdge(edges, Brush.verticalGradient(listOf(color, back), startY = -gone, endY = end), height = end.coerceIn(0f, size.height))
        },
    ) {
        LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = pagePadding(top = if (picture) 0.dp else top, bottom = bottomChromeInset() + 24.dp), content = rows)
        Box(
            Modifier
                .readFirst()
                .keepsTaps { passed(listState.scrolled(), listState.height(PAGE_HEAD) - under, 0.4f, 0.9f) > 0.5f }
                .fillMaxWidth()
                .height(top)
                .drawBehind {
                    val shown = passed(listState.scrolled(), listState.height(PAGE_HEAD) - under, 0.4f, 0.9f)
                    if (shown > 0f) drawToEdge(edges, Brush.verticalGradient(listOf(lerp(color, back, 0.15f), lerp(color, back, 0.8f))), alpha = shown)
                }
                .insidePage()
                .padding(top = top - PAGE_BAR),
        ) {
            ShadedMark(ArtistGlyphs.Back, "Back", onBack, Modifier.align(Alignment.CenterStart).padding(start = 4.dp)) { 0f }
            BarTitle(title, Modifier.align(Alignment.Center).padding(horizontal = 56.dp)) {
                passed(listState.scrolled(), listState.height(PAGE_HEAD) - under, 0.5f, 0.8f)
            }
            actions()
        }
    }
}
