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

package com.music.spotui.ui.artist

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavController
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ArtistPageCache
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistEvent
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistPlaylist
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.library.BlockedArtists
import com.music.spotui.ui.components.InWindowSheetHost
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.WindowHost
import java.time.LocalDate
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

/** The page of an artist: its sections, its tabs and what it does with an artist who lacks some of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArtistPageTest {
    private val context: Application = RuntimeEnvironment.getApplication()

    @Before
    @After
    fun forget() {
        ArtistPageCache.clear()
        BlockedArtists.set(context, ID, NAME, false)
    }

    private fun song(place: Int) = SongsModel(place, "Song $place", "Album", NAME, "", "spotify:track:$place", "$place", durationMs = 200_000)

    private fun release(name: String, type: String, time: String) = AlbumsModel(0, NAME, "", name, time, type = type, spotifyId = name)

    private val releases = listOf(
        release("Newest", "album", LocalDate.now().minusDays(3).toString()),
        release("Loved", "single", "2022-03-04"),
        release("Known", "album", "2020-01-31"),
        release("Small", "ep", "2019-07-12"),
        release("Oldest", "single", "2018-07-12"),
    )

    private val full = ArtistOverviewModel(
        id = ID,
        name = NAME,
        verified = true,
        monthlyListeners = 38_888_888,
        biography = "They began in a garage.",
        topTracks = (1..10).map { ArtistTrackUi(song(it), playcount = 1_000_000L * (11 - it)) },
        popularReleases = releases,
        discography = releases,
        leadingReleases = releases,
        latestReleaseId = "Newest",
        featuring = listOf(ArtistPlaylist("mix", "Garage Mix", "", "One, Two and more")),
        ownPlaylists = listOf(ArtistPlaylist("own", "What we hear", "", owner = NAME)),
        relatedArtists = listOf(ArtistsModel("Cellar Band", "", "cellar")),
        appearsOn = listOf(release("Of others", "compilation", "2016-01-01")),
        events = (1..12).map { ArtistEvent("e$it", "Evening $it", "2099-04-%02dT19:00+02:00".format(it), "Oslo", "Hall $it") },
        eventCount = 12,
    )

    private fun open(
        artist: ArtistOverviewModel,
        widthDp: Int = 400,
        heightDp: Int = 5000,
        screen: @Composable (NavController) -> Unit = { ArtistScreen(it, artist.name, artist.id) },
    ): WindowHost {
        ArtistPageCache.put(artist)
        val state = CurrentSongState()
        val repository = AppRepository(Api(context))
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        val models = ViewModelProvider(owner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                (if (modelClass == ArtistViewModel::class.java) ArtistViewModel(repository, state) else PlayerViewModel(state, repository)) as T
        })
        models[ArtistViewModel::class.java]
        models[PlayerViewModel::class.java]
        return WindowHost(widthDp, heightDp) {
            val cover = remember { SheetCover() }
            cover.hostView = LocalView.current
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner, LocalSheetCover provides cover) {
                screen(remember { NavController(context) })
                InWindowSheetHost(cover)
            }
        }
    }

    private fun WindowHost.texts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun WindowHost.labels() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    /** Presses the element that shows [text], or that a screen reader calls so. */
    private fun WindowHost.press(text: String) {
        fun shows(node: SemanticsNode): Boolean =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } ||
                text in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() || node.children.any(::shows)
        val pressed = nodes().last { SemanticsActions.OnClick in it.config && shows(it) }
        checkNotNull(pressed.config[SemanticsActions.OnClick].action).invoke()
        settle()
    }

    /** Scrolls the list of the page by [px]. */
    private fun WindowHost.scroll(px: Float) {
        val list = nodes().first { SemanticsActions.ScrollBy in it.config && SemanticsProperties.VerticalScrollAxisRange in it.config }
        checkNotNull(list.config[SemanticsActions.ScrollBy].action).invoke(0f, px)
        settle()
    }

    /** Opens the releases or the songs of an artist with many of both. */
    private fun openAll(songs: Boolean): WindowHost {
        val many = full.copy(discography = (1..40).map { release("Album $it", "album", "2020-01-%02d".format(it % 28 + 1)) })
        return open(many, heightDp = 700) { DiscographyScreen(it, many.name, many.id, startWithSongs = songs) }
    }

    @Test
    fun theTitleOfAllReleasesGoesIntoTheBar() {
        val page = openAll(songs = false)
        fun titles() = page.nodes().filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Releases" } }
        assertEquals("only the heading at the top", 1, titles().size)
        val heading = titles().single().boundsInRoot
        page.scroll(3000f)
        val title = titles().single().boundsInRoot
        assertTrue("$title is in the bar, above $heading", title.bottom < heading.top)
        assertEquals("$title is in the middle", page.nodes().first().boundsInRoot.center.x, title.center.x, 2f)
        page.scroll(-9000f)
        assertEquals("back at the top only the heading is left", heading, titles().single().boundsInRoot)
    }

    @Test
    fun theTitleOfAllSongsGoesIntoTheBar() {
        val page = openAll(songs = true)
        assertEquals(1, page.texts().count { it == "Songs" })
        page.scroll(3000f)
        assertEquals("${page.texts()}", 1, page.texts().count { it == "Songs" })
        assertFalse("the heading has gone: ${page.texts()}", page.texts().any { it.startsWith("\u2068$NAME") })
    }

    private fun List<String>.inOrder(vararg wanted: String) {
        val places = wanted.map { indexOf(it) }
        assertFalse("${wanted.zip(places)} in $this", -1 in places)
        assertEquals("$this", places.sorted(), places)
    }

    @Test
    fun theSectionsStandInTheOrderOfTheOfficialApp() {
        val page = open(full)
        page.texts().inOrder(
            NAME, "Verified by Spotify", "38.9M monthly listeners", "Listen to the new album",
            "Popular", "Song 1", "10,000,000", "Song 6", "See more", "Popular releases", "Albums", "Singles", "EPs",
            "Latest release", "Newest", "Loved", "Known", "Small", "See discography", "Featuring $NAME", "One, Two and more",
            "About", "Artist Playlists", "What we hear", "Fans also like", "Cellar Band", "Appears on", "Of others",
        )
        assertTrue("Follow $NAME" in page.labels())
        assertFalse("the seventh song waits for See more", "Song 7" in page.texts())
        assertFalse("four releases are enough", "Oldest" in page.texts())
    }

    @Test
    fun seeMoreShowsTenSongs() {
        val page = open(full)
        page.press("See more")
        page.texts().inOrder("Song 6", "Song 10", "See less")
        page.press("See less")
        assertFalse("Song 7" in page.texts())
    }

    @Test
    fun aChipNarrowsTheReleasesAndASecondTapShowsAllAgain() {
        val page = open(full)
        page.press("Singles")
        page.texts().inOrder("Loved", "Oldest")
        assertFalse("Known" in page.texts())
        page.press("All")
        page.texts().inOrder("Newest", "Loved", "Known", "Small")
    }

    @Test
    fun theOtherTabListsTheConcerts() {
        val page = open(full)
        page.press("Events")
        page.texts().inOrder("Wed, 7:00 PM • Hall 1", "Sun, 7:00 PM • Hall 5", "See all events")
        assertEquals("five of the twelve", 5, page.texts().count { it == "Oslo" })
        assertFalse("Popular" in page.texts())
        page.press("Music")
        assertTrue("Popular" in page.texts())
    }

    @Test
    fun anArtistWithLittleHasNoEmptySections() {
        val page = open(ArtistOverviewModel(id = ID, name = NAME, topTracks = listOf(ArtistTrackUi(song(1), 12)), discography = releases.takeLast(1)))
        page.texts().inOrder(NAME, "Popular", "Song 1", "< 1000", "Popular releases", "Oldest")
        for (absent in listOf("Music", "Events", "Verified by Spotify", "See more", "All", "See discography", "About", "Fans also like")) {
            assertFalse(absent, absent in page.texts())
        }
    }

    @Test
    fun anArtistWithoutSongsHasNothingToPlay() {
        val page = open(ArtistOverviewModel(id = ID, name = NAME, monthlyListeners = 1, discography = releases))
        assertTrue(page.texts().toString(), "1 monthly listener" in page.texts())
        assertFalse(page.labels().toString(), page.labels().any { it == "Play" || it.endsWith("shuffle") })
    }

    @Test
    fun aBlockedArtistHasTheMarkInTheFollowButtonsPlace() {
        // Without the card "About", which has a Follow button of its own.
        val page = open(full.copy(monthlyListeners = null, biography = null))
        BlockedArtists.set(context, ID, NAME, true)
        page.settle()
        assertFalse(page.labels().toString(), "Follow $NAME" in page.labels())
        page.press("Allow to play this artist")
        assertTrue("Follow $NAME" in page.labels())
        assertFalse(BlockedArtists.isBlocked(context, ID, NAME))
    }

    @Test
    fun theBadgeSaysWhatItStandsFor() {
        val page = open(full, heightDp = 900)
        page.press("Verified by Spotify")
        assertTrue(page.texts().toString(), "Artist badges" in page.texts())
    }

    @Test
    fun theMenuNamesTheArtist() {
        val page = open(full, heightDp = 900)
        page.press("More options")
        page.texts().inOrder("Share", "Don't play this artist", "Go to artist radio", "Show Spotify Code")
    }

    @Test
    fun aNameOfTwoLinesStaysBetweenTheBarAndThePhotosEnd() {
        val long = "The Extraordinary Orchestra of Unforgettable Evenings"
        val page = open(full.copy(name = long), widthDp = 360, heightDp = 780)
        val name = page.text(long)
        assertTrue("$name", name.left >= 16 && name.right <= 344)
        assertTrue("$name", name.top >= 56 && name.bottom <= 270)
    }

    @Test
    fun aNameALittleTooWideForOneLineGetsSmaller() {
        // The room for the name changes with the window, and the text itself does not: in some width
        // just below the one that the name needs, it stays in one line of the same height.
        val heights = (300..420 step 10).associateWith { wide ->
            open(full.copy(name = "Twenty One Pilots"), widthDp = wide, heightDp = 780).text("Twenty One Pilots").run { bottom - top }
        }
        val one = heights.getValue(420)
        val lastOfTwo = heights.filterValues { it > one * 1.3f }.keys.maxOrNull()
        assertTrue("$heights", heights.values.all { it <= one * 1.05f || it > one * 1.3f })
        assertTrue("$heights", lastOfTwo == null || lastOfTwo < 390)
    }

    private companion object {
        const val ID = "0OdUWJ0sBjDrqHygGUXeCF"
        const val NAME = "Garage Band"
    }
}
