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

package com.music.spotui.ui.navigation

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.ui.AppWindow
import com.music.spotui.ui.PageControl
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.LocalPageWidth
import com.music.spotui.ui.window.WindowLayout
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.vibes.Decor
import com.music.spotui.vibes.VibeSettings
import com.music.spotui.vibes.Vibes
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tabs and the mini player at the side of a phone that lies on its side, and the pages beside them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SidePanelTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val song = SongsModel(
        id = 7, title = "A title that is much longer than the panel has room for", album = "Album",
        singer = "An artist with a long name", coverUri = "", url = "spotify:track:1", durationMs = 200_000,
    )

    /** A large phone, a usual one, and small ones with large text and navigation buttons. The title bar of the test's window takes 56 dp of the height. */
    private val windows = listOf(
        PhoneWindow(914, 467, cutout = 45), PhoneWindow(780, 416, cutout = 37), PhoneWindow(780, 416, rightToLeft = true),
        PhoneWindow(667, 431, 1.3f), PhoneWindow(640, 416, 2f, buttons = 48),
    )

    @Before
    fun prepare() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, app as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
        state.updateQueue(listOf(song, song.copy(id = 8)), null)
        state.updateSongState("", song.title, song.singer, false, song.id, 0, "A list")
    }

    @After
    fun reset() {
        app.getSharedPreferences("spotishit_controls", 0).edit().clear().commit()
        Looks.prefs(app).edit().clear().commit()
        LookUi.init(app)
        Vibes.prefs(app).edit().clear().commit()
        Vibes.restored(app)
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun use(look: Looks.Look) {
        assertTrue(Looks.save(app, look))
        LookUi.init(app)
    }

    private fun panel(): @Composable (ComponentActivity) -> Unit = { activity ->
        val owner = remember {
            object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }.also {
                ViewModelProvider(it, viewModelFactory { initializer { PlayerViewModel(state, AppRepository(Api(activity))) } })[PlayerViewModel::class.java]
            }
        }
        val sides = PageSides.remember(windowLayout())
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            Box(Modifier.fillMaxSize()) {
                SidePanel(rememberNavController(), remember { mutableStateOf(true) }, remember { mutableStateOf(true) }, sides.panel, sides.start)
            }
        }
    }

    @Test
    fun theOpenTabStaysMarkedWhenThePhoneIsTurned() {
        val tabs = listOf(Routes.Home, Routes.Search, Routes.Library)
        var route by mutableStateOf(Routes.Library.route)
        var sideways by mutableStateOf(false)
        var marked: String? = null
        PhoneWindow(780, 416).open({
            val last = rememberLastTab()
            // Each has a place of its own in the app, so nothing that one of them remembers reaches the other.
            if (sideways) marked = currentTab(route, tabs, last) else marked = currentTab(route, tabs, last)
        }) {
            route = Routes.Playlist.route
            settle()
            assertEquals(Routes.Library.route, marked)
            sideways = true
            settle()
            assertEquals(Routes.Library.route, marked)
        }
    }

    /** What is wrong with the panel in [window]: controls that are cut off, too small, under a bar or the cutout, or outside the panel. */
    private fun faults(window: PhoneWindow, found: List<PageControl>): List<String> {
        val width = WindowLayout(window.width, window.height).sidePanelWidth(window.cutout.dp).value
        val room = if (window.rightToLeft) window.width - width..window.width.toFloat() else window.cutout.toFloat()..width
        return window.faults(found, listOf("Home", "Library", "Search", "Play", "Next")) +
            found.filter { it.seen.left < room.start - 0.5f && it.name != "Now playing" || it.seen.right > room.endInclusive + 0.5f }
                .map { "${it.name} lies outside: ${it.seen}, $room" }
    }

    @Test
    fun theTabsAndTheSongFitInEveryLook() {
        for (look in Looks.PRESETS.indices) {
            use(Looks.preset(look))
            val faults = windows.flatMap { window ->
                window.open(panel()) { faults(window, controls().filter { it.name in listOf("Home", "Library", "Search", "Play", "Next") }) }.map { "$window: $it" }
            }
            assertEquals(Looks.PRESETS[look], "", faults.joinToString("\n"))
        }
    }

    @Test
    fun fiveTabsUnderADecorationStayReachable() {
        app.getSharedPreferences("spotishit_controls", 0).edit().putString("tabs", JSONArray(listOf("home", "search", "library", "liked", "downloads")).toString()).commit()
        Vibes.save(app, VibeSettings(decor = Decor.LIGHTS))
        val names = PhoneWindow(914, 411).open(panel()) { controls().map { it.name } }.toSet() - setOf("Play", "Next")
        for (window in windows) {
            val left = names.toMutableSet()
            window.open(panel()) {
                for (step in 0..8) {
                    left -= controls().filterNot { it.cut }.map { it.name }.toSet()
                    if (left.isEmpty()) break
                    scroll(20f)
                }
            }
            assertEquals("$window", emptySet<String>(), left)
        }
    }

    /** Where a page and what it shows lie in a window of [width] by [height] dp with a cutout of [cutout] dp at its left. */
    private fun page(window: PhoneWindow, alone: Boolean = false, overAll: Boolean = false): Triple<Rect, Rect, Dp> {
        var page = Rect.Zero
        var inside = Rect.Zero
        var pageWidth = 0.dp
        lateinit var controller: NavHostController
        window.open({
            controller = rememberNavController()
            CompositionLocalProvider(LocalPageSides provides PageSides.remember(windowLayout())) {
                NavHost(controller, startDestination = "page", Modifier.fillMaxSize()) {
                    composable("page", overAll = overAll) {
                        LocalPagePlace.current?.alone = alone
                        pageWidth = LocalPageWidth.current
                        Box(Modifier.fillMaxSize().onGloballyPositioned { page = it.boundsInRoot() }) {
                            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).onGloballyPositioned { inside = it.boundsInRoot() })
                        }
                    }
                }
            }
        }) { settle() }
        return Triple(page, inside, pageWidth)
    }

    @Test
    fun aPageLiesBesideThePanel() {
        val window = PhoneWindow(914, 411, cutout = 45)
        val panel = WindowLayout(914, 411).sidePanelWidth(45.dp).value
        val (page, inside, width) = page(window)
        assertEquals(panel, page.left, 1f)
        assertEquals(914f, page.right, 0f)
        // The panel lies over the cutout, so the page leaves no second room for it.
        assertEquals(page, inside)
        assertEquals(914f - panel, width.value, 1f)
        // From right to left the panel is at the other side.
        assertEquals(914f - WindowLayout(914, 411).sidePanelWidth(0.dp).value, page(window.copy(cutout = 0, rightToLeft = true)).first.right, 1f)
    }

    @Test
    fun aPageWithoutTheTabsHasTheWindowBesideTheCutout() {
        val (page, inside, _) = page(PhoneWindow(914, 411, cutout = 45), alone = true)
        assertEquals(45f to 914f, page.left to page.right)
        assertEquals(page, inside)
        val whole = page(PhoneWindow(914, 411, cutout = 45), overAll = true).first
        assertEquals(0f to 914f, whole.left to whole.right)
    }

    @Test
    fun uprightAndLargeWindowsHaveNoPanel() {
        for (window in listOf(PhoneWindow(411, 914), PhoneWindow(360, 780), PhoneWindow(1280, 800), PhoneWindow(560, 360))) {
            val (page, _, width) = page(window)
            assertEquals("$window", 0f to window.width.toFloat(), page.left to page.right)
            assertFalse("$window", width.value > 0f)
        }
    }

    @Test
    fun thePanelTakesAQuarterOfTheWindow() {
        assertEquals(228.5f, WindowLayout(914, 411).sidePanelWidth(45.dp).value, 0.1f)
        assertEquals(213f, WindowLayout(780, 360).sidePanelWidth(37.dp).value, 0.1f)
        assertEquals(176f, WindowLayout(640, 360).sidePanelWidth(0.dp).value, 0.1f)
        assertTrue(WindowLayout(600, 360).sidePanel)
        for ((width, height) in listOf(599 to 360, 411 to 914, 1280 to 800, 841 to 673)) assertFalse("$width x $height", WindowLayout(width, height).sidePanel)
    }

    @Test
    fun theAppTurnsWithAPhoneUntilTheListenerSwitchesItOff() {
        RuntimeEnvironment.setQualifiers("w411dp-h914dp-port-mdpi")
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        AppWindow.orient(activity)
        assertTrue(AppWindow.turns(activity))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        AppWindow.setTurns(activity, false)
        assertFalse(AppWindow.turns(activity))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        AppWindow.setTurns(activity, true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
    }
}
