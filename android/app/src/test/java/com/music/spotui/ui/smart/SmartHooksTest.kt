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
package com.music.spotui.ui.smart

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.auto.CarIds
import com.music.spotui.auto.carPage
import com.music.spotui.auto.contextOfPlaylist
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.library.FolderTree
import com.music.spotui.library.LibraryFolders
import com.music.spotui.playlisttools.ExportFormat
import com.music.spotui.playlisttools.PlaylistTools
import com.music.spotui.smart.AllOf
import com.music.spotui.smart.Criteria
import com.music.spotui.smart.CriteriaJson
import com.music.spotui.smart.Operator
import com.music.spotui.smart.ReadyMade
import com.music.spotui.smart.Recordings
import com.music.spotui.smart.Rule
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.smart.forgetMusicOfOtherTests
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.ui.navigation.smartRoute
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.LibraryFilter
import com.music.spotui.ui.screens.LibrarySortOrder
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.PlaylistOwnerFilter
import com.music.spotui.ui.screens.buildFolderUiItems
import com.music.spotui.ui.screens.buildLibraryUiItems
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Duration
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Smart playlists in the parts of the app that know playlists: the Library, folders, files, the car. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartHooksTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val liked = Criteria(AllOf(Rule(Operator.IS, "loved", true)), sort = "title")

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(context, "cookie-hooks-${System.nanoTime()}", "")
        HomeCache.forgetCatalogForTest()
        forgetMusicOfOtherTests()
        HomeCache.clear(context)
        File(context.filesDir, "smart-playlists.json").delete()
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        File(context.filesDir, "smart-playlists.json").delete()
    }

    private fun list(id: String, name: String, folder: String = "") = SmartPlaylist("smart-$id", name, CriteriaJson.write(liked), 1L, folder)

    private fun entry(id: String, name: String = id) = LibraryEntry(id, name, "Playlist \u2022 Me", "", isPlaylist = true)

    private fun song(n: Int) = "smartHooksTrack000000$n".let { id ->
        SongsModel(Recordings.localId(id), "Song $n", "Album", "Artist", "", "spotify:track:$id", spotifyTrackId = id, durationMs = 180_000)
    }

    private fun tree(vararg uris: String) = FolderTree.build(uris.asList())

    private fun settle(done: () -> Boolean) {
        repeat(300) {
            if (done()) return
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        }
        assertTrue(done())
    }

    @Test
    fun `without a smart playlist the Library is the very same list`() {
        val entries = listOf(entry(HomeCache.LIKED_SONGS_ID), entry("p1"))
        assertSame(entries, withSmart(entries, emptyList()))
        assertEquals(entries, withSmart(context, entries))
        val folders = tree("spotify:start-group:f1:One", "spotify:playlist:p1", "spotify:end-group:f1")
        assertSame(folders, folders.with(emptyList()))
    }

    @Test
    fun `smart playlists follow the app's own rows and pass the filters of playlists`() {
        val own = listOf(HomeCache.LIKED_SONGS_ID, HomeCache.DOWNLOADS_ID).map { entry(it) }
        val all = withSmart(own + entry("p1"), listOf(list("a", "Top"), list("b", "Gems")))
        assertEquals(own.map { it.spotifyId } + listOf("smart-a", "smart-b", "p1"), all.map { it.spotifyId })
        fun shown(filter: LibraryFilter, owner: PlaylistOwnerFilter = PlaylistOwnerFilter.ALL, query: String = "") =
            buildLibraryUiItems(all, emptyList(), filter, query, LibrarySortOrder.ALPHABETICAL, owner, "Me").map { it.title }
        assertTrue(shown(LibraryFilter.PLAYLISTS).containsAll(listOf("Gems", "Top")))
        assertTrue(shown(LibraryFilter.PLAYLISTS, PlaylistOwnerFilter.BY_YOU).containsAll(listOf("Gems", "Top")))
        assertTrue(shown(LibraryFilter.PLAYLISTS, PlaylistOwnerFilter.BY_SPOTIFY).none { it in listOf("Gems", "Top") })
        assertTrue(shown(LibraryFilter.ALBUMS).isEmpty())
        assertEquals(listOf("Gems"), shown(LibraryFilter.ALL, query = "gem"))
    }

    @Test
    fun `a folder holds its smart playlist until it is gone`() {
        val folders = tree(
            "spotify:start-group:f1:One", "spotify:playlist:p1", "spotify:start-group:f2:Two", "spotify:end-group:f2", "spotify:end-group:f1", "spotify:playlist:p2",
        )
        val smart = listOf(list("a", "Inside", "f1"), list("b", "Deeper", "f2"), list("c", "Lost", "gone"), list("d", "Free"))
        val shown = folders.with(smart)
        assertEquals("f1", shown.folderOf("smart-a")?.id)
        assertEquals("f2", shown.folderOf("smart-b")?.id)
        assertNull(shown.folderOf("smart-c"))
        assertEquals(setOf("p1", "smart-a", "smart-b"), shown.playlistsIn("f1"))
        val entries = withSmart(listOf(entry("p1"), entry("p2")), smart)
        val inside = buildFolderUiItems(entries, shown, "f1", LibrarySortOrder.ALPHABETICAL, loaded = true, freshFolders = emptySet())
        assertEquals(setOf("Inside", "p1", "Two"), inside.map { it.title }.toSet())
        assertTrue(inside.none { it is LibraryUiItem.Missing })
        // The account never hears of them.
        assertTrue(folders.uris.none { "smart" in it })
    }

    @Test
    fun `moving a smart playlist changes this phone and not the account`() {
        val made = SmartPlaylists.create(context, "Mine", liked)!!
        val before = LibraryFolders.tree
        LibraryFolders.movePlaylist(context, made.id, "f1")
        settle { SmartPlaylists.find(context, made.id)?.folder == "f1" }
        assertSame(before, LibraryFolders.tree)
        LibraryFolders.movePlaylist(context, made.id, null)
        settle { SmartPlaylists.find(context, made.id)?.folder == "" }
    }

    /** Without a connection the account takes no change of a folder, so its smart playlists stay as they were. */
    @Test
    fun `a folder that could not be changed keeps its smart playlist`() {
        val made = SmartPlaylists.create(context, "Mine", liked, "f1")!!
        fun folder() = SmartPlaylists.find(context, made.id)?.folder
        val new = LibraryFolders.create(context, "New", listOf(made.id))
        settle { folder() == new }
        settle { folder() == "f1" }
        LibraryFolders.dissolve(context, "f1")
        settle { folder() == "" }
        settle { folder() == "f1" }
        LibraryFolders.deleteAll(context, "f1")
        settle { made.id !in LibraryFolders.leaving }
        assertEquals("f1", folder())
    }

    @Test
    fun `a length is given when that of every song is known`() {
        assertEquals("2 songs \u2022 6min", factsOf(listOf(song(1), song(2))))
        assertEquals("2 songs", factsOf(listOf(song(1), song(2).copy(durationMs = 0))))
    }

    @Test
    fun `the songs are found for the car, a folder and a file`() = runBlocking {
        val account = HomeCache.accountCacheKey(context)
        HomeCache.persistent(context).saveLikedSongs(account, listOf(song(2), song(1)))
        val made = SmartPlaylists.create(context, "Liked by name", liked)!!
        val answers = AppRepository(Api(context)).provideJoinedPlaylistSongs(made.id).toList()
        assertEquals(listOf("Song 1", "Song 2"), (answers.single() as Response.Success).data.map { it.title })
        val read = PlaylistTools.songs(context, made.id)!!
        assertEquals(listOf("Song 1", "Song 2"), read.all.map { it.title })
        assertTrue(read.addedKeys.isEmpty())
        assertNull(PlaylistTools.songs(context, "smart-gone"))
    }

    @Test
    fun `the car leads back to the page and names no list of the catalog`() {
        val made = SmartPlaylists.create(context, "Drive", liked)!!
        assertEquals(PhoneList("Drive", smartRoute(made.id)), carPage(context, CarIds.playlist(made.id), emptyList()))
        assertNull(carPage(context, CarIds.playlist("smart-gone"), emptyList()))
        assertNull(contextOfPlaylist(made.id))
        assertNotNull(contextOfPlaylist("37i9dQZF1DXcBWIGoYBM5M"))
    }

    @Test
    fun `rules are saved in a file and read again`() {
        val made = list("a", "Road \uD83D\uDE97").copy(rules = CriteriaJson.write(ReadyMade.FORGOTTEN_FAVORITES.criteria(25)))
        val text = SmartFiles.write(made)!!
        assertEquals("Road \uD83D\uDE97", JSONObject(text).getString("name"))
        for (start in listOf("", "\uFEFF", "\n  ")) {
            val read = SmartFiles.rules(ByteArrayInputStream((start + text).toByteArray()))!!
            assertEquals("Road \uD83D\uDE97", SmartFiles.nameIn(read))
            assertEquals(ReadyMade.FORGOTTEN_FAVORITES.criteria(25), CriteriaJson.read(read))
        }
        assertNull(SmartFiles.rules(ByteArrayInputStream("Title,Artist\na,b".toByteArray())))
        assertNull(SmartFiles.rules(ByteArrayInputStream(ByteArray(0))))
        assertNull(SmartFiles.nameIn("{}"))
        for (rules in listOf("", "[]", "{\"all\":")) assertNull("no rules, no file", SmartFiles.write(made.copy(rules = rules)))
        assertEquals(listOf(ExportFormat.CSV, ExportFormat.M3U), ExportFormat.entries.filter { it.fits("p1") })
        assertEquals(ExportFormat.entries, ExportFormat.entries.filter { it.fits(made.id) })
    }

    /** The names in the lists of the editor are not found by the test of the tables, which looks for calls. */
    @Test
    fun `every label of the editor is in every language`() {
        val labels = RuleField.entries.map { it.label } + Condition.entries.map { it.label } + SmartOrder.entries.map { it.label } +
            ReadyMade.entries.map { it.label } + listOf("Smart playlist", "Smart playlists", "No limit", "Limit", "Add rule", "days", "months")
        for (file in File("src/main/assets/lang").listFiles { file -> file.extension == "json" }!!) {
            val table = JSONObject(file.readText())
            assertEquals(file.name, emptyList<String>(), labels.filterNot { table.has(it) || it == "BPM" })
        }
    }
}
