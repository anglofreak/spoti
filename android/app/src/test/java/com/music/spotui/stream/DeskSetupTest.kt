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

package com.music.spotui.stream

import android.content.Context
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.desk.DeskSetup
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.studio.StudioPrefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a computer is given for its own settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskSetupTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val song = "4uLU6hMCjMI75M1A2tKUQC"
    private val other = "7GhIk7Il098yCjg4BQjzvb"
    private val list = "37i9dQZF1DXcBWIGoYBM5M"
    private val stores = listOf("spotishit_sound", StudioPrefs.PREFS, "spotishit_dj", "spotishit_tune")

    private fun setup(): JSONObject = DeskSetup.answer(context).getJSONObject("setup")

    private fun JSONArray.list(): List<Double> = List(length(), ::getDouble)

    private fun effect(speed: Float = 0f, reverb: Float = 0f) = FloatArray(SoundEffect.SIZE).also {
        it[SoundEffect.SPEED] = speed
        it[0] = reverb
    }

    @After
    fun clear() {
        stores.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        LyricsTrackOffsets.store(context).edit().clear().commit()
        ThemeStore.prefs(context).edit().clear().commit()
        SoundFx.reload(context)
    }

    @Test
    fun aNewInstallBringsNothingThatTheComputerHasNot() {
        val setup = setup()
        assertEquals("Default", setup.getString("icon"))
        assertEquals(0, setup.getJSONArray("palettes").length())
        assertEquals("{}", setup.getJSONObject("lyrics").toString())
        assertEquals("{}", setup.getJSONObject("offsets").toString())
        assertFalse(setup.getJSONObject("effects").has("all"))
        assertFalse(setup.getJSONObject("equalizer").getBoolean("on"))
        assertEquals(10, setup.getJSONObject("equalizer").getJSONArray("bands").length())
        assertEquals("Lossless", setup.getJSONObject("quality").getString("download"))
        assertTrue(setup.getBoolean("djTalks"))
    }

    @Test
    fun whatTheListenerChangedComesAlong() {
        val palette = ThemeStore.encode(ThemeStore.generate(0xff3366cc.toInt(), 0.5f, 0.5f, 0.5f, -1))
        ThemeStore.prefs(context).edit().putString("saved", JSONArray().put(JSONObject().put("name", "Mine").put("colors", palette)).put(JSONObject().put("colors", "broken")).toString()).commit()
        val lyrics = StudioPrefs.prefs(context)
        StudioPrefs.putInt(lyrics, "size", 120)
        StudioPrefs.putInt(lyrics, "font", StudioPrefs.FONT_ADDED)
        lyrics.edit().putBoolean("spicy_lyrics_glow", false).putBoolean("spicy_lyrics_bold", true).putInt("spicy_lyrics_offset", -120)
            .putString("spicy_lyrics_translate_to", "de").putString("spicy_lyrics_source_lrclib", "x").putString("spicy_lyrics_catalog_key", "secret").commit()
        LyricsTrackOffsets.set(context, song, 300)
        LyricsTrackOffsets.set(context, "song|artist", 200)
        setDownloadQuality(context, StreamQuality.HIGH)
        context.getSharedPreferences("spotishit_dj", Context.MODE_PRIVATE).edit().putBoolean("voice", false).putString("apiKey", "secret").commit()
        context.getSharedPreferences("spotishit_sound", Context.MODE_PRIVATE).edit().putBoolean("mono", true).putFloat("balance", -0.25f).commit()
        val profile = EqualizerProfile().apply { on = true; bands[0] = 4.5f; preamp = -2f; preset = "Bass" }
        SavedEqualizers.saveProfile(context, profile)

        val setup = setup()
        assertEquals("""[{"name":"Mine","palette":"$palette"}]""", setup.getJSONArray("palettes").toString())
        assertEquals(mapOf("size" to 120, "glow" to false, "offset" to -120, "translate_to" to "de"), setup.getJSONObject("lyrics").let { all -> all.keys().asSequence().associateWith(all::get) })
        assertEquals("""{"$song":300}""", setup.getJSONObject("offsets").toString())
        assertEquals("High", setup.getJSONObject("quality").getString("download"))
        assertFalse(setup.getBoolean("djTalks"))
        assertTrue(setup.getBoolean("mono"))
        assertEquals(-0.25, setup.getDouble("balance"), 0.0)
        val equalizer = setup.getJSONObject("equalizer")
        assertTrue(equalizer.getBoolean("on"))
        assertEquals(4.5, equalizer.getJSONArray("bands").getDouble(0), 0.0)
        assertEquals(-2.0, equalizer.getDouble("preamp"), 0.0)
        assertEquals("Bass", equalizer.getString("preset"))
        assertFalse("nothing secret leaves the phone", "secret" in setup.toString())
    }

    @Test
    fun theEffectsOfSongsAndListsComeWithTheirSpeeds() {
        SpeedsAndEffects.setFxAt(context, 2, song, null, true, effect(speed = 1.2f))
        SpeedsAndEffects.setSpeed(context, 2, other, null, 0.85f, 1f)
        SpeedsAndEffects.setFxAt(context, 2, "local:song", null, true, effect(speed = 1.3f))
        SpeedsAndEffects.setFxAt(context, 1, null, "playlist:$list", true, effect(speed = 0.9f))
        SpeedsAndEffects.setFxAt(context, 1, null, "collection:tracks", true, effect(speed = 1.1f))
        SpeedsAndEffects.setFxAt(context, 1, null, "local:folder", true, effect(speed = 1.4f))
        val effects = setup().getJSONObject("effects")
        assertFalse(effects.has("all"))
        val songs = effects.getJSONObject("songs")
        assertEquals(setOf(song, other), songs.keys().asSequence().toSet())
        assertEquals(17, songs.getJSONArray(song).length())
        assertEquals(1.2, songs.getJSONArray(song).list()[SoundEffect.SPEED], 0.0)
        assertEquals(0.85, songs.getJSONArray(other).list()[SoundEffect.SPEED], 0.0)
        val lists = effects.getJSONObject("lists")
        assertEquals(setOf("spotify:playlist:$list", "spotify:collection:tracks"), lists.keys().asSequence().toSet())
        assertEquals(0.9, lists.getJSONArray("spotify:playlist:$list").list()[SoundEffect.SPEED], 0.0)
    }

    @Test
    fun theSettingForAllMusicHidesTheOthersHereAndThere() {
        SpeedsAndEffects.setFxAt(context, 2, song, null, true, effect(speed = 1.2f))
        SpeedsAndEffects.setFx(context, true, effect(speed = 0.8f))
        val effects = setup().getJSONObject("effects")
        assertEquals(0.8, effects.getJSONArray("all").list()[SoundEffect.SPEED], 0.0)
        assertEquals(0, effects.getJSONObject("songs").length())
    }

    @Test
    fun noMoreThanFiveHundredSongsAreSent() {
        val names = List(520) { "0".repeat(22 - it.toString().length) + it }
        context.getSharedPreferences("spotishit_sound", Context.MODE_PRIVATE).edit().apply { names.forEach { putString("speed_t:$it", "1.100,1.0000") } }.commit()
        assertEquals(500, setup().getJSONObject("effects").getJSONObject("songs").length())
    }
}
