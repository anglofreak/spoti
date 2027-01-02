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

package com.music.spotui.hide

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The mark in a hidden row tells a screen reader what it means and what a tap does; the menu rows and the sheet can be read at any text size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HiddenMarkTest {
    @Test
    fun theMarkSaysWhatATapDoes() {
        runLeftoverComposeWork()
        var shown = 0
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent { HiddenMark("Ride", rememberHiddenFade(hidden = true)) { shown++ } }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val mark = roots(view).flatMap { tree(it.semanticsOwner.rootSemanticsNode) }.single { SemanticsActions.OnClick in it.config }
        assertEquals(listOf("Ride is hidden"), mark.config[SemanticsProperties.ContentDescription])
        val tap = mark.config[SemanticsActions.OnClick]
        assertEquals("Show", tap.label)
        tap.action!!.invoke()
        assertEquals(1, shown)
        controller.pause().stop().destroy()
    }

    /** The word that tells the two choices apart can stand at the end, as in German. */
    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aMenuRowShowsItsWholeLabelAtTheLargestText() {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        val label = "Titel aus Geschmacksprofil ausschließen"
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, 2f)) { Column(Modifier.width(411.dp)) { MenuOptionRow(MenuGlyphs.CrossCircle, label) {} } }
        }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val text = roots(view).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }.single { SemanticsActions.GetTextLayoutResult in it.config }
        val laidOut = mutableListOf<TextLayoutResult>()
        checkNotNull(text.config[SemanticsActions.GetTextLayoutResult].action).invoke(laidOut)
        val lines = laidOut.single()
        val seen = (0 until lines.lineCount).map { label.substring(lines.getLineStart(it), lines.getLineEnd(it, visibleEnd = true)) }
        assertEquals("in ${lines.size}", label, seen.joinToString(" "))
        assertFalse(lines.didOverflowHeight)
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "w914dp-h200dp-land-420dpi")
    fun theSheetCanBeScrolledWhereItDoesNotFit() {
        RuntimeEnvironment.setFontScale(2f)
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        HiddenSongSheet.open("spotify:playlist:37i9dQZEVXcJZyENOWUFo7", SongsModel(1, "Ride", "", "", "", ""))
        view.setContent { HiddenSongSheetHost(route = null) }
        controller.get().setContentView(view)
        repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val sheet = roots(ShadowDialog.getLatestDialog().window!!.decorView).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }
        assertTrue(sheet.any { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == "Song hidden in this playlist" } })
        assertTrue(sheet.any { (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f })
        HiddenSongSheet.close()
        controller.pause().stop().destroy()
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
