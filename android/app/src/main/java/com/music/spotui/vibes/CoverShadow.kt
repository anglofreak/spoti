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

package com.music.spotui.vibes

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withTranslation
import kotlin.math.ceil
import kotlin.math.roundToInt

/** How high a cover lies over the page. */
private val HEIGHT = 28.dp

/**
 * The shadow of a cover cut to [outline] that lies over the page as far as [lift] says: 1 is its usual
 * height, 0 flat on the page.
 *
 * Android draws the shadow of a rectangle, a rounded rectangle and a circle. For every other outline its
 * graphics library builds the shadow from the points of the outline, and for one that is not convex
 * ([CoverShape.FLOWER]) that work does not end at some sizes: the window stops drawing and the app is
 * closed as not responding. The shadow of such an outline is therefore drawn here.
 */
internal fun Modifier.coverShadow(outline: Shape, lift: () -> Float): Modifier =
    if (outline.hasSystemShadow()) {
        graphicsLayer {
            shape = outline
            shadowElevation = HEIGHT.toPx() * lift()
        }
    } else {
        drawWithCache {
            val picture = shadowPicture(outline)
            onDrawBehind {
                val strength = lift()
                if (picture != null && strength > 0f) {
                    drawImage(
                        picture.image, dstOffset = picture.offset, dstSize = picture.size,
                        alpha = (SPOT_ALPHA + AMBIENT_ALPHA) * strength, filterQuality = FilterQuality.Low,
                    )
                }
            }
        }
    }

/** Whether Android itself draws the shadow of this shape: a rectangle or one with four equal corners. */
private fun Shape.hasSystemShadow(): Boolean =
    this === RectangleShape || this is CornerBasedShape && topStart == topEnd && topEnd == bottomEnd && bottomEnd == bottomStart

/** A shadow at a lower resolution than the screen's, with its place around the cover in pixels. */
private class ShadowPicture(val image: ImageBitmap, val offset: IntOffset, val size: IntSize)

/*
 * The numbers follow from Android's light, which hangs 500 dp over the upper edge of the window and is
 * 800 dp wide: over a page 28 dp below, the shadow is larger than the cover by 28 / (500 - 28), its edge
 * is blurred by 800 times that share, and on Now Playing it falls about 20 dp below the cover.
 */
private const val SPREAD = 28f / (500f - 28f)
private val SPOT_BLUR = (800f * SPREAD).dp
private val SPOT_DROP = 20.dp
private const val SPOT_ALPHA = 0.19f

/** The even shadow around the cover, from the light of the surroundings. */
private val AMBIENT_BLUR = 14.dp
private const val AMBIENT_ALPHA = 0.03f

/** The side of a point of the picture. The edge of the shadow is far softer than that. */
private val GRAIN = 3.dp

/** The shadow of [outline] at the size of the element, or null while that is empty. */
private fun CacheDrawScope.shadowPicture(outline: Shape): ShadowPicture? {
    if (size.minDimension <= 0f) return null
    val grain = GRAIN.toPx()
    // The blur reaches a little further than its radius.
    val room = ceil((SPOT_BLUR.toPx() * 1.5f + SPOT_DROP.toPx()) / grain)
    val width = ceil(size.width / grain + 2 * room).toInt()
    val height = ceil(size.height / grain + 2 * room).toInt()
    val path = Path().apply { addOutline(outline.createOutline(size, layoutDirection, this@shadowPicture)) }.asAndroidPath()
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.translate(room, room)
    canvas.scale(1f / grain, 1f / grain)
    fun draw(blur: Float, grow: Float, drop: Float, alpha: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.alpha = (alpha * 255f).roundToInt()
        paint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        canvas.withTranslation(y = drop) {
            scale(grow, grow, size.width / 2f, size.height / 2f)
            drawPath(path, paint)
        }
    }
    // The picture holds the shadow at full strength and is drawn faintly, which keeps its edge smooth.
    draw(SPOT_BLUR.toPx(), 1f + SPREAD, SPOT_DROP.toPx(), SPOT_ALPHA / (SPOT_ALPHA + AMBIENT_ALPHA))
    draw(AMBIENT_BLUR.toPx(), 1f, 0f, AMBIENT_ALPHA / (SPOT_ALPHA + AMBIENT_ALPHA))
    val corner = -(room * grain).roundToInt()
    return ShadowPicture(bitmap.asImageBitmap(), IntOffset(corner, corner), IntSize((width * grain).roundToInt(), (height * grain).roundToInt()))
}
