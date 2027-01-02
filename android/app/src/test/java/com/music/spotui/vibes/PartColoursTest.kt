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
package com.music.spotui.vibes

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.screens.NowLyricStrip
import com.music.spotui.ui.screens.PlayerInfo
import com.music.spotui.ui.screens.activeControlTint
import com.music.spotui.ui.theme.AppFonts
import java.time.Duration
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The font and the colour of the song title, of the lyrics under the cover and of the buttons. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-mdpi")
class PartColoursTest {
    private val app = RuntimeEnvironment.getApplication()
    private val cover = mutableStateOf(Color(0xFF104010))

    @Before
    fun standard() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(40))
        CustomizeMode.ui = null
        AppFonts.load(app)
        PageStyles.save(app, PageStyle())
        PageStyles.setLyricLine(app, false)
        Vibes.save(app, VibeSettings())
        runLeftoverComposeWork()
    }

    @After
    fun reset() = standard()

    @Test
    fun choicesAreStoredAndReadAgain() {
        val chosen = PageStyle(titleFont = "serif", titleColour = RED, lyricFont = "mono", lyricColour = PartColour.COVER, buttonColour = PartColour.ACCENT)
        assertEquals(chosen, PageStyle.decode(chosen.encode()))
        assertEquals("", PageStyle().encode())
        // A number from a later version, or one that is no opaque colour.
        assertEquals(PageStyle(titleColour = PartColour.HIGHLIGHT), PageStyle.decode("""{"title_colour": 77}"""))
    }

    @Test
    fun aChoiceBecomesAColour() {
        fun colour(choice: Int, cover: Color? = Color(0xFF104010)) = PartColour.resolve(choice, accent = Color.Cyan, highlight = Color.Magenta) { cover }
        assertEquals(Color.White, colour(PartColour.OWN))
        assertEquals(Color.Cyan, colour(PartColour.ACCENT))
        assertEquals(Color.Magenta, colour(PartColour.HIGHLIGHT))
        assertEquals(Color(RED), colour(RED))
        // The cover's colour is made light enough for the dark page.
        assertTrue(colour(PartColour.COVER).green > 0.7f)
        assertEquals(Color.White, colour(PartColour.COVER, cover = null))
        assertTrue(PartColour.READY.all { it.second in PartColour.RANGE && !PartColour.picked(it.second) })
        assertTrue(PartColour.picked(RED))
        assertEquals(Color.Black, PartColour.on(Color.White))
        assertEquals(Color.White, PartColour.on(Color(0xFF203060)))
    }

    @Test
    fun aColourBeingPickedIsShownButNotStored() {
        PageStyles.draft(PageStyles.saved.copy(titleColour = RED))
        assertEquals(RED, PageStyles.current.titleColour)
        assertEquals(PartColour.OWN, Appearance.capture(app).pages.titleColour)
        PageStyles.draft(null)
        assertEquals(PartColour.OWN, PageStyles.current.titleColour)
        PageStyles.draft(PageStyles.saved.copy(titleColour = RED))
        PageStyles.edit(app) { it.copy(titleColour = RED) }
        assertEquals(RED, PageStyles.saved.titleColour)
    }

    @Test
    fun undoAlsoPutsBackTheLyricsUnderTheCover() {
        val editor = Editor(EditorUi(Appearance.capture(app)), app)
        editor.change { PageStyles.setLyricLine(app, true) }
        assertTrue(PageStyles.lyricLine)
        editor.undo()
        assertFalse(PageStyles.lyricLine)
    }

    @Test
    fun theTitleHasTheChosenColourAndFont() {
        val before = picture { Title() }
        assertTrue(before.count(Color.White) > 20)
        PageStyles.edit(app) { it.copy(titleColour = RED) }
        val red = picture { Title() }
        assertTrue(red.count(Color(RED)) > 20)
        assertEquals(0, red.count(Color.White))
        PageStyles.edit(app) { it.copy(titleColour = PartColour.OWN, titleFont = "mono") }
        assertFalse(before.contentEquals(picture { Title() }))
        // A font whose file is gone leaves the title as it was.
        PageStyles.edit(app) { it.copy(titleFont = "added:gone.ttf") }
        assertTrue(before.contentEquals(picture { Title() }))
    }

    @Test
    fun theButtonsHaveTheChosenColour() {
        for (style in listOf(ButtonStyle.MINIMAL, ButtonStyle.RING, ButtonStyle.SQUARE)) {
            PageStyles.edit(app) { it.copy(buttonColour = RED) }
            assertTrue("$style", picture { Play(style) }.count(Color(RED)) > 20)
        }
        // A light and a dark button keep a symbol that is seen on them.
        assertEquals(Color.Black, glyphColor(ButtonStyle.CLASSIC, faces(Color.White)))
        assertEquals(Color.White, glyphColor(ButtonStyle.CLASSIC, faces(Color(0xFF203060))))
    }

    /** Shuffle that is on differs from the other buttons, whatever colour they have. */
    @Test
    fun aButtonThatIsOnIsToldApart() {
        val accent = Color(0xFF55D6BE)
        val highlight = Color(0xFFFF5364)
        assertEquals(accent, activeControlTint(accent, highlight, idle = Color(0xFFFF8FB1)))
        assertEquals(highlight, activeControlTint(accent, highlight, idle = accent))
        assertEquals(Color.White, activeControlTint(accent, accent, idle = accent))
    }

    @Test
    fun theEditorShowsALineWhereTheSongHasNoLyrics() {
        assertEquals(0, picture { Strip(enabled = true) }.count { it ushr 24 != 0 })
        CustomizeMode.ui = EditorUi(Appearance.capture(app)).also { it.show(Part.LYRICS) }
        PageStyles.edit(app) { it.copy(lyricColour = RED) }
        assertTrue(picture { Strip(enabled = true) }.count(Color(RED)) > 20)
        assertEquals(0, picture { Strip(enabled = false) }.count { it ushr 24 != 0 })
    }

    @Composable
    private fun Title() = PlayerInfo("Blue Hour", "Some Artist", 1, app, mutableStateOf(false), cover, sourceShown = false, savable = false)

    @Composable
    private fun Play(style: ButtonStyle) = VibePlayButton(style, playing = true, loading = false, label = "Pause", cover = cover.value, onClick = {}, size = 64.dp)

    @Composable
    private fun Strip(enabled: Boolean) = NowLyricStrip(
        trackId = "", title = "", artist = "", album = "", durationMs = 0L, playing = false,
        enabled = enabled, active = true, position = { 0L }, colour = cover, onOpen = {},
    )

    private fun faces(symbol: Color) = FaceColors(Color.Gray, Color.Cyan, Color.Magenta, Color.White, Color.Black, symbol)

    private fun IntArray.count(colour: Color): Int = count { it == colour.toArgb() }

    /** The pixels of [content] on a page without a background. */
    private fun picture(content: @Composable () -> Unit): IntArray {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity).apply { setContent { content() } }
        activity.setContentView(view)
        repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        controller.pause().stop().destroy()
        return pixels
    }

    private companion object {
        const val RED = 0xFFE01020.toInt()
    }
}
