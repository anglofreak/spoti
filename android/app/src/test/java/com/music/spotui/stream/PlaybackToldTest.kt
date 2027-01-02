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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.orpheon.OrpheonSpotify
import com.music.spotui.play.PrivateSession
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.ui.screens.averageKbps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What extensions are told of the song that plays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackToldTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var host: PluginHost

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        PrivateSession.resetForTest(context)
        host = PluginHost(context)
    }

    @After
    fun tearDown() {
        PrivateSession.resetForTest(context)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        host.close()
    }

    private fun play(song: SongsModel) = SongPlayer.bindState(
        CurrentSongState().apply {
            updateQueue(listOf(song))
            updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        },
    )

    private fun song(cover: String) =
        SongsModel(1, "Title", "Album", "Artist", cover, "spotify:track:$ID", ID, durationMs = 200_000)

    @Test
    fun theSongIsToldWithItsCoverButNotInIncognito() {
        val bridge = PluginProviderBridge(host)
        play(song("https://i.example.com/1"))
        val told = bridge.currentPlaybackSnapshot()
        assertEquals("Title", told.track?.title)
        assertEquals("https://i.example.com/1", told.track?.extras?.getString(PluginContract.ExtraKeys.ALBUM_ART_URL))
        assertEquals(200_000L, told.durationMs)
        assertNotNull(OrpheonSpotify.call(context, "player", "state", emptyList()))

        PrivateSession.set(context, true)
        val hidden = bridge.currentPlaybackSnapshot()
        assertEquals(PluginContract.PlaybackState.IDLE, hidden.state)
        assertNull(hidden.track)
        assertEquals(emptyList<String>(), hidden.queueUris)
        assertEquals("", hidden.providerLabel)
        assertNull(OrpheonSpotify.call(context, "player", "state", emptyList()))
        assertNull(OrpheonSpotify.call(context, "player", "queue", emptyList()))

        PrivateSession.set(context, false)
        assertEquals("Title", bridge.currentPlaybackSnapshot().track?.title)
    }

    @Test
    fun aCoverOnThePhoneIsNotHandedOut() {
        play(song("content://media/1"))
        assertNull(PluginProviderBridge(host).currentPlaybackSnapshot().track?.extras?.getString(PluginContract.ExtraKeys.ALBUM_ART_URL))
    }

    /** One minute with 1000 and three minutes with 200 kbit/s; the last two say nothing. */
    @Test
    fun theAverageBitrateCountsEachFileByItsLength() {
        assertEquals(400L, averageKbps(listOf(7_500_000L to 60_000, 4_500_000L to 180_000, 0L to 60_000, 5L to 0)))
        assertNull(averageKbps(listOf(0L to 0)))
    }

    private companion object {
        const val ID = "0000000000000000000001"
    }
}
