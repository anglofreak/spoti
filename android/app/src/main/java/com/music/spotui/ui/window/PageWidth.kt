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

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/*
 * How the pages use the width of a wide window. The rows of a list stay in the middle, no wider
 * than ReadingWidth (pagePadding, insidePage), while the colours and pictures of a header go across
 * the whole page (acrossPage). Grids and tiles get more columns instead (columnsOnPage). In any
 * other window all of this changes nothing.
 */

/**
 * The width of a page: that of the window without what stands beside the page, and zero in an upright
 * window that is not wide. Outside the app's shell it is unspecified, and the window's own width is used.
 */
val LocalPageWidth = compositionLocalOf { Dp.Unspecified }

/** The width a page has in a wide window or beside the panel of a low one, or zero in any other. */
@Composable
fun widePageWidth(): Dp {
    val given = LocalPageWidth.current
    if (given.isSpecified) return given
    val window = windowLayout()
    return if (window.wide) window.widthDp.dp else 0.dp
}

/**
 * The space at each side of a page's rows, which keeps them within [ReadingWidth] in the middle. A low
 * window has little room, so the rows there go from one side of the page to the other.
 */
@Composable
fun pageSide(): Dp =
    if (windowLayout().lowLandscape) 0.dp else ((widePageWidth() - ReadingWidth) / 2).coerceAtLeast(0.dp)

/**
 * The padding of a page's list, with its rows in the middle of a wide page. With [toEdge] it is that of a
 * list which goes [toWindowEdge].
 */
@Composable
fun pagePadding(top: Dp = 0.dp, bottom: Dp = 0.dp, side: Dp = 0.dp, toEdge: Boolean = false): PaddingValues {
    val beside = pageSide() + side
    val edges = if (toEdge) LocalPageEdges.current else null
    return PaddingValues(start = beside + (edges?.start ?: 0.dp), top = top, end = beside + (edges?.end ?: 0.dp), bottom = bottom)
}

/** Keeps this element in the middle of a wide page, as [pagePadding] does with the rows of a list. */
@Composable
fun Modifier.insidePage(toEdge: Boolean = false): Modifier {
    val beside = pageSide()
    return if (beside > 0.dp) padding(horizontal = beside) else if (toEdge) offWindowEdge() else this
}

/** Keeps the content of a dialog that covers the window in the middle of a wide window. */
@Composable
fun Modifier.insideWindow(): Modifier =
    if (windowLayout().wide) fillMaxWidth().wrapContentWidth().widthIn(max = ReadingWidth).fillMaxWidth() else this

/**
 * Lets an item of a list with [pagePadding] go across the whole page, such as the backdrop of a header. In
 * a list that goes [toWindowEdge] it needs the same [toEdge] as the padding.
 */
@Composable
fun Modifier.acrossPage(toEdge: Boolean = false): Modifier {
    val beside = pageSide()
    if (beside <= 0.dp) return if (toEdge) toWindowEdge() else this
    return layout { measurable, constraints ->
        val side = beside.roundToPx()
        val item = measurable.measure(
            Constraints(
                minWidth = constraints.maxWidth + side * 2,
                maxWidth = constraints.maxWidth + side * 2,
                minHeight = constraints.minHeight,
                maxHeight = constraints.maxHeight,
            ),
        )
        layout(constraints.maxWidth, item.height) { item.place(-side, 0) }
    }
}

/** The height of a picture across the top of a wide page, which its own shape would make too tall. */
private val WidePictureHeight = 360.dp

/** The part of a low window's height that a picture across the top of a page has. */
private const val LOW_PICTURE_SHARE = 0.56f

/** The size of a picture across the top of a page: the shape [ratio], or a strip on a wide page and in a low window. */
@Composable
fun Modifier.pictureAcross(ratio: Float): Modifier {
    val window = windowLayout()
    return when {
        window.lowLandscape -> fillMaxWidth().height(minOf(WidePictureHeight, window.heightDp.dp * LOW_PICTURE_SHARE))
        pageSide() > 0.dp -> fillMaxWidth().height(WidePictureHeight)
        else -> fillMaxWidth().aspectRatio(ratio)
    }
}

/**
 * The shape of an upright clip for a card that fills the height of its page: in the middle, so that
 * a wide page does not cut the clip to a strip. It fills any other page, and a low window, whose height
 * would leave it narrower than a phone.
 */
@Composable
fun Modifier.uprightClip(): Modifier {
    if (widePageWidth() <= 0.dp || windowLayout().lowLandscape) return this
    return layout { measurable, constraints ->
        val width = (constraints.maxHeight * 9 / 16).coerceAtMost(constraints.maxWidth)
        val card = measurable.measure(Constraints.fixed(width, constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) { card.place((constraints.maxWidth - width) / 2, 0) }
    }
}

/** The part of a picture that a wide strip shows: mostly the upper half, where faces are. */
@Composable
fun pictureAlignment(): Alignment = if (pageSide() > 0.dp || windowLayout().lowLandscape) BiasAlignment(0f, -0.6f) else Alignment.Center

/** The width of a phone's page in dp, for which the number of columns of a grid was chosen. */
private const val PHONE_PAGE = 400f

/**
 * The number of columns of a grid that has [onPhone] columns on a phone: a wide page gets more of
 * the same size, and no more than [atMost].
 */
@Composable
fun columnsOnPage(onPhone: Int, atMost: Int = Int.MAX_VALUE): Int =
    (widePageWidth().value / PHONE_PAGE * onPhone).toInt().coerceAtMost(atMost).coerceAtLeast(onPhone)

/** The least width of a page beside the side panel that shows four shortcuts in a row. */
private val FourShortcuts = 520.dp

/** The number of columns of the shortcuts at the top of Home: four on a phone on its side, as in Spotify's app. */
@Composable
fun shortcutColumns(): Int =
    if (windowLayout().sidePanel && widePageWidth() >= FourShortcuts) 4 else columnsOnPage(2, atMost = 4)
