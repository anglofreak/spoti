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
package com.music.spotui.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.music.spotui.R
import com.music.spotui.lyrics.studio.StudioPrefs
import java.io.File
import java.io.FileOutputStream

/**
 * Pure layout rules for the square Lyrics card: text direction detection and iterative font sizing
 * so one to five lines fit comfortably in the card without overflowing.
 */
object LyricsCardLayout {
    const val CARD_WIDTH = 1080
    const val CARD_HEIGHT = 1080
    const val MARGIN = 49f
    const val MAX_FONT_PX = 184f
    const val MIN_FONT_PX = 36f
    const val FONT_STEP_PX = 4f
    const val LINE_SPACING_MULT = 1.15f

    /** Returns true when the first strong directional character in [text] is right-to-left. */
    fun isRtl(text: String): Boolean {
        for (ch in text) {
            when (Character.getDirectionality(ch)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE -> return true
                Character.DIRECTIONALITY_LEFT_TO_RIGHT,
                Character.DIRECTIONALITY_LEFT_TO_RIGHT_EMBEDDING,
                Character.DIRECTIONALITY_LEFT_TO_RIGHT_OVERRIDE -> return false
            }
        }
        return false
    }

    /**
     * Picks the largest font size between [MIN_FONT_PX] and [MAX_FONT_PX] (stepping by
     * [FONT_STEP_PX]) whose measured height fits within [maxHeightPx].
     */
    fun fitFontSize(maxHeightPx: Int, measureHeight: (Float) -> Int): Float {
        var size = MAX_FONT_PX
        while (size > MIN_FONT_PX) {
            if (measureHeight(size) <= maxHeightPx) return size
            size -= FONT_STEP_PX
        }
        return MIN_FONT_PX
    }

    /** Where a text of [contentHeight] begins between [top] and [bottom]: nearer to the top, under the name of the song. */
    fun bodyTop(top: Float, bottom: Float, contentHeight: Int): Float =
        top + ((bottom - top) - contentHeight).coerceAtLeast(0f) * 0.3f
}

/**
 * Manages the shared `cache/lyric-cards` folder exposed by `lyric_share_paths.xml`. Only the
 * newest exported card or video is kept so cached shares never accumulate.
 */
object ShareCache {
    private const val FOLDER = "lyric-cards"

    fun directory(context: Context): File =
        File(context.applicationContext.cacheDir, FOLDER).apply { mkdirs() }

    /** Removes older cached share files, optionally keeping [keep]. */
    fun keepOnly(context: Context, keep: File? = null) {
        val dir = directory(context)
        dir.listFiles()?.forEach { file ->
            if (keep == null || file.absolutePath != keep.absolutePath) {
                file.delete()
            }
        }
    }

    /** Writes [bitmap] as a PNG into the cache folder, removing older files, and returns its URI. */
    fun writeImage(context: Context, bitmap: Bitmap, prefix: String = "share"): Pair<File, Uri> {
        val app = context.applicationContext
        val dir = directory(app)
        val file = File(dir, "$prefix-${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                error("Could not write share image")
            }
        }
        keepOnly(app, keep = file)
        return file to uriFor(app, file)
    }

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context.applicationContext, "${context.applicationContext.packageName}.lyricshare", file)
}

/**
 * Draws shareable Song (upright 9:16) and Lyrics (square 1:1) cards to bitmaps using the
 * existing Spotishit launcher mark and the listener's chosen lyrics font.
 */
object ShareCardRenderer {
    private const val DEFAULT_CARD_COLOR = 0xFF6B1D29.toInt()
    private const val SONG_WIDTH = 1080
    private const val SONG_HEIGHT = 1920

