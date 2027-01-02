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

import com.music.spotui.lyrics.LyricsTranslator
import com.music.spotui.lyrics.TtmlLyrics
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The lyrics as a computer reads them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskLyricsTest {
    private fun word(from: Int, to: Int, start: Long, end: Long) = JSONObject().put("from", from).put("to", to).put("start", start).put("end", end)

    private fun line(text: String, start: Long, end: Long, vararg words: JSONObject) =
        JSONObject().put("text", text).put("start", start).put("end", end).put("words", JSONArray(words.toList()))

    private fun lyrics(mode: String, vararg lines: JSONObject) =
        JSONObject().put("mode", mode).put("source", "Test").put("credits", JSONArray(listOf("Ann"))).put("lines", JSONArray(lines.toList()))

    private fun JSONObject.lyrics(): JSONObject = getJSONObject("lyrics")

    private fun JSONArray.rows(): List<JSONObject> = List(length(), ::getJSONObject)

    @Test
    fun wordsKeepTheirTimesTheirTextAndTheirSide() {
        val first = line("Never gonna, give", 1000, 3000, word(0, 5, 1000, 1500), word(6, 9, 1500, 1700), word(9, 11, 1700, 2000), word(13, 17, 2100, 2600))
            .put("background", JSONArray().put(line("(ooh)", 2700, 2900, word(1, 4, 2700, 2900))))
        val answer = DeskLyrics.answer(lyrics("Syllable", first, line("you up", 4000, 5000).put("opposite", true)))
        assertEquals("Test", answer.getString("source"))
        assertFalse(answer.has("translation"))
        val content = answer.lyrics().getJSONArray("Content").rows()
        assertEquals("Syllable", answer.lyrics().getString("Type"))
        assertEquals("Ann", answer.lyrics().getJSONArray("SongWriters").getString(0))
        assertEquals(listOf(false, true), content.map { it.getBoolean("OppositeAligned") })
        val lead = content[0].getJSONObject("Lead")
        assertEquals(1.0, lead.getDouble("StartTime"), 0.0)
        val syllables = lead.getJSONArray("Syllables").rows()
        assertEquals(listOf("Never", "gon", "na,", "give"), syllables.map { it.getString("Text") })
        assertEquals(listOf(false, true, false, false), syllables.map { it.getBoolean("IsPartOfWord") })
        assertEquals(1.7, syllables[2].getDouble("StartTime"), 0.0)
        assertEquals("(ooh)", content[0].getJSONArray("Background").rows().single().getJSONArray("Syllables").rows().single().getString("Text"))
        // A line without times for its words is sung as a whole.
        val whole = content[1].getJSONObject("Lead").getJSONArray("Syllables").rows().single()
        assertEquals("you up", whole.getString("Text"))
        assertEquals(5.0, whole.getDouble("EndTime"), 0.0)
    }

    @Test
    fun linesAndPlainTextHaveTheirOwnForms() {
        val timed = DeskLyrics.answer(lyrics("Line", line("One", 1500, 2500), line(" ", 2500, 3000), line("Two", 3000, 4000))).lyrics()
        assertEquals("Line", timed.getString("Type"))
        assertEquals(listOf("One", "Two"), timed.getJSONArray("Content").rows().map { it.getString("Text") })
        assertEquals(listOf("Vocal", "Vocal"), timed.getJSONArray("Content").rows().map { it.getString("Type") })
        assertEquals(1.5, timed.getJSONArray("Content").getJSONObject(0).getDouble("StartTime"), 0.0)
        for (mode in listOf("Static", "Instrumental")) {
            val plain = DeskLyrics.answer(lyrics(mode, line("One", 0, 0))).lyrics()
            assertEquals("Static", plain.getString("Type"))
            assertEquals("One", plain.getJSONArray("Lines").getJSONObject(0).getString("Text"))
        }
    }

    @Test
    fun aTranslationStandsInTheOrderOfTheLines() {
        val data = lyrics("Line", line("Eins", 0, 1000), line("", 1000, 2000), line("Oh", 2000, 3000), line("Drei", 3000, 4000))
        val stored = JSONObject().put("digest", LyricsTranslator.digest(LyricsTranslator.leadTexts(data))).put("from", "de").put("lines", JSONArray(listOf("One", "", "Oh", "Three")))
        val answer = DeskLyrics.answer(data, LyricsTranslator.decorate(data, true, "en", stored, ""))
        assertEquals(listOf("One", "", "Three"), answer.getJSONArray("translation").let { all -> List(all.length(), all::getString) })
        assertEquals(3, answer.lyrics().getJSONArray("Content").length())
        assertFalse(DeskLyrics.answer(data, LyricsTranslator.decorate(data, true, "en", null, "failed")).has("translation"))
    }

    @Test
    fun aSongWithoutLyricsHasAnEmptyAnswer() {
        for (nothing in listOf(null, JSONObject(), lyrics("Line", line(" ", 0, 0)))) {
            val answer = DeskLyrics.answer(nothing)
            assertEquals(0, answer.lyrics().length())
            assertEquals("", answer.getString("source"))
        }
    }

    @Test
    fun aFileWithTimesForItsWordsLosesNothing() {
        val data = TtmlLyrics.parseLrc("[00:01.00]<00:01.00>Hel<00:01.20>lo <00:01.50>there\n[00:03.00]Second line", "Test")
        val lyrics = DeskLyrics.answer(data).lyrics()
        assertTrue(lyrics.toString(), lyrics.getJSONArray("Content").length() == 2)
        val first = lyrics.getJSONArray("Content").getJSONObject(0)
        val text = if (lyrics.getString("Type") == "Line") first.getString("Text")
        else first.getJSONObject("Lead").getJSONArray("Syllables").rows().joinToString("") { it.getString("Text") + if (it.getBoolean("IsPartOfWord")) "" else " " }.trim()
        assertEquals("Hello there", text)
    }
}
