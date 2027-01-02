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

package com.music.spotui.tags

import android.app.Application
import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Backup
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The listener's own tags: what they are stored as, which songs have one, and their part of a backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongTagsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val file = File(context.filesDir, "song-tags.json")

    @Before
    @After
    fun clean() {
        file.delete()
    }

    private fun song(trackId: String = "", url: String = "") =
        SongsModel(1, "Song", "Album", "Artist", "", url, spotifyTrackId = trackId)

    @Test
    fun withoutTagsThereIsNoFile() {
        assertFalse(SongTags.exist(context))
        assertTrue(SongTags.all(context).isEmpty())
        assertTrue(SongTags.songsWith(context, "Gym").isEmpty())
        assertNull(SongTags.collect(context))
        SongTags.set(context, "a", "Gym", on = false)
        assertFalse(file.exists())
    }

    @Test
    fun aSongGetsATagAndLosesIt() {
        SongTags.set(context, "a", "Gym", on = true)
        SongTags.set(context, "b", "Gym", on = true)
        SongTags.set(context, "a", "autumn", on = true)
        assertEquals(setOf("a", "b"), SongTags.songsWith(context, "Gym"))
        assertEquals(listOf("autumn", "Gym"), SongTags.all(context).keys.toList())
        SongTags.set(context, "a", "autumn", on = false)
        assertEquals(listOf("Gym"), SongTags.all(context).keys.toList())
        SongTags.set(context, "a", "Gym", on = false)
        SongTags.set(context, "b", "Gym", on = false)
        assertFalse("the last tag takes the file with it", file.exists())
    }

    @Test
    fun aNameIsTheSameTagInOtherCapitalsAndWithNeedlessSpaces() {
        SongTags.set(context, "a", "  Late   Night ", on = true)
        SongTags.set(context, "b", "late night", on = true)
        assertEquals(mapOf("Late Night" to setOf("a", "b")), SongTags.all(context).toMap())
        SongTags.set(context, "a", "   ", on = true)
        SongTags.set(context, "", "Late Night", on = true)
        assertEquals(1, SongTags.all(context).size)
        assertEquals(2, SongTags.songsWith(context, "Late Night").size)
        assertEquals(SongTags.MAX_NAME, SongTags.nameOf(emptyMap<String, Any>(), "x".repeat(80)).length)
    }

    @Test
    fun anEmojiAtTheEndOfALongNameIsNotCutInHalf() {
        assertEquals("🏋️", SongTags.nameOf(emptyMap<String, Any>(), " 🏋️ "))
        assertEquals("x".repeat(29), SongTags.nameOf(emptyMap<String, Any>(), "x".repeat(29) + "🎧"))
        assertEquals("x".repeat(28) + "🎧", SongTags.nameOf(emptyMap<String, Any>(), "x".repeat(28) + "🎧🎧"))
    }

    @Test
    fun songsWithoutACatalogIdHaveTagsToo() {
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", SongTags.keyOf(song("4uLU6hMCjMI75M1A2tKUQC", "query")))
        val local = song(url = "content://media/external/audio/media/12")
        val server = song(url = "server:abc:9")
        SongTags.set(context, SongTags.keyOf(local), "Ж \"quoted\" 🎧", on = true)
        SongTags.set(context, SongTags.keyOf(server), "Ж \"quoted\" 🎧", on = true)
        assertEquals(setOf(local.url, server.url), SongTags.songsWith(context, "Ж \"quoted\" 🎧"))
    }

    @Test
    fun tenThousandSongsAreAnsweredQuickly() {
        val keys = (0 until 10_000).map { "%022d".format(it) }
        SongTags.apply(context, JSONObject().put("tags", JSONObject().put("Big", org.json.JSONArray(keys))))
        assertEquals(10_000, SongTags.songsWith(context, "Big").size)
        val start = System.nanoTime()
        val songs = SongTags.songsWith(context, "Big")
        assertTrue(keys.all { it in songs })
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("$ms ms", ms < 1_000)
    }

    @Test
    fun aFileThatCannotBeReadCountsAsNoTags() {
        file.writeText("{\"tags\":")
        assertTrue(SongTags.all(context).isEmpty())
        assertNull(SongTags.collect(context))
    }

    @Test
    fun tagsThatCannotBeReadNowAreNotWrittenOver() {
        // A folder in the file's place fails to be read as a file on every system.
        file.mkdirs()
        SongTags.set(context, "a", "Gym", on = true)
        assertTrue(file.isDirectory)
        assertTrue(SongTags.all(context).isEmpty())
    }

    @Test
    fun aBackupAddsItsTagsToThoseOnThePhone() {
        SongTags.set(context, "a", "Gym", on = true)
        SongTags.set(context, "c", "Sleep", on = true)
        val saved = JSONObject(SongTags.collect(context).toString())
        file.delete()
        SongTags.set(context, "b", "gym", on = true)
        val before = SongTags.revision.value
        SongTags.apply(context, saved)
        assertEquals(mapOf("gym" to setOf("b", "a"), "Sleep" to setOf("c")), SongTags.all(context).toMap())
        assertEquals(before + 1, SongTags.revision.value)
        SongTags.apply(context, saved)
        assertEquals("a second time changes nothing", before + 1, SongTags.revision.value)
    }
}
