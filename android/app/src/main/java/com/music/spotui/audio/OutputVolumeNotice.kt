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
package com.music.spotui.audio

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * A small panel at the top of the screen that shows the volume of a Cast speaker or a DAC while the
 * volume keys change it. The system volume panel shows the phone's own volume, which the keys do not
 * change then (see [OutputVolume]).
 *
 * A key goes to the window that has the focus. Android 13 and later change the phone's own volume when
 * that window does not take it, so every window that stays open while music plays asks [onKey].
 */
object OutputVolumeNotice {

    private const val SHOW_MS = 1_600L

    private val main = Handler(Looper.getMainLooper())
    private var popup: WeakReference<PopupWindow>? = null
    private var shownIn: WeakReference<Window>? = null
    private var label: WeakReference<TextView>? = null
    private var bar: WeakReference<ProgressBar>? = null
    private val hide = Runnable { popup?.get()?.let { runCatching { it.dismiss() } } }

    /** Takes [event] when it is a volume key and [window] is shown while such an output plays. */
    @JvmStatic
    fun onKey(window: Window, event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (!OutputVolume.isActive) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            OutputVolume.adjust(event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            show(window)
        }
        return true
    }

    /** Shows or refreshes the panel over [window]. */
    private fun show(window: Window) {
        val name = OutputVolume.name ?: return
        val percent = Math.round(OutputVolume.level * 100f)
        val text = "$name · $percent%"
        val existing = popup?.get()
        if (existing != null && existing.isShowing && shownIn?.get() === window) {
            label?.get()?.text = text
            bar?.get()?.progress = percent
        } else {
            existing?.let { runCatching { it.dismiss() } }
            val context: Context = window.context
            val density = context.resources.displayMetrics.density
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((18 * density).toInt(), (12 * density).toInt(), (18 * density).toInt(), (14 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(0xF0202B2F.toInt())
                    cornerRadius = 22 * density
                }
            }
            val title = TextView(context).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 14f
                maxLines = 1
            }
            val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                this.progress = percent
                progressTintList = android.content.res.ColorStateList.valueOf(0xFF1ED760.toInt())
            }
            panel.addView(title)
            panel.addView(progress, LinearLayout.LayoutParams((220 * density).toInt(), (10 * density).toInt()).apply {
                topMargin = (8 * density).toInt()
            })
            val shown = PopupWindow(panel, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false)
            shown.isTouchable = false
            runCatching {
                shown.showAtLocation(window.decorView, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, (56 * density).toInt())
            }
            popup = WeakReference(shown)
            shownIn = WeakReference(window)
            label = WeakReference(title)
            bar = WeakReference(progress)
        }
        main.removeCallbacks(hide)
        main.postDelayed(hide, SHOW_MS)
    }
}
