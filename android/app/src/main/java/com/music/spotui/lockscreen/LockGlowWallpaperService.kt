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

import android.app.KeyguardManager
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import androidx.core.content.ContextCompat
import com.music.spotui.lyrics.SpicyBackdrop
import com.music.spotui.ui.theme.AppFonts
import java.io.File
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/**
 * The lock screen glow wallpaper.
 *
 * While music plays and the lock screen is showing, it draws the moving glow of the song's cover
 * (the same shader as the lyrics screen) with the current lyric line, or the title and artist when
 * the song has no synced lyrics. When the music stops, after a short pause, and on the home screen,
 * it shows the user's own picture remembered by [LockGlow]. The song and the play state come from
 * [LockGlowPublisher] in the main process.
 *
 * It runs in the `:lockglow` process and draws only while it is visible. The backdrop drifts at the
 * frame rate of the lyrics screen, a changing line is drawn at [FRAME_MS], and when visuals hold
 * still (battery saving or a warm phone) a frame is drawn only when the words change.
 */
class LockGlowWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = GlowEngine()

    private class Track(
        val key: String,
        val title: String,
        val artist: String,
        val cover: String,
        val coverReady: Boolean,
        val lyrics: Boolean,
        val lines: List<LockGlowLyrics.Line>,
    )

    private inner class GlowEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private val density = resources.displayMetrics.density
        private var width = 0
        private var height = 0
        private var visible = false

        private var enabled = true
        private var playing = false
        private var positionMs = 0L
        private var atMs = 0L
        private var speed = 1f
        private var stateAtMs = 0L
        private var askedAtMs = 0L
        private var stoppedAtMs = 0L
        private var keyguardLocked = true

        private var track: Track? = null
        private var coverShown = ""
        private val backdrop = GlowBackdrop()

        private var picture: Bitmap? = null
        private var pictureName = ""

        private var glow = 0f
        private var lastFrameAt = 0L
        private var hardwareFailed = false

        /** Milliseconds until the text changes by itself: 0 while it is moving, [LockGlowLyrics.RESTS] when it does not. */
        private var textRestMs = LockGlowLyrics.RESTS
        private var style = LockGlowLyrics.Style()
        private var dim = 30
        private var saving = false
        private var still = false
        private var stillReadAt = -STILL_READ_MS
        private var offsetMs = 0L
        private var appOffsetMs = 0L
        private val dimPaint = Paint()

        private val pictureBitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val lyrics = LockGlowLyrics(density, AppFonts.montserrat(this@LockGlowWallpaperService, 800))

        private val frame = Runnable { draw() }

        /**
         * While the wallpaper shows the lock screen and music plays, the state is asked for again
         * from time to time. The publisher reports every change by itself; asking keeps the words
         * with the audio over a long song and shows when the main process has ended.
         */
        private val sync = object : Runnable {
            override fun run() {
                if (!visible) return
                if (playing && onLockScreen()) {
                    pull()
                    requestFrame()
                }
                handler.postDelayed(this, LockGlowPublisher.VISIBLE_SYNC_MS)
            }
        }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    LockGlow.ACTION_STATE -> {
                        val wasPlaying = playing
                        playing = intent.getBooleanExtra(LockGlow.EXTRA_PLAYING, false)
                        positionMs = intent.getLongExtra(LockGlow.EXTRA_POSITION, 0L)
                        atMs = intent.getLongExtra(LockGlow.EXTRA_AT, SystemClock.elapsedRealtime())
                        speed = intent.getFloatExtra(LockGlow.EXTRA_SPEED, 1f).takeIf { it > 0f } ?: 1f
                        stateAtMs = SystemClock.elapsedRealtime()
                        if (wasPlaying && !playing) stoppedAtMs = stateAtMs
                        if (playing) stoppedAtMs = 0L
                    }
                    LockGlow.ACTION_CONFIG -> reload()
                    Intent.ACTION_USER_PRESENT -> keyguardLocked = false
                    Intent.ACTION_SCREEN_OFF -> keyguardLocked = true
                    Intent.ACTION_SCREEN_ON -> keyguardLocked = keyguardIsLocked()
                }
                requestFrame()
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            val filter = IntentFilter().apply {
                addAction(LockGlow.ACTION_STATE)
                addAction(LockGlow.ACTION_CONFIG)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this@LockGlowWallpaperService, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            keyguardLocked = keyguardIsLocked()
            reload()
            pull()
        }

        override fun onDestroy() {
            handler.removeCallbacks(frame)
            handler.removeCallbacks(sync)
            runCatching { unregisterReceiver(receiver) }
            backdrop.release()
            lyrics.release()
            super.onDestroy()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            if (visible) {
                keyguardLocked = keyguardIsLocked()
                pull()
                lastFrameAt = 0L
                // The screen turning on shows the right content at once, without a fade.
                glow = if (wantsGlow(SystemClock.elapsedRealtime())) 1f else 0f
                lyrics.jump()
                handler.removeCallbacks(sync)
                handler.postDelayed(sync, LockGlowPublisher.VISIBLE_SYNC_MS)
                requestFrame()
            } else {
                handler.removeCallbacks(frame)
                handler.removeCallbacks(sync)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            this.width = width
            this.height = height
            requestFrame()
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            draw()
        }

        /**
         * Asks the main process for the current state; nothing answers when it is not running.
         * [askedAtMs] keeps the time of the first question that is still unanswered.
         */
        private fun pull() {
            if (stateAtMs >= askedAtMs) askedAtMs = SystemClock.elapsedRealtime()
            runCatching { sendBroadcast(Intent(LockGlow.ACTION_PULL).setPackage(packageName)) }
        }

        private fun keyguardIsLocked(): Boolean =
            (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked ?: true

        /** True when this engine is drawing the lock screen right now. */
        private fun onLockScreen(): Boolean {
            if (isPreview) return true
            if (Build.VERSION.SDK_INT >= 34) {
                val flags = wallpaperFlags
                if (flags == WallpaperManager.FLAG_LOCK) return true
                if (flags == WallpaperManager.FLAG_SYSTEM) return false
            }
            return keyguardLocked
        }

        /** Reads the settings, the song and the picture for the current screen. */
        private fun reload() {
            val folder = LockGlow.folder(this@LockGlowWallpaperService)
            runCatching {
                val text = File(folder, LockGlow.CONFIG_FILE).takeIf { it.isFile }?.readText()
                val config = text?.let { JSONObject(it) } ?: JSONObject()
                enabled = config.optBoolean("enabled", true)
                fun value(setting: LockGlow.Setting) = config.optInt(setting.key, setting.default).coerceIn(setting.min, setting.max)
                style = LockGlowLyrics.Style(
                    position = value(LockGlow.Setting.POSITION),
                    size = value(LockGlow.Setting.SIZE),
                    rows = value(LockGlow.Setting.ROWS),
                    margin = value(LockGlow.Setting.MARGIN),
                    align = value(LockGlow.Setting.ALIGN),
                    glow = value(LockGlow.Setting.GLOW),
                )
                dim = value(LockGlow.Setting.DIM)
                saving = config.optBoolean(LockGlow.KEY_SAVING, false)
                stillReadAt = -STILL_READ_MS
                offsetMs = value(LockGlow.Setting.OFFSET).toLong()
                appOffsetMs = config.optInt("appOffset", 0).coerceIn(-2000, 2000).toLong()
            }
            val loaded = runCatching { readTrack(File(folder, LockGlow.TRACK_FILE)) }.getOrNull()
            if (loaded != null) {
                track = loaded
                if (loaded.coverReady && loaded.cover != coverShown) {
                    val blurred = runCatching { GlowBackdrop.blur(File(folder, LockGlow.COVER_FILE).readBytes()) }.getOrNull()
                    if (blurred != null) {
                        backdrop.cover(blurred, SystemClock.uptimeMillis())
                        coverShown = loaded.cover
                    }
                }
            }
            pictureName = ""
        }

        private fun readTrack(file: File): Track? {
            if (!file.isFile) return null
            val json = JSONObject(file.readText())
            val source = json.optJSONArray("lines")
            val lines = ArrayList<LockGlowLyrics.Line>()
            for (i in 0 until (source?.length() ?: 0)) {
                val entry = source!!.optJSONArray(i) ?: continue
                val text = entry.optString(2).trim()
                if (text.isEmpty()) continue
                val timed = entry.optJSONArray(3)
                val words = if (timed != null && timed.length() > 0) {
                    Array(timed.length()) { w ->
                        val word = timed.optJSONArray(w)
                        longArrayOf(word?.optLong(0) ?: 0L, word?.optLong(1) ?: 0L, word?.optLong(2) ?: 0L, word?.optLong(3) ?: 0L)
                    }
                } else {
                    null
                }
                lines += LockGlowLyrics.Line(entry.optLong(0), entry.optLong(1), text, words)
            }
            val count = lines.size
            val cover = json.optString("cover")
            return Track(
                key = json.optString("key"),
                title = json.optString("title"),
                artist = json.optString("artist"),
                cover = cover,
                coverReady = cover.isNotEmpty() && cover == json.optString("want"),
                lyrics = json.optBoolean("lyrics", true) && json.optBoolean("synced") && count > 0,
                lines = lines,
            )
        }

        /** The user's picture for the screen this engine shows now, decoded to the surface size. */
        private fun currentPicture(): Bitmap? {
            val context = this@LockGlowWallpaperService
            val wanted = if (onLockScreen()) {
                LockGlow.lockPicture(context) ?: LockGlow.homePicture(context)
            } else {
                LockGlow.homePicture(context) ?: LockGlow.lockPicture(context)
            }
            val name = wanted?.let { it.name + ":" + it.lastModified() } ?: ""
            if (name == pictureName) return picture
            pictureName = name
            picture?.recycle()
            picture = wanted?.let { decodeFitting(it, max(width, 1), max(height, 1)) }
            return picture
        }

        private fun wantsGlow(now: Long): Boolean {
            // The wallpaper preview always shows the glow, so the lyrics style can be checked there.
            if (isPreview) return true
            val song = track ?: return false
            if (!enabled || song.title.isBlank() || !backdrop.ready || !onLockScreen()) return false
            // A question that stays unanswered means that the main process, and the music, stopped.
            if (playing) return stateAtMs >= askedAtMs || now - askedAtMs < ANSWER_MS
            return stoppedAtMs > 0L && now - stoppedAtMs < PAUSE_GRACE_MS
        }

        private fun requestFrame() {
            if (!visible) return
            handler.removeCallbacks(frame)
            handler.post(frame)
        }

        private fun draw() {
            handler.removeCallbacks(frame)
            val holder = surfaceHolder ?: return
            if (width <= 0 || height <= 0) return
            val now = SystemClock.elapsedRealtime()
            val uptime = SystemClock.uptimeMillis()
            val dt = if (lastFrameAt == 0L) 0f else min(0.1f, (uptime - lastFrameAt) / 1000f)
            lastFrameAt = uptime
            val target = if (wantsGlow(now)) 1f else 0f
            glow = if (target > glow) min(target, glow + dt / FADE_SECONDS) else max(target, glow - dt / FADE_SECONDS)
            val motion = motionAllowed(now)
            backdrop.advance(dt, playing && motion)

            var canvas: Canvas? = null
            try {
                canvas = if (Build.VERSION.SDK_INT >= 26 && !hardwareFailed) {
                    runCatching { holder.lockHardwareCanvas() }.getOrElse {
                        hardwareFailed = true
                        holder.lockCanvas()
                    }
                } else {
                    holder.lockCanvas()
                }
                if (canvas == null) return
                if (glow < 1f || !backdrop.ready) drawPicture(canvas)
                if (glow > 0f) drawGlow(canvas, glow, uptime, motion)
            } catch (error: Throwable) {
                Log.w(TAG, "frame not drawn", error)
            } finally {
                if (canvas != null) runCatching { holder.unlockCanvasAndPost(canvas) }
            }

            if (!visible) return
            val wait = nextFrameIn(now, fading = glow != target, coverBlending = backdrop.blending(uptime), motion)
            if (wait != LockGlowLyrics.RESTS) handler.postDelayed(frame, wait)
        }

        /** Milliseconds until the picture changes by itself, or [LockGlowLyrics.RESTS] when it does not. */
        private fun nextFrameIn(now: Long, fading: Boolean, coverBlending: Boolean, motion: Boolean): Long = when {
            fading -> FRAME_MS
            glow <= 0f -> LockGlowLyrics.RESTS
            coverBlending || textRestMs == 0L -> FRAME_MS
            // Fade back to the picture when the pause grace period ends.
            !playing -> if (stoppedAtMs > 0L) max(FRAME_MS, PAUSE_GRACE_MS - (now - stoppedAtMs)) else LockGlowLyrics.RESTS
            motion -> min(DRIFT_FRAME_MS, max(FRAME_MS, textRestMs))
            textRestMs == LockGlowLyrics.RESTS -> LockGlowLyrics.RESTS
            // The sung words keep lighting up while the backdrop holds still.
            else -> max(FRAME_MS, (textRestMs / speed).toLong())
        }

        /** Whether the backdrop drifts now. The system is asked at most every [STILL_READ_MS]. */
        private fun motionAllowed(now: Long): Boolean {
            if (now - stillReadAt >= STILL_READ_MS) {
                stillReadAt = now
                still = saving || !SpicyBackdrop.motion(this@LockGlowWallpaperService)
            }
            return !still
        }

        private fun drawPicture(canvas: Canvas) {
            val image = currentPicture()
            if (image == null) {
                canvas.drawColor(Color.rgb(16, 20, 24))
                return
            }
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(image, GlowBackdrop.crop(image, width, height, 1f), pictureBitmapPaint)
        }

        private fun drawGlow(canvas: Canvas, alpha: Float, uptime: Long, motion: Boolean) {
            backdrop.draw(canvas, width, height, alpha, uptime)
            if (dim > 0) {
                dimPaint.color = Color.argb((alpha * dim * 2.55f).toInt().coerceIn(0, 255), 0, 0, 0)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            }
            drawText(canvas, alpha, uptime, motion)
        }

        private fun drawText(canvas: Canvas, alpha: Float, uptime: Long, motion: Boolean) {
            val song = track
            lyrics.resize(width, height)
            lyrics.style(style)
            textRestMs = LockGlowLyrics.RESTS
            if (song == null) {
                // The wallpaper preview before any song has played shows where the lyrics go.
                if (isPreview) lyrics.drawTitle(canvas, alpha, "Your lyrics appear here", "Spoti", backdrop.accent)
                return
            }
            if (song.lyrics) {
                lyrics.setLines(song.key, song.lines)
                val at = lyricTime()
                textRestMs = when {
                    lyrics.draw(canvas, alpha, at, uptime, backdrop.accent, motion) -> 0L
                    playing -> lyrics.restAfter(at)
                    else -> LockGlowLyrics.RESTS
                }
                return
            }
            lyrics.drawTitle(canvas, alpha, song.title, song.artist, backdrop.accent)
        }

        /**
         * The lyric time now: the last reported position moved on by the time since and the play
         * speed, less the timing corrections (positive corrections show the lyrics later).
         */
        private fun lyricTime(): Long {
            val now = SystemClock.elapsedRealtime()
            val position = if (playing) positionMs + ((now - atMs) * speed).toLong() else positionMs
            return position - appOffsetMs - offsetMs
        }
    }

    private companion object {
        const val TAG = "LockGlow"
        const val FRAME_MS = 33L

        /** Between two frames in which only the backdrop drifts, as on the lyrics screen. */
        const val DRIFT_FRAME_MS = 50L

        /** How long the answer to "should visuals hold still" is reused. */
        const val STILL_READ_MS = 2_000L

        /** How long the main process has to answer before its music counts as stopped. */
        const val ANSWER_MS = 3_000L
        const val FADE_SECONDS = 0.6f

        /** How long the glow stays after the music pauses before the user's picture returns. */
        const val PAUSE_GRACE_MS = 8_000L

        /** Decodes [file] at the smallest power-of-two size that still covers the surface. */
        fun decodeFitting(file: File, width: Int, height: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) sample *= 2
            return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }

    }
}
