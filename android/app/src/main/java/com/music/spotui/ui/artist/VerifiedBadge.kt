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
package com.music.spotui.ui.artist

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import com.music.spotui.ui.components.svgPathNodes
import com.music.spotui.ui.theme.AppBackground

/** The rosette of a verified artist with its check, in its own colours, on a square of [SIDE]. */
private object VerifiedBadge {
    const val SIDE = 16f
    const val ROSETTE =
        "M5.6 2L7.3 0.3Q8 -0.4 8.7 0.3L10.4 2H13.1Q14.03 1.97 14 2.9V5.6L15.7 7.3Q16.4 8 15.7 8.7L14 10.4V13.1Q14.03 14.03 13.1 14H10.4" +
            "L8.7 15.7Q8 16.4 7.3 15.7L5.6 14H2.9Q1.97 14.03 2 13.1V10.4L0.3 8.7Q-0.4 8 0.3 7.3L2 5.6V2.9Q1.97 1.97 2.9 2Z"
    const val CHECK = "M4.86 8.55L6.65 10.33L11.12 5.95"
    const val CHECK_WIDTH = 1.35f
    private val OnDark = Color(0xFFC5F0C9) to Color(0xFF0B0A0A)
    private val OnLight = Color(0xFF1E7F3C) to Color.White

    /** The colours of the rosette and of its check on the page of the listener's design. */
    val onPage: Pair<Color, Color> get() = if (AppBackground.luminance() > 0.4f) OnLight else OnDark

    val overPhoto: ImageVector by lazy { mark(OnDark) }
    private val onLight: ImageVector by lazy { mark(OnLight) }

    fun vector(): ImageVector = if (onPage == OnLight) onLight else overPhoto

    private fun mark(colours: Pair<Color, Color>): ImageVector =
        ImageVector.Builder("Verified", SIDE.dp, SIDE.dp, SIDE, SIDE)
            .addPath(svgPathNodes(ROSETTE), fill = SolidColor(colours.first))
            .addPath(svgPathNodes(CHECK), stroke = SolidColor(colours.second), strokeLineWidth = CHECK_WIDTH, strokeLineCap = StrokeCap.Round)
            .build()
}

/**
 * The mark of a verified artist beside the name. [label] says so to a screen reader, or is null
 * where a text beside it does. [overPhoto] is for the photo at the top of the page, which is dark in every design.
 */
@Composable
fun VerifiedMark(modifier: Modifier = Modifier, size: Dp = 16.dp, label: String? = "Verified by Spotify", overPhoto: Boolean = false) {
    Icon(if (overPhoto) VerifiedBadge.overPhoto else VerifiedBadge.vector(), contentDescription = label, tint = Color.Unspecified, modifier = modifier.size(size))
}

/** The same mark for pages made with views, [size] pixels wide and high. */
class VerifiedDrawable(private val size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = VerifiedBadge.CHECK_WIDTH
        strokeCap = Paint.Cap.ROUND
    }
    private val rosette = PathParser.createPathFromPathData(VerifiedBadge.ROSETTE)
    private val check = PathParser.createPathFromPathData(VerifiedBadge.CHECK)

    init {
        setBounds(0, 0, size, size)
    }

    override fun draw(canvas: Canvas) {
        val (green, ink) = VerifiedBadge.onPage
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / VerifiedBadge.SIDE, bounds.height() / VerifiedBadge.SIDE)
        paint.style = Paint.Style.FILL
        paint.color = green.toArgb()
        canvas.drawPath(rosette, paint)
        paint.style = Paint.Style.STROKE
        paint.color = ink.toArgb()
        canvas.drawPath(check, paint)
        canvas.restore()
    }

    override fun getIntrinsicWidth(): Int = size

    override fun getIntrinsicHeight(): Int = size

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
