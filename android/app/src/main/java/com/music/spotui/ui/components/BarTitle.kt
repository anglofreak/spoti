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
package com.music.spotui.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

/** How far a page is scrolled once its top is gone. */
internal const val FAR = Float.MAX_VALUE

/** The part of a heading's way under the bar in which the small title of the bar comes in. */
internal const val TITLE_FROM = 0.64f
internal const val TITLE_TO = 0.92f

/** How far the heading of this list, which is its first row, is scrolled away, in pixels. Read while drawing. */
internal fun LazyListState.scrolledHeading(): Float = if (firstVisibleItemIndex > 0) FAR else firstVisibleItemScrollOffset.toFloat()

/** The key of the row at the top of a page that has other rows above it at times, such as a field that is pulled down. */
internal const val PAGE_HEAD = "head"

/** How far the page is scrolled beyond the top of its row [PAGE_HEAD], or [FAR] when that row is gone. Read while drawing. */
internal fun LazyListState.scrolled(): Float {
    val head = layoutInfo.visibleItemsInfo.firstOrNull { it.key == PAGE_HEAD } ?: return if (firstVisibleItemIndex > 0) FAR else 0f
    return (-head.offset).coerceAtLeast(0).toFloat()
}

/** The height of the row [key] in pixels, or 0 when it is not on the screen. */
internal fun LazyListState.height(key: String): Float = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.size?.toFloat() ?: 0f

/**
 * How much of the part from [from] to [to] of its [way] under the bar the top of a page has gone, between 0 and 1.
 * A page that is opened again further below, as with Back, has gone all of it although its top was never measured.
 */
internal fun passed(scroll: Float, way: Float, from: Float, to: Float): Float = when {
    scroll == FAR -> 1f
    way <= 0f -> 0f
    else -> ((scroll / way - from) / (to - from)).coerceIn(0f, 1f)
}

/**
 * The small title in the middle of a bar that stays while the page's large heading scrolls away below it. [modifier]
 * gives its place. [shown], from 0 to 1, is how much of it is seen, read while drawing; at 0 it is not there.
 */
@Composable
internal fun BarTitle(title: String, modifier: Modifier, shown: () -> Float) {
    val there by remember { derivedStateOf { shown() > 0f } }
    if (!there) return
    Box(modifier.graphicsLayer { alpha = shown() }, contentAlignment = Alignment.Center) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
