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

package com.music.spotui.ui.screens

import android.app.Application
import android.os.Looper
import android.view.View
import com.metrolist.spotify.models.SpotifyInternalToken
import com.metrolist.spotify.models.SpotifyPaging
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.podcast.SavedEpisodes
import com.music.spotui.podcast.YourEpisodes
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

/** What the save sheet checks when the answer about the song is there before the listener's playlists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SaveChoicesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val song = SongsModel(id = 1, title = "Song", album = "", singer = "", coverUri = "", url = "", spotifyTrackId = "track")
    private val episode = SongsModel(id = 2, title = "Episode", album = "Show", singer = "Show", coverUri = "", url = "episode:ep1", spotifyTrackId = "")
    private val mine = PlaylistPicker.Choice("mine", "Mine", "", 1)
    private val empty = PlaylistPicker.Choice("empty", "Empty", "", 1)
    private val theirs = PlaylistPicker.Choice("theirs", "Theirs", "", 1, kept = true)
    private val yourEpisodes = PlaylistPicker.Choice(SavedEpisodes.LIST_ID, "Your Episodes", "", 1)
    private val defaultReader = YourEpisodes.reader
    private val defaultSender = YourEpisodes.sender
    private val defaultSession = YourEpisodes.session
    private val defaultSavedSource = SavedEpisodes.source
    private val defaultSavedVideos = SavedEpisodes.videos
    private val defaultTokenSource = SpotifyTokenProvider.tokenSource

    @Suppress("UNCHECKED_CAST")
    private val held = PlaylistPicker::class.java.getDeclaredField("held").apply { isAccessible = true }.get(PlaylistPicker) as MutableMap<PlaylistPicker.Order, Any>

    /** The playlists of the account, as if they had been read just now. */
    private fun playlists(vararg choices: PlaylistPicker.Choice) {
        held[PlaylistPicker.Order.RECENTS] = Class.forName("com.music.spotui.playlistedit.PlaylistPicker\$Held").declaredConstructors.first { it.parameterCount == 3 }
            .apply { isAccessible = true }.newInstance(HomeCache.generation(), choices.asList(), System.nanoTime() / 1_000_000L)
    }

    private fun sheet() = SaveChoices(RuntimeEnvironment.getApplication(), listOf(song), null, null, SaveSheetStart.FULL)

    @Before
    fun start() {
        held.clear()
        SpotifyTokenProvider.tokenSource = { spDc, _ -> Result.success(SpotifyInternalToken("tok-$spDc", System.currentTimeMillis() + 3_600_000L)) }
        SavedEpisodes.source = { Result.success(SpotifyPaging(emptyList(), total = 0)) }
        SavedEpisodes.videos = { Result.success(emptySet()) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-save-choices", "")
        SavedEpisodes.list.forget()
    }

    @After
    fun forget() {
        held.clear()
        YourEpisodes.reader = defaultReader
        YourEpisodes.sender = defaultSender
        YourEpisodes.session = defaultSession
        SavedEpisodes.source = defaultSavedSource
        SavedEpisodes.videos = defaultSavedVideos
        SpotifyTokenProvider.tokenSource = defaultTokenSource
        SavedEpisodes.list.forget()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
    }

    @Test
    fun anAnswerBeforeThePlaylistsLeavesThoseOfOthersUnchecked() {
        val save = sheet()
        assertNull(save.playlists)
        save.found(setOf("mine", "theirs"))
        playlists(mine, empty, theirs)
        runBlocking { save.read() }
        assertTrue(save.isChecked("mine"))
        assertFalse(save.isChecked("empty"))
        // The listener did not add the song there and so cannot take it out.
        assertFalse(save.isChecked("theirs"))
        assertEquals(listOf(mine), save.saved)
        assertFalse(save.changed)
    }

    /** A playlist of somebody else that was followed on another device is not in the list kept on the phone. */
    @Test
    fun aPlaylistOfSomebodyElseReadLaterIsUncheckedAgain() {
        playlists(mine, empty)
        val save = sheet()
        save.found(setOf("mine", "theirs"))
        playlists(mine, empty, theirs)
        runBlocking { save.read() }
        assertTrue(save.isChecked("mine"))
        assertFalse(save.isChecked("theirs"))
        assertEquals(listOf(mine), save.saved)
        assertFalse(save.changed)
    }

    @Test
    fun whatTheListenerChoseStaysWhenThePlaylistsAreReadAgain() {
        playlists(mine, empty)
        val save = sheet()
        save.found(setOf("mine", "theirs"))
        val view = View(RuntimeEnvironment.getApplication())
        save.toggle("mine", view)
        save.toggle("empty", view)
        playlists(mine, empty, theirs)
        runBlocking { save.read() }
        assertFalse(save.isChecked("mine"))
        assertTrue(save.isChecked("empty"))
        assertEquals("the row stays where it is", listOf(mine), save.saved)
        assertTrue(save.changed)
    }

    @Test
    fun anAnswerAfterThePlaylistsSaysTheSame() {
        playlists(mine, empty, theirs)
        val save = sheet()
        save.found(setOf("mine", "theirs"))
        assertTrue(save.isChecked("mine"))
        assertFalse(save.isChecked("theirs"))
        assertEquals(listOf(mine), save.saved)
        assertFalse(save.changed)
    }

    @Test
    fun anEpisodeOffersOnlyOwnPlaylistsAndTracksYourEpisodesAsItsDefault() = runBlocking {
        playlists(mine, theirs, yourEpisodes)
        val sent = mutableListOf<Pair<String, Boolean>>()
        YourEpisodes.session = { true }
        YourEpisodes.reader = { Result.success(true) }
        YourEpisodes.sender = { uri, saved -> sent += uri to saved; Result.success(Unit) }

        val save = SaveChoices(context, listOf(episode), null, null, SaveSheetStart.FULL)
        assertEquals("ep1", save.episodeId)
        assertTrue(save.hasDefault)
        // Playlists of others and the "Your Episodes" playlist itself are omitted for an episode.
        assertEquals(listOf("mine"), save.playlists?.map { it.id })
        assertFalse(save.liked)

        // findSaved updates liked and likedAbove from the account when untouched.
        save.findSaved()
        assertTrue(save.liked)
        assertTrue(save.likedAbove)
        assertFalse(save.changed)

        // Unchecking Your Episodes marks changed and applies once through YourEpisodes.
        save.toggleLiked(View(context))
        assertFalse(save.liked)
        assertTrue(save.changed)
        save.apply()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("spotify:episode:ep1" to false), sent)
        // A second apply sends nothing more.
        save.apply()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, sent.size)
    }

    @Test
    fun findSavedPreservesAnEarlierUserToggleOnAnEpisode() = runBlocking {
        playlists(mine)
        YourEpisodes.session = { true }
        YourEpisodes.reader = { Result.success(true) }

        val save = SaveChoices(context, listOf(episode), null, null, SaveSheetStart.FULL)
        // Listener toggled on before lookup finished; lookup finds it was already saved, so changed becomes false.
        save.toggleLiked(View(context))
        assertTrue(save.liked)
        save.findSaved()
        assertTrue(save.liked)
        assertFalse(save.changed)
    }
}
