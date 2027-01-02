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
package com.music.spotui.playlisttools

import android.app.Application
import android.os.Looper
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistEdit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which rows of a playlist are copies of others, and that taking them out never takes the last one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistCopiesTest {
    private var number = 0

    private fun song(id: String, title: String = "Song $id", singer: String = "Artist", ms: Int = 200_000, plays: Boolean? = true, url: String = "") =
        SongsModel(++number, title, "Album", singer, "", url.ifEmpty { "spotify:track:$id" }, if (url.isEmpty()) id else "", durationMs = ms, spotifyPlayable = plays)

    private fun rows(songs: List<SongsModel>) = PlaylistCopies.find(songs).map { it.row }

    /** The ids that are left once all copies of [songs] went. */
    private fun left(songs: List<SongsModel>, added: Set<String> = emptySet()) =
        PlaylistCopies.without(songs, PlaylistCopies.rules(songs, PlaylistCopies.find(songs), added)).map(PlaylistEdit::listedId)

    @Test
    fun `playlists without copies stay as they are`() {
        assertTrue(rows(emptyList()).isEmpty())
        assertTrue(rows(listOf(song("a"))).isEmpty())
        val songs = listOf(song("a"), song("b"), song("c", title = "Song a", singer = "Somebody else"), song("d", title = "Song a", ms = 260_000))
        assertTrue(rows(songs).isEmpty())
        assertSame(songs, PlaylistCopies.without(songs, emptyList()))
    }

    @Test
    fun `the same song and the same recording of another release are copies`() {
        val songs = listOf(song("a"), song("b"), song("a"), song("c", title = "song B ", ms = 201_000), song("a"))
        val copies = PlaylistCopies.find(songs)
        assertEquals(listOf(2, 3, 4), copies.map { it.row })
        assertEquals(listOf("a", "b", "a"), copies.map { it.original.spotifyTrackId })
        assertEquals(listOf("a", "b"), left(songs))
    }

    @Test
    fun `the copy that can be played stays`() {
        val songs = listOf(song("gone", title = "Hello", plays = false), song("b"), song("new", title = "Hello"))
        assertEquals(listOf(0), rows(songs))
        assertEquals(listOf("b", "new"), left(songs))
    }

    @Test
    fun `rows without a name are no copies of each other`() {
        assertTrue(rows(listOf(song("x", title = ""), song("y", title = ""), song("x", title = ""))).isEmpty())
    }

    @Test
    fun `only the chosen rows go`() {
        val songs = listOf(song("a"), song("a"), song("b"), song("b2", title = "Song b"))
        val copies = PlaylistCopies.find(songs)
        val rules = PlaylistCopies.rules(songs, copies.filter { it.song.spotifyTrackId == "b2" })
        assertEquals(listOf("a", "a", "b"), PlaylistCopies.without(songs, rules).map { it.spotifyTrackId })
    }

    @Test
    fun `of several copies the chosen one goes and the others keep their places and dates`() {
        val songs = listOf(song("a"), song("b"), song("a"), song("c"), song("a")).mapIndexed { i, one -> one.copy(addedAt = i.toLong()) }
        val copies = PlaylistCopies.find(songs)
        assertEquals(listOf(2, 4), copies.map { it.row })
        val first = PlaylistCopies.rules(songs, copies.take(1))
        assertEquals(listOf(0L, 1L, 3L, 4L), PlaylistCopies.without(songs, first).map { it.addedAt })
        val once = PlaylistCopies.without(songs, first)
        assertSame(once, PlaylistCopies.without(once, first))
        val last = PlaylistCopies.rules(songs, copies.drop(1))
        assertEquals(listOf(0L, 1L, 2L, 3L), PlaylistCopies.without(songs, last).map { it.addedAt })
    }

    @Test
    fun `equal rows are found when a list that was read again holds them as one object`() {
        val twice = song("a")
        val songs = listOf(twice, song("b"), twice)
        assertEquals(listOf(2), rows(songs))
        assertEquals(listOf("a", "b"), left(songs))
    }

    @Test
    fun `applying the rules twice removes nothing more`() {
        val songs = listOf(song("a"), song("a"), song("a"), song("b"), song("b2", title = "Song b"))
        val rules = PlaylistCopies.rules(songs, PlaylistCopies.find(songs))
        val once = PlaylistCopies.without(songs, rules)
        assertEquals(listOf("a", "b"), once.map { it.spotifyTrackId })
        assertSame(once, PlaylistCopies.without(once, rules))
    }

    @Test
    fun `a song whose other copy was removed elsewhere stays`() {
        val songs = listOf(song("b"), song("b2", title = "Song b"), song("a"), song("a"))
        val rules = PlaylistCopies.rules(songs, PlaylistCopies.find(songs))
        // Meanwhile another device took out "b" and one "a".
        assertEquals(emptySet<Int>(), PlaylistCopies.places(listOf("b2", "a"), rules))
        assertEquals(setOf(2), PlaylistCopies.places(listOf("a", "b2", "a"), rules))
    }

    @Test
    fun `a copy of a song added on this phone goes from the service`() {
        // The song of the phone stands in the place of one that is gone.
        val phone = song("", title = "Song b", url = "content://media/7")
        val read = listOf(song("gone", plays = false), song("b"), song("c"))
        val copies = PlaylistCopies.find(listOf(phone) + read.drop(1))
        assertEquals(listOf(1), copies.map { it.row })
        val rules = PlaylistCopies.rules(read, copies, added = setOf("content://media/7"))
        assertEquals(listOf("gone", "c"), PlaylistCopies.without(read, rules).map { it.spotifyTrackId })
    }

    @Test
    fun `ten thousand songs take less than two seconds`() {
        val songs = List(10_000) { song("id${it % 5_000}", title = "Title ${it % 5_000}") }
        val start = System.nanoTime()
        assertEquals(5_000, left(songs).size)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
    }

    @Test
    fun `undo brings the rows back in their places without a request`() = runBlocking {
        val shown = listOf(song("a"), song("b"), song("a"), song("c"))
        var page: List<SongsModel> = shown
        val seen = ArrayList<List<String>>()
        val pages = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            PlaylistEdit.songsChanges.collect { if (it.playlistId == "undo-test") { page = it.edit(page); seen += page.map { song -> song.spotifyTrackId } } }
        }
        val rules = PlaylistCopies.rules(shown, PlaylistCopies.find(shown))
        val removal = PlaylistEdit.removeCopies(RuntimeEnvironment.getApplication(), "undo-test", rules, shown)
        assertEquals(listOf("a", "b", "c"), seen.single())
        removal.undo()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("a", "b", "a", "c"), seen.last())
        assertEquals(shown, page)
        assertFalse(removal.removed.await())
        removal.undo()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, seen.size)
        pages.cancel()
    }

    @Test
    fun `undo keeps a song that was added meanwhile`() = runBlocking {
        val shown = listOf(song("a"), song("b"), song("a"))
        var page: List<SongsModel> = shown
        val pages = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            PlaylistEdit.songsChanges.collect { if (it.playlistId == "undo-more") page = it.edit(page) }
        }
        val rules = PlaylistCopies.rules(shown, PlaylistCopies.find(shown))
        val removal = PlaylistEdit.removeCopies(RuntimeEnvironment.getApplication(), "undo-more", rules, shown)
        page = page + song("new")
        removal.undo()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("a", "b", "a", "new"), page.map { it.spotifyTrackId })
        pages.cancel()
    }

    @Test
    fun `each playlist sends its own waiting removal before it is read again`() = runBlocking {
        val shown = listOf(song("a"), song("a"))
        val rules = PlaylistCopies.rules(shown, PlaylistCopies.find(shown))
        val app = RuntimeEnvironment.getApplication()
        val first = PlaylistEdit.removeCopies(app, "send-first", rules, shown)
        val second = PlaylistEdit.removeCopies(app, "send-second", rules, shown)
        val sent = launch(Dispatchers.Unconfined) { PlaylistEdit.sendHiddenCopies("send-first") }
        assertTrue(first.send.isCompleted && first.send.await())
        assertFalse(second.send.isCompleted)
        second.undo()
        sent.cancel()
    }
}
