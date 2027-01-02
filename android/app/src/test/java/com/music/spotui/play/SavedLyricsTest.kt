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
package com.music.spotui.play

import android.app.Application
import android.content.Context
import com.music.spotui.data.entity.SongsModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Finding songs by a piece of the lyrics that are saved on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedLyricsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val folder get() = File(context.filesDir, "spicy-lyrics")

    @After
    fun clean() {
        folder.deleteRecursively()
    }

    /** Ids of no other test, because the listening history knows songs by them. */
    private fun id(number: Int) = "SavedLyrics" + "$number".padStart(11, '0')

    private fun save(number: Int, title: String, vararg lines: String, change: JSONObject.() -> Unit = {}) {
        folder.mkdirs()
        val rows = JSONArray()
        for (line in lines) {
            val words = JSONArray(line.split(' ').map { JSONObject().put("text", it).put("start", 1) })
            rows.put(JSONObject().put("words", words).put("text", line).put("start", 1).put("background", JSONArray().put(JSONObject().put("text", "ooh ooh"))))
        }
        val file = File(folder, "${id(number)}.json")
        file.writeText(
            JSONObject().put("mode", "Syllable").put("lines", rows).put("schema", 2).put("trackId", id(number))
                .put("title", title).put("artist", "Artist").put("album", "Album").put("savedAt", System.currentTimeMillis()).apply(change).toString(),
        )
        file.setLastModified(1_700_000_000_000L + number * 60_000L)
    }

    private fun find(query: String, offline: Boolean = false) =
        SavedLyrics.phrase(query)?.let { SavedLyrics.find(context, it, offline) { true } }.orEmpty()

    @Test
    fun `a short search is no piece of lyrics`() {
        for (short in listOf("", "hello", "adele 25", "supercalifragilistic", "你好", "사랑")) assertNull(short, SavedLyrics.phrase(short))
        for (long in listOf("hello from the", "Don’t stop me", "後來我總算", "보고 싶다고", "ฉันรักเธอ")) assertNotNull(long, SavedLyrics.phrase(long))
    }

    @Test
    fun `a line is found without regard to capitals, accents and punctuation`() {
        save(1, "Hello", "Hello, it's me", "Hello from the other side!")
        save(2, "Paroles", "Déjà vu, c'était l'été")
        assertEquals("Hello from the other side!", find("hello FROM the other").single().line)
        assertEquals("Hello", find("hello its me").single().song.title)
        assertEquals("Paroles", find("deja vu c’etait").single().song.title)
        assertTrue("starts inside a word", find("ello from the other").isEmpty())
        assertTrue(find("goodbye from the other").isEmpty())
    }

    @Test
    fun `words over the end of a line belong together`() {
        save(1, "Hello", "Hello from the other side", "", "I must have called a thousand times")
        assertEquals("Hello from the other side", find("other side I must have").single().line)
    }

    @Test
    fun `other scripts are found`() {
        save(1, "Later", "後來 我總算學會了如何去愛")
        save(2, "Miss you", "너무 보고 싶다고 말하면")
        save(3, "Hindi", "तुम ही हो अब तुम ही हो")
        save(4, "Arabic", "أنا بحبك يا حبيبي")
        assertEquals("Later", find("總算學會").single().song.title)
        assertEquals("Miss you", find("보고 싶다고").single().song.title)
        assertEquals("Hindi", find("अब तुम ही हो").single().song.title)
        assertEquals("Arabic", find("بحبك يا حبيبي").single().song.title)
    }

    @Test
    fun `the songs used last come first and their number is limited`() {
        for (i in 1..30) save(i, "Song $i", "the same words in every song")
        val found = find("same words in every")
        assertEquals(SavedLyrics.MOST, found.size)
        assertEquals(listOf("Song 30", "Song 29"), found.take(2).map { it.song.title })
        assertEquals("spotify:track:${id(30)}", found[0].song.url)
    }

    @Test
    fun `releases of one recording are one song`() {
        save(1, "Mr. Brightside", "coming out of my cage")
        save(2, "Mr. Brightside", "coming out of my cage")
        save(3, "Mr. Brightside", "coming out of my cage") { put("artist", "Another") }
        assertEquals(listOf("Another", "Artist"), find("coming out of my cage").map { it.song.singer })
    }

    @Test
    fun `files that cannot be read or are outdated say nothing`() {
        save(1, "Old", "the same words in every song") { put("catalogRemote", true).put("savedAt", 1L) }
        save(2, "Nameless", "the same words in every song") { put("title", "") }
        save(3, "Fresh", "the same words in every song") { put("catalogRemote", true) }
        File(folder, "broken.json").writeText("{\"lines\":[{\"text\":\"the same words in ev")
        File(folder, "other.json").writeText("[]")
        File(folder, "odd.json").writeText("{\"lines\":5}")
        assertEquals(listOf("Fresh"), find("same words in every").map { it.song.title })
    }

    @Test
    fun `without a file there is nothing`() {
        assertTrue(find("same words in every").isEmpty())
    }

    @Test
    fun `offline only songs that are on the phone are found`() {
        save(1, "Not here", "the same words in every song")
        assertTrue(find("same words in every", offline = true).isEmpty())
        assertEquals(1, find("same words in every").size)
    }

    @Test
    fun `a song without an id and without its file is left out`() {
        save(1, "File", "the same words in every song") { put("trackId", "") }
        assertTrue(find("same words in every").isEmpty())
    }

    @Test
    fun `typing on ends the search at the next file`() {
        for (i in 1..50) save(i, "Song $i", "nothing to see here")
        var asked = 0
        assertTrue(SavedLyrics.find(context, "same words in every", offline = false) { ++asked < 5 }.isEmpty())
        assertEquals(5, asked)
    }

    @Test
    fun `the rows stand below the results and repeat none of them`() {
        val page = SearchApi.Page().apply {
            tracks = listOf(SearchApi.Hit().apply { type = SearchApi.TRACK; id = "one"; title = "One" })
        }
        fun song(id: String) = SongsModel(id.hashCode(), "Song $id", "Album", "Artist", "", "spotify:track:$id", id)
        fun rows(vararg lyrics: String, offline: Boolean = false, results: SearchApi.Page = page) =
            SearchRows.results("query", results, SearchFilter.TOP, offline, false, lyrics.map { LyricsFound(song(it), "a line") })
        assertEquals(listOf("One"), rows().map { it.title })
        assertEquals("a result again", listOf("One"), rows("one").map { it.title })
        val rows = rows("one", "two")
        assertEquals(listOf("One", "Lyrics", "Song two"), rows.map { it.title })
        assertTrue(rows.last().detail.contains("Artist • a line"))
        assertEquals("two", rows.last().song()!!.spotifyTrackId)
        assertEquals(listOf("Searching your downloads", "One", "Lyrics", "Song two"), rows("two", offline = true).map { it.title })
        assertEquals(listOf("Lyrics", "Song two"), rows("two", results = SearchApi.Page()).map { it.title })
    }

    @Test
    fun `another release of a result is not repeated`() {
        val page = SearchApi.Page().apply {
            tracks = listOf(SearchApi.Hit().apply { type = SearchApi.TRACK; id = "one"; title = "One"; artists = "Artist, Guest"; durationMs = 200_000 })
        }
        fun rows(title: String, singer: String) = SearchRows.results(
            "query", page, SearchFilter.TOP, false, false,
            listOf(LyricsFound(SongsModel(5, title, "Best of", singer, "", "spotify:track:five", "five"), "a line")),
        ).map { it.title }
        assertEquals(listOf("One"), rows("One", "Artist"))
        assertEquals(listOf("One", "Lyrics", "One"), rows("One", "Somebody else"))
    }

    @Test
    fun `a long list of artists leaves room for the line`() {
        fun detail(singer: String) = SearchRow.lyrics(SongsModel(5, "One", "", singer, "", "spotify:track:five", "five"), "a line").detail
        for ((singer, shown) in listOf(
            "" to "a line",
            "Earth, Wind & Fire" to "Earth, Wind & Fire • a line",
            "Tyler, The Creator, Kali Uchis" to "Tyler, The Creator • a line",
            "Daft Punk, Pharrell Williams, Nile Rodgers" to "Daft Punk • a line",
            "King Gizzard & The Lizard Wizard, Guest" to "King Gizzard & The Lizard Wizard • a line",
            "King Gizzard & The Lizard Wizard" to "King Gizzard & The Lizard Wizard • a line",
        )) assertTrue("$singer: ${detail(singer)}", detail(singer).contains(shown))
    }

    @Test
    fun `two thousand files take a moment only`() {
        val lines = Array(60) { "line number $it of a song with words" }
        for (i in 1..2_000) save(i, "Song $i", *lines)
        val start = System.nanoTime()
        assertTrue(find("words that nobody sings").isEmpty())
        println("2000 files: ${(System.nanoTime() - start) / 1_000_000} ms, ${folder.listFiles()!!.sumOf { it.length() } / 1_000_000} MB")
    }
}
