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

package com.music.spotui.ui.nowplaying

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt

/** A Canvas is made for a phone's screen, which is this wide for its height. */
private const val CANVAS_SHAPE = 9f / 16f

/** Up to this shape a Canvas fills the page; a wider page crops too much of it. */
private const val FILLED_SHAPE = 0.7f

/** How much of its height a Canvas shows beside the controls of a low window, where it is as wide as the cover's part. */
private const val SEEN_BESIDE = 0.62f

/** The part of a Canvas beside the controls that runs out towards them. */
private const val SOFT_BESIDE = 0.45f

/** The part of a Canvas in the middle of a page that runs out at each of its sides. */
private const val SOFT_MIDDLE = 0.2f

/**
 * Where a Canvas is drawn on a page, in pixels from its left edge: over the whole height, [width] wide from
 * [left] on. Over [softLeft] and [softRight] at its sides it runs out into what surrounds it.
 */
@Immutable
internal data class CanvasFrame(val left: Int, val width: Int, val softLeft: Int, val softRight: Int) {
    val right: Int get() = left + width
}

/** The place of a Canvas behind Now Playing. */
internal enum class CanvasPlace {
    /** The page is about as wide as the Canvas is, which fills it. */
    WHOLE_PAGE,

    /** In a wide window, below the controls and in the middle, at its own shape. */
    MIDDLE,

    /**
     * In a low window: from the edge of the window over the part of the cover, and out before the controls.
     * Over the whole of such a window only a quarter of the Canvas would be seen.
     */
    BESIDE_CONTROLS;

    fun frame(width: Int, height: Int, direction: LayoutDirection): CanvasFrame = when (this) {
        WHOLE_PAGE -> CanvasFrame(0, width, 0, 0)
        MIDDLE -> {
            val across = canvasWidth(width, height)
            val beside = (width - across) / 2
            // Where the page is only a little wider than the Canvas, there is little for it to run out into.
            val soft = (across * SOFT_MIDDLE).roundToInt().coerceAtMost(beside)
            CanvasFrame(beside, across, soft, soft)
        }
        BESIDE_CONTROLS -> {
            val across = (height * CANVAS_SHAPE / SEEN_BESIDE).coerceAtMost(width * COVER_SHARE).roundToInt()
            val soft = (across * SOFT_BESIDE).roundToInt()
            if (direction == LayoutDirection.Ltr) CanvasFrame(0, across, 0, soft) else CanvasFrame(width - across, across, soft, 0)
        }
    }
}

/**
 * How wide a Canvas is shown in the middle of a page of [width] by [height]. It fills a page of about its own
 * shape. On a wider page it has its own shape. In between, its width follows the page's, so the picture does not
 * jump while the pane grows to the whole window.
 */
internal fun canvasWidth(width: Int, height: Int): Int {
    val shape = width.toFloat() / height.coerceAtLeast(1)
    if (shape <= FILLED_SHAPE) return width
    val shown = lerp(FILLED_SHAPE, CANVAS_SHAPE, ((shape - FILLED_SHAPE) / (1f - FILLED_SHAPE)).coerceAtMost(1f))
    return (height * shown).roundToInt()
}

/** Lays the Canvas, or a frame of it, out at its [place] on the page. */
internal fun Modifier.canvasAt(place: CanvasPlace): Modifier = if (place == CanvasPlace.WHOLE_PAGE) this else layout { measurable, constraints ->
    val frame = place.frame(constraints.maxWidth, constraints.maxHeight, layoutDirection)
    val picture = measurable.measure(Constraints.fixed(frame.width, constraints.maxHeight))
    layout(constraints.maxWidth, constraints.maxHeight) { picture.place(frame.left, 0) }
}

/**
 * Draws the content around the Canvas at its [place], over which this lies: whole outside of it, and thinning
 * out over its soft sides. The video is a surface below the window, so its own edges cannot be made soft.
 */
internal fun Modifier.aroundCanvas(place: CanvasPlace): Modifier = drawWithCache {
    val frame = place.frame(size.width.roundToInt(), size.height.roundToInt(), layoutDirection)
    val left = frame.left.toFloat()
    val right = frame.right.toFloat()
    val leftSide = SoftSide(Rect(left, 0f, left + frame.softLeft, size.height), towardsRight = false)
    val rightSide = SoftSide(Rect(right - frame.softRight, 0f, right, size.height), towardsRight = true)
    onDrawWithContent {
        clipRect(left, 0f, right, size.height, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
        with(leftSide) { draw() }
        with(rightSide) { draw() }
    }
}

/** One side of a Canvas, over which its surroundings grow from nothing to their full strength. */
private class SoftSide(private val area: Rect, towardsRight: Boolean) {
    private val strength = Brush.horizontalGradient(
        *Array(STEPS + 1) { step ->
            val at = step.toFloat() / STEPS
            val grown = if (towardsRight) at else 1f - at
            // Slow at both ends, so that neither shows as a line.
            at to Color.Black.copy(alpha = grown * grown * (3f - 2f * grown))
        },
        startX = area.left,
        endX = area.right,
    )

    fun ContentDrawScope.draw() {
        if (area.width <= 0f) return
        drawIntoCanvas { it.saveLayer(area, Paint()) }
        clipRect(area.left, area.top, area.right, area.bottom) { this@draw.drawContent() }
        drawRect(strength, area.topLeft, area.size, blendMode = BlendMode.DstIn)
        drawIntoCanvas { it.restore() }
    }

    private companion object {
        const val STEPS = 12
    }
}
