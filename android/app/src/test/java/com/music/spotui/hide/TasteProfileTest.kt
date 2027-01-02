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

package com.music.spotui.hide

import android.app.Application
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.play.PrivateSession
import com.music.spotui.stream.SettingsBackup
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the app learns from songs and lists outside the taste profile, and what a backup keeps of the choices. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TasteProfileTest {
    private val context = RuntimeEnvironment.getApplication()
    private val list = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"
    private val song = "4uLU6hMCjMI75M1A2tKUQC"
    private val other = "7ouMYWpwJ422jRcDASZB7P"

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(context, "", "")
        PrivateSession.resetForTest(context)
        clearChoices()
        ListeningSignals.clear()
    }

    @After
    fun tearDown() = setUp()

    private fun clearChoices() {
        TasteProfile.set(context, list, false)
        TasteProfile.set(context, "spotify:track:$song", false)
        HiddenSongs.set(context, list, song, false)
        runBlocking { ChoiceStore.settle() }
    }

    private fun model(id: String, n: Int) = SongsModel(n, "Song $n", "Album", "Artist $n", "", "spotify:track:$id", spotifyTrackId = id, durationMs = 200_000)

    private fun hear(id: String) {
        val now = System.currentTimeMillis()
        ListeningSignals.notePlayStarted(id, now)
        ListeningSignals.notePlayEnded(id, 195_000, 200_000, now)
    }

    @Test
    fun anExcludedSongLeavesNoSignal() {
        TasteProfile.set(context, "spotify:track:$song", true)
        hear(song)
        hear(other)
        assertEquals(0L, ListeningSignals.lastPlayed(song))
        assertTrue(ListeningSignals.lastPlayed(other) > 0)
        TasteProfile.set(context, "spotify:track:$song", false)
        hear(song)
        assertTrue(ListeningSignals.lastPlayed(song) > 0)
    }

    @Test
    fun aListOutsideTheTasteProfileCountsOnlyWhileItPlays() {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        try {
            val songs = listOf(model(song, 91), model(other, 92))
            state.replaceQueueByUser(songs, SpotifyPlaybackContext("playlist", list.substringAfterLast(':')), null)
            state.updateSongState("", "Song 91", "Artist 91", true, 91, 0, "")
            assertFalse(TasteProfile.leavesOut(song))
            TasteProfile.set(context, list, true)
            assertTrue(TasteProfile.leavesOut(song))
            hear(song)
            assertEquals(0L, ListeningSignals.lastPlayed(song))
            // The same song from another list counts.
            state.replaceQueueByUser(songs, SpotifyPlaybackContext("playlist", "37i9dQZEVXcJZyENOWUFo7"), null)
            state.updateSongState("", "Song 91", "Artist 91", true, 91, 0, "")
            assertFalse(TasteProfile.leavesOut(song))
        } finally {
            SongPlayer.unbindState(state)
        }
    }

    /** The next song is heard in the blend before the state names it. */
    @Test
    fun theSongThatBeginsInABlendIsFromTheListToo() {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        try {
            state.replaceQueueByUser(listOf(model(song, 91), model(other, 92)), SpotifyPlaybackContext("playlist", list.substringAfterLast(':')), null)
            state.updateSongState("", "Song 91", "Artist 91", true, 91, 0, "")
            TasteProfile.set(context, list, true)
            assertTrue(TasteProfile.leavesOut(other))
            assertFalse("a song that is not in the queue", TasteProfile.leavesOut("3zOYmiNOuyDL0ClxJcEJ0T"))
        } finally {
            SongPlayer.unbindState(state)
        }
    }

    @Test
    fun aBackupOfTheSettingsKeepsWhatNoAccountHoldsAndTheLookDoesNot() {
        assertFalse(JSONObject(SettingsBackup.export(context, false)).has("choices"))
        val before = SettingsBackup.fingerprint(context, false)
        HiddenSongs.set(context, list, song, true)
        TasteProfile.set(context, list, true)
        assertTrue("an automatic backup notices the change", before != SettingsBackup.fingerprint(context, false))
        val saved = SettingsBackup.export(context, false)
        assertFalse(JSONObject(SettingsBackup.export(context, true)).has("choices"))
        clearChoices()
        SettingsBackup.restore(context, saved, false)
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(TasteProfile.excludes(list))
    }
}
