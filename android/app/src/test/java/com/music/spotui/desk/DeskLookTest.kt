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

package com.music.spotui.desk

import com.music.spotui.ui.theme.FontChoice
import com.music.spotui.vibes.Amount
import com.music.spotui.vibes.AppearanceSnapshot
import com.music.spotui.vibes.ButtonStyle
import com.music.spotui.vibes.ChipStyle
import com.music.spotui.vibes.CoverShape
import com.music.spotui.vibes.Decor
import com.music.spotui.vibes.Glyph
import com.music.spotui.vibes.LibraryRows
import com.music.spotui.vibes.LibraryTitle
import com.music.spotui.vibes.LikeEffect
import com.music.spotui.vibes.PageStyle
import com.music.spotui.vibes.PartColour
import com.music.spotui.vibes.Particles
import com.music.spotui.vibes.PlayerBackdrop
import com.music.spotui.vibes.Skip
import com.music.spotui.vibes.SnowCap
import com.music.spotui.vibes.VibeSettings
import com.music.spotui.vibes.Where
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The names under which a computer learns the look of the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskLookTest {
    private fun look(vibes: VibeSettings, fonts: FontChoice = FontChoice(), pages: PageStyle = PageStyle()) =
        AppearanceSnapshot(vibes, "", "", false, null, null, null, "", fonts = fonts, pages = pages)

    @Test
    fun theLookOfANewInstallHasNoNames() {
        val vibes = VibeSettings(decor = Decor.NONE)
        assertEquals("{}", DeskLook.names(look(vibes), vibes, null, null).toString())
    }

    @Test
    fun everyChoiceIsToldInSmallLetters() {
        val vibes = VibeSettings(decor = Decor.LIGHTS, where = Where.TABS, button = ButtonStyle.NEON, chips = ChipStyle.TABS, likeEffect = LikeEffect.STARS)
        val pages = PageStyle(
            rows = LibraryRows.CARDS, libraryTitle = LibraryTitle.GLOW, libraryCovers = CoverShape.LEAF,
            playerCover = CoverShape.CIRCLE, playerBackdrop = PlayerBackdrop.BLUR,
        )
        val names = DeskLook.names(look(vibes, FontChoice("figtree"), pages), vibes, "Midnight Iris", "Wide dots")
        val expected = mapOf(
            "design" to "midnight iris", "font" to "figtree", "seek" to "wide dots", "button" to "neon", "chips" to "tabs", "rows" to "cards",
            "title" to "glow", "covers" to "leaf", "playerCover" to "circle", "backdrop" to "blur", "decor" to "lights", "where" to "tabs", "like" to "stars",
        )
        assertEquals(expected, names.keys().asSequence().associateWith(names::getString))
    }

    @Test
    fun thePartsOfThePlayerAreToldWithTheirFontsAndColours() {
        val vibes = VibeSettings(decor = Decor.NONE, particles = Particles.PETALS, amount = Amount.LIGHT, snow = SnowCap.ON, glyph = Glyph.SPIN, skip = Skip.DROP)
        val pages = PageStyle(titleFont = "figtree", titleColour = PartColour.COVER, lyricFont = "file:Mine.ttf", lyricColour = PartColour.ACCENT, buttonColour = 0xFFFFD54F.toInt())
        val names = DeskLook.names(look(vibes, pages = pages), vibes, null, null)
        val expected = mapOf<String, Any>(
            "title_font" to "figtree", "title_colour" to 1, "lyric_colour" to 2, "button_colour" to 0xFFFFD54F.toInt(),
            "particles" to "petals", "amount" to "few", "snow" to "always", "glyph" to "spin", "skip" to "drop",
        )
        // The font file that the listener added is not on the computer.
        assertEquals(expected, names.keys().asSequence().associateWith(names::get))
    }

    @Test
    fun aSwitchedOffLikeEffectIsToldAsSuch() {
        val vibes = VibeSettings(decor = Decor.NONE, likeBurst = false)
        assertEquals(JSONObject().put("like", "off").toString(), DeskLook.names(look(vibes), vibes, null, null).toString())
    }
}
