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

package com.music.spotui.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import androidx.annotation.DrawableRes
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.core.content.ContextCompat
import com.music.spotui.R
import com.music.spotui.lockscreen.GlowBackdrop
import com.music.spotui.lockscreen.LockGlowLyrics
import com.music.spotui.lockscreen.NowSinging
import com.music.spotui.lockscreen.SessionCover
import com.music.spotui.lyrics.SpicyBackdrop
import com.music.spotui.ui.theme.AppFonts
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the car's lyrics page on the surface the car gives to the app: the moving glow of the cover,
 * the line being sung in large letters that light up word by word, and the controls.
 *
 * The page is told of the song a few times a second ([show]) and draws the frames between by itself,
 * on a thread of its own, so nothing in the app can hold up the words. It draws only while there is a
 * surface and the page is open, and rests when nothing on it moves.
 */
internal class CarLyricsSurface(
    private val context: Context,
    private val drawControls: Boolean,
    private val onTouch: (Touch) -> Unit,
) : SurfaceCallback {
    /** What was touched: the back arrow, or [control] when it is not null. */
    class Touch(val control: CarLyricsLayout.Control?)

    /** One of the session's buttons: its icon, and what identifies it. */
    data class Extra(@DrawableRes val icon: Int)

    /** Everything the page shows. [text] stands in for the lyrics when the song has none. */
    class Content(val now: NowSinging?, val extras: List<Extra>, val text: String)

    private val thread = HandlerThread("Spoti-carlyrics").apply { start() }
    private val handler = Handler(thread.looper)
    private val frame = Runnable { draw() }

    // From here on everything belongs to the drawing thread, but for what is marked as shared.
    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var layout: CarLyricsLayout? = null
    private var width = 0
    private var height = 0
    private var density = 1f
    private var free: Rect? = null
    private var open = false
    private var content = Content(null, emptyList(), "")
    private var layoutExtras = -1
    private var lyrics: LockGlowLyrics? = null
    private var lyricsDensity = 0f
    private val backdrop = GlowBackdrop()
    private var coverKey = ""
    private var cover: Bitmap? = null
    private var pastel = Color.WHITE
    private var lastFrameAt = 0L
    private var motion = true
    private var motionReadAt = 0L
    private var failed = false
    private val icons = HashMap<Int, Drawable?>()

    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = AppFonts.montserrat(context, 700)
    }
    private val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 255, 255, 255)
        typeface = AppFonts.montserrat(context, 500)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val coverShape = Path()

    /** Shows [value] from the next frame on. Any thread. */
    fun show(value: Content) {
        handler.post {
            val before = content
            content = value
            takeCover(value.now?.cover)
            // A song that plays on draws its frames by itself; anything else needs one now.
            val same = before.now?.linesKey == value.now?.linesKey && before.now?.playing == value.now?.playing &&
                before.extras == value.extras && before.text == value.text
            if (!same || value.now?.playing != true || !handler.hasCallbacks(frame)) request()
        }
    }

    /** Starts and stops drawing with the page. Any thread. */
    fun open(value: Boolean) {
        handler.post {
            open = value
            lastFrameAt = 0L
            lyrics?.jump()
            if (value) request() else handler.removeCallbacks(frame)
        }
    }

    /** Ends the drawing for good. */
    fun release() {
        surface = null
        handler.post {
            handler.removeCallbacks(frame)
            backdrop.release()
            lyrics?.release()
            thread.quitSafely()
        }
    }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val given = container.surface
        val (w, h) = container.width to container.height
        val dpi = container.dpi
        surface = given
        handler.post {
            failed = false
            width = w
            height = h
            density = if (dpi > 0) dpi / 160f else 1f
            layout = null
            request()
        }
    }

    override fun onSurfaceDestroyed(container: SurfaceContainer) {
        surface = null
        handler.removeCallbacks(frame)
    }

    override fun onVisibleAreaChanged(area: Rect) = keepFree(area)

    override fun onStableAreaChanged(area: Rect) = keepFree(area)

    private fun keepFree(area: Rect) {
        val copy = Rect(area)
        handler.post {
            if (copy.isEmpty || copy == free) return@post
            free = copy
            layout = null
            request()
        }
    }

    override fun onClick(x: Float, y: Float) {
        val shown = layout ?: return
        val control = shown.controlAt(x, y)
        if (control != null || (drawControls && shown.back.contains(x, y))) onTouch(Touch(control))
    }

    private fun request() {
        handler.removeCallbacks(frame)
        if (open && surface != null) handler.post(frame)
    }

    /**
     * Decodes the cover of [key] when the session has it. Until then the one before stays, and a song
     * without a cover gets a glow in the accent colour.
     */
    private fun takeCover(key: String?) {
        val loaded = SessionCover.latest?.takeIf { it.key == key }
        val wanted = loaded?.key ?: if (key == null || !backdrop.ready) NO_COVER else return
        if (wanted == coverKey) return
        coverKey = wanted
        runCatching {
            val glow = if (loaded != null) GlowBackdrop.blur(loaded.bytes) else GlowBackdrop.plain(CarStyle.accentArgb(context))
            if (glow != null) backdrop.cover(glow, SystemClock.uptimeMillis())
            cover = loaded?.let { GlowBackdrop.decode(it.bytes, COVER_PX) }
            val hsv = FloatArray(3)
            Color.colorToHSV(backdrop.accent, hsv)
            pastel = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.32f, 0.93f))
        }.onFailure { Log.w(TAG, "The cover for the car's lyrics was not read", it) }
    }

    private fun layoutNow(): CarLyricsLayout {
        val extras = content.extras.size
        layout?.takeIf { extras == layoutExtras }?.let { return it }
        val area = free?.takeIf { it.right <= width && it.bottom <= height }
        val margin = 12f * density
        val box = if (area == null) {
            CarLyricsLayout.Box(margin, margin, width - margin, height - margin)
        } else {
            CarLyricsLayout.Box(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat())
        }
        val made = CarLyricsLayout.of(box, density, extras, drawControls)
        layout = made
        layoutExtras = extras
        titlePaint.textSize = 21f * density
        artistPaint.textSize = 16f * density
        val words = lyrics?.takeIf { lyricsDensity == density } ?: LockGlowLyrics(density, AppFonts.montserrat(context, 700)).also {
            lyrics?.release()
            lyrics = it
            lyricsDensity = density
        }
        words.style(LockGlowLyrics.Style(position = 50, size = made.textDp, rows = made.rows, margin = 0, align = 0, glow = 35))
        words.resize(made.lyrics.width.toInt(), made.lyrics.height.toInt())
        return made
    }

    private fun draw() {
        handler.removeCallbacks(frame)
        val target = surface ?: return
        if (!open || width <= 0 || height <= 0 || !target.isValid) return
        val uptime = SystemClock.uptimeMillis()
        val seconds = if (lastFrameAt == 0L) 0f else min(0.1f, (uptime - lastFrameAt) / 1000f)
        lastFrameAt = uptime
        if (uptime - motionReadAt > MOTION_READ_MS || motionReadAt == 0L) {
            motionReadAt = uptime
            motion = SpicyBackdrop.motion(context)
        }
        val now = content.now
        backdrop.advance(seconds, now?.playing == true && motion)
        val shape = layoutNow()
        var moving = false
        var canvas: Canvas? = null
        try {
            canvas = if (failed) target.lockCanvas(null) else runCatching { target.lockHardwareCanvas() }.getOrElse {
                failed = true
                target.lockCanvas(null)
            }
            if (canvas == null) return
            moving = paint(canvas, shape, now, uptime)
        } catch (error: Throwable) {
            // The car took the surface away while this frame was drawn.
            Log.w(TAG, "The car's lyrics frame was not drawn: ${error.javaClass.simpleName}")
        } finally {
            if (canvas != null) runCatching { target.unlockCanvasAndPost(canvas) }
        }
        val wait = nextFrameIn(now, moving, uptime)
        if (open && surface != null && wait != LockGlowLyrics.RESTS) handler.postDelayed(frame, wait)
    }

    private fun nextFrameIn(now: NowSinging?, moving: Boolean, uptime: Long): Long {
        if (moving || backdrop.blending(uptime)) return FRAME_MS
        if (now?.playing != true) return LockGlowLyrics.RESTS
        val rest = lyrics?.restAfter(now.lyricsAt(uptime)) ?: LockGlowLyrics.RESTS
        val words = if (rest == LockGlowLyrics.RESTS) rest else max(FRAME_MS, now.realTime(rest))
        return if (motion) min(DRIFT_FRAME_MS, words) else words
    }

    /** Draws the page and returns whether its text is still changing. */
    private fun paint(canvas: Canvas, shape: CarLyricsLayout, now: NowSinging?, uptime: Long): Boolean {
        canvas.drawColor(Color.rgb(16, 18, 22))
        backdrop.draw(canvas, width, height, 1f, uptime)
        // The words have to be read at a glance, so the glow stays darker than on the phone.
        fill.color = Color.argb(96, 0, 0, 0)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        paintHeader(canvas, shape, now)
        if (drawControls) paintControls(canvas, shape, now)
        val words = lyrics ?: return false
        val saved = canvas.save()
        canvas.translate(shape.lyrics.left, shape.lyrics.top)
        val moving = if (now != null && now.lines.isNotEmpty()) {
            words.setLines(now.linesKey, now.lines)
            words.draw(canvas, 1f, now.lyricsAt(uptime), uptime, backdrop.accent, motion && now.playing) && now.playing
        } else {
            if (content.text.isNotEmpty()) words.drawTitle(canvas, 0.6f, content.text, "", backdrop.accent)
            false
        }
        canvas.restoreToCount(saved)
        return moving
    }

    private fun paintHeader(canvas: Canvas, shape: CarLyricsLayout, now: NowSinging?) {
        if (drawControls) icon(canvas, R.drawable.car_back, shape.back.centerX, shape.back.centerY, 28f, Color.WHITE)
        now ?: return
        val box = shape.cover
        val image = cover?.takeIf { coverKey == now.cover }
        val radius = 8f * density
        val area = RectF(box.left, box.top, box.right, box.bottom)
        if (image == null) {
            fill.color = Color.argb(40, 255, 255, 255)
            canvas.drawRoundRect(area, radius, radius, fill)
        } else {
            val saved = canvas.save()
            coverShape.rewind()
            coverShape.addRoundRect(area, radius, radius, Path.Direction.CW)
            canvas.clipPath(coverShape)
            canvas.drawBitmap(image, null, area, picture)
            canvas.restoreToCount(saved)
        }
        val room = shape.title.width
        if (room < 40f * density) return
        val title = TextUtils.ellipsize(now.song.title, titlePaint, room, TextUtils.TruncateAt.END).toString()
        val artist = TextUtils.ellipsize(now.song.singer, artistPaint, room, TextUtils.TruncateAt.END).toString()
        val middle = shape.title.centerY
        if (artist.isBlank()) {
            canvas.drawText(title, shape.title.left, middle + titlePaint.textSize * 0.36f, titlePaint)
        } else {
            canvas.drawText(title, shape.title.left, middle - 3f * density, titlePaint)
            canvas.drawText(artist, shape.title.left, middle + 19f * density, artistPaint)
        }
    }

    private fun paintControls(canvas: Canvas, shape: CarLyricsLayout, now: NowSinging?) {
        for (control in shape.controls) {
            val box = control.box
            when (control.kind) {
                CarLyricsLayout.Kind.TOGGLE -> {
                    fill.color = pastel
                    val inset = 4f * density
                    val radius = box.height / 2f
                    canvas.drawRoundRect(box.left, box.top + inset, box.right, box.bottom - inset, radius, radius, fill)
                    val symbol = if (now?.playing == true) R.drawable.wgt_ic_pause else R.drawable.wgt_ic_play
                    icon(canvas, symbol, box.centerX, box.centerY, 34f, Color.rgb(24, 22, 26))
                }
                CarLyricsLayout.Kind.PREVIOUS -> icon(canvas, R.drawable.wgt_ic_prev, box.centerX, box.centerY, 34f, Color.WHITE)
                CarLyricsLayout.Kind.NEXT -> icon(canvas, R.drawable.wgt_ic_next, box.centerX, box.centerY, 34f, Color.WHITE)
                CarLyricsLayout.Kind.EXTRA -> content.extras.getOrNull(control.index)?.let {
                    icon(canvas, it.icon, box.centerX, box.centerY, 30f, Color.WHITE)
                }
            }
        }
    }

    private fun icon(canvas: Canvas, @DrawableRes id: Int, x: Float, y: Float, sizeDp: Float, color: Int) {
        if (id == 0) return
        val drawable = icons.getOrPut(id) { runCatching { ContextCompat.getDrawable(context, id)?.mutate() }.getOrNull() } ?: return
        val half = sizeDp * density / 2f
        drawable.setBounds((x - half).toInt(), (y - half).toInt(), (x + half).toInt(), (y + half).toInt())
        drawable.setTint(color)
        drawable.draw(canvas)
    }

    private companion object {
        const val TAG = "SpotishitCar"

        /** Stands for the glow of a song without a cover. */
        const val NO_COVER = "none"

        /** The header's cover is decoded at about this size. */
        const val COVER_PX = 160

        /** Time between frames while words move, and while only the glow drifts. */
        const val FRAME_MS = 33L
        const val DRIFT_FRAME_MS = 50L
        const val MOTION_READ_MS = 5_000L
    }
}
