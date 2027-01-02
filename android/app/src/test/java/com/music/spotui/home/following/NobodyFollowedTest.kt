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
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card for a listener who follows nobody: small and complete with every width and size of text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class NobodyFollowedTest {
    private var taps = 0

    private fun card(width: Int, fontScale: Float, pictures: List<String>): Pair<View, List<SemanticsNode>> {
        runLeftoverComposeWork()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = ComposeView(activity)
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                NobodyFollowed(pictures, "You haven't followed any artists yet", "Browse music", round = true) { taps++ }
            }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, width, view.measuredHeight)
        return view to tree((view.getChildAt(0) as RootForTest).semanticsOwner.unmergedRootSemanticsNode)
    }

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)

    private fun List<SemanticsNode>.text(words: String): Rect = first { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == words } == true
    }.boundsInRoot

    @Test
    fun `it is as high as the official card, with and without pictures`() {
        for (pictures in listOf(emptyList(), List(5) { "https://example.org/$it.jpg" })) {
            val (view, nodes) = card(411, 1f, pictures)
            // 251 dp there, where the title takes two lines; one line with the font of this test.
            assertTrue("${view.height}", view.height in 215..256)
            assertTrue(nodes.text("Browse music").bottom <= view.height - 14)
        }
    }

    @Test
    fun `everything has its place on small phones and with large text`() {
        for (width in listOf(280, 411, 900)) for (scale in listOf(1f, 1.5f)) {
            val (view, nodes) = card(width, scale, emptyList())
            val parts = listOf("You haven’t followed any artists yet", "Follow your favorites to stay up to date.").map { nodes.text(it) }
            assertTrue("$width $scale", parts[0].top >= 96f && parts[0].bottom <= parts[1].top)
            val button = nodes.first { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertTrue("$width $scale", parts[1].bottom <= button.boundsInRoot.top && button.boundsInRoot.bottom <= view.height)
            button.config[SemanticsActions.OnClick].action!!.invoke()
        }
        assertEquals(6, taps)
    }
}
