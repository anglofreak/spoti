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

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.SavedStateHandle
import com.music.spotui.desk.DeskStore
import com.music.spotui.desk.LinkedDesk
import com.music.spotui.modes.AppModes
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Checks the links on the About page, and which page Settings shows when the listener comes back to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsLinksTest {

    @Test
    fun aLinkOnADeviceWithoutABrowserDoesNotEndTheApp() {
        // From here on starting an activity that no installed app handles throws, as on a device.
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        val page = settings(SavedStateHandle(mapOf("page" to "About")))

        listOf("Website", "GitHub", "Discord").forEach { name ->
            press(page, name)
        }
    }

    /** Spotishit Desktop is not released, so its page is only offered where a computer is linked. */
    @Test
    fun theComputerRowNeedsALinkedComputer() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(find(settings(SavedStateHandle()), "Computer"))
        DeskStore.put(context, LinkedDesk(pairId = "pair", deskId = "desk", name = "PC", key = ""))
        try {
            assertNotNull(find(settings(SavedStateHandle()), "Computer"))
        } finally {
            DeskStore.remove(context, "pair")
        }
    }

    @Test
    fun settingsReturnsToThePageThatWasLeft() {
        assertNotNull(find(settings(SavedStateHandle(mapOf("page" to "Appearance"))), "Customize"))
        assertNotNull(find(settings(SavedStateHandle(mapOf("page" to "A page that needs its parent"))), "Language"))
        assertNotNull(find(settings(SavedStateHandle()), "Language"))
    }

    /** Android can end the app while Settings is open; the page is then opened again from what was kept. */
    @Test
    fun theOpenPageIsKeptAtOnce() {
        val place = SavedStateHandle()
        press(settings(place), "Playback")
        assertNotNull(find(settings(place), "Wi-Fi quality"))

        // A page that cannot be opened by its name, such as that of one pair of headphones, leads to the page above it.
        assertNotNull(find(settings(SavedStateHandle(mapOf("page" to "My headphones", "parent" to "Sound"))), "Volume leveling"))
    }

    /** Every page that the search knows opens again, with the way back it had. */
    @Test
    fun everyPageIsOpenedAgain() {
        // These lead to screens of their own, which the app's navigation keeps.
        val elsewhere = setOf("Extensions", "Listening history", "Spoti TV", "Customize", "Google Drive")
        val pages = SettingsIndex.entries().filter { it.row == null }.map { it.title } - elsewhere
        pages.forEach { name ->
            val place = SavedStateHandle(mapOf("page" to name))
            settings(place)
            assertTrue(name, place.get<String>("page").let { it != null && it != "Settings" })
        }
        assertTrue(pages.size > 25)
    }

    @Test
    fun backLeadsToThePageAbove() {
        val place = SavedStateHandle(mapOf("page" to "Wi-Fi quality", "parent" to "Playback"))
        back(settings(place))
        assertEquals("Playback", place["page"])
    }

    /** Escape on a keyboard goes back by one page and leaves the window open. */
    @Test
    fun escapeLeadsBackByOnePage() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val place = SavedStateHandle(mapOf("page" to "Wi-Fi quality", "parent" to "Playback"))
        activity.setContentView(SettingsHome.build(activity, {}, null, place))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val window = ShadowDialog.getLatestDialog()
        listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { window.dispatchKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_ESCAPE)) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals("Playback", place["page"])
        assertTrue(window.isShowing)
    }

    /** A page that a search found leads back to its results. */
    @Test
    fun backLeadsToTheResults() {
        val place = SavedStateHandle(mapOf("page" to "Equalizer", "parent" to "Sound", "result" to "Equalizer", "query" to "bass"))
        back(settings(place))
        assertEquals("Settings", place["page"])
        assertEquals("bass", place["query"])
    }

    private fun back(page: ViewGroup) {
        val views = generateSequence(listOf<View>(page)) { level ->
            level.filterIsInstance<ViewGroup>().flatMap { group -> (0 until group.childCount).map(group::getChildAt) }.ifEmpty { null }
        }.flatten()
        views.first { it.contentDescription?.toString() == "Back" }.performClick()
    }

    /** The words typed into the search are kept like the open page, until they are cleared. */
    @Test
    fun theTypedSearchIsKept() {
        val place = SavedStateHandle()
        val search = checkNotNull(field(settings(place)))
        search.setText("sleep")
        assertEquals("sleep", field(settings(place))?.text.toString())
        search.setText("")
        assertEquals("", field(settings(place))?.text.toString())
    }

    /** What onboarding asks for can be changed later: both rows show the state and open Android's page or question. */
    @Test
    fun thePermissionsOfTheFirstStartAreFoundAgain() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        while (app.nextStartedActivity != null) Unit
        press(settings(SavedStateHandle(mapOf("page" to "Battery"))), "Background use")
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app.nextStartedActivity?.action)
        press(settings(SavedStateHandle(mapOf("page" to "Controls"))), "Notifications")
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, app.nextStartedActivity?.action)
    }

    /** Without the Spotify screens there is no profile panel, so Settings leads to its pages. */
    @Test
    fun thePagesOfTheProfilePanelAreReachedWithoutSpotify() {
        val context = RuntimeEnvironment.getApplication()
        val pages = listOf("Extensions", "Listening history")
        pages.forEach { assertNull(find(settings(SavedStateHandle()), it)) }
        AppModes.setLocal(context, true)
        AppModes.setSpotify(context, false)
        try {
            pages.forEach { assertNotNull(find(settings(SavedStateHandle()), it)) }
        } finally {
            AppModes.setModes(context, spotify = true, local = false, chosen = false)
        }
    }

    private fun field(parent: ViewGroup): EditText? =
        (0 until parent.childCount).firstNotNullOfOrNull { i ->
            val child = parent.getChildAt(i)
            child as? EditText ?: (child as? ViewGroup)?.let(::field)
        }

    private fun settings(place: SavedStateHandle): ViewGroup {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return SettingsHome(activity, null, null, place).root
    }

    /** Presses the row that shows [text]. */
    private fun press(page: ViewGroup, text: String) {
        val label: View = checkNotNull(find(page, text)) { "no row $text" }
        generateSequence(label) { it.parent as? View }.first { it.isClickable }.performClick()
    }

    private fun find(parent: ViewGroup, text: String): TextView? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is TextView && child.text.toString() == text) return child
            if (child is ViewGroup) find(child, text)?.let { return it }
        }
        return null
    }
}
