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

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.Glide
import com.music.spotui.lockscreen.GlowBackdrop
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/*
 * The background of an extension in the store: a soft haze of the colours of its own icon, so each one
 * looks like itself without a picture made for it.
 */

/** Fills its place with the haze of the icon at [iconUrl]. [brand] stands in until it is loaded, or without an icon. */
@Composable
internal fun ExtensionHaze(iconUrl: String?, brand: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var haze by remember(iconUrl) { mutableStateOf(iconUrl?.let(hazes::get)) }
    LaunchedEffect(iconUrl) {
        if (haze == null && !iconUrl.isNullOrBlank()) haze = loadHaze(context.applicationContext, iconUrl)
    }
    val shown by animateFloatAsState(if (haze != null) 1f else 0f, tween(220), label = "haze")
    Canvas(modifier.clipToBounds()) {
        drawRect(Brush.verticalGradient(listOf(lerp(brand, Color.Black, 0.3f), lerp(brand, Color.Black, 0.7f))))
        haze?.let {
            val side = (max(size.width, size.height) * 1.1f).roundToInt()
            drawImage(
                image = it,
                dstOffset = IntOffset(((size.width - side) / 2f).roundToInt(), ((size.height - side) / 2f).roundToInt()),
                dstSize = IntSize(side, side),
                alpha = shown,
            )
        }
    }
}

/** The finished hazes, 4 KB each. */
private val hazes = LruCache<String, ImageBitmap>(64)

private suspend fun loadHaze(context: Context, iconUrl: String): ImageBitmap? = runCatching {
    val icon = runInterruptible(Dispatchers.IO) {
        Glide.with(context).asBitmap().load(iconUrl).disallowHardwareConfig().submit(BLUR_SIDE, BLUR_SIDE).get()
    }
    withContext(Dispatchers.Default) { hazeOf(icon)?.asImageBitmap() }?.also { hazes.put(iconUrl, it) }
}.onFailure {
    if (it is kotlinx.coroutines.CancellationException) throw it
    Log.i("ExtensionHaze", "No haze of $iconUrl: ${it.message}")
}.getOrNull()

/** The haze of [icon], or null when the icon has no colour of its own. */
internal fun hazeOf(icon: Bitmap): Bitmap? {
    val pixels = IntArray(BLUR_SIDE * BLUR_SIDE)
    Bitmap.createScaledBitmap(icon, BLUR_SIDE, BLUR_SIDE, true).getPixels(pixels, 0, BLUR_SIDE, 0, 0, BLUR_SIDE, BLUR_SIDE)
    val own = pixels.filterNot(::isBlank)
    if (own.size < pixels.size / 50) return null
    fun mean(shift: Int) = own.sumOf { ((it ushr shift) and 255).toLong() }.div(own.size).toInt()
    val colour = (0xFF shl 24) or (mean(16) shl 16) or (mean(8) shl 8) or mean(0)
    // The white mark that most icons carry, and what shows through, would only turn the haze grey.
    for (i in pixels.indices) if (isBlank(pixels[i])) pixels[i] = colour
    val soft = GlowBackdrop.blur(pixels)
    for (i in soft.indices) soft[i] = livelier(soft[i])
    return Bitmap.createScaledBitmap(Bitmap.createBitmap(soft, BLUR_SIDE, BLUR_SIDE, Bitmap.Config.ARGB_8888), HAZE_SIDE, HAZE_SIDE, true)
}

/** Whether [colour] is see-through, white or a light grey. */
private fun isBlank(colour: Int): Boolean {
    if (colour ushr 24 < 128) return true
    val parts = intArrayOf((colour ushr 16) and 255, (colour ushr 8) and 255, colour and 255)
    val high = parts.max()
    return high > 150 && (high - parts.min()) * 4 < high
}

/** [colour] with a third more colour in it, as the blur takes some away. */
private fun livelier(colour: Int): Int {
    val r = (colour ushr 16) and 255
    val g = (colour ushr 8) and 255
    val b = colour and 255
    val grey = (r * 3 + g * 6 + b) / 10
    fun more(part: Int) = (grey + (part - grey) * 4 / 3).coerceIn(0, 255)
    return (0xFF shl 24) or (more(r) shl 16) or (more(g) shl 8) or more(b)
}

/** The side of the picture that [GlowBackdrop.blur] takes. */
private const val BLUR_SIDE = 128

/** A haze has no detail, so a small picture of it is as good as a large one. */
private const val HAZE_SIDE = 32