    /** Extracts a rich dark card background colour from [cover] suitable for white text. */
    fun cardColorFrom(cover: Bitmap?): Int {
        if (cover == null || cover.isRecycled) return DEFAULT_CARD_COLOR
        val swatch = runCatching {
            val palette = Palette.from(cover).maximumColorCount(16).generate()
            palette.darkVibrantSwatch ?: palette.vibrantSwatch ?: palette.dominantSwatch ?: palette.mutedSwatch
        }.getOrNull() ?: return DEFAULT_CARD_COLOR
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(swatch.rgb, hsl)
        if (hsl[1] > 0.08f) hsl[1] = hsl[1].coerceIn(0.35f, 0.78f)
        hsl[2] = hsl[2].coerceIn(0.20f, 0.34f)
        return ColorUtils.HSLToColor(hsl)
    }

    /** The colours offered for the Lyrics card: that of the cover, a darker one and two pale ones. */
    fun lyricsColors(coverColor: Int): List<Int> {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(coverColor, hsl)
        fun tint(saturation: Float, lightness: Float) = ColorUtils.HSLToColor(floatArrayOf(hsl[0], minOf(hsl[1], saturation), lightness))
        return listOf(coverColor, tint(1f, hsl[2] * 0.5f), tint(0.3f, 0.52f), tint(0.3f, 0.78f))
    }

    /** White, or black on a pale [color]. */
    fun inkOn(color: Int): Int = if (ColorUtils.calculateLuminance(color) > 0.4) 0xFF161616.toInt() else Color.WHITE

    /** Produces the darker inner panel shade for the Song card from [baseColor]. */
    fun innerPanelColor(baseColor: Int, background: CardBackground): Int {
        if (background == CardBackground.BLACK) return 0xFF1A1A1A.toInt()
        if (background == CardBackground.PAPER) return 0xFFF6F1E3.toInt()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(baseColor, hsl)
        hsl[2] = (hsl[2] * 0.42f).coerceIn(0.06f, 0.14f)
        return ColorUtils.HSLToColor(hsl)
    }

