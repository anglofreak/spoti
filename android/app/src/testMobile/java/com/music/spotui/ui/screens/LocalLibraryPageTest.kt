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

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import com.music.spotui.MyApplication
import com.music.spotui.additions.Additions
import com.music.spotui.additions.EngineSongs
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.modes.AppModes
import com.music.spotui.smart.ReadyMade
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.smart.forgetMusicOfOtherTests
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.smart.RuleChoices
import com.music.spotui.ui.smart.RuleField
import com.music.spotui.ui.smart.SmartDraft
import com.music.spotui.ui.smart.SmartEditorBody
import com.music.spotui.ui.smart.SmartFlow
import com.music.spotui.ui.smart.likesExist
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Your Library while nobody is signed in: the + button and the smart playlists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalLibraryPageTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()

    @Before
    fun setUp() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, app as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
        SoundFx::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(app, "", "")
        HomeCache.forgetCatalogForTest()
        clean()
        AppModes.setModes(app, spotify = false, local = true, chosen = true)
        allowMusic(true)
    }

    @After
    fun tearDown() {
        clean()
        AppModes.setModes(app, spotify = true, local = false, chosen = true)
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun clean() {
        SmartFlow.step = null
        forgetMusicOfOtherTests()
        runBlocking { Additions.resetForTest() }
        HomeCache.clear(app)
        File(app.filesDir, "smart-playlists.json").delete()
        LikedAdditions.set(app, LIKED.id.toString(), LIKED, liked = false)
    }

    private fun allowMusic(on: Boolean) =
        shadowOf(app).run { if (on) grantPermissions(Manifest.permission.READ_MEDIA_AUDIO) else denyPermissions(Manifest.permission.READ_MEDIA_AUDIO) }

    private fun page(): @Composable (ComponentActivity) -> Unit = { activity ->
        val owner = remember {
            object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }.also {
                ViewModelProvider(it, viewModelFactory { initializer { PlayerViewModel(state, AppRepository(Api(activity))) } })[PlayerViewModel::class.java]
            }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { LocalLibraryScreen(remember { NavController(activity) }) }
    }

    private fun lists(count: Int) = repeat(count) { SmartPlaylists.create(app, "List ${it + 1}", ReadyMade.TOP_PLAYED.criteria()) }

    @Test
    fun thePlusOffersWhatWorksWithoutAnAccount() = PhoneWindow(411, 890).open(page()) {
        assertEquals(listOf("Search", "Create a playlist", "Settings"), descriptions().filter { it in setOf("Search", "Create a playlist", "Settings") })
        press("Create a playlist")
        assertTrue(until { SmartFlow.step is SmartFlow.Step.Choose })
        assertFalse("nothing can be liked yet", (SmartFlow.step as SmartFlow.Step.Choose).likes)
        assertFalse(File(app.filesDir, "smart-playlists.json").exists())
    }

    @Test
    fun likesOfOtherEnginesCount() {
        assertFalse(likesExist(app))
        assertTrue(LikedAdditions.set(app, LIKED.id.toString(), LIKED, liked = true))
        assertTrue(likesExist(app))
        LikedAdditions.set(app, LIKED.id.toString(), LIKED, liked = false)
        assertFalse(likesExist(app))
        AppModes.setModes(app, spotify = true, local = false, chosen = true)
        assertTrue("an account has Liked Songs", likesExist(app))
    }

    @Test
    fun rulesThatNeedAnAccountAreNotOffered() {
        val rules = SmartDraft().adding(RuleField.PLAYS)
        for (likes in listOf(true, false)) {
            assertEquals(likes, RuleField.LIKED in RuleChoices(likes = likes).fields(emptyList()))
            assertEquals(likes, RuleField.DATE_LIKED in RuleChoices(likes = likes).fields(emptyList()))
        }
        assertFalse(RuleField.PLAYLIST in RuleChoices(likes = false).fields(emptyList()))
        assertTrue(RuleField.PLAYS in RuleChoices(likes = false).fields(emptyList()))
        PhoneWindow(411, 890).open({ SmartEditorBody("", {}, rules, {}, RuleChoices(likes = false)) }) { assertTrue(shows("Plays")) }
    }

    @Test
    fun aLongListOfSmartPlaylistsIsShortened() {
        lists(7)
        PhoneWindow(411, 1200).open(page()) {
            assertTrue(shows("Smart playlists", "List 7", "List 4", "Show all"))
            assertFalse("List 3" in texts())
            press("Show all")
            assertTrue(shows("List 3", "List 1"))
            press("Search")
            type("list 2")
            assertTrue(until { "List 2" in texts() && "List 7" !in texts() })
        }
    }

    @Test
    fun aShortOneIsWhole() {
        lists(4)
        PhoneWindow(411, 1200).open(page()) {
            assertTrue(shows("List 4", "List 1"))
            assertFalse("Show all" in texts())
        }
    }

    @Test
    fun theyAreThereWithoutAccessToTheMusic() {
        allowMusic(false)
        PhoneWindow(411, 1200).open(page()) { assertFalse("Smart playlists" in texts()) }
        lists(1)
        PhoneWindow(411, 1200).open(page()) { assertTrue(shows("Smart playlists", "List 1")) }
    }

    /** The third button takes its room from the title, which must stay readable. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theTitleHasRoomBesideTheButtons() {
        fun inLanguage(tag: String, check: () -> Unit) = if (tag == "en") check() else SourceLanguageTables.inLanguage(app, tag, check)
        for (language in listOf("en", "de", "ru")) inLanguage(language) {
            for (window in listOf(PhoneWindow(411, 890), PhoneWindow(360, 640), PhoneWindow(360, 640, 1.3f), PhoneWindow(780, 360, cutout = 40), PhoneWindow(360, 640, rightToLeft = true))) window.open(page()) {
                settle()
                assertEquals("$language $window", emptyList<String>(), shortened() + broken())
                assertEquals("$language $window", emptyList<String>(), window.faults(controls().filter { it.whole.top < 106 }, emptyList(), least = 40f).filterNot { "under a system bar" in it })
            }
        }
    }

    private companion object {
        val LIKED = SongsModel(77, "Upload", "", "Someone", "", EngineSongs.youTubeAddress("abcdefghijk"))
    }
}
