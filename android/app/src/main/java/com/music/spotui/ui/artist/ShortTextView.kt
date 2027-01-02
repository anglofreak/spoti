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
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.util.TypedValue
import android.view.View
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppFonts

/**
 * The first three lines of a long [text], which end with "see more" when there is more of it. The
 * card "About" of an artist's page shows the same in Compose. A screen reader reads all of the text.
 */
class ShortTextView(context: Context, text: String, colour: Int, private val strong: Int) : View(context) {
    private val whole = text.trim().replace(BLANK_LINES, "\n")
    private val more = Lang.t("see more")
    private val bold: Typeface = AppFonts.face(context, 700)
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        color = colour
        textSize = sp(13f)
        typeface = AppFonts.face(context, 400)
    }
    private var lines: StaticLayout? = null

    init {
        Lang.describe(this, Lang.name(text))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val laid = lines?.takeIf { it.width == width } ?: shorten(width).also { lines = it }
        setMeasuredDimension(width, laid.height)
    }

    override fun onDraw(canvas: Canvas) {
        lines?.draw(canvas)
    }

    /** As much of the text as stands in three lines of [width] together with "see more", or all of it. */
    private fun shorten(width: Int): StaticLayout {
        // Three lines never hold more than this, so a long text is not laid out as a whole.
        val start = whole.take(LONGEST_START)
        val laid = lay(start, width)
        if (laid.lineCount <= LINES && start.length == whole.length) return laid
        var end = if (laid.lineCount > LINES) laid.getLineEnd(LINES - 1) else start.length
        var shown = lay(upTo(end), width)
        while (end > 0 && shown.lineCount > LINES) {
            end = (end - 3).coerceAtLeast(0)
            shown = lay(upTo(end), width)
        }
        return shown
    }

    private fun upTo(end: Int): CharSequence = SpannableStringBuilder(whole.take(end).trimEnd(' ', ',', '.', '\n')).append("… ").apply {
        val from = length
        append(more)
        setSpan(Strong(strong, bold), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun lay(text: CharSequence, width: Int): StaticLayout {
        val natural = paint.fontMetrics.run { descent - ascent }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing((sp(17.7f) - natural).coerceAtLeast(0f), 1f)
            .build()
    }

    private fun sp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    /** The colour and the weight of "see more". */
    private class Strong(private val colour: Int, private val face: Typeface) : CharacterStyle() {
        override fun updateDrawState(paint: TextPaint) {
            paint.color = colour
            paint.typeface = face
        }
    }

    private companion object {
        const val LINES = 3
        const val LONGEST_START = 600
        val BLANK_LINES = Regex("\\s*\\n\\s*")
    }
}
