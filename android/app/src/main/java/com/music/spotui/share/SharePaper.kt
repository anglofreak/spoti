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
package com.music.spotui.share

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The page behind the photo of [CardBackground.PAPER]: ruled paper with loose notes at its edges and doodles in ink. */
internal object SharePaper {
    private const val PINK = 0xFFE4549B.toInt()
    private const val BLUE = 0xFF3F57B5.toInt()
    private const val CORAL = 0xFFE4695B.toInt()
    private const val BLACK = 0xFF2A2A2A.toInt()
    private const val RULE = 0xFFC9E3F3.toInt()

    /** Fills [width] by [height]; the notes are placed for a card of 1080 by 1920. */
    fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawColor(0xFFFCFCFA.toInt())
        rule(canvas, RectF(0f, 0f, width, height), 92f, RULE)
        canvas.save()
        canvas.scale(width / 1080f, height / 1920f)
        note(canvas, 890f, 30f, 820f, 300f, 14f) { ink ->
            write(canvas, ink, PINK, 1, -300f, 30f, 520f, 40f)
            write(canvas, ink, PINK, 2, -250f, 95f, 380f, 36f)
            star(canvas, ink, PINK, -80f, 95f, 34f)
        }
        note(canvas, 20f, 640f, 420f, 640f, -9f) { ink ->
            write(canvas, ink, BLACK, 3, -20f, -120f, 200f, 38f)
            write(canvas, ink, BLACK, 4, -20f, -30f, 180f, 38f)
            write(canvas, ink, BLACK, 5, -20f, 60f, 200f, 38f)
            star(canvas, ink, BLACK, 110f, -210f, 30f)
        }
        note(canvas, 40f, 1560f, 520f, 620f, -13f) { ink ->
            heart(canvas, ink, BLUE, 40f, -190f, 44f)
            write(canvas, ink, BLUE, 6, -40f, -70f, 260f, 44f)
            write(canvas, ink, BLUE, 7, -40f, 20f, 230f, 44f)
            write(canvas, ink, BLUE, 8, -40f, 110f, 250f, 44f)
        }
        note(canvas, 1080f, 1010f, 340f, 520f, 7f) { ink ->
            write(canvas, ink, CORAL, 9, -110f, -140f, 200f, 38f)
            write(canvas, ink, CORAL, 10, -110f, -50f, 200f, 38f)
            write(canvas, ink, CORAL, 11, -110f, 40f, 200f, 38f)
        }
        canvas.restore()
    }

    private fun rule(canvas: Canvas, area: RectF, step: Float, color: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeWidth = 4f }
        var y = area.top + step
        while (y < area.bottom) {
            canvas.drawLine(area.left, y, area.right, y, paint)
            y += step
        }
    }

    /** A loose sheet around ([x], [y]); [content] draws on it, from its middle. */
    private fun note(canvas: Canvas, x: Float, y: Float, width: Float, height: Float, degrees: Float, content: (Paint) -> Unit) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(degrees)
        val area = RectF(-width / 2, -height / 2, width / 2, height / 2)
        canvas.drawRect(area, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFDFCF8.toInt(); setShadowLayer(22f, 0f, 6f, 0x38000000) })
        rule(canvas, area, 90f, 0xFFE3E8EC.toInt())
        content(Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4.5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND })
        canvas.restore()
    }

    /** Strokes that look like quick handwriting, the same for each [seed]. */
    private fun write(canvas: Canvas, ink: Paint, color: Int, seed: Int, x: Float, y: Float, width: Float, size: Float) {
        val random = Random(seed)
        val path = Path()
        var at = x
        while (at < x + width) {
            path.moveTo(at, y)
            repeat(random.nextInt(2, 6)) {
                val step = size * (0.45f + random.nextFloat() * 0.35f)
                val rise = size * (if (random.nextInt(4) == 0) 1.15f else 0.55f)
                path.rCubicTo(step * 0.9f, -rise * 0.3f, step * 0.7f, -rise * 1.3f, step * 0.25f, -rise * 0.7f)
                path.rCubicTo(-step * 0.2f, rise * 0.7f, step * 0.3f, rise * 0.9f, step * 0.75f, rise * 0.7f)
                at += step
            }
            at += size * 0.7f
        }
        ink.color = color
        canvas.drawPath(path, ink)
    }

    private fun star(canvas: Canvas, ink: Paint, color: Int, x: Float, y: Float, radius: Float) {
        ink.color = color
        repeat(4) { ray ->
            val angle = Math.PI * ray / 4
            val dx = (cos(angle) * radius).toFloat()
            val dy = (sin(angle) * radius).toFloat()
            canvas.drawLine(x - dx, y - dy, x + dx, y + dy, ink)
        }
    }

    private fun heart(canvas: Canvas, ink: Paint, color: Int, x: Float, y: Float, size: Float) {
        ink.color = color
        canvas.drawPath(
            Path().apply {
                moveTo(x, y + size)
                cubicTo(x - size * 1.7f, y - size * 0.1f, x - size * 0.7f, y - size * 1.1f, x, y - size * 0.25f)
                cubicTo(x + size * 0.7f, y - size * 1.1f, x + size * 1.7f, y - size * 0.1f, x + size * 0.1f, y + size)
            },
            ink,
        )
    }
}
