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
package com.music.spotui.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.spotui.power.PowerMode
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.vibes.ChipStyle
import com.music.spotui.vibes.VibeSettings
import com.music.spotui.vibes.Vibes
import java.io.File
import java.time.Duration
import org.junit.After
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
import org.robolectric.shadows.ShadowChoreographer

/**
 * Checks the Home filter chip bar: where a chosen chip that is cut off scrolls to, how the chosen
 * style is stored, and that every style draws its chosen chip apart from the others. When the
 * `CHIPS_RENDER_OUT` environment variable names a folder, a picture of every style (at rest, part
 * way through a slide, and with Wrapped chosen) is written there for review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FilterChipsTest {
    private val colors = ChipColors(
        background = Color(0xFF121212),
        surface = Color(0xFF2A2A2A),
        text = Color(0xFFF4F4F4),
        muted = Color(0xFFB3B3B3),
        accent = Color(0xFF1ED760),
        outline = Color(0xFF535353),
        highlight = Color(0xFFFF5364),
    )

    private val items = filterChipItems(HomeFacet.entries.toList())

    private val pairs = filterChipItems(listOf(HomeFacet.ALL, HomeFacet.MUSIC, HomeFacet.PODCASTS), setOf(HomeFacet.MUSIC, HomeFacet.PODCASTS))

    /** A bar with "Following" beside two of its chips, in a window of its own, that can be tapped and measured. */
    private inner class Bar(style: ChipStyle, direction: LayoutDirection = LayoutDirection.Ltr) : AutoCloseable {
        val chosen = mutableIntStateOf(0)
        private val joined = mutableStateOf(false)
        private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        private val view = ComposeView(controller.get())

        init {
            runLeftoverComposeWork()
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f, 1f), LocalLayoutDirection provides direction) {
                    FilterChipBar(
                        items = pairs,
                        selected = chosen.intValue,
                        onSelect = { chosen.intValue = it },
                        style = style,
                        colors = colors,
                        modifier = Modifier.width(1_000.dp),
                        joinedChosen = joined.value,
                        onJoined = { joined.value = !joined.value },
                    )
                }
            }
            controller.get().setContentView(view, ViewGroup.LayoutParams(2_000, 200))
            goOn(100)
        }

        fun goOn(millis: Long) {
            // A change made by the test itself is only seen once it is announced.
            Snapshot.sendApplyNotifications()
            repeat((millis / 20).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
            // Chips are placed anew when the window is drawn.
            view.draw(Canvas(Bitmap.createBitmap(2_000, 200, Bitmap.Config.ARGB_8888)))
        }

        fun find(name: String): SemanticsNode? = tree((view.getChildAt(0) as RootForTest).semanticsOwner.unmergedRootSemanticsNode)
            .firstOrNull { name in it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }

        fun place(name: String): Rect = find(name)!!.boundsInRoot

        fun tap(name: String) {
            find(name)!!.config[SemanticsActions.OnClick].action!!.invoke()
            goOn(60)
        }

        private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)

        override fun close() {
            controller.pause().stop().destroy()
        }
    }

    @Before
    fun aPhoneThatDoesNotSaveBattery() {
        saveBattery(false)
        // Frames come with the clock of the test, or an animation would run to its end at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(10))
    }

    @After
    fun forgetWhatWasSet() {
        saveBattery(false)
        ShadowChoreographer.reset()
    }

    private fun saveBattery(on: Boolean) {
        val context = RuntimeEnvironment.getApplication()
        PowerMode.set(context, if (on) PowerMode.SAVER else PowerMode.STANDARD)
        PowerMode.setFollowsSystem(context, false)
    }

    @Test
    fun aChipThatShowsKeepsTheScrollWhereItIs() {
        assertEquals(120, revealScroll(start = 300f, end = 400f, current = 120, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun aChipCutOffAtTheEndScrollsInWithRoomToSpare() {
        // The chip ends at 1000; the bar shows 0 to 900, so it moves to 1000 + 40 - 900.
        assertEquals(140, revealScroll(start = 880f, end = 1000f, current = 0, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun aChipCutOffAtTheStartScrollsBackButNeverPastTheStart() {
        assertEquals(160, revealScroll(start = 200f, end = 300f, current = 400, viewport = 900, margin = 40f, max = 600))
        assertEquals(0, revealScroll(start = 16f, end = 100f, current = 50, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun aChipWiderThanTheBarShowsItsStartAndTheScrollStaysInRange() {
        assertEquals(60, revealScroll(start = 100f, end = 1200f, current = 300, viewport = 900, margin = 40f, max = 600))
        assertEquals(600, revealScroll(start = 1500f, end = 1600f, current = 0, viewport = 900, margin = 40f, max = 600))
    }

    @Test
    fun theFiltersKeepTheirOrderAndOnlyWrappedIsMarked() {
        assertEquals(listOf(ChipGlyph.ALL, ChipGlyph.MUSIC, ChipGlyph.PODCASTS, ChipGlyph.AUDIOBOOKS, ChipGlyph.WRAPPED), items.map { it.glyph })
        assertEquals(listOf(false, false, false, false, true), items.map { it.wrapped })
    }

    @Test
    fun followingComesOutBesideTheChosenFilterOnly() {
        assertEquals(listOf(null, "Following", "Following"), pairs.map { it.joined?.label })
        assertEquals(ChipGlyph.FOLLOWING, pairs[1].joined?.glyph)
        assertTrue(items.all { it.joined == null })
    }

    @Test
    fun theChipBeforeTheChosenOneStandsAtTheStart() {
        // All, Music with Following, Podcasts, Audiobooks: everything fits beside the first chip.
        assertEquals(0, barScroll(before = 0, start = 150, end = 550, width = 1300, pad = 45, viewport = 900, margin = 40f))
        assertEquals(150, barScroll(before = 150, start = 350, end = 800, width = 1300, pad = 45, viewport = 900, margin = 40f))
        // No further than the end of the row, and not at all when the row fits.
        assertEquals(490, barScroll(before = 700, start = 1000, end = 1300, width = 1300, pad = 45, viewport = 900, margin = 40f))
        assertEquals(0, barScroll(before = 150, start = 350, end = 600, width = 700, pad = 45, viewport = 900, margin = 40f))
        // A pair that is too wide beside the chip before it is shown to its end.
        assertEquals(485, barScroll(before = 300, start = 700, end = 1300, width = 2000, pad = 45, viewport = 900, margin = 40f))
    }

    @Test
    fun followingSlidesOutMovesTheOthersAndGoesBack() {
        for (direction in LayoutDirection.entries) for (style in ChipStyle.entries) {
            val name = "${style.label}, $direction"
            Bar(style, direction).use { bar ->
                val rest = bar.place("Podcasts")
                assertEquals(name, null, bar.find("Following"))
                bar.chosen.intValue = 1
                bar.goOn(120)
                val halfway = bar.place("Podcasts")
                bar.goOn(600)
                val out = bar.place("Podcasts")
                val way = if (direction == LayoutDirection.Ltr) 1 else -1
                assertTrue("$name: $rest $halfway $out", (halfway.left - rest.left) * way > 0 && (out.left - halfway.left) * way > 0)
                val following = bar.place("Following")
                assertEquals(name, following.width, (out.left - rest.left) * way, 1.5f)
                val music = bar.place("Music")
                if (way > 0) assertEquals(name, music.right, following.left, 1f) else assertEquals(name, music.left, following.right, 1f)
                bar.chosen.intValue = 0
                bar.goOn(120)
                // It cannot be tapped on its way back, and the others come along.
                assertEquals(name, null, bar.find("Following"))
                val back = bar.place("Podcasts")
                assertTrue("$name: $back", (out.left - back.left) * way > 0 && (back.left - rest.left) * way > 0)
                bar.goOn(600)
                assertEquals(name, rest, bar.place("Podcasts"))
            }
        }
    }

    @Test
    fun nothingMovesWhileThePhoneSavesBattery() {
        saveBattery(true)
        Bar(ChipStyle.CLASSIC).use { bar ->
            val rest = bar.place("Podcasts")
            bar.chosen.intValue = 1
            bar.goOn(40)
            assertEquals(bar.place("Following").width, bar.place("Podcasts").left - rest.left, 1.5f)
            bar.chosen.intValue = 0
            bar.goOn(40)
            assertEquals(rest, bar.place("Podcasts"))
        }
    }

    @Test
    fun bothChipsOfAPairAreTabsAndSayWhetherTheyAreChosen() {
        for (style in ChipStyle.entries) Bar(style).use { bar ->
            bar.chosen.intValue = 1
            bar.goOn(700)
            fun chosen(name: String) = bar.find(name)!!.config[SemanticsProperties.Selected]
            assertEquals(listOf(false, true, false, false), listOf("All", "Music", "Following", "Podcasts").map(::chosen))
            assertEquals(Role.Tab, bar.find("Following")!!.config[SemanticsProperties.Role])
            bar.tap("Following")
            assertEquals(listOf(true, true), listOf("Music", "Following").map(::chosen))
            bar.tap("Podcasts")
            assertEquals(2, bar.chosen.intValue)
            // Its own "Following" comes out; the one that goes away cannot be tapped any more.
            bar.chosen.intValue = 0
            bar.goOn(60)
            assertEquals(style.label, null, bar.find("Following"))
        }
    }

    @Test
    fun theJoinedPairIsDrawnInEveryStyle() {
        val rows = mutableListOf<Pair<String, Bitmap>>()
        for (style in ChipStyle.entries) {
            val beside = render(style, from = 1, to = 1, midwayMillis = null, items = pairs)
            val chosen = render(style, from = 1, to = 1, midwayMillis = null, items = pairs, joinedChosen = true)
            rows += "${style.label} · Music, Following beside it" to beside
            rows += "${style.label} · Following chosen" to chosen
            rows += "${style.label} · coming out" to render(style, from = 0, to = 1, midwayMillis = 130, items = pairs)
            rows += "${style.label} · right to left" to render(style, from = 1, to = 1, midwayMillis = null, items = pairs, joinedChosen = true, direction = LayoutDirection.Rtl)
            assertTrue("${style.label}: chosen and not chosen look the same", !beside.sameAs(chosen))
        }
        val out = System.getenv("CHIPS_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        File(out).mkdirs()
        rows.chunked(16).forEachIndexed { index, part -> save(sheet(part), File(out, "chip_pairs_$index.png")) }
    }

    @Test
    fun theChosenStyleIsStoredAndReadBack() {
        val context = RuntimeEnvironment.getApplication()
        Vibes.save(context, VibeSettings(chips = ChipStyle.NEON))
        assertEquals("NEON", Vibes.prefs(context).getString("chip_style", null))
        // Reads the stored choices again as a new process would.
        reload(context)
        assertEquals(ChipStyle.NEON, Vibes.saved.chips)
        Vibes.save(context, VibeSettings())
        assertEquals(ChipStyle.GLASS, Vibes.saved.chips)
    }

    @Test
    fun glassIsTheStyleUntilOneIsChosenEvenOverAnEarlyTestValue() {
        val context = RuntimeEnvironment.getApplication()
        // A test build stored Classic under the old key while it was the default.
        Vibes.prefs(context).edit().clear().putString("chips", "CLASSIC").commit()
        reload(context)
        assertEquals(ChipStyle.GLASS, Vibes.saved.chips)
        Vibes.save(context, Vibes.saved)
        assertEquals(null, Vibes.prefs(context).getString("chips", null))
    }

    private fun reload(context: android.content.Context) {
        Vibes::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(Vibes, false)
        Vibes.load(context)
    }

    @Test
    fun everyStyleDrawsTheChosenChipApartFromTheOthers() {
        val rows = mutableListOf<Pair<String, Bitmap>>()
        for (style in ChipStyle.entries) {
            val rest = render(style, from = 1, to = 1, midwayMillis = null)
            val slide = render(style, from = 0, to = 2, midwayMillis = 70)
            val wrapped = render(style, from = 4, to = 4, midwayMillis = null)
            rows += "${style.label} · Music chosen" to rest
            rows += "${style.label} · sliding from All to Podcasts" to slide
            rows += "${style.label} · Wrapped chosen" to wrapped
            assertTrue("${style.label} drew nothing", distinctColours(rest) > 12)
        }
        val out = System.getenv("CHIPS_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        File(out).mkdirs()
        save(sheet(rows), File(out, "chip_styles.png"))
    }

    @Test
    fun anOutlinedChipIsDrawnAllTheWayRound() {
        val context = RuntimeEnvironment.getApplication()
        ThemeStore.init(context)
        val palette = ChipColors(colors.background, Color(ThemeStore.map(ThemeStore.DEFAULT[3])), colors.text, colors.muted, colors.accent, colors.outline, colors.highlight)
        try {
            val drawn = listOf(0f, 1f, 2f).map { surfaces ->
                Looks.save(context, Looks.preset(0).set(Looks.SURFACES, surfaces))
                LookUi.init(context)
                render(ChipStyle.CLASSIC, from = 0, to = 0, midwayMillis = null, palette)
            }
            val (solid, glass, outlined) = drawn
            for ((name, bitmap) in listOf("glass" to glass, "outlined" to outlined)) {
                val rim = rim(solid)
                val missing = rim.count { (x, y) -> !near(bitmap, x, y) }
                assertTrue("$name: $missing of ${rim.size} points of the chips' edge are not drawn", missing < rim.size / 50)
            }
        } finally {
            Looks.prefs(context).edit().clear().commit()
            LookUi.init(context)
        }
    }

    /** The points of [solid] where a chip borders on the page, without the chosen chip and the faded end of the bar. */
    private fun rim(solid: Bitmap): List<Pair<Int, Int>> {
        fun page(x: Int, y: Int) = solid.getPixel(x, y) == colors.background.toArgb()
        val middle = solid.height / 2
        val afterFirst = (0 until WIDTH).first { !page(it, middle) }.let { start -> (start until WIDTH).first { page(it, middle) } }
        return buildList {
            for (y in 1 until solid.height - 1) for (x in afterFirst until WIDTH * 2 / 3) {
                if (!page(x, y) && (page(x - 1, y) || page(x + 1, y) || page(x, y - 1) || page(x, y + 1))) add(x to y)
            }
        }
    }

    /** True when [bitmap] shows more than the page at ([x], [y]) or within two pixels of it. */
    private fun near(bitmap: Bitmap, x: Int, y: Int): Boolean =
        (-2..2).any { dy -> (-2..2).any { dx -> y + dy in 0 until bitmap.height && bitmap.getPixel(x + dx, y + dy) != colors.background.toArgb() } }

    /** Draws the bar in [style] with [from] chosen, then chooses [to] and draws it [midwayMillis] later (or settled). */
    private fun render(
        style: ChipStyle,
        from: Int,
        to: Int,
        midwayMillis: Long?,
        colors: ChipColors = this.colors,
        items: List<FilterChipItem> = this.items,
        joinedChosen: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ): Bitmap {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity)
        val chosen: MutableIntState = mutableIntStateOf(from)
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.8125f, 1f), LocalLayoutDirection provides direction) {
                FilterChipBar(
                    items = items,
                    selected = chosen.intValue,
                    onSelect = { chosen.intValue = it },
                    style = style,
                    colors = colors,
                    modifier = Modifier.fillMaxWidth().background(colors.background),
                    joinedChosen = joinedChosen,
                )
            }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(WIDTH, ViewGroup.LayoutParams.WRAP_CONTENT))
        val looper = shadowOf(activity.mainLooper)
        looper.idleFor(Duration.ofMillis(800))
        if (to != from) {
            chosen.intValue = to
            Snapshot.sendApplyNotifications()
            repeat(((midwayMillis ?: 1_000L) / 10).toInt()) { looper.idleFor(Duration.ofMillis(10)) }
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = view.measuredHeight.coerceAtLeast(1)
        view.layout(0, 0, WIDTH, height)
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF121212.toInt())
        view.draw(canvas)
        controller.pause().stop().destroy()
        return bitmap
    }

    private fun distinctColours(bitmap: Bitmap): Int {
        val seen = HashSet<Int>()
        for (y in 0 until bitmap.height step 3) for (x in 0 until bitmap.width step 3) seen += bitmap.getPixel(x, y) and 0xF0F0F0
        return seen.size
    }

    /** Stacks the pictures with a caption above each. */
    private fun sheet(rows: List<Pair<String, Bitmap>>): Bitmap {
        val caption = 54
        val height = rows.sumOf { it.second.height + caption }
        val out = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF000000.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9A9A9A.toInt(); textSize = 30f }
        var y = 0f
        for ((label, bitmap) in rows) {
            canvas.drawText(label, 24f, y + 38f, paint)
            y += caption
            canvas.drawBitmap(bitmap, 0f, y, null)
            y += bitmap.height
        }
        return out
    }

    private fun save(bitmap: Bitmap, file: File) {
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val WIDTH = 1080
    }
}
