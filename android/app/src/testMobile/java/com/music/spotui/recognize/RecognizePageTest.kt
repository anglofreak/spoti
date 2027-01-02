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
package com.music.spotui.recognize

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page that listens to the room, in the windows of phones, sideways, with large text and in Arabic. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class RecognizePageTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val named = NamedSong("A song with a rather long name that needs two lines", "An artist with a long name as well", cover = "")
    private val track = SongsModel(7, named.title, "Album", named.artist, "", "spotify:track:0123456789012345678901", "0123456789012345678901")
    private val heard = (1..3).map { HeardSong(it.toLong(), NamedSong("Heard $it", "Artist $it")) }
    private val states = listOf(
        RecognizeState.Idle to listOf("Back", "Identify a song"),
        RecognizeState.Listening(heard = false) to listOf("Back", "Stop"),
        RecognizeState.Listening(heard = true) to listOf("Back", "Stop"),
        RecognizeState.Empty("Too many tries. Wait a minute and try again.") to listOf("Back", "Identify a song", "Try again"),
        RecognizeState.Found(named, null, looking = true) to listOf("Back", "Identify a song"),
        RecognizeState.Found(named, null, looking = false) to listOf("Back", "Identify a song", "Search"),
        RecognizeState.Found(named, track, looking = false) to listOf("Back", "Identify a song", "Play", "More options", "Add"),
    )

    @Before
    fun prepare() = ThemeStore.init(app)

    @After
    fun reset() = RuntimeEnvironment.setFontScale(1f)

    @Test
    fun everyControlIsReached() {
        val windows = listOf(
            PhoneWindow(411, 830), PhoneWindow(360, 640, 1.3f, buttons = 48), PhoneWindow(320, 640, 2f, buttons = 48),
            PhoneWindow(411, 830, rightToLeft = true), PhoneWindow(740, 360), PhoneWindow(740, 360, 2f, buttons = 48), PhoneWindow(740, 360, rightToLeft = true),
        )
        val faults = windows.flatMap { window ->
            states.flatMap { (state, wanted) ->
                window.open({ RecognizeContent(state, { 0.4f }, emptyList(), RecognizeActions(search = {})) }) {
                    // The name of a song may end in dots.
                    window.faults(controls(), wanted) + clipped().filter { it != named.title && it != named.artist }.map { "$it is clipped" } + broken().map { "$it breaks inside a word" }
                }.map { "$state, $window: $it" }
            }
        }
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun longWordsOfOtherLanguagesLeaveRoomForTheOtherButtons() {
        SourceLanguageTables.inLanguage(app, "ru") {
            PhoneWindow(360, 740, 2f).let { window ->
                window.open({ RecognizeContent(states.last().first, { 0f }, emptyList(), RecognizeActions()) }) {
                    assertEquals(emptyList<String>(), window.faults(controls(), listOf("Play", "More options", "Add").map(Lang::t)) + clipped().filter { it == Lang.t("Play") })
                }
            }
        }
    }

    @Test
    fun theListStandsBelowAndCanBeCleared() {
        var cleared = 0
        val removed = ArrayList<HeardSong>()
        PhoneWindow(411, 1_000).open({ RecognizeContent(RecognizeState.Idle, { 0f }, heard, RecognizeActions(forget = { removed += it }, forgetAll = { cleared++ })) }) {
            assertTrue(texts().toString(), texts().containsAll(listOf("Identify a song", "History", "Heard 1", "Heard 3")))
            press("Remove")
            assertEquals(listOf(heard[0]), removed)
            press("Clear all")
            assertEquals("one tap clears nothing", 0, cleared)
            press("Tap again to remove")
            assertEquals(1, cleared)
        }
    }

    @Test
    fun aTapStartsAndEndsIt() {
        val said = ArrayList<String>()
        val actions = RecognizeActions(listen = { said += "listen" }, stop = { said += "stop" }, play = { said += "play ${it.id}" })
        val window = PhoneWindow(411, 830)
        window.open({ RecognizeContent(RecognizeState.Idle, { 0f }, emptyList(), actions) }) { press("Identify a song") }
        window.open({ RecognizeContent(RecognizeState.Listening(false), { 0f }, emptyList(), actions) }) { press("Stop") }
        window.open({ RecognizeContent(RecognizeState.Empty("No match found"), { 0f }, emptyList(), actions) }) { press("Try again") }
        window.open({ RecognizeContent(RecognizeState.Found(named, track, false), { 0f }, emptyList(), actions) }) { press("Play") }
        assertEquals(listOf("listen", "stop", "listen", "play 7"), said)
    }

    @Test
    fun pictures() {
        val folder = File("build/recognize-pictures").apply { mkdirs() }
        for ((name, window) in listOf("tall" to PhoneWindow(411, 830, fine = true), "side" to PhoneWindow(800, 360, fine = true), "large" to PhoneWindow(360, 740, 2f, fine = true), "ar" to PhoneWindow(411, 830, rightToLeft = true, fine = true),
            "de" to PhoneWindow(360, 740, 2f, fine = true), "ru" to PhoneWindow(360, 740, 2f, fine = true))) {
            SourceLanguageTables.inLanguage(app, name.takeIf { it.length == 2 } ?: "en") {
                states.forEachIndexed { i, (state, _) ->
                    window.open({ RecognizeContent(state, { 0.5f }, heard, RecognizeActions(search = {})) }) {
                        File(folder, "$name-$i.png").outputStream().use { picture().compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
            }
        }
    }
}
