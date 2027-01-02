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
package com.music.spotui.ui.extensions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.alongText

/**
 * Drawn artwork for the Extensions screens: icon glyphs for known extensions and
 * built-in sources, chevrons and the drag handle.
 * Everything is vector drawing, so it stays sharp at any size and needs no assets.
 */

/** Direction of a [Chevron]. Left and right change places in a layout that runs from right to left. */
internal enum class ChevronDirection { Left, Right, Down, Up }

/** Thin rounded chevron used for back, disclosure and expand affordances. */
@Composable
internal fun Chevron(
    direction: ChevronDirection,
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.15f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path()
        when (direction) {
            ChevronDirection.Right -> { path.moveTo(w * 0.35f, h * 0.15f); path.lineTo(w * 0.70f, h * 0.5f); path.lineTo(w * 0.35f, h * 0.85f) }
            ChevronDirection.Left -> { path.moveTo(w * 0.65f, h * 0.15f); path.lineTo(w * 0.30f, h * 0.5f); path.lineTo(w * 0.65f, h * 0.85f) }
            ChevronDirection.Down -> { path.moveTo(w * 0.15f, h * 0.35f); path.lineTo(w * 0.5f, h * 0.70f); path.lineTo(w * 0.85f, h * 0.35f) }
            ChevronDirection.Up -> { path.moveTo(w * 0.15f, h * 0.65f); path.lineTo(w * 0.5f, h * 0.30f); path.lineTo(w * 0.85f, h * 0.65f) }
        }
        alongText { drawPath(path, color, style = stroke) }
    }
}

/** Two short rounded lines, the hold-and-drag affordance of the play order list. */
@Composable
internal fun DragHandle(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = h * 0.09f
        listOf(0.38f, 0.62f).forEach { y ->
            drawLine(color, Offset(w * 0.2f, h * y), Offset(w * 0.8f, h * y), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

/** Which drawn glyph an extension or built-in source uses. */
internal enum class ExtensionGlyph { Lossless, Video, Offline, Bolt, Saved, Lyrics, None }

internal fun glyphFor(id: String): ExtensionGlyph {
    val key = id.lowercase()
    return when {
        "monochrome" in key || "flac" in key || "lossless" in key || "qobuz" in key || "tidal" in key ->
            ExtensionGlyph.Lossless
        "youtube" in key -> ExtensionGlyph.Video
        "noteburner" in key -> ExtensionGlyph.Offline
        "direct" in key -> ExtensionGlyph.Bolt
        "download" in key || "saved" in key || "local" in key -> ExtensionGlyph.Saved
        "lyric" in key -> ExtensionGlyph.Lyrics
        else -> ExtensionGlyph.None
    }
}

/** Draws [glyph] in white, centred, filling about half of the canvas. */
internal fun DrawScope.drawGlyph(glyph: ExtensionGlyph, ink: Color = Color.White) {
    val w = size.width
    val h = size.height
    val c = Offset(w / 2f, h / 2f)
    when (glyph) {
        ExtensionGlyph.Lossless -> {
            // Symmetric waveform: seven rounded bars.
            val heights = listOf(0.18f, 0.34f, 0.52f, 0.62f, 0.52f, 0.34f, 0.18f)
            val bar = w * 0.062f
            val gap = w * 0.034f
            val total = heights.size * bar + (heights.size - 1) * gap
            var x = c.x - total / 2f
            heights.forEach { f ->
                val bh = h * f
                drawRoundRect(ink, Offset(x, c.y - bh / 2f), Size(bar, bh), CornerRadius(bar / 2f))
                x += bar + gap
            }
        }
        ExtensionGlyph.Video -> {
            // Rounded play triangle inside a soft ring.
            drawCircle(ink.copy(alpha = 0.22f), radius = w * 0.30f, center = c)
            val p = Path().apply {
                moveTo(c.x - w * 0.09f, c.y - h * 0.15f)
                lineTo(c.x + w * 0.16f, c.y)
                lineTo(c.x - w * 0.09f, c.y + h * 0.15f)
                close()
            }
            drawPath(p, ink)
            drawPath(p, ink, style = Stroke(width = w * 0.05f, join = StrokeJoin.Round))
        }
        ExtensionGlyph.Offline -> {
            // Arrow into a tray.
            val s = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawLine(ink, Offset(c.x, h * 0.24f), Offset(c.x, h * 0.58f), strokeWidth = s.width, cap = StrokeCap.Round)
            val head = Path().apply {
                moveTo(c.x - w * 0.14f, h * 0.45f); lineTo(c.x, h * 0.59f); lineTo(c.x + w * 0.14f, h * 0.45f)
            }
            drawPath(head, ink, style = s)
            val tray = Path().apply {
                moveTo(w * 0.26f, h * 0.60f); lineTo(w * 0.26f, h * 0.74f); lineTo(w * 0.74f, h * 0.74f); lineTo(w * 0.74f, h * 0.60f)
            }
            drawPath(tray, ink, style = s)
        }
        ExtensionGlyph.Bolt -> {
            val p = Path().apply {
                moveTo(w * 0.56f, h * 0.18f)
                lineTo(w * 0.30f, h * 0.55f)
                lineTo(w * 0.48f, h * 0.55f)
                lineTo(w * 0.42f, h * 0.82f)
                lineTo(w * 0.70f, h * 0.43f)
                lineTo(w * 0.52f, h * 0.43f)
                close()
            }
            drawPath(p, ink)
            drawPath(p, ink, style = Stroke(width = w * 0.03f, join = StrokeJoin.Round))
        }
        ExtensionGlyph.Saved -> {
            // A phone outline with a note.
            val s = Stroke(width = w * 0.06f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(ink, Offset(w * 0.32f, h * 0.2f), Size(w * 0.36f, h * 0.6f), CornerRadius(w * 0.07f), style = s)
            drawCircle(ink, radius = w * 0.055f, center = Offset(w * 0.46f, h * 0.58f))
            drawLine(ink, Offset(w * 0.51f, h * 0.58f), Offset(w * 0.51f, h * 0.38f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
            drawLine(ink, Offset(w * 0.51f, h * 0.38f), Offset(w * 0.58f, h * 0.42f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
        }
        ExtensionGlyph.Lyrics -> {
            val s = w * 0.065f
            listOf(0.36f to 0.5f, 0.5f to 0.36f, 0.64f to 0.44f).forEach { (y, len) ->
                drawLine(ink, Offset(w * 0.26f, h * y), Offset(w * (0.26f + len), h * y), strokeWidth = s, cap = StrokeCap.Round)
            }
        }
        ExtensionGlyph.None -> Unit
    }
}

/** App-icon background: the brand colour as a soft diagonal gradient with a top sheen. */
internal fun DrawScope.drawIconBackground(brand: Color, corner: Float) {
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(lerp(brand, Color.White, 0.22f), brand, lerp(brand, Color.Black, 0.35f)),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
        cornerRadius = CornerRadius(corner),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = size.height * 0.5f),
        cornerRadius = CornerRadius(corner),
    )
}
