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
package com.music.spotui.recognize

import android.app.Application
import android.content.Context
import com.music.spotui.data.entity.SongsModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The list of heard songs: fifty at most, each once, on this phone only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HeardSongsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val file = File(context.noBackupFilesDir, "heard-songs.json")

    @Before
    fun clean() {
        HeardSongs.clear(context)
    }

    private fun heard(n: Int, at: Long = n.toLong()) = HeardSong(at, NamedSong("Song $n", "Artist", "Album", "ISRC", "https://c/$n"), "id$n", "spotify:track:id$n", n)

    @Test
    fun `the last fifty stay, the newest first`() {
        assertFalse(file.exists())
        assertEquals(emptyList<HeardSong>(), HeardSongs.all(context))
        for (n in 1..55) HeardSongs.add(context, heard(n))
        assertEquals((55 downTo 6).map { heard(it) }, HeardSongs.all(context))
    }

    @Test
    fun `a song that is heard again moves up, and its entry of the catalog takes the place of what was heard`() {
        HeardSongs.add(context, HeardSong(1, NamedSong("song one", "Artist")))
        HeardSongs.add(context, heard(2))
        assertNull(HeardSongs.all(context).last().track())
        HeardSongs.add(context, heard(1))
        assertEquals("the place in time stays", listOf(heard(2), heard(1)), HeardSongs.all(context))
        HeardSongs.add(context, heard(1, at = 3))
        assertEquals(listOf(3L, 2L), HeardSongs.all(context).map { it.at })
        val track = HeardSongs.all(context).first().track()!!
        assertEquals(listOf("Song 1", "Artist", "Album", "https://c/1", "spotify:track:id1", "id1", 1), listOf(track.title, track.singer, track.album, track.coverUri, track.url, track.spotifyTrackId, track.id))
    }

    @Test
    fun `a file of the phone is shown with the picture that came with its name and played with its own`() {
        val named = NamedSong("Song", "Artist", cover = "https://c/named")
        val file = SongsModel(5, "Song", "", "Artist", "content://media/art/1", "content://media/5", "")
        assertEquals("https://c/named", pictureOf(file, named))
        assertEquals("content://media/art/1", pictureOf(file, named.copy(cover = "")))
        assertEquals("https://c/track", pictureOf(file.copy(coverUri = "https://c/track"), named))
        HeardSongs.add(context, HeardSong(1, named.copy(cover = file.coverUri), "", file.url, file.id, picture = pictureOf(file, named)))
        val row = HeardSongs.all(context).single()
        assertEquals("https://c/named" to "content://media/art/1", row.entry().image to row.track()!!.coverUri)
    }

    @Test
    fun `what is found out about a song that was removed meanwhile does not bring it back`() {
        HeardSongs.add(context, heard(1))
        HeardSongs.add(context, HeardSong(2, NamedSong("song two", "Artist")))
        assertEquals(listOf(heard(2), heard(1)), HeardSongs.replace(context, heard(2)))
        HeardSongs.remove(context, 2)
        assertEquals(listOf(heard(1)), HeardSongs.replace(context, heard(2)))
        HeardSongs.clear(context)
        assertEquals(emptyList<HeardSong>(), HeardSongs.replace(context, heard(1)))
        assertFalse(file.exists())
    }

    @Test
    fun `without a song there is no file, and a damaged one is an empty list`() {
        HeardSongs.add(context, heard(1))
        assertEquals(emptyList<HeardSong>(), HeardSongs.remove(context, 1))
        assertFalse(file.exists())
        HeardSongs.add(context, heard(1))
        HeardSongs.clear(context)
        assertFalse(file.exists())
        file.writeText("[{")
        assertEquals(emptyList<HeardSong>(), HeardSongs.all(context))
        assertEquals(listOf(heard(4)), HeardSongs.add(context, heard(4)))
        val row = file.readText().removeSurrounding("[", "]")
        file.writeText("[$row,$row,{}]")
        assertEquals("the list on screen needs one row for each time", listOf(heard(4)), HeardSongs.all(context))
    }
}
