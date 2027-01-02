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

package com.music.spotui.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.music.spotui.stream.PlaybackSwipe
import kotlinx.coroutines.CoroutineScope

/**
 * What [SongSwipeRow] is for lists made of views, such as those of an opened search: a swipe to the
 * right moves [row] aside, uncovers the green strip and adds the row's song to the queue. The rules
 * of the gesture are those of [QueueSwipe].
 */
class QueueSwipeView(context: Context, val row: View) : FrameLayout(context) {
    private val swipe = QueueSwipe(::follow)
    private val scope = CoroutineScope(AndroidUiDispatcher.Main)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val glyphSize = 24f * resources.displayMetrics.density
    private var onAddToQueue: Runnable? = null

    /** The finger that may move the row, or -1 when this touch belongs to somebody else. */
    private var finger = -1
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f

    init {
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** Has a swipe run [action]. Without one, as for an artist or an album, the row stays where it is. */
    fun onAddToQueue(action: Runnable?) {
        onAddToQueue = action
    }

    /** Puts the row back at once. The list calls it when the view gets another row to show. */
    fun reset() {
        finger = -1
        swipe.reset()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        reset()
    }

    /** Takes the touch from the row once it is a swipe; until then the row sees it as before. */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finger = if (onAddToQueue == null) -1 else event.getPointerId(0)
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val at = event.findPointerIndex(finger).takeIf { finger >= 0 && it >= 0 } ?: return false
                val moved = event.getX(at) - downX
                when (QueueSwipe.decide(moved, event.getY(at) - downY, slop)) {
                    QueueSwipe.Start.WAIT -> Unit
                    QueueSwipe.Start.LIST -> finger = -1
                    QueueSwipe.Start.ROW -> {
                        parent.requestDisallowInterceptTouchEvent(true)
                        lastX = event.getX(at)
                        swipe.start(width, moved - slop)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finger = -1
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility") // The row in this view takes the taps.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val at = event.findPointerIndex(finger)
        if (finger < 0 || at < 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val x = event.getX(at)
                if (swipe.move(x - lastX)) tick(this)
                lastX = x
            }
            MotionEvent.ACTION_UP -> letGo(completed = true)
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == at) letGo(completed = true)
            MotionEvent.ACTION_CANCEL -> letGo(completed = false)
        }
        return true
    }

    private fun letGo(completed: Boolean) {
        finger = -1
        swipe.release(scope, completed) {
            onAddToQueue?.run()
            PlaybackSwipe.accepted()
        }
    }

    private fun follow() {
        row.translationX = swipe.offset
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (swipe.offset > 0f) {
            canvas.save()
            canvas.clipRect(0f, 0f, swipe.offset, height.toFloat())
            canvas.drawColor(QueueStripColor.toArgb())
            // The mark moves from the edge of the row to the middle of the fully opened strip.
            canvas.translate(swipe.offset / swipe.limit * (swipe.limit - glyphSize) / 2f, (height - glyphSize) / 2f)
            canvas.drawGlyph(MenuGlyphs.AddToQueue, glyphSize)
            canvas.restore()
        }
        super.dispatchDraw(canvas)
    }
}

/** Draws [glyph], one of [MenuGlyphs], in black and [size] pixels large. */
private fun Canvas.drawGlyph(glyph: ImageVector, size: Float) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    scale(size / glyph.viewportWidth, size / glyph.viewportHeight)
    for (part in glyph.root) {
        if (part !is VectorPath) continue
        paint.style = if (part.fill != null) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = part.strokeLineWidth
        drawPath(part.pathData.toPath().asAndroidPath(), paint)
    }
}
