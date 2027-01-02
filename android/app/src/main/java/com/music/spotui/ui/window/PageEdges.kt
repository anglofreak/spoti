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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.offset

/**
 * The strips at the sides of a page in a low window, in which a cutout or navigation buttons lie. What
 * can be read or touched stays clear of them; backgrounds and lists go on to the edge of the window.
 */
@Stable
internal class PageEdges(private val before: () -> Dp, val end: Dp) {
    /** The strip before the page; none where the tabs stand there. */
    val start: Dp get() = before()
}

/** The strips beside the page this is on; null in a window that has none. */
internal val LocalPageEdges = compositionLocalOf<PageEdges?> { null }

/** Lets this part of a page go on to the edges of the window. */
@Composable
internal fun Modifier.toWindowEdge(): Modifier {
    val edges = LocalPageEdges.current ?: return this
    return layout { measurable, constraints ->
        val start = edges.start.roundToPx()
        val both = start + edges.end.roundToPx()
        val part = measurable.measure(
            constraints.copy(
                minWidth = if (constraints.hasFixedWidth) constraints.minWidth + both else constraints.minWidth,
                maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + both else constraints.maxWidth,
            ),
        )
        layout((part.width - both).coerceAtLeast(0), part.height) { part.placeRelative(-start, 0) }
    }
}

/** Keeps what lies in a part of the page that goes [toWindowEdge] clear of the edges again. */
@Composable
internal fun Modifier.offWindowEdge(): Modifier {
    val edges = LocalPageEdges.current ?: return this
    return layout { measurable, constraints ->
        val start = edges.start.roundToPx()
        val both = start + edges.end.roundToPx()
        val part = measurable.measure(constraints.offset(horizontal = -both))
        layout(part.width + both, part.height) { part.placeRelative(start, 0) }
    }
}

/**
 * The surface of a whole page in [color]. A [Surface] cuts off everything outside of itself, so this one
 * goes on to the edges of the window and keeps [content] clear of them.
 */
@Composable
internal fun PageSurface(color: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(Modifier.toWindowEdge().fillMaxSize().then(modifier), color = color, contentColor = Color.Transparent) {
        Box(Modifier.offWindowEdge(), propagateMinConstraints = true) { content() }
    }
}

/** A background as [background] draws it, which goes on to the edges of the window. */
@Composable
internal fun Modifier.backgroundToEdge(brush: Brush): Modifier {
    val edges = LocalPageEdges.current ?: return background(brush)
    return drawBehind { drawToEdge(edges, brush) }
}

/** A plain background that goes on to the edges of the window. */
@Composable
internal fun Modifier.backgroundToEdge(color: Color): Modifier {
    val edges = LocalPageEdges.current ?: return background(color)
    return drawBehind { drawToEdge(edges, SolidColor(color)) }
}

/** Fills the page and the strips beside it, if there are [edges], with [brush]. */
internal fun DrawScope.drawToEdge(edges: PageEdges?, brush: Brush, alpha: Float = 1f, height: Float = size.height) {
    val before = edges?.start?.toPx() ?: 0f
    val after = edges?.end?.toPx() ?: 0f
    val left = if (layoutDirection == LayoutDirection.Ltr) before else after
    drawRect(brush, Offset(-left, 0f), Size(size.width + before + after, height), alpha)
}
