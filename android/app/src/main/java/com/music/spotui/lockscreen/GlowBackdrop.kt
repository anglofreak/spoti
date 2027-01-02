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

package com.music.spotui.lockscreen

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.music.spotui.lyrics.SpicyCanvasShader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The moving glow of a song's cover, drawn on any canvas: behind the lyrics of the lock screen
 * wallpaper, the lock screen player and the car's lyrics page.
 *
 * It uses the shader of the lyrics screen where Android has runtime shaders (13 and later) and a
 * slowly turning blurred cover otherwise. An instance belongs to the thread that draws it.
 */
internal class GlowBackdrop {
    private var previous: Bitmap? = null
    private var current: Bitmap? = null
    private var changedAt = 0L
    private var time = 0f
    private var speed = CALM_SPEED
    private var shader: Any? = null
    private var node: RenderNode? = null
    private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadePaint = Paint()
    private var shadeHeight = 0

    /** The strongest colour of the cover, for the light around sung words. */
    var accent: Int = DEFAULT_ACCENT
        private set

    /** True once a cover was given. */
    val ready: Boolean get() = current != null

    /** Shows [blurred] (see [blur]) from [uptime] on, blending over from the cover before it. */
    fun cover(blurred: Bitmap, uptime: Long) {
        previous = current ?: blurred
        current = blurred
        changedAt = uptime
        accent = accentOf(blurred)
        val inputs = shader
        if (inputs != null && Build.VERSION.SDK_INT >= 33) setShaderImages(inputs)
    }

    /** True while one cover blends into the next. */
    fun blending(uptime: Long): Boolean = uptime - changedAt < COVER_BLEND_MS

    /** Moves the glow on by [seconds]; it drifts faster while music plays ([lively]). */
    fun advance(seconds: Float, lively: Boolean) {
        val target = if (lively) PLAYING_SPEED else CALM_SPEED
        speed += (target - speed) * (1f - exp(-seconds * 3f))
        time += seconds * speed
    }

    /** Draws the glow over [width] by [height] pixels, darker towards the bottom. */
    fun draw(canvas: Canvas, width: Int, height: Int, alpha: Float, uptime: Long) {
        val drawn = current != null && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated &&
            drawShader(canvas, width, height, alpha, uptime)
        if (!drawn) drawSoftGlow(canvas, width, height, alpha)
        if (shadeHeight != height) {
            shadeHeight = height
            shadePaint.shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(0x40000000, 0x00000000, 0x30000000, 0x99000000.toInt()),
                floatArrayOf(0f, 0.3f, 0.6f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        shadePaint.alpha = (alpha * 255).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shadePaint)
    }

    /** Frees what the graphics driver holds. There is a node from Android 10 on only. */
    @SuppressLint("NewApi")
    fun release() {
        node?.discardDisplayList()
    }

    /**
     * Draws the living backdrop. The shader runs for a picture of 320 pixels on its longer side,
     * as on the lyrics screen; the node keeps that picture in a layer of its own, which is then
     * stretched over the screen. Without the layer the shader would run for every screen pixel.
     */
    @RequiresApi(33)
    private fun drawShader(canvas: Canvas, width: Int, height: Int, alpha: Float, uptime: Long): Boolean = try {
        val runtime = (shader as? RuntimeShader) ?: RuntimeShader(SpicyCanvasShader.source()).also {
            shader = it
            setShaderImages(it)
        }
        val scale = 320f / max(width, height)
        val renderWidth = max(1, (width * scale).toInt())
        val renderHeight = max(1, (height * scale).toInt())
        runtime.setFloatUniform("u_resolution", renderWidth.toFloat(), renderHeight.toFloat())
        runtime.setFloatUniform("u_time", time)
        runtime.setFloatUniform("u_blend", min(1f, (uptime - changedAt) / COVER_BLEND_MS.toFloat()))
        glowPaint.shader = runtime
        val target = node ?: RenderNode("LockGlow").also {
            it.setUseCompositingLayer(true, null)
            node = it
        }
        target.setPosition(0, 0, renderWidth, renderHeight)
        target.alpha = alpha
        val recording = target.beginRecording()
        try {
            recording.drawPaint(glowPaint)
        } finally {
            target.endRecording()
        }
        val saved = canvas.save()
        canvas.scale(width.toFloat() / renderWidth, height.toFloat() / renderHeight)
        canvas.drawRenderNode(target)
        canvas.restoreToCount(saved)
        true
    } catch (error: Throwable) {
        Log.w(TAG, "glow shader unavailable; using the plain glow", error)
        shader = null
        false
    }

    @RequiresApi(33)
    private fun setShaderImages(inputs: Any) {
        val runtime = inputs as? RuntimeShader ?: return
        val to = current ?: return
        val from = previous ?: to
        runtime.setInputBuffer("u_previous", linear(from))
        runtime.setInputBuffer("u_current", linear(to))
        runtime.setFloatUniform("u_previousSize", from.width.toFloat(), from.height.toFloat())
        runtime.setFloatUniform("u_currentSize", to.width.toFloat(), to.height.toFloat())
    }

    @RequiresApi(33)
    private fun linear(image: Bitmap): BitmapShader =
        BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }

