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
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.playlistedit.EditPageTopBar
import com.music.spotui.smart.AllOf
import com.music.spotui.smart.Criteria
import com.music.spotui.smart.Operator
import com.music.spotui.smart.Recordings
import com.music.spotui.smart.Rule
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.smart.forgetMusicOfOtherTests
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.io.File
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
import org.robolectric.annotation.GraphicsMode

/** The page of a smart playlist and the editor of its rules, as they are drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartPagesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()

    @Before
    fun setUp() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, app as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
        SoundFx::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(app, "cookie-pages-${System.nanoTime()}", "")
        HomeCache.forgetCatalogForTest()
        forgetMusicOfOtherTests()
        HomeCache.clear(app)
        File(app.filesDir, "smart-playlists.json").delete()
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(app, "", "")
        HomeCache.clear(app)
        File(app.filesDir, "smart-playlists.json").delete()
        RuntimeEnvironment.setFontScale(1f)
    }

    private val rules = SmartDraft().adding(RuleField.LIKED).adding(RuleField.PLAYS).adding(RuleField.LAST_PLAYED).adding(RuleField.TAG).adding(RuleField.ARTIST)

    private fun editor(holder: (SmartDraft) -> Unit = {}, start: SmartDraft = rules, choices: RuleChoices = RuleChoices()): @Composable (ComponentActivity) -> Unit = {
        var draft by remember { mutableStateOf(start) }
        SmartEditorBody("", {}, draft, { draft = it; holder(it) }, choices)
    }

    @Test
    fun theEditorFitsEveryWindow() = SourceLanguageTables.inLanguage(app, "de") {
        val wrong = listOf(
            PhoneWindow(360, 640), PhoneWindow(411, 890), PhoneWindow(300, 520, 2f, buttons = 48), PhoneWindow(780, 360, cutout = 40), PhoneWindow(360, 640, rightToLeft = true),
        ).flatMap { window ->
            window.open(editor()) {
                val found = mutableListOf<String>()
                for (step in 0..14) {
                    // What the window's edge cuts comes with the next step.
                    found += window.faults(controls().filterNot { it.cut }, emptyList(), least = 36f).filterNot { "under a system bar" in it }
                    scroll(120f)
                }
                found.distinct().map { "$window: $it" }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The number of songs is what tells whether the rules are right, so it stays with the largest text. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theBarShowsHowManySongsMatchInEveryTextSize() {
        for (window in listOf(PhoneWindow(411, 890), PhoneWindow(360, 640, 1.5f), PhoneWindow(360, 640, 2f))) {
            window.open({ Column { EditPageTopBar(title = "", onBack = {}, center = { EditorTitle("Edit rules", 42, 80.dp) }) } }) {
                assertTrue(shows("Edit rules", "42 songs match"))
                assertEquals("$window", emptyList<String>(), clipped())
            }
        }
    }

    @Test
    fun aShareOfTheSongsIsNamedAsALimit() {
        val share = SmartDraft.of(Criteria(AllOf(Rule(Operator.IS, "loved", true)), limitPercent = 25))
        PhoneWindow(411, 890).open(editor(start = share)) { assertTrue(shows("25%")) }
    }

    @Test
    fun rulesAreChangedAndRemoved() {
        var now = rules
        PhoneWindow(411, 1600).open(editor({ now = it })) {
            assertTrue(shows("Liked", "Plays", "Last played", "Add rule", "Sort by", "Limit"))
            press("Match any")
            assertFalse(now.all)
            press("Liked")
            assertFalse((now.rows[0] as EditedRule).on)
            press("months")
            assertFalse((now.rows[2] as EditedRule).months)
            press("Remove")
            assertEquals(4, now.rows.size)
        }
    }

    @Test
    fun aTagOrPlaylistThatIsGoneIsNamed() {
        val tag = SmartDraft().adding(RuleField.TAG).let { it.with((it.rows[0] as EditedRule).copy(value = "Gym")) }
        PhoneWindow(411, 890).open(editor(start = tag)) { assertTrue(shows("Gym", "No longer available")) }
        PhoneWindow(411, 890).open(editor(start = tag, choices = RuleChoices(tags = listOf("gym")))) { assertFalse("No longer available" in texts()) }
        val list = SmartDraft().adding(RuleField.PLAYLIST).let { it.with((it.rows[0] as EditedRule).copy(value = "p1")) }
        PhoneWindow(411, 890).open(editor(start = list)) { assertTrue(shows("No longer available")) }
        PhoneWindow(411, 890).open(editor(start = list, choices = RuleChoices(playlists = mapOf("p1" to "Party")))) {
            assertTrue(shows("Party"))
            assertFalse("No longer available" in texts())
        }
    }

    private fun song(n: Int) = "smartPagesTrack000000$n".let { id ->
        SongsModel(Recordings.localId(id), "Song $n", "Album", "Artist $n", "", "spotify:track:$id", spotifyTrackId = id, durationMs = 180_000)
    }

    private fun page(id: String): @Composable (ComponentActivity) -> Unit = { activity ->
        val owner = remember {
            object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }.also {
                ViewModelProvider(it, viewModelFactory { initializer { PlayerViewModel(state, AppRepository(Api(activity))) } })[PlayerViewModel::class.java]
            }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { SmartPlaylistScreen(remember { NavController(activity) }, id) }
    }

    @Test
    fun thePageShowsItsSongsAndFollowsNewRules() {
        HomeCache.persistent(app).saveLikedSongs(HomeCache.accountCacheKey(app), listOf(song(2), song(1)))
        val made = SmartPlaylists.create(app, "My mix", Criteria(AllOf(Rule(Operator.IS, "loved", true)), sort = "title"))!!
        for (window in listOf(PhoneWindow(411, 1200), PhoneWindow(780, 900, cutout = 40))) window.open(page(made.id)) {
            assertTrue(shows("My mix", "Song 1", "Song 2", "Edit rules"))
            assertTrue(texts().indexOf("Song 1") < texts().indexOf("Song 2"))
            // Only a random order can be made anew.
            assertFalse("Refresh" in texts())
        }
        PhoneWindow(411, 1200).open(page(made.id)) {
            assertTrue(shows("Song 2"))
            SmartPlaylists.update(app, made.id) { it.copy(name = "Renamed", rules = it.rules.replace("title", "random").replace("true", "false")) }
            assertTrue(until { "Renamed" in texts() && "Song 1" !in texts() })
            assertTrue(shows("No songs yet"))
        }
    }

    @Test
    fun aPageWithoutAPlaylistIsEmpty() {
        PhoneWindow(411, 890).open(page("smart-gone")) { assertEquals(emptyList<String>(), texts()) }
    }
}
