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

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.music.spotui.library.FollowedArtists
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.ZiroTextPrimary
import kotlinx.coroutines.Job

/**
 * The button Follow or Following of an artist for a page that is made of views; [FollowPill] is the
 * same button in Compose. It always shows the shared state of [FollowedArtists]. A list may give it
 * another artist with [show] at any time.
 */
class FollowButton(context: Context) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val label = TextView(context)

    private var artistId = ""
    private var artistName = ""

    /** Brings changes to the button while it is on the screen. */
    private var watching: Job? = null

    init {
        val colour = ZiroTextPrimary
        label.gravity = Gravity.CENTER
        label.maxLines = 1
        label.minHeight = px(32f)
        label.setPadding(px(16f), 0, px(16f), 0)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        label.setTextColor(colour.toArgb())
        label.typeface = AppFonts.face(context, 700)
        label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        label.background = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = 100 * density
            setStroke(px(1f), colour.copy(alpha = FOLLOW_OUTLINE).toArgb())
        }
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        minimumHeight = px(48f)
        setOnClickListener { FollowedArtists.set(context, artistId, artistName, !FollowedArtists.follows(artistId)) }
    }

    /** Makes this the button of the artist [name]. */
    fun show(artistId: String, name: String) {
        this.artistId = artistId
        artistName = name
        following(FollowedArtists.follows(artistId))
        if (isAttachedToWindow) watch()
    }

    private fun following(follows: Boolean) {
        label.text = Lang.t(if (follows) "Following" else "Follow")
        contentDescription = Lang.format(if (follows) "Unfollow {}" else "Follow {}", artistName)
    }

    private fun watch() {
        watching?.cancel()
        watching = FollowedArtists.watch(artistId, ::following)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        watch()
    }

    override fun onDetachedFromWindow() {
        watching?.cancel()
        watching = null
        super.onDetachedFromWindow()
    }

    /** The pill shrinks and its text dims while it is pressed, as in Compose. */
    override fun setPressed(pressed: Boolean) {
        if (pressed != isPressed) {
            val size = if (pressed) 0.9f else 1f
            label.animate().scaleX(size).scaleY(size).setDuration(PRESS_MS.toLong()).start()
            label.setTextColor(ZiroTextPrimary.copy(alpha = if (pressed) 0.6f else 1f).toArgb())
        }
        super.setPressed(pressed)
    }

    /** Read out as a button. */
    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    private fun px(dp: Float): Int = Math.round(dp * density)
}
