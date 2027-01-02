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
package com.music.spotui.alarm

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.music.spotui.ui.window.drawBehindSystemBars

/**
 * The page of the ringing alarm: the time, the song, Snooze and Stop. It stands above the lock screen
 * and is made of plain views, because it has to open before the phone was unlocked and at once.
 */
class AlarmPage : Activity() {
    private var song: TextView? = null
    private val follow: () -> Unit = { show() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.drawBehindSystemBars()
        // The volume keys change what is heard here.
        volumeControlStream = android.media.AudioManager.STREAM_ALARM
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContentView(page())
    }

    override fun onStart() {
        super.onStart()
        isOpen = true
        AlarmService.listeners += follow
        if (AlarmStore.state(this).ringing == 0L) {
            finish()
            return
        }
        // Where the service was not allowed to start from the background, it is now.
        if (AlarmService.current == null) MusicAlarm.check(this)
        show()
    }

    override fun onStop() {
        AlarmService.listeners -= follow
        isOpen = false
        AlarmService.leaveSoon(this)
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        setContentView(page())
        show()
    }

    private fun show() {
        val service = AlarmService.current
        if (service == null && AlarmStore.state(this).ringing == 0L) {
            finish()
            return
        }
        service?.pageOpened()
        song?.text = service?.song.orEmpty()
    }

    private fun answer(action: String) {
        AlarmService.answer(this, action)
        finish()
    }

    private fun page(): View {
        val words = AlarmStore.words(this)
        val wide = resources.configuration.run { screenWidthDp > screenHeightDp }
        val name = text(words.alarm, 17f, 0.7f)
        val clock = TextClock(this).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            // The size follows the window and not the size of the text in the system, so it always fits.
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (wide) 76f else 96f)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        song = text("", 16f, 0.85f).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(name)
            addView(clock)
            addView(song, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        }
        val snooze = button(words.snooze, filled = true, words.accent) { answer(AlarmService.SNOOZE) }
        val stop = button(words.stop, filled = false, words.accent) { answer(AlarmService.STOP) }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(snooze, LinearLayout.LayoutParams(-1, -2))
            addView(stop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        }
        val both = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            if (wide) {
                addView(top, LinearLayout.LayoutParams(0, -1, 1f))
                addView(buttons, LinearLayout.LayoutParams(0, -1, 1f))
            } else {
                addView(top, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(buttons, LinearLayout.LayoutParams(-1, -2))
            }
        }
        return FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ColorUtils.blendARGB(NIGHT, words.accent, 0.22f), NIGHT),
            )
            addView(both, FrameLayout.LayoutParams(if (wide) -1 else -1, -1, Gravity.CENTER))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                // On a tablet the buttons stay as wide as on a phone.
                val spare = ((resources.displayMetrics.widthPixels - bars.left - bars.right - dp(if (wide) 760 else 420)) / 2).coerceAtLeast(dp(28))
                view.setPadding(bars.left + spare, bars.top + dp(16), bars.right + spare, bars.bottom + dp(if (wide) 16 else 36))
                insets
            }
        }
    }

    private fun text(value: String, size: Float, alpha: Float) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(ColorUtils.setAlphaComponent(Color.WHITE, (alpha * 255).toInt()))
        gravity = Gravity.CENTER
    }

    private fun button(label: String, filled: Boolean, accent: Int, press: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        maxLines = 2
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, buttonText(label))
        setTextColor(if (filled && ColorUtils.calculateLuminance(accent) > 0.3) Color.BLACK else Color.WHITE)
        minHeight = dp(64)
        setPadding(dp(20), dp(12), dp(20), dp(12))
        val shape = GradientDrawable().apply {
            cornerRadius = dp(34).toFloat()
            setColor(if (filled) accent else ColorUtils.setAlphaComponent(Color.WHITE, 36))
        }
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(Color.WHITE, 70)), shape, null)
        ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        })
        setOnClickListener { press() }
    }

    /** The size of the text on a button, smaller where a word would not fit beside the edges. In a low window it stays on one line. */
    private fun TextView.buttonText(label: String): Float {
        val window = resources.configuration
        val low = window.screenHeightDp < LOW
        val whole = if (window.screenWidthDp > window.screenHeightDp) minOf(window.screenWidthDp - 56, 760) / 2 else minOf(window.screenWidthDp - 56, 420)
        val wanted = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 19f, resources.displayMetrics)
        paint.textSize = wanted
        val widest = (if (low) listOf(label) else label.split(' ')).maxOf(paint::measureText)
        return wanted * minOf(1f, dp(whole - 44) / widest)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        internal var isOpen = false
            private set
        /** The height of a window, in dp, that has no room for two lines on a button. */
        private const val LOW = 400
        private const val NIGHT = 0xFF0B0B12.toInt()

        fun intent(context: Context): Intent = Intent(context, AlarmPage::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        /** Opens the page when the app is opened while the alarm rings. */
        fun openIfRinging(context: Context) {
            if (AlarmStore.exists(context) && AlarmStore.state(context).ringing != 0L) context.startActivity(intent(context))
        }
    }
}
