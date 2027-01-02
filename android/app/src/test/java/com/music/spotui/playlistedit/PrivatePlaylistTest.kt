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
package com.music.spotui.playlistedit

import android.app.Application
import android.content.Context
import android.os.Looper
import com.metrolist.spotify.Spotify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** A playlist made of others is the listener's alone, or it is not kept. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrivatePlaylistTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val real = PrivatePlaylist.account
    private val asked = ArrayList<String>()

    /** What the account answers, and what it then says. */
    private var makes: suspend () -> PrivatePlaylist.Created = { PrivatePlaylist.Created("p") }
    private var holds: suspend () -> Int? = { 0 }
    private var removes: suspend () -> Boolean = { true }
    private var takes: suspend () -> Boolean = { true }
    private var says: suspend () -> String? = { Spotify.PlaylistPermission.PRIVATE }

    @Before
    fun setUp() {
        PrivatePlaylist.mostMs = 200L
        PrivatePlaylist.pauseMs = 5L
        File(context.filesDir, "unfinished-playlists").delete()
        PrivatePlaylist.account = object : PrivatePlaylist.Account {
            override suspend fun create(context: Context, name: String) = makes().also { asked += "create" }
            override suspend fun size(id: String) = holds()
            override suspend fun close(id: String) = takes().also { asked += "close $id" }
            override suspend fun permission(id: String) = says()
            override suspend fun remove(context: Context, id: String) = removes().also { asked += "remove $id" }
        }
    }

    @After
    fun tearDown() {
        PrivatePlaylist.account = real
        PrivatePlaylist.mostMs = 25_000L
        PrivatePlaylist.pauseMs = 500L
    }

    private val note = File(context.filesDir, "unfinished-playlists")

    private suspend fun make() = PrivatePlaylist.create(context, "Mix")

    @Test
    fun `it is made private and stays`() = runBlocking {
        assertEquals("p", make())
        assertTrue(PrivatePlaylist.keep(context, "p"))
        assertEquals(listOf("create", "close p"), asked)
        assertFalse(note.exists())
    }

    @Test
    fun `a permission that is taken late is asked for again`() = runBlocking {
        var answers = 0
        says = { if (++answers < 3) Spotify.PlaylistPermission.PUBLIC else Spotify.PlaylistPermission.PRIVATE }
        assertEquals("p", make())
        assertEquals(listOf("create") + List(3) { "close p" }, asked)
    }

    @Test
    fun `one that is refused is taken away again`() = runBlocking {
        takes = { false }
        assertNull(make())
        assertEquals("remove p", asked.last())
        asked.clear()
        // The account says yes and does not do it.
        takes = { true }
        says = { Spotify.PlaylistPermission.PUBLIC }
        assertNull(make())
        assertEquals("remove p", asked.last())
        assertEquals(1, asked.count { it.startsWith("remove") })
    }

    @Test
    fun `without an answer it is taken away, and the listener does not wait for ever`() = runBlocking {
        takes = { awaitCancellation() }
        assertNull(make())
        assertEquals(listOf("create", "remove p"), asked)
        assertFalse(note.exists())
    }

    @Test
    fun `a missing answer after the songs changes nothing`() = runBlocking {
        says = { null }
        assertTrue(PrivatePlaylist.keep(context, "p"))
        says = { awaitCancellation() }
        assertTrue(PrivatePlaylist.keep(context, "p"))
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `one that is open after the songs is closed again or taken away`() = runBlocking {
        var open = true
        takes = { open = false; true }
        says = { if (open) Spotify.PlaylistPermission.PUBLIC else Spotify.PlaylistPermission.PRIVATE }
        assertTrue(PrivatePlaylist.keep(context, "p"))
        assertEquals(listOf("close p"), asked)
        open = true
        takes = { false }
        assertFalse(PrivatePlaylist.keep(context, "p"))
        assertEquals("remove p", asked.last())
    }

    @Test
    fun `one that could not be removed is taken away before the next one is made`() = runBlocking {
        takes = { false }
        removes = { false }
        holds = { null }
        assertNull(make())
        assertTrue(note.exists())
        asked.clear()
        // The connection is back.
        var id = "p"
        makes = { id = "q"; PrivatePlaylist.Created(id) }
        takes = { true }
        removes = { true }
        holds = { 0 }
        assertEquals("q", make())
        assertEquals(listOf("remove p", "create", "close q"), asked)
        assertFalse(note.exists())
    }

    @Test
    fun `one that is left when the app ends is taken away at the next start`() = runBlocking {
        val closing = CompletableDeferred<Unit>()
        var noted = false
        takes = { noted = note.exists(); closing.complete(Unit); false }
        removes = { false }
        assertNull(make())
        assertTrue("it is noted before the account is asked", noted)
        asked.clear()
        removes = { true }
        PrivatePlaylist.tidy(context)
        assertEquals(listOf("remove p"), asked)
        assertFalse(note.exists())
        PrivatePlaylist.tidy(context)
        assertEquals(1, asked.size)
    }

    @Test
    fun `a leftover that the listener filled stays`() = runBlocking {
        takes = { false }
        removes = { false }
        make()
        asked.clear()
        holds = { 12 }
        PrivatePlaylist.tidy(context)
        assertEquals(emptyList<String>(), asked)
        assertFalse(note.exists())
    }

    @Test
    fun `one that may not be listed is removed, and none is made without an account`() = runBlocking {
        makes = { PrivatePlaylist.Created("p", isListed = false) }
        assertNull(make())
        assertEquals(listOf("create", "remove p"), asked)
        asked.clear()
        makes = { PrivatePlaylist.Created(null) }
        assertNull(make())
        assertEquals(listOf("create"), asked)
    }

    @Test
    fun `one that nobody waits for any more is removed`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        makes = { started.complete(Unit); answer.await(); PrivatePlaylist.Created("p") }
        val page = launch(Dispatchers.Default) { make() }
        started.await()
        page.cancelAndJoin()
        answer.complete(Unit)
        val end = System.nanoTime() + 5_000_000_000
        while ("remove p" !in asked && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
        assertEquals(listOf("create", "close p", "remove p"), asked)
    }

    @Test
    fun `a lost answer after the songs is asked for again`() = runBlocking {
        var answers = 0
        says = { if (++answers == 1) null else Spotify.PlaylistPermission.PUBLIC }
        takes = { false }
        assertFalse(PrivatePlaylist.keep(context, "p"))
        assertEquals("remove p", asked.last())
    }
}
