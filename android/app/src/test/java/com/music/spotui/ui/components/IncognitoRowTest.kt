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
import android.content.Context
import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.music.spotui.PagePictures
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.play.PrivateSession
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.ThemeStore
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
import org.robolectric.shadows.ShadowDialog

/** Unit tests have no packed texts of libraries; Material's dialog asks for the one that names it to a screen reader. */
@Suppress("DEPRECATION")
class PageWithoutLibraryTexts : ComponentActivity() {
    private val texts by lazy {
        val real = super.getResources()
        object : Resources(real.assets, real.displayMetrics, real.configuration) {
            override fun getText(id: Int): CharSequence = runCatching { super.getText(id) }.getOrDefault("")
        }
    }

    override fun getResources(): Resources = texts
}

/** The Incognito row of the account panel: what it says when it is switched on, and the colours it leaves. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class IncognitoRowTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    @After
    fun end() {
        PrivateSession.set(context, false)
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
    }

    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }

    private fun compose(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { compose(group.getChildAt(it)) } }

    private fun nodes(view: View): List<SemanticsNode> {
        fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
        return tree(compose(view)!!.semanticsOwner.rootSemanticsNode)
    }

    private fun words(view: View) = nodes(view).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun press(view: View, words: String) = nodes(view)
        .last { node -> words in node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } && node.config.getOrNull(SemanticsActions.OnClick) != null }
        .config[SemanticsActions.OnClick].action!!.invoke()

    @Test
    fun itSaysWhatItDoesEachTimeItBegins() {
        val controller = Robolectric.buildActivity(PageWithoutLibraryTexts::class.java).setup()
        val page = ComposeView(controller.get())
        runLeftoverComposeWork()
        page.setContent {
            SpotuiProfileHub(AccountModel(name = "Listener", imageUrl = ""), {}, {}, {}, {}, {}, {}, {})
        }
        controller.get().setContentView(page)
        settle()
        val usual = ThemeStore.map(ThemeStore.DEFAULT[0])
        repeat(2) {
            press(page, "Incognito")
            settle()
            assertTrue(PrivateSession.active(context))
            assertTrue(usual != ThemeStore.map(ThemeStore.DEFAULT[0]))
            val told = ShadowDialog.getLatestDialog()
            assertTrue(told.isShowing)
            val window = told.window!!.decorView
            assertTrue("What you play and search isn't saved" in words(window))
            PagePictures.save("incognito-panel", PagePictures.of(page))
            PagePictures.save("incognito-told", PagePictures.of(window))
            press(window, "Got it")
            settle()
            assertFalse(told.isShowing)

            press(page, "Incognito")
            settle()
            assertFalse(PrivateSession.active(context))
            assertFalse(ShadowDialog.getLatestDialog().isShowing)
            assertEquals(usual, ThemeStore.map(ThemeStore.DEFAULT[0]))
        }
        controller.pause().stop().destroy()
    }
}
