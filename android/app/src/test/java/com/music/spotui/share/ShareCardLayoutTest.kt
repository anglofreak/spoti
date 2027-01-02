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
import android.graphics.Color
import com.music.spotui.lyrics.studio.StudioPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests Lyrics and Song card layout rules across one to five lines and RTL scripts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ShareCardLayoutTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun rtlDetectionMatchesScriptDirection() {
        assertFalse(LyricsCardLayout.isRtl("You can turn me on with just a touch"))
        assertFalse(LyricsCardLayout.isRtl("123 Hello world"))
        assertTrue(LyricsCardLayout.isRtl("يا ليل يا عين"))
        assertTrue(LyricsCardLayout.isRtl("שלום עולם"))
        assertTrue(LyricsCardLayout.isRtl("123 مرحبا بكم"))
    }

    @Test
    fun fontSizeShrinksAsLineCountGrowsFromOneToFive() {
        val maxHeight = 520
        val sizes = (1..5).map { lineCount ->
            LyricsCardLayout.fitFontSize(maxHeight) { fontSize ->
                // Simulate wrapped paragraph height scaling linearly with font size and line count.
                (fontSize * 1.4f * lineCount * 1.4f).toInt()
            }
        }
        assertEquals(LyricsCardLayout.MAX_FONT_PX, sizes.first(), 0.01f)
        for (i in 1 until sizes.size) {
            assertTrue("More lines should not pick a larger font", sizes[i] <= sizes[i - 1])
        }
        assertTrue("Five long lines stay at or above minimum font size", sizes.last() >= LyricsCardLayout.MIN_FONT_PX)
        assertTrue("Five long lines shrink below one-line font size", sizes.last() < sizes.first())
    }

    @Test
    fun lyricsCardRendersForOneToFiveLinesAndArabicRtl() {
        val cover = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(180, 30, 40)) }
        val baseColor = ShareCardRenderer.cardColorFrom(cover)
        val englishLines = listOf(
            "You can turn me on with just a touch, baby",
            "I look around and Sin City's cold and empty",
            "No one's around to judge me",
            "I can't see clearly when you're gone",
            "I said, ooh, I'm blinded by the lights",
        )
        for (count in 1..5) {
            val card = ShareCardRenderer.renderLyricsCard(
                context = context,
                lines = englishLines.take(count),
                title = "Blinding Lights",
                artist = "The Weeknd",
                songLabel = "Song",
                cover = cover,
                baseColor = baseColor,
                font = StudioPrefs.FONT_LYRICS,
            )
            assertEquals(LyricsCardLayout.CARD_WIDTH, card.width)
            assertEquals(LyricsCardLayout.CARD_HEIGHT, card.height)
            card.recycle()
        }

        val arabicCard = ShareCardRenderer.renderLyricsCard(
            context = context,
            lines = listOf("يا حبيبي تعال إلى هنا", "الليل جميل والنجوم تضيء السماء", "قلبي يغني معك كل يوم"),
            title = "أغنية",
            artist = "فنان",
            songLabel = "أغنية",
            cover = cover,
            baseColor = baseColor,
            font = StudioPrefs.FONT_SYSTEM,
        )
        assertEquals(LyricsCardLayout.CARD_WIDTH, arabicCard.width)
        assertEquals(LyricsCardLayout.CARD_HEIGHT, arabicCard.height)
        arabicCard.recycle()
        cover.recycle()
    }

    @Test
    fun songCardRendersEveryBackground() {
        val cover = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(150, 20, 30)) }
        val baseColor = ShareCardRenderer.cardColorFrom(cover)
        for (bg in CardBackground.entries) {
            val card = ShareCardRenderer.renderSongCard(
                context = context,
                title = "Blinding Lights",
                subtitle = "The Weeknd",
                cover = cover,
                baseColor = baseColor,
                background = bg,
            )
            assertEquals(1080, card.width)
            assertEquals(1920, card.height)
            if (bg == CardBackground.BLACK) {
                val corner = card.getPixel(4, 4)
                assertEquals(0xFF101010.toInt(), corner)
            }
            card.recycle()
        }
        cover.recycle()
    }
}
