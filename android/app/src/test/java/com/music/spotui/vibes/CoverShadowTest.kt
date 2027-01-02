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
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.media.ImageReader
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.PlayerArtwork
import com.music.spotui.ui.screens.PlayerRoom
import com.music.spotui.ui.screens.PlayerSong
import com.music.spotui.ui.screens.rememberPlayerCovers
import com.music.spotui.ui.viewmodel.PlayerViewModel
import org.junit.After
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
import kotlin.concurrent.thread

/**
 * Draws the cover of Now Playing with its shadow on the canvas of a window, in every shape and at the
 * sizes that Now Playing and the Customize editor show it. The system's own shadow of a flower was
 * never finished at some of them, so the app stopped responding (GitHub issue 29).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi", application = Application::class)
class CoverShadowTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val looper = shadowOf(Looper.getMainLooper())

    @Before
    fun start() {
        runLeftoverComposeWork()
        controller.setup()
    }

    @After
    fun stop() {
        PageStyles.save(controller.get(), PageStyle())
        Vibes.save(controller.get(), VibeSettings())
        controller.pause().stop().destroy()
    }

    private fun show(content: @Composable BoxScope.() -> Unit) {
        val view = ComposeView(controller.get())
        controller.get().setContentView(view)
        view.setContent { Box(Modifier.fillMaxSize().background(Color.White), Alignment.Center, content = content) }
    }

    /** Draws one frame of the window and returns whether it was finished within [LIMIT_MS]. */
    private fun frame(): Boolean {
        looper.idle()
        val root: View = controller.get().window.decorView
        val reader = ImageReader.newInstance(root.width, root.height, PixelFormat.RGBA_8888, 2)
        val renderer = HardwareRenderer().apply {
            setSurface(reader.surface)
            setLightSourceGeometry(root.width / 2f, 0f, 500 * 2.625f, 800 * 2.625f)
            setLightSourceAlpha(0.039f, 0.19f)
        }
        val node = RenderNode("window").apply { setPosition(0, 0, root.width, root.height) }
        val canvas = node.beginRecording()
        root.draw(canvas)
        node.endRecording()
        renderer.setContentRoot(node)
        val drawing = thread(isDaemon = true) { renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw() }
        drawing.join(LIMIT_MS)
        if (drawing.isAlive) return false
        renderer.destroy()
        reader.close()
        return true
    }

    /** Fails at the first frame that is not finished: its thread keeps a processor busy until the tests end. */
    private fun assertDrawn(what: String) = assertTrue("$what was never finished", frame())

    @Test
    fun everyShapeIsDrawnWithItsShadow() {
        var shape by mutableStateOf(CoverShape.SOFT)
        var scale by mutableFloatStateOf(1f)
        show {
            Box(Modifier.size(345.dp).graphicsLayer { scaleX = scale; scaleY = scale }) {
                Box(Modifier.fillMaxSize().coverShadow(shape.outline(10f)) { 1f })
            }
        }
        for (design in CoverShape.entries) for (size in CoverSize.entries) for (stage in STAGES + 0.5f) {
            shape = design
            scale = size.scale * stage
            assertDrawn("$design ${size.name} at $stage")
        }
    }

    /** The cover as Now Playing shows it, with every choice of the Customize editor that changes it. */
    @Test
    fun nowPlayingIsDrawnWithEveryCoverDesign() {
        val app = RuntimeEnvironment.getApplication()
        val player = PlayerViewModel(CurrentSongState(), AppRepository(Api(app)))
        val queue = List(3) { SongsModel(it + 1, "Song $it", "Album", "Artist", "", "spotify:track:$it") }
        val song = PlayerSong(2, "Song 1", "Artist", "Album", "", queue, 1, null)
        var stage by mutableFloatStateOf(1f)
        show {
            val covers = rememberPlayerCovers(player, song, remember { mutableStateOf(false) }, afterCanvas = false)
            PlayerArtwork(
                player, song, covers,
                colour = remember { mutableStateOf(Color.Red) },
                room = PlayerRoom(wide = false, compact = false, sideBySide = false),
                shown = true,
                alpha = remember { mutableStateOf(1f) },
                picture = null,
                captions = null,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = stage; scaleY = stage },
            )
        }
        for (art in Art.entries) {
            Vibes.save(app, VibeSettings(art = art))
            for (design in CoverShape.entries) for (size in CoverSize.entries) for (at in STAGES) {
                PageStyles.save(app, PageStyle(playerCover = design, coverSize = size, coverShadow = true))
                stage = at
                assertDrawn("${art.name} $design ${size.name} at $at")
            }
        }
    }

    private companion object {
        const val LIMIT_MS = 4_000L

        /** The size of Now Playing on its own page and on the stage of the editor. */
        val STAGES = listOf(1f, 0.436f)
    }
}
