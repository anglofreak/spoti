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
package com.music.spotui.orpheon

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.music.spotui.stream.Lang

/**
 * Covers a verification page while the page itself shows nothing: with a spinner while the check
 * runs, and with what happened and another try when it failed. A check page draws only its widget,
 * and the widget draws nothing unless it waits for the listener.
 */
@SuppressLint("ViewConstructor")
internal class CheckCover(context: Context, background: Int, onRetry: () -> Unit) : FrameLayout(context) {
    private val spinner = ProgressBar(context).apply {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
    }
    private val code = text(13f, Color.parseColor("#B3FFFFFF"))
    private val failure = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(text(17f, Color.WHITE).apply { text = Lang.t("Browser check didn't finish"); typeface = Typeface.DEFAULT_BOLD })
        addView(code, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
        addView(
            text(15f, Color.BLACK).apply {
                text = Lang.t("Try again")
                typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(48)
                setPadding(dp(28), 0, dp(28), 0)
                this.background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(24).toFloat() }
                isFocusable = true
                setOnClickListener { onRetry() }
            },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(20) },
        )
    }

    init {
        setBackgroundColor(background)
        isClickable = true
        addView(spinner, LayoutParams(dp(40), dp(40), Gravity.CENTER))
        addView(failure, LayoutParams(WRAP, WRAP, Gravity.CENTER))
    }

    /** Shows that the check runs. */
    fun showRunning() {
        visibility = View.VISIBLE
        spinner.visibility = View.VISIBLE
        failure.visibility = View.GONE
    }

    /** Shows that the check failed; [reason] is the widget's own code for it, or empty. */
    fun showFailure(reason: String) {
        visibility = View.VISIBLE
        spinner.visibility = View.GONE
        failure.visibility = View.VISIBLE
        code.text = reason
        code.visibility = if (reason.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Uncovers the page. */
    fun showPage() {
        visibility = View.GONE
    }

    private fun text(size: Float, color: Int) = TextView(context).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        gravity = Gravity.CENTER
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        /** Tells whether a page shows anything: a text, or an element of a visible size. */
        const val SHOWS_SOMETHING_JS = """
(function () {
  var body = document.body;
  if (!body) return false;
  if ((body.innerText || '').trim().length > 0) return true;
  var all = body.getElementsByTagName('*');
  for (var i = 0; i < all.length && i < 500; i++) {
    if (all[i].childElementCount > 0) continue;
    var box = all[i].getBoundingClientRect();
    if (box.width >= 20 && box.height >= 20 && getComputedStyle(all[i]).visibility !== 'hidden') return true;
  }
  return false;
})()
"""
    }
}
