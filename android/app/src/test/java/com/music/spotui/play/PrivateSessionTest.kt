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
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.connect.ConnectManager
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.RecentItem
import com.music.spotui.data.preferences.addListeningHistory
import com.music.spotui.data.preferences.addRecentItem
import com.music.spotui.data.preferences.clearListeningHistory
import com.music.spotui.data.preferences.clearRecentItems
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.data.preferences.getRecentItems
import com.music.spotui.playcount.PlayCountMirror
import com.music.spotui.playcount.PlayCountSettings
import com.music.spotui.replay.compat.Song as ReplaySong
import com.music.spotui.replay.stats.ListeningRecorder
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.scrobble.ScrobbleSession
import com.music.spotui.scrobble.Scrobbler
import com.music.spotui.stream.ThemeStore
import java.io.File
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
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Tests the single Incognito switch, its 6-hour automatic end, every history/learning writer
 * that checks it, recent searches, and that Spotify Connect is off meanwhile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrivateSessionTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val historyFile = File(context.filesDir, "nbplay/history.tsv")

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        PrivateSession.resetForTest(context)
        historyFile.delete()
        PlayHistory.resetForTest()
        clearListeningHistory(context)
        clearRecentItems(context)
        ListeningSignals.clear()
        ListeningStats.init(context)
        ListeningStats.clear()
    }

    @After
    fun tearDown() {
        PrivateSession.resetForTest(context)
        historyFile.delete()
        PlayHistory.resetForTest()
        clearListeningHistory(context)
        clearRecentItems(context)
        ListeningSignals.clear()
        ListeningStats.clear()
    }

    @Test
    fun offByDefaultAndEndsAfterSixHours() {
        var now = 1_000_000_000L
        PrivateSession.clock = { now }

        assertFalse(PrivateSession.active(context))
        assertFalse(PrivateSession.state.value)
        assertEquals(0L, PrivateSession.remainingMs())

        PrivateSession.set(context, true)
        assertTrue(PrivateSession.active(context))
        assertTrue(PrivateSession.state.value)
        assertEquals(PrivateSession.DURATION_MS, PrivateSession.remainingMs())

        // Still active one millisecond before 6 hours.
        now += PrivateSession.DURATION_MS - 1L
        assertTrue(PrivateSession.active(context))

        // Ends automatically at 6 hours.
        now += 1L
        assertFalse(PrivateSession.active(context))
        assertFalse(PrivateSession.state.value)
        assertEquals(0L, PrivateSession.remainingMs())
    }

    @Test
    fun noOtherDeviceSeesWhatPlays() {
        context.getSharedPreferences("spotify_session", Context.MODE_PRIVATE).edit().putString("sp_dc", "cookie").commit()
        assertTrue(ConnectManager.mayConnect(context))
        PrivateSession.set(context, true)
        assertFalse(ConnectManager.mayConnect(context))
        PrivateSession.set(context, false)
        assertTrue(ConnectManager.mayConnect(context))
    }

    @Test
    fun pausesListeningHistoryPlayHistoryAndRecentSearches() {
        PrivateSession.set(context, true)

        addListeningHistory(
            context,
            HistoryEntry(ts = 100L, songId = 42, title = "Secret Track", singer = "Artist"),
        )
        assertTrue(getListeningHistory(context).isEmpty())

        PlayHistory.record(
            PlayHistory.Entry().apply {
                ts = System.currentTimeMillis()
                sid = "privatesessiontrack001"
                id = 42
                durMs = 200_000L
                playedMs = 190_000L
                title = "Secret Track"
                artist = "Artist"
                album = "Album"
            },
        )
        assertTrue(PlayHistory.recent(10).isEmpty())

        addRecentItem(context, RecentItem(type = "song", key = "k1", name = "Searched Song", singer = "Artist"))
        assertTrue(getRecentItems(context).isEmpty())

        // Turning off resumes history recording.
        PrivateSession.set(context, false)
        addListeningHistory(
            context,
            HistoryEntry(ts = 200L, songId = 43, title = "Normal Track", singer = "Artist"),
        )
        assertEquals(listOf("Normal Track"), getListeningHistory(context).map { it.title })
    }

    @Test
    fun thePagesAreGreyUntilItEnds() {
        var now = 1_000_000_000L
        PrivateSession.clock = { now }
        ThemeStore.init(context)
        fun page() = ThemeStore.map(ThemeStore.DEFAULT[0])
        val own = page()

        PrivateSession.set(context, true)
        assertEquals(0xFF202124.toInt(), page())
        now += PrivateSession.DURATION_MS
        assertFalse(PrivateSession.active(context))
        assertEquals(own, page())
    }

    @Test
    fun pausesListeningSignals() {
        val trackId = "4cOdK2wGLETKBW3PvgPWqT"
        val song = SongsModel(
            id = 1, title = "T", album = "A", singer = "S", coverUri = "",
            url = "spotify:track:$trackId", spotifyTrackId = trackId,
        )

        PrivateSession.set(context, true)
        ListeningSignals.rememberContextOpened("playlist:1", listOf(song), nowMs = 10_000L)
        ListeningSignals.noteSeen(listOf(trackId), nowMs = 10_000L)
        ListeningSignals.notePlayStarted(trackId, nowMs = 10_000L)
        ListeningSignals.notePlayEnded(trackId, 180_000L, 200_000L, nowMs = 190_000L)
        assertEquals(0L, ListeningSignals.lastPlayed(trackId))
        assertEquals(0.0, ListeningSignals.affinity(trackId, nowMs = 190_000L), 0.0001)

        PrivateSession.set(context, false)
        ListeningSignals.notePlayStarted(trackId, nowMs = 200_000L)
        assertEquals(200_000L, ListeningSignals.lastPlayed(trackId))
    }

    @Test
    fun pausesReplayRecorder() = runBlocking {
        val song = ReplaySong(
            videoId = "4cOdK2wGLETKBW3PvgPWqT",
            title = "Private Song",
            artist = "Artist",
            thumbnailUrl = null,
            durationMs = 180_000L,
        )
        PrivateSession.set(context, true)
        ListeningRecorder.onSample(song, 1_000L, 180_000L)
        Thread.sleep(20)
        ListeningRecorder.onSample(song, 60_000L, 180_000L)
        assertEquals(0L, ListeningStats.summary(ReplayPeriod.ALL_TIME).totalMs)
    }

    @Test
    fun pausesScrobblerSampling() {
        Scrobbler.start(context)
        val session = ReflectionHelpers.getField<ScrobbleSession>(Scrobbler, "session")
        val song = SongsModel(
            id = 5, title = "Track", album = "Album", singer = "Artist", coverUri = "",
            url = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            spotifyTrackId = "4cOdK2wGLETKBW3PvgPWqT",
            durationMs = 180_000,
        )
        PrivateSession.set(context, true)
        ReflectionHelpers.callInstanceMethod<Unit>(
            Scrobbler,
            "sample",
            ReflectionHelpers.ClassParameter.from(SongsModel::class.java, song),
            ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, 5_000L),
            ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, 180_000L),
        )
        // Session stayed stopped while private session is active.
        val activeKey = ReflectionHelpers.getField<String?>(session, "key")
        assertNull(activeKey)
    }

    @Test
    fun pausesPlayCountMirrorStatus() {
        PlayCountSettings.setEnabled(context, true)
        PrivateSession.set(context, true)
        assertEquals("Incognito", PlayCountMirror.statusText(context))
        PrivateSession.set(context, false)
        PlayCountSettings.setEnabled(context, false)
    }
}
