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

package com.music.spotui.ui.components

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The row above the field of the sheet that asks for the name of a tag or folder. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class NameSheetTest {
    /** A text with the place it needs and the place where it can be seen. */
    private class Word(val layout: TextLayoutResult, val seen: Rect)

    @Test
    fun theButtonsAndTheTitleAreWholeInEveryTextSize() {
        for (scale in listOf(1f, 1.3f, 2f)) {
            for ((title, action) in listOf("New tag" to "Create", "Neuer Tag" to "Erstellen", "Переименовать папку" to "Сохранить")) {
                val words = words(title, action, scale)
                assertEquals(3, words.size)
                for (word in words) {
                    val name = "${word.layout.layoutInput.text.text} at $scale"
                    assertTrue("$name is not cut off", word.seen.height >= word.layout.size.height - 1)
                    assertFalse("$name is not broken inside a word", (0 until word.layout.lineCount - 1).any { line ->
                        word.layout.layoutInput.text.text[word.layout.getLineEnd(line) - 1].isLetter()
                    })
                }
                assertFalse("nothing overlaps in $title at $scale", words.any { a -> words.any { b -> a !== b && a.seen.overlaps(b.seen) } })
            }
        }
    }

    @Test
    fun theTitleIsInTheMiddleWhereItFits() {
        val title = words("New tag", "Create", 1f).single { it.layout.layoutInput.text.text == "New tag" }
        assertEquals(411 * 2.625f / 2, title.seen.center.x, 2f)
    }

    private fun words(title: String, action: String, fontScale: Float): List<Word> {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, fontScale)) {
                Box(Modifier.padding(horizontal = 16.dp)) { NameSheetTop(title, action, ready = true, onCancel = {}, onSave = {}) }
            }
        }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val found = roots(view).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }.filter { SemanticsActions.GetTextLayoutResult in it.config }.map { node ->
            val layout = mutableListOf<TextLayoutResult>().also { checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(it) }.single()
            Word(layout, node.boundsInRoot)
        }
        controller.pause().stop().destroy()
        return found
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