    /**
     * Renders the square Lyrics card (1080x1080) with cover, title, "Song · Artist", up to five
     * lines in the listener's lyrics font, and the Spotishit mark.
     */
    fun renderLyricsCard(
        context: Context,
        lines: List<String>,
        title: String,
        artist: String,
        songLabel: String,
        cover: Bitmap?,
        baseColor: Int,
        font: Int,
        fontAdded: String = "",
    ): Bitmap {
        val width = LyricsCardLayout.CARD_WIDTH
        val height = LyricsCardLayout.CARD_HEIGHT
        val margin = LyricsCardLayout.MARGIN
        val card = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // From the colour at the top left to a lighter one at the bottom right.
        val ink = inkOn(baseColor)
        paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            baseColor, lighter(baseColor),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        val joined = lines.joinToString("\n")
        val rtl = LyricsCardLayout.isRtl(joined)

        // Header: rounded cover square + title + "Song · Artist".
        val thumb = 97f
        val thumbLeft = if (rtl) width - margin - thumb else margin
        if (cover != null && !cover.isRecycled) {
            val box = RectF(thumbLeft, margin, thumbLeft + thumb, margin + thumb)
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(box, 12f, 12f, Path.Direction.CW) })
            canvas.drawBitmap(cover, cropSquare(cover), box, paint)
            canvas.restore()
        } else {
            paint.color = 0x33FFFFFF
            canvas.drawRoundRect(RectF(thumbLeft, margin, thumbLeft + thumb, margin + thumb), 12f, 12f, paint)
        }

        val headerGap = 38f
        val headWidth = width - margin * 2 - thumb - headerGap
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textSize = 36f
            typeface = StudioPrefs.typeface(context, StudioPrefs.FONT_LYRICS, true)
            textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        }
        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(ink, 0xD9)
            textSize = 34f
            typeface = StudioPrefs.typeface(context, StudioPrefs.FONT_LYRICS, false)
            textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        }
        val textAnchorX = if (rtl) thumbLeft - headerGap else thumbLeft + thumb + headerGap
        val midY = margin + thumb / 2f
        val subtitleText = listOf(songLabel, artist).filter { it.isNotBlank() }.joinToString(" · ")
        canvas.drawText(
            TextUtils.ellipsize(title, titlePaint, headWidth, TextUtils.TruncateAt.END).toString(),
            textAnchorX, midY - 11f, titlePaint,
        )
        canvas.drawText(
            TextUtils.ellipsize(subtitleText, subPaint, headWidth, TextUtils.TruncateAt.END).toString(),
            textAnchorX, midY + 34f, subPaint,
        )

        // Lyrics body in the listener's chosen lyrics typeface, as large as it fits without a word being cut in two.
        val bodyWidth = (width - margin * 2).toInt()
        val bodyTop = margin + thumb + 58f
        val bodyBottom = height - margin - FOOTER_LOGO - 48f
        val availableHeight = (bodyBottom - bodyTop).toInt()

        val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            typeface = StudioPrefs.typeface(context, font, true, fontAdded)
        }
        val words = joined.split(' ', '\n')
        lyricPaint.textSize = LyricsCardLayout.fitFontSize(availableHeight) { candidate ->
            lyricPaint.textSize = candidate
            if (words.any { lyricPaint.measureText(it) > bodyWidth }) Int.MAX_VALUE else buildLayout(joined, lyricPaint, bodyWidth, rtl).height
        }
        val layout = buildLayout(joined, lyricPaint, bodyWidth, rtl)
        canvas.save()
        canvas.translate(margin, LyricsCardLayout.bodyTop(bodyTop, bodyBottom, layout.height))
        layout.draw(canvas)
        canvas.restore()

        // Footer: Spotishit logo mark + "Spotishit".
        drawBrandFooter(context, canvas, margin, height - margin, width.toFloat(), rtl, FOOTER_LOGO, textSize = 36f, ink)
        return card
    }

    /**
     * Renders the upright 9:16 Song card (1080x1920) with the chosen [background], inner tinted
     * panel, square cover artwork, title, subtitle, and Spotishit mark.
     */
    fun renderSongCard(
        context: Context,
        title: String,
        subtitle: String,
        cover: Bitmap?,
        baseColor: Int,
        background: CardBackground,
    ): Bitmap {
        val width = SONG_WIDTH
        val height = SONG_HEIGHT
        val card = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        when (background) {
            CardBackground.COLOR -> {
                card.eraseColor(baseColor)
            }
            CardBackground.GRADIENT -> {
                card.eraseColor(0xFF0E0E0E.toInt())
                paint.shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    intArrayOf(baseColor, 0xFF0E0E0E.toInt()),
                    floatArrayOf(0f, 0.85f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
                paint.shader = null
            }
            CardBackground.BLACK -> {
                card.eraseColor(0xFF101010.toInt())
            }
            CardBackground.PAPER -> SharePaper.draw(canvas, width.toFloat(), height.toFloat())
        }

        // The panel in the middle, in the proportions of the official app's card, where 1080 pixels are 207 dp.
        val pad = 42f
        val coverSize = width - 2 * (63f + pad)
        val panel = RectF(0f, 0f, coverSize + pad * 2, pad + coverSize + 381f).apply { offset((width - width()) / 2, (height - height()) / 2) }
        val paper = background == CardBackground.PAPER
        val ink = if (paper) 0xFF1B1B1B.toInt() else Color.WHITE
        canvas.save()
        if (paper) {
            canvas.rotate(-6f, width / 2f, height / 2f)
            canvas.scale(0.88f, 0.88f, width / 2f, height / 2f)
            paint.setShadowLayer(36f, 0f, 14f, 0x59000000)
        }
        paint.color = innerPanelColor(baseColor, background)
        canvas.drawRoundRect(panel, 42f, 42f, paint)
        paint.clearShadowLayer()

        // Cover artwork.
        val coverRect = RectF(panel.left + pad, panel.top + pad, panel.right - pad, panel.top + pad + coverSize)
        if (cover != null && !cover.isRecycled) {
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(coverRect, 21f, 21f, Path.Direction.CW) })
            canvas.drawBitmap(cover, cropSquare(cover), coverRect, paint)
            canvas.restore()
        } else {
            paint.color = 0xFF282828.toInt()
            canvas.drawRoundRect(coverRect, 21f, 21f, paint)
        }

        fun line(text: String, bold: Boolean, alpha: Int, below: Float) {
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColorUtils.setAlphaComponent(ink, alpha)
                textSize = 64f
                typeface = StudioPrefs.typeface(context, StudioPrefs.FONT_LYRICS, bold)
            }
            canvas.drawText(TextUtils.ellipsize(text, textPaint, coverSize, TextUtils.TruncateAt.END).toString(), coverRect.left, coverRect.bottom + below, textPaint)
        }
        line(title, bold = true, alpha = 0xFF, below = 118f)
        line(subtitle, bold = false, alpha = 0xB3, below = 212f)
        drawBrandFooter(context, canvas, coverRect.left, coverRect.bottom + 342f, width.toFloat(), rtl = false, logoSize = 68f, textSize = 46f, ink)
        canvas.restore()
        return card
    }

    private fun buildLayout(text: String, paint: TextPaint, width: Int, rtl: Boolean): StaticLayout {
        val dir = if (rtl) android.text.TextDirectionHeuristics.RTL else android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(dir)
            .setLineSpacing(0f, LyricsCardLayout.LINE_SPACING_MULT)
            .setIncludePad(false)
            .build()
    }

    /** Draws the existing Spotishit launcher foreground logo inside a circular dark badge beside "Spotishit". */
    private fun drawBrandFooter(
        context: Context,
        canvas: Canvas,
        startX: Float,
        bottomY: Float,
        totalWidth: Float,
        rtl: Boolean,
        logoSize: Float,
        textSize: Float,
        ink: Int,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            this.textSize = textSize
            typeface = StudioPrefs.typeface(context, StudioPrefs.FONT_LYRICS, true)
            textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        }
        val logoTop = bottomY - logoSize
        val logoLeft = if (rtl) totalWidth - startX - logoSize else startX
        val badgeRect = RectF(logoLeft, logoTop, logoLeft + logoSize, bottomY)

        // Draw circular dark badge + existing Spotishit foreground mark (zoomed like SpotuiCircularLogo).
        val logoBmp = runCatching {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
        }.getOrNull()
        canvas.save()
        canvas.clipPath(Path().apply { addOval(badgeRect, Path.Direction.CW) })
        paint.color = Color.BLACK
        canvas.drawRect(badgeRect, paint)
        if (logoBmp != null) {
            val inset = logoSize * 0.06f
            val dest = RectF(logoLeft - inset, logoTop - inset, logoLeft + logoSize + inset, bottomY + inset)
            canvas.drawBitmap(logoBmp, null, dest, paint)
            logoBmp.recycle()
        }
        canvas.restore()

        val labelX = if (rtl) logoLeft - 14f else logoLeft + logoSize + 14f
        val fm = textPaint.fontMetrics
        val baseline = logoTop + logoSize / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText("Spoti", labelX, baseline, textPaint)
    }

    private fun cropSquare(source: Bitmap): Rect {
        val size = minOf(source.width, source.height)
        val left = (source.width - size) / 2
        val top = (source.height - size) / 2
        return Rect(left, top, left + size, top + size)
    }

    private fun lighter(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] *= 0.7f
        hsl[2] = (hsl[2] + 0.15f).coerceAtMost(0.92f)
        return ColorUtils.HSLToColor(hsl)
    }

    /** The logo at the foot of the Lyrics card. */
    private const val FOOTER_LOGO = 50f
}
