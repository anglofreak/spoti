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
package com.music.spotui.ui.tv

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.ViewModelStore
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.smart.AllOf
import com.music.spotui.smart.Criteria
import com.music.spotui.smart.Operator
import com.music.spotui.smart.Recordings
import com.music.spotui.smart.Rule
import com.music.spotui.smart.SmartFromPhone
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.smart.forgetMusicOfOtherTests
import com.music.spotui.stream.SoundFx
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Smart playlists in the TV's Library and on their page, used with the keys of a remote. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TvSmartPlaylistTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val repository = AppRepository(Api(app))
    private val opened = ViewModelStore()
    private val player = PlayerViewModel(state, repository).also { opened.put("player", it) }
    private val tokenSource = SpotifyTokenProvider.tokenSource
    private lateinit var pages: TvPages
    private lateinit var held: TvSmartSongs

    @Before
    fun setUp() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, app as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
        SoundFx::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        // The account of the test does not exist, and nobody is asked for it.
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(java.io.IOException("not part of the test")) }
        SpotifySession.changeSession(app, "cookie-tv-pages-${System.nanoTime()}", "")
        HomeCache.forgetCatalogForTest()
        forgetMusicOfOtherTests()
        clean()
    }

    @After
    fun tearDown() {
        // A page that is still open would ask for the songs of the next test's account.
        opened.clear()
        SpotifySession.changeSession(app, "", "")
        SpotifyTokenProvider.tokenSource = tokenSource
        SpotifyTokenProvider.retryNow()
        clean()
    }

    private fun clean() {
        HomeCache.clear(app)
        File(app.filesDir, "smart-playlists.json").delete()
        File(app.filesDir, "smart-from-phone").deleteRecursively()
        File(app.cacheDir, "smart-playlists").deleteRecursively()
    }

    private fun song(n: Int) = ("tvSmartTrack0000" + n.toString().padStart(6, '0')).let { id ->
        SongsModel(Recordings.localId(id), "Song $n", "Album", "Artist $n", "", "spotify:track:$id", spotifyTrackId = id, durationMs = 180_000 + n * 7)
    }

    private fun list(name: String, songs: Int, sort: String = "title", limit: Int = 0): SmartPlaylist {
        HomeCache.persistent(app).saveLikedSongs(HomeCache.accountCacheKey(app), (1..songs).map(::song))
        HomeCache.forgetCatalogForTest()
        val made = SmartPlaylists.create(app, name, Criteria(AllOf(Rule(Operator.IS, "loved", true)), sort = sort, limit = limit))!!
        SmartFromPhone.take(app, SmartFromPhone.collect(app)!!)
        return made
    }

    /** The TV's Library with what is opened from it. */
    private fun library(): @Composable (ComponentActivity) -> Unit = {
        val saved = rememberSaveableStateHolder()
        pages = remember { TvPages(TvDestination.Library, saved) }
        held = remember { TvSmartSongs() }
        val libraryModel = remember { LibraryViewModel(repository).also { opened.put("library", it) } }
        val liked = remember { LikedSongsViewModel(repository, state, app).also { opened.put("liked", it) } }
        Box(Modifier.fillMaxSize()) {
            pages.Show { page ->
                if (page is TvDestination.Playlist) {
                    TvSmartPlaylistScreen(page.id, held, chrome(), onGone = { pages.back() })
                } else {
                    TvLibraryScreen(
                        libraryModel, liked, player, AccountModel(), "", "", "", false, false, {}, {}, {}, {}, {},
                        onOpenPlaylist = { id, name -> pages.open(TvDestination.Playlist(id, name)) },
                        onOpenAlbum = { _, _, _ -> }, onOpenArtist = { _, _ -> },
                    )
                }
            }
        }
    }

    private fun chrome() = TvDetailChrome(
        player, AccountModel(), "", "", "", false, false, {}, {}, {}, {}, {}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _ -> },
    )

    /** The menu over the page, which is a window of its own. */
    private fun ShownPage.menu(use: ShownPage.() -> Unit) {
        press("More options")
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        ShownPage(dialog.window!!.decorView).use()
        settle()
        assertFalse(dialog.isShowing)
    }

    private fun tv(use: ShownPage.() -> Unit) = PhoneWindow(960, 540, status = 0).open(library(), use)

    @Test
    fun theLibraryIsAsBeforeWithoutOne() = tv {
        assertTrue(shows("Liked Songs"))
        assertFalse("Smart playlist" in texts())
        assertFalse(File(app.filesDir, "smart-playlists.json").exists())
        assertFalse(File(app.cacheDir, "smart-playlists").exists())
    }

    @Test
    fun aCardOpensThePageAndBackReturnsToIt() {
        list("My mix", 30)
        tv {
            assertTrue(shows("Liked Songs", "My mix", "Smart playlist"))
            // From the first card to the one beside it.
            assertTrue("the first card: ${focused()}", until { focused() == "Liked Songs" || focused().isNotEmpty() })
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            val card = focused()
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(shows("My mix", "Song 1", "30 songs"))
            assertTrue("the play button: ${focused()}", until { focused() == "Play" })
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(focused(), "Song 1" in focused())
            repeat(3) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertFalse(focused(), "Song 1 " in focused() + " ")
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals("Play", focused())
            pages.back()
            settle()
            assertTrue(shows("Liked Songs"))
            assertTrue("$card, now ${focused()}", until { focused() == card })
        }
    }

    @Test
    fun aRowIsFoundAgainAfterAnotherPage() {
        val made = list("My mix", 60)
        tv {
            pages.open(TvDestination.Playlist(made.id, made.name))
            assertTrue(shows("Song 1"))
            until { focused() == "Play" }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            repeat(25) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            val row = focused()
            assertTrue(row, "Song" in row)
            pages.open(TvDestination.Library)
            assertTrue(shows("Liked Songs"))
            pages.back()
            assertTrue("$row, now ${focused()}", until { focused() == row })
        }
    }

    @Test
    fun theMenuPlaysRefreshesAndDeletes() {
        val made = list("Dice", 40, sort = "random", limit = 10)
        tv {
            pages.open(TvDestination.Playlist(made.id, made.name))
            assertTrue(shows("10 songs"))
            val before = texts().filter { it.startsWith("Song ") }
            menu {
                assertTrue(shows("Dice", "Play", "Refresh", "Delete playlist", "Close"))
                assertEquals("nothing about rules", 5, texts().size)
                assertTrue("the first row: ${focused()}", until { focused() == "Play" })
                press("Refresh")
            }
            assertTrue(until { texts().filter { it.startsWith("Song ") }.let { it.isNotEmpty() && it != before } })
            menu { press("Delete playlist") }
            // It was the last one: the Library is shown as it was before there was any.
            assertTrue(until { !pages.canGoBack })
            assertTrue(shows("Liked Songs"))
            assertFalse("Smart playlist" in texts())
            assertTrue("a control has the focus", until { focused().isNotEmpty() })
            assertFalse(File(app.filesDir, "smart-playlists.json").exists())
        }
    }

    @Test
    fun onlyARandomOrderCanBeRefreshed() {
        val made = list("Fixed", 3)
        tv {
            pages.open(TvDestination.Playlist(made.id, made.name))
            assertTrue(shows("3 songs"))
            menu {
                assertTrue(shows("Play", "Delete playlist"))
                assertFalse("Refresh" in texts())
                press("Close")
            }
        }
    }

    @Test
    fun oneWithoutSongsSaysSo() {
        val made = list("Nothing", 0)
        tv {
            pages.open(TvDestination.Playlist(made.id, made.name))
            assertTrue(shows("Nothing", "No songs yet", "0 songs"))
            until { focused() == "Play" }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            menu {
                assertTrue(shows("Delete playlist"))
                assertFalse("Play" in texts())
                press("Close")
            }
            assertNull(state.queue.value.firstOrNull())
        }
    }

    /** How many of the pixels in [part] of the page are as light as the mark for a missing cover. */
    private fun ShownPage.light(part: Rect): Int {
        val shown = picture()
        return (part.top.toInt() until part.bottom.toInt()).sumOf { y ->
            (part.left.toInt() until part.right.toInt()).count { x -> android.graphics.Color.luminance(shown.getPixel(x, y)) > 0.2f }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun oneWithoutSongsHasThePictureOfAMissingCover() {
        val made = list("Nothing", 0)
        tv {
            assertTrue(shows("Nothing"))
            val card = controls().single { "Nothing" in it.name }.whole
            assertTrue("a blank card", light(card.deflate(card.width / 4)) > 50)
            pages.open(TvDestination.Playlist(made.id, made.name))
            assertTrue(shows("No songs yet"))
            // The cover stands at the left between the bar at the top and the name.
            assertTrue("a blank cover", light(Rect(120f, 130f, 230f, 230f)) > 50)
        }
    }

    @Test
    fun tenThousandSongsAreScrolledLikeTen() {
        val made = list("Everything", 10_000)
        tv {
            pages.open(TvDestination.Playlist(made.id, made.name))
            assertTrue(until { texts().any { it.endsWith("songs") && it.startsWith("10") } })
            until { focused() == "Play" }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            repeat(40) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertTrue(focused(), "Song" in focused())
            assertTrue("only the rows on the screen exist: ${texts().size}", texts().size < 60)
        }
    }

    @Test
    fun oneThatTheTvNoLongerHasClosesItsPage() {
        list("Mine", 2)
        tv {
            pages.open(TvDestination.Playlist("smart-gone", "Gone"))
            assertTrue(until { !pages.canGoBack })
        }
    }
}