    /** The glow without the shader: the blurred cover, slowly turning and breathing. */
    private fun drawSoftGlow(canvas: Canvas, width: Int, height: Int, alpha: Float) {
        val image = current ?: return
        canvas.drawColor(Color.argb((alpha * 255).toInt(), 0, 0, 0))
        val matrix = crop(image, width, height, 1.6f + 0.08f * sin(time * 0.9f))
        matrix.postRotate(sin(time * 0.35f) * 12f, width / 2f, height / 2f)
        glowPaint.shader = null
        glowPaint.alpha = (alpha * 255 * 0.85f).toInt()
        canvas.drawBitmap(image, matrix, glowPaint)
        glowPaint.alpha = 255
    }

    companion object {
        private const val TAG = "LockGlow"
        private const val COVER_BLEND_MS = 700L
        private const val CALM_SPEED = 0.1f
        private const val PLAYING_SPEED = 0.65f
        private val DEFAULT_ACCENT = Color.rgb(255, 83, 100)

        /** Fills [width] by [height] with [image], centred and enlarged by [zoom]. */
        fun crop(image: Bitmap, width: Int, height: Int, zoom: Float): Matrix {
            val scale = max(width.toFloat() / image.width, height.toFloat() / image.height) * zoom
            return Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - image.width * scale) / 2f, (height - image.height * scale) / 2f)
            }
        }

        /** The cover in [bytes] at the smallest size of at least [edge] pixels, or null when it is not a picture. */
        fun decode(bytes: ByteArray, edge: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = max(1, Integer.highestOneBit(max(1, max(bounds.outWidth, bounds.outHeight) / edge)))
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }

        /** What stands in for the blurred cover of a song without one: soft fields of [color] on a dark ground. */
        fun plain(color: Int): Bitmap {
            val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)
            canvas.drawColor(Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.7f, 0.14f)))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            fun field(x: Float, y: Float, radius: Float, turn: Float, value: Float) {
                val tone = Color.HSVToColor(floatArrayOf((hsv[0] + turn + 360f) % 360f, hsv[1] * 0.8f, value))
                paint.shader = RadialGradient(x, y, radius, tone, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawCircle(x, y, radius, paint)
            }
            field(24f, 30f, 80f, 0f, 0.62f)
            field(110f, 96f, 74f, 28f, 0.46f)
            field(100f, 14f, 50f, -24f, 0.4f)
            return image
        }

        /** A 128 px blurred copy of the cover in [bytes], made the same way as the lyrics backdrop's. */
        fun blur(bytes: ByteArray): Bitmap? {
            val source = decode(bytes, 128) ?: return null
            val small = Bitmap.createScaledBitmap(source, 128, 128, true)
            if (small !== source) source.recycle()
            val pixels = IntArray(128 * 128)
            small.getPixels(pixels, 0, 128, 0, 0, 128, 128)
            small.recycle()
            return Bitmap.createBitmap(blur(pixels), 128, 128, Bitmap.Config.ARGB_8888)
        }

        /** Blurs a picture of 128 by 128 [colours]. The result can lie in the same array. */
        fun blur(colours: IntArray): IntArray {
            var pixels = colours
            var next = IntArray(128 * 128)
            for (pass in 0 until 8) {
                val offset = pass + 1
                for (y in 0 until 128) {
                    for (x in 0 until 128) {
                        val top = max(0, y - offset) * 128
                        val bottom = min(127, y + offset) * 128
                        val l = max(0, x - offset)
                        val r = min(127, x + offset)
                        val a = pixels[top + l]
                        val b = pixels[top + r]
                        val c = pixels[bottom + l]
                        val d = pixels[bottom + r]
                        val red = (((a ushr 16) and 255) + ((b ushr 16) and 255) + ((c ushr 16) and 255) + ((d ushr 16) and 255)) / 4
                        val green = (((a ushr 8) and 255) + ((b ushr 8) and 255) + ((c ushr 8) and 255) + ((d ushr 8) and 255)) / 4
                        val blue = ((a and 255) + (b and 255) + (c and 255) + (d and 255)) / 4
                        next[y * 128 + x] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                    }
                }
                val swap = pixels
                pixels = next
                next = swap
            }
            return pixels
        }

        /** The most saturated bright colour of [image], used for the glow around the text. */
        fun accentOf(image: Bitmap): Int {
            var best = Color.rgb(255, 83, 100)
            var bestScore = -1f
            val hsv = FloatArray(3)
            for (y in 8 until image.height step 16) {
                for (x in 8 until image.width step 16) {
                    Color.colorToHSV(image.getPixel(x, y), hsv)
                    val score = hsv[1] * 0.7f + hsv[2] * 0.3f
                    if (score > bestScore) {
                        bestScore = score
                        best = Color.HSVToColor(floatArrayOf(hsv[0], min(1f, hsv[1] * 1.1f), max(0.85f, hsv[2])))
                    }
                }
            }
            return best
        }
    }
}
