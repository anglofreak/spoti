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
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which songs show as added: one question for the rows of a screen, and changes at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddedTest {
    private val service = Added.reader
    private val asked = java.util.Collections.synchronizedList(ArrayList<List<String>>())

    @After
    fun restore() { Added.reader = service }

    private fun id(name: String) = name.padEnd(22, '0')

    private fun answer(vararg added: String) {
        Added.reader = { uris -> asked += uris; Result.success(uris.map { uri -> added.any { uri.endsWith(id(it)) } }) }
    }

    private fun awaitQuestions(count: Int) = runBlocking {
        repeat(100) { if (asked.size < count) delay(20) }
        delay(50)
        assertEquals(count, asked.size)
    }

    @Test
    fun rowsThatComeTogetherAreAskedAboutOnce() {
        answer("addedRowOne")
        listOf("addedRowOne", "addedRowTwo", "addedRowOne").forEach { Added.ask(id(it)) }
        Added.ask("not a catalogue id")
        awaitQuestions(1)
        assertEquals(listOf("spotify:track:" + id("addedRowOne"), "spotify:track:" + id("addedRowTwo")), asked.single())
        assertTrue(Added.known(id("addedRowOne")))
        assertFalse(Added.known(id("addedRowTwo")))
        Added.ask(id("addedRowTwo"))
        awaitQuestions(1)
    }

    @Test
    fun aChangeInTheAppShowsAtOnce() {
        answer()
        val song = id("addedChange")
        SongPlaylists.keep(song, setOf("gym"))
        SongPlaylists.changed("road", listOf(song), present = true)
        assertTrue(Added.known(song))
        SongPlaylists.changed("road", listOf(song), present = false)
        assertTrue("it is still in the other playlist", Added.known(song))
        SongPlaylists.changed("gym", listOf(song), present = false)
        assertFalse(Added.known(song))
    }
}
