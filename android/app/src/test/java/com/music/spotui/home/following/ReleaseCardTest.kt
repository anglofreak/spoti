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
package com.music.spotui.home.following

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.spotui.PagePictures
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.preview.PreviewClips
import com.music.spotui.preview.ReelItem
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.theme.AppBackground
import java.time.Duration
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

/** The cards of "Following" beside Music: their parts, their room and what they do. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ReleaseCardTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val done = mutableListOf<String>()

    private fun release(id: String, name: String, type: String, artists: List<String>, songs: Int, explicit: Boolean = false) = FollowedRelease(
        id, name, type, LocalDate.now().minusDays(3).toString(), "", artists.map { AlbumArtist(it, "id-$it") },
        ReleaseFacts(List(songs) { it }, List(songs.coerceAtMost(3)) { "Song number ${it + 1}" }, explicit, "clip-$id", 180_000),
    )

    private val single = release("s", "Blue Hour", "single", listOf("Mira Solen"), 1, explicit = true)
    private val album = release("a", "A Very Long Title That Does Not Fit On One Line Of A Phone (Deluxe)", "album", listOf("The Quiet Hours", "Harbour Lights", "Kite & Co"), 14)

    @Before
    fun knowTheClips() = runBlocking {
        for (id in listOf("s", "a")) {
            PreviewClips.keep(context, "clip-$id", "https://p.scdn.co/mp3-preview/$id")
            PreviewClips.find(context, ReelItem(id = "clip-$id", title = "", artist = "", album = "", cover = "", durationMs = 1, explicit = false))
        }
    }

    private fun actions(id: String) = ReleaseCardActions({ done += "open $id" }, { done += "menu $id" }, { done += "play $id" }, { done += "save $id" }, { done += "preview $id" })

    private inner class Page(width: Int = 411, fontScale: Float = 1f, direction: LayoutDirection = LayoutDirection.Ltr, previewing: String? = null, quiet: Boolean = true) : AutoCloseable {
        private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(controller.get())
        private val pixels = width * 2

        init {
            runLeftoverComposeWork()
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f, fontScale), LocalLayoutDirection provides direction) {
                    Column(Modifier.width(width.dp).background(AppBackground).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        ReleaseCard(single, saved = true, playing = false, starting = false, previewing = previewing == "s", quiet = quiet, actions = actions("s"))
                        ReleaseCard(album, saved = false, playing = true, starting = false, previewing = previewing == "a", quiet = quiet, actions = actions("a"))
                        ReleaseCard(album.copy(id = "n", facts = null), saved = false, playing = false, starting = true, previewing = false, quiet = quiet, actions = actions("n"))
                    }
                }
            }
            controller.get().setContentView(view, ViewGroup.LayoutParams(pixels, ViewGroup.LayoutParams.WRAP_CONTENT))
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
            view.measure(View.MeasureSpec.makeMeasureSpec(pixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, pixels, view.measuredHeight)
        }

        fun nodes(): List<SemanticsNode> = tree((view.getChildAt(0) as RootForTest).semanticsOwner.unmergedRootSemanticsNode)

        fun named(name: String) = nodes().filter { name in it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }

        private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)

        fun picture(): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

        override fun close() {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun everyPartDoesItsOwnThing() = Page().use { page ->
        fun press(name: String) = page.named(name).first().config[SemanticsActions.OnClick].action!!.invoke()
        press("Preview single")
        press("Play")
        press("Pause")
        press("More options")
        page.nodes().first { it.config.getOrNull(SemanticsActions.OnLongClick) != null }.config[SemanticsActions.OnClick].action!!.invoke()
        assertEquals(listOf("preview s", "play s", "play a", "menu s", "open s"), done)
    }

    @Test
    fun aCardWithoutAClipHasNoPreview() = Page().use { page ->
        assertEquals(listOf(1, 1), listOf("Preview single", "Preview album").map { page.named(it).size })
    }

    @Test
    fun buttonsKeepTheirRoomInEveryWidthAndTextSize() {
        for (width in listOf(320, 411, 700)) for (scale in listOf(1f, 2f)) for (direction in LayoutDirection.entries) for (previewing in listOf(null, "a")) {
            Page(width, scale, direction, previewing).use { page ->
                val name = "$width dp, text $scale, $direction, preview $previewing"
                val buttons = page.nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsActions.OnLongClick) == null }
                assertEquals(name, 11, buttons.size)
                val places = buttons.map { it.boundsInRoot }
                assertTrue(name, places.all { it.left >= 32f && it.right <= (width - 16) * 2f && it.height >= 95f && it.width >= 95f })
                for (i in places.indices) for (j in 0 until i) assertTrue("$name: ${places[i]} ${places[j]}", !places[i].deflate(1f).overlaps(places[j].deflate(1f)))
            }
        }
    }

    @Test
    fun theSongThatIsHeardStaysInItsPill() {
        val still = Page().use { it.picture() }
        val heard = Page(previewing = "a", quiet = false).use { it.picture() }
        // The page and the card leave 32 dp before the pill, which is 251 dp wide at most.
        val end = (32 + 251) * 2 + 1
        val changed = (0 until still.height).sumOf { y -> (end until still.width).count { x -> still.getPixel(x, y) != heard.getPixel(x, y) } }
        assertEquals(0, changed)
    }

    @Test
    fun pictures() {
        PagePictures.take(context, "following-cards") { Page().use { it.picture() } }
        PagePictures.save("following-cards-large", Page(fontScale = 2f).use { it.picture() })
        PagePictures.save("following-cards-rtl", Page(direction = LayoutDirection.Rtl, previewing = "a").use { it.picture() })
        PagePictures.save("following-cards-heard", Page(previewing = "a", quiet = false).use { it.picture() })
        PagePictures.save("following-cards-narrow", Page(width = 320, previewing = "a").use { it.picture() })
    }
}
