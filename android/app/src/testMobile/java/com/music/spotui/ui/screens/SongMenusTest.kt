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
import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavController
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.di.CurrentSongState
import com.music.spotui.library.AiArtists
import com.music.spotui.ui.artist.ArtistMenuSheet
import com.music.spotui.ui.components.InWindowSheetHost
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.WindowHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The menus of songs and artists: where they open and that they offer the radio. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongMenusTest {
    private val context: Application = RuntimeEnvironment.getApplication()

    /** Gives the sheets the player that Hilt creates in the app. */
    private val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }.also {
        val player = PlayerViewModel(CurrentSongState(), AppRepository(Api(context)))
        ViewModelProvider(it, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = player as T
        })[PlayerViewModel::class.java]
    }

    /** The menu of a song looks for Google Play services, which check that the manifest names their version. */
    @Before
    fun nameThePlayServices() {
        val about = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).applicationInfo!!
        about.metaData = Bundle(about.metaData ?: Bundle()).apply { putInt("com.google.android.gms.version", PLAY_SERVICES) }
    }

    private val song = SongsModel(7, "Fisher Price", "Album", "zx!", "", "spotify:track:1abcdefghijklmnopqrstu", "1abcdefghijklmnopqrstu")

    private fun open(content: @Composable () -> Unit) = WindowHost(400, 1600) {
        val cover = remember { SheetCover() }
        cover.hostView = LocalView.current
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner, LocalSheetCover provides cover) {
            content()
            InWindowSheetHost(cover)
        }
    }

    private fun WindowHost.texts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    @Test
    fun everySongOfTheCatalogOffersItsRadio() {
        val rows = open { SongOptionsSheet(song, NavController(context), context, onDismiss = {}) }.texts()
        assertTrue("$rows", "Go to song radio" in rows)
    }

    @Test
    fun aFileOnThePhoneHasNoRadio() {
        val file = song.copy(url = "content://media/1", spotifyTrackId = "")
        val rows = open { SongOptionsSheet(file, NavController(context), context, onDismiss = {}) }.texts()
        assertTrue("$rows", "Add to Queue" in rows)
        assertFalse("$rows", "Go to song radio" in rows)
    }

    @Test
    fun theRowOfAnArtistAsksForTheirRadio() {
        var asked = 0
        val host = open { ArtistMenuSheet(ArtistsModel("zx!", "", "5L0NK02KAcJmap4DectuFr"), onRadio = { asked++ }, onDismiss = {}) }
        val row = host.nodes().first { node ->
            SemanticsActions.OnClick in node.config && (listOf(node) + node.children).any { part ->
                part.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Go to artist radio" }
            }
        }
        checkNotNull(row.config[SemanticsActions.OnClick].action).invoke()
        host.settle()
        assertEquals(1, asked)
    }

    /** The row that lets the app choose an artist again whom the community list names. */
    @Test
    fun anArtistOfTheAiListCanBeAllowed() {
        val id = "3h9rLaviiFj1TeEhdIRpP5"
        context.getSharedPreferences(AiArtists.PREFERENCES, 0).edit().clear().commit()
        AiArtists.reopen()
        AiArtists.source = { "Artist,Id\nListed,$id\n".byteInputStream() }
        try {
            fun rows(of: String) = open { ArtistMenuSheet(ArtistsModel("Listed", "", of), onRadio = {}, onDismiss = {}) }.run {
                repeat(20) { Thread.sleep(20); settle() }
                texts()
            }
            assertFalse("the switch is off", "Allow this artist" in rows(id))
            AiArtists.set(context, true)
            runBlocking { AiArtists.settle() }
            assertTrue("${rows(id)}", "Allow this artist" in rows(id))
            assertFalse("not in the list", "Allow this artist" in rows("5L0NK02KAcJmap4DectuFr"))
            AiArtists.allow(context, id, "Listed")
            assertFalse("allowed already", "Allow this artist" in rows(id))
        } finally {
            context.getSharedPreferences(AiArtists.PREFERENCES, 0).edit().clear().commit()
            AiArtists.reopen()
        }
    }

    @Test
    fun aLongPressOpensTheMenuInTheQueueAndTheHistory() {
        val opened = ArrayList<String>()
        val host = open {
            Column {
                QueueTrackRow(song.copy(title = "Now"), Color.White, playing = true, onMenu = { opened += "now" }) {}
                QueueUpcomingRow(song.copy(title = "Next"), checked = null, lifted = null, handle = null, offlineUnavailable = false, onMenu = { opened += "next" }) { opened += "played" }
                HistoryRow(HistoryEntry(ts = 1L, songId = 7, title = "Before", singer = "zx!"), onPlay = {}, onQueue = {}, onMenu = { opened += "before" }, onRemove = {})
            }
        }
        host.nodes().mapNotNull { it.config.getOrNull(SemanticsActions.OnLongClick)?.action }.forEach { it() }
        assertEquals(listOf("now", "next", "before"), opened)
    }

    private companion object {
        /** The version that the library of Google Play services expects in the manifest. */
        const val PLAY_SERVICES = 12451000
    }
}
