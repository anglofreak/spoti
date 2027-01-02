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
package com.music.spotui.play

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.navigation.NavController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import com.music.spotui.MyApplication
import com.music.spotui.PagePictures
import com.music.spotui.data.api.Api
import com.music.spotui.di.CurrentSongState
import com.music.spotui.drive.online
import com.music.spotui.recognize.Recognition
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.SearchViewModel
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The microphone at the end of the opened search field, which shares its place with the Clear button. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SearchMicrophoneTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun start() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        online(context)
        Recognition.take()
        microphone(true)
    }

    @After
    fun end() {
        SearchOverlay::class.java.getDeclaredField("closedAt").apply { isAccessible = true }.setLong(null, 0L)
        Recognition.take()
    }

    private fun microphone(there: Boolean) = shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_MICROPHONE, there)

    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()

    /** Opens an empty search and hands [use] its views and the pages behind it. */
    private fun search(window: PhoneWindow = PhoneWindow(400, 800), use: ShownPage.(content: ViewGroup, pages: NavController) -> Unit) {
        lateinit var activity: ComponentActivity
        window.open({ activity = it }) {
            val pages = NavController(activity).apply {
                navigatorProvider.addNavigator(ComposeNavigator())
                graph = createGraph("search") {
                    composable("search") {}
                    composable(Recognition.ROUTE) {}
                }
            }
            val model = SearchViewModel(AppRepository(Api(context)), CurrentSongState())
            SearchOverlay.capture(model, activity, pages, mutableStateOf(""))
            SearchOverlay.openNow()
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            val page = ShownPage(content)
            page.settle()
            try {
                assertTrue(SearchOverlay.isOpen())
                page.use(content, pages)
            } finally {
                SearchOverlay.close(false)
                page.settle()
            }
        }
    }

    private fun named(content: ViewGroup, name: String) = all(content).firstOrNull { it.contentDescription == name }

    @Test
    fun itGivesWayToWhatIsTyped() = search { content, _ ->
        val microphone = named(content, "Identify a song")!!
        val clear = named(content, "Clear search")!!
        assertEquals(View.VISIBLE to View.GONE, microphone.visibility to clear.visibility)
        val field = all(content).filterIsInstance<EditText>().first()
        field.setText("night")
        assertEquals(View.GONE to View.VISIBLE, microphone.visibility to clear.visibility)
        settle()
        assertEquals("they share one place", microphone.left to microphone.right, clear.left to clear.right)
        clear.performClick()
        assertEquals(View.VISIBLE to View.GONE, microphone.visibility to clear.visibility)
    }

    @Test
    fun aTapOpensThePageAndAsksItToListenOnce() = search { content, pages ->
        assertFalse(Recognition.take())
        named(content, "Identify a song")!!.performClick()
        settle()
        assertEquals(Recognition.ROUTE, pages.currentDestination?.route)
        assertFalse("the search makes room for the page", SearchOverlay.isOpen())
        assertTrue(Recognition.take())
        assertFalse(Recognition.take())
    }

    @Test
    fun aDeviceWithoutAMicrophoneHasNone() {
        microphone(false)
        search { content, _ -> assertNull(named(content, "Identify a song")) }
    }

    @Test
    fun pictures() {
        for ((name, window) in listOf(
            "search-microphone" to PhoneWindow(400, 860, fine = true),
            "search-microphone-side" to PhoneWindow(800, 360, fine = true),
            "search-microphone-large" to PhoneWindow(360, 740, 2f, fine = true),
        )) PagePictures.take(context, name) {
            lateinit var shot: android.graphics.Bitmap
            search(window) { content, _ -> shot = android.graphics.Bitmap.createBitmap(content.width, content.height, android.graphics.Bitmap.Config.ARGB_8888).also { content.draw(android.graphics.Canvas(it)) } }
            shot
        }
    }
}
