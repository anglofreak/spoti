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

package com.music.spotui.preview

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.SurfaceHolder
import com.music.spotui.ui.components.FRAME_STEP_MS
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * A Canvas video as the small moving picture on an artist's previews card.
 *
 * The video is decoded once, faster than it plays, and its pictures are written to a file in the
 * cache at the size of the card, one after the other in the pace of the video. The card then shows
 * them from that file, one at a time, on a surface of its own. So neither a decoder nor a player exists while the card
 * moves, and the pictures take up no memory beyond the one that is shown and the one that comes next.
 */
internal class CanvasLoop private constructor(private val context: Context, private val url: String, private val width: Int, private val height: Int) {
    private val pictureBytes = width * height * 2
    private val folder = File(context.cacheDir, FOLDER)
    private val whole = File(folder, "%08x-%dx%d".format(url.hashCode(), width, height))
    private var file: RandomAccessFile? = null

    /** The pictures written so far, and whether these are all. */
    @Volatile
    private var ready = 0

    @Volatile
    private var complete = false

    /** How long each picture is shown, in milliseconds. It is known once the second one was decoded. */
    @Volatile
    var periodMs = FRAME_STEP_MS
        private set

    private val buffer = ByteBuffer.allocateDirect(pictureBytes).order(ByteOrder.nativeOrder())
    private var shown = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
    private var next = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)

    /** Opens the pictures of an earlier visit. Returns false when there are none and [decode] has to make them. */
    private fun openWhole(): Boolean {
        val length = whole.length()
        if (length < pictureBytes || length % pictureBytes != PERIOD_BYTES) return false
        whole.setLastModified(System.currentTimeMillis())
        val pictures = RandomAccessFile(whole, "r")
        file = pictures
        pictures.seek(length - PERIOD_BYTES)
        periodMs = pictures.readLong().coerceAtLeast(FRAME_STEP_MS)
        ready = (length / pictureBytes).toInt()
        complete = true
        return true
    }

    /**
     * Makes the pictures and returns when all of them are written; [picture] can show the first ones
     * long before. With [firstOnly] it stops after the first, for a phone on which nothing shall move.
     */
    suspend fun decode(firstOnly: Boolean): Unit = withContext(Dispatchers.IO) {
        if (openWhole()) return@withContext
        folder.mkdirs()
        val part = File.createTempFile("part-", null, folder)
        try {
            val out = RandomAccessFile(part, "rw")
            file = out
            val bytes = ByteBuffer.allocateDirect(pictureBytes).order(ByteOrder.nativeOrder())
            var began = -1L
            CanvasReader(context, url).read(width, height) { pixels, atMs ->
                if (began < 0L) began = atMs
                if (ready == 1) periodMs = maxOf(periodMs, atMs - began)
                // A video with more pictures than the app draws in a second leaves some out.
                val step = ((atMs - began + periodMs / 2) / periodMs).toInt()
                while (ready <= step && ready < MOST_PICTURES) {
                    bytes.clear()
                    bytes.asShortBuffer().put(pixels)
                    out.channel.write(bytes, ready.toLong() * pictureBytes)
                    ready++
                }
                !firstOnly && ready < MOST_PICTURES
            }
            complete = ready > 0
            out.seek(ready.toLong() * pictureBytes)
            out.writeLong(periodMs)
            if (complete && !firstOnly && part.renameTo(whole)) trim() else part.delete()
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    /** Deletes the files that were not used for the longest time. */
    private fun trim() {
        var room = MOST_BYTES
        folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEach {
            room -= it.length()
            if (room < 0 && it != whole) it.delete()
        }
    }

    /** [read], away from the caller's thread. */
    suspend fun picture(step: Long): Bitmap? = withContext(Dispatchers.IO) { read(step) }

    /**
     * The picture of the step [step] since the start, over and over, or null when it is not there yet.
     * It stays unchanged until the call after the next one.
     */
    private fun read(step: Long): Bitmap? {
        val count = ready
        if (count == 0 || (!complete && step >= count)) return null
        buffer.clear()
        val from = step % count * pictureBytes
        val channel = file?.channel ?: return null
        while (buffer.hasRemaining()) if (channel.read(buffer, from + buffer.position()) < 0) return null
        buffer.flip()
        next.copyPixelsFromBuffer(buffer)
        return next.also {
            next = shown
            shown = it
        }
    }

    /** The picture that was read last. */
    val last: Bitmap? get() = shown.takeIf { ready > 0 }

    /**
     * Shows the pictures on [surface] in their pace until it is cancelled. It begins with the step in [at]
     * and keeps count there, so that the next call goes on from the same place. [onFirst] is called when
     * the surface has its first picture. One thread does all of it: a coroutine that waits for each
     * picture anew would cost more time than the pictures.
     */
    suspend fun show(surface: SurfaceHolder, at: LongArray, onFirst: () -> Unit): Unit = withContext(Dispatchers.IO) {
        var due = SystemClock.uptimeMillis()
        var told = false
        while (isActive) {
            // Until the decoder has made the next picture, the video waits for it.
            if (read(at[0])?.let { put(surface, it) } == true) {
                at[0]++
                if (!told) onFirst()
                told = true
            }
            val now = SystemClock.uptimeMillis()
            due = maxOf(due + periodMs, now)
            Thread.sleep(due - now)
        }
    }

    /** Returns false when [surface] is gone or not there yet. */
    private fun put(surface: SurfaceHolder, picture: Bitmap): Boolean {
        val canvas = surface.lockCanvas() ?: return false
        try {
            canvas.drawBitmap(picture, 0f, 0f, null)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        return true
    }

    fun close() {
        runCatching { file?.close() }
        file = null
    }

    companion object {
        private const val TAG = "SpotishitPreview"
        private const val FOLDER = "canvas-cards"

        /** Longer videos start again after this many pictures, about nine seconds. */
        private const val MOST_PICTURES = 272

        /** The length of [periodMs] at the end of the file. */
        private const val PERIOD_BYTES = 8L
        private const val MOST_BYTES = 16L * 1024 * 1024

        /** The widest picture kept, in pixels; a sharper one would not be told apart at the size of the card. */
        private const val WIDEST = 72

        /** The size of the pictures for a card of [width] x [height] pixels. */
        fun pictureSize(width: Int, height: Int): Size {
            val narrow = minOf(width, WIDEST)
            return Size(narrow, (height.toFloat() * narrow / width).toInt().coerceAtLeast(1))
        }

        /**
         * Opens the moving picture of [url] for a card of [width] x [height] pixels, gives it to [use] and
         * lets go of everything when that returns or is cancelled.
         */
        suspend fun play(context: Context, url: String, width: Int, height: Int, use: suspend (CanvasLoop) -> Unit) {
            val size = pictureSize(width, height)
            val loop = CanvasLoop(context.applicationContext, url, size.width, size.height)
            try {
                use(loop)
            } finally {
                loop.close()
            }
        }

        /** Notes that a video could not be read; the card then keeps the cover. */
        fun failed(error: Throwable) {
            Log.i(TAG, "canvas for the card unavailable: ${error.javaClass.simpleName}")
        }
    }
}
