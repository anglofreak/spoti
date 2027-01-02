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
package com.music.spotui.lyrics.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.spotui.lyrics.SpicyCanvasShader
import com.music.spotui.stream.Lang
import com.music.spotui.ui.screens.SpotuiCircularLogo
import com.music.spotui.vibes.partColour
import kotlin.math.roundToInt
import org.json.JSONObject

/** Reads the listener's current Studio configuration from shared preferences. */
internal fun readStudioConfig(context: Context): StudioConfig {
    val json = JSONObject()
    StudioPrefs.fill(StudioPrefs.prefs(context), json)
    return studioConfigFrom(json)
}

/** Parses and applies the listener's case, backing-vocal, and instrumental-gap settings to lyrics JSON. */
internal fun buildStudioLines(data: JSONObject?, config: StudioConfig): List<StudioLine> {
    var lines = parseStudioLines(data, config.romanized)
    if (config.letterCase != StudioPrefs.CASE_AS_WRITTEN) lines = lines.map { it.withCase(config.letterCase) }
    if (config.backing) lines = lines.withBackgroundVocals()
    if (config.dots && lines.any { it.timeMs > 0 }) lines = lines.withInstrumentalGaps()
    return lines
}

/**
 * Renders the exact full-screen Studio lyrics page for video export and live video preview:
 * uses the same [SongBeside], [Header], [StudioBackground], and [StudioLyricsPanel] composables
 * with all [StudioPrefs] settings (font, size, highlight, blur, glow, lift, backing vocals,
 * duet lanes, background, darken), driven deterministically by [clock], and omits buttons,
 * seek line, and clock.
 */
@Composable
internal fun StudioShareStage(
    state: StudioUiState,
    clock: LyricsClock,
    landscape: Boolean,
    modifier: Modifier = Modifier,
) {
    val config = state.config
    val chrome = rememberLyricsFont()
    val lineFont = remember(chrome, config.font, config.fontAdded) {
        lyricFontFamily(config.font, chrome, config.fontAdded)
    }
    val pageFont = remember(chrome, config.pageFont, config.pageFontAdded) {
        lyricFontFamily(config.pageFont, chrome, config.pageFontAdded)
    }
    val pageColour = partColour(config.pageColour) { state.accent }
    val highlight = studioHighlight(config, state.accent)
    // Cover, title, and artist always remain visible in shared videos.
    val videoConfig = remember(config) {
        if (config.header == StudioPrefs.HEADER_HIDDEN) config.copy(header = StudioPrefs.HEADER_FULL) else config
    }

    CompositionLocalProvider(
        LocalStudioFont provides chrome,
        LocalLyricLineFont provides lineFont,
        LocalPageFont provides pageFont,
        LocalPageColour provides pageColour,
    ) {
        Box(modifier.fillMaxSize()) {
            StudioShareBackground(state, videoConfig, clock)
            if (landscape) {
                Row(Modifier.fillMaxSize()) {
                    SongBeside(
                        state = state,
                        clock = clock,
                        actions = NoOpStudioActions,
                        controlsShown = false,
                        bottomButtons = 0.dp,
                        onSettings = {},
                        showFooter = false,
                    )
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Spacer(Modifier.height(BESIDE_TOP))
                        StudioLyricsPanel(
                            lines = state.lines,
                            trackKey = state.trackId,
                            clock = clock,
                            isPlaying = true,
                            active = true,
                            loading = false,
                            config = videoConfig,
                            inline = false,
                            footer = null,
                            onSeekToLine = {},
                            modifier = Modifier.fillMaxSize(),
                            highlight = highlight,
                            onLineMenu = null,
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Header(state, inline = false, config = videoConfig, low = false)
                    StudioLyricsPanel(
                        lines = state.lines,
                        trackKey = state.trackId,
                        clock = clock,
                        isPlaying = true,
                        active = true,
                        loading = false,
                        config = videoConfig,
                        inline = false,
                        footer = null,
                        onSeekToLine = {},
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        highlight = highlight,
                        onLineMenu = null,
                    )
                }
            }
            // Above the cover, or beside it where the cover stands at the top.
            ShareMark(
                Modifier
                    .align(if (landscape) Alignment.TopStart else Alignment.TopEnd)
                    .padding(horizontal = studioGutter(config.margin, inline = false).coerceAtMost(25.dp), vertical = if (landscape) 24.dp else 14.dp),
            )
        }
    }
}

/** The app's mark and name on a shared video. */
@Composable
private fun ShareMark(modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    SpotuiCircularLogo(22.dp, contentDescription = "")
    Text(
        Lang.name("Spoti"),
        style = TextStyle(fontFamily = LocalPageFont.current, fontWeight = FontWeight.Bold, fontSize = fixedSp(15f)),
        color = LocalPageColour.current,
        maxLines = 1,
        modifier = Modifier.padding(start = 7.dp),
    )
}

/**
 * Draws the Studio background for video frames. For [StudioPrefs.BACKGROUND_MOVING], drives the
 * same AGSL backdrop shader as [com.music.spotui.lyrics.SpicyCanvas] deterministically from
 * [clock] on Android 13+, falling back to the darkened blurred cover on older APIs.
 */
@Composable
private fun StudioShareBackground(state: StudioUiState, config: StudioConfig, clock: LyricsClock) {
    if (config.background != StudioPrefs.BACKGROUND_MOVING) {
        if (config.background == StudioPrefs.BACKGROUND_COVER) {
            Box(Modifier.fillMaxSize().background(Color(0xFF120F17)))
            state.blurred?.let { image ->
                Image(
                    image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.35f) }),
                )
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0.5f))),
                ),
            )
            if (config.darken > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = config.darken / 100f)))
        } else {
            StudioBackground(state, config)
        }
        return
    }

    val blurredBitmap = remember(state.blurred) {
        state.blurred?.let { runCatching { it.asAndroidBitmap() }.getOrNull() }?.takeUnless { it.isRecycled }
    }
    if (Build.VERSION.SDK_INT >= 33 && blurredBitmap != null) {
        MovingShaderBackdrop(blurredBitmap, clock)
    } else {
        Box(Modifier.fillMaxSize().background(Color(0xFF14111B)))
        if (state.blurred != null) {
            val matrix = remember {
                ColorMatrix().apply { setToSaturation(1.5f) }.also { m ->
                    val dim = ColorMatrix(
                        floatArrayOf(
                            0.65f, 0f, 0f, 0f, 0f,
                            0f, 0.65f, 0f, 0f, 0f,
                            0f, 0f, 0.65f, 0f, 0f,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    )
                    m.timesAssign(dim)
                }
            }
            Image(
                state.blurred!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                colorFilter = ColorFilter.colorMatrix(matrix),
            )
        }
    }
    // Same top-to-bottom readability shade that SpicyBackdrop applies.
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                0f to Color(0x30000000),
                0.34f to Color.Transparent,
                0.62f to Color(0x20080610),
                1f to Color(0xB0080610),
            ),
        ),
    )
    if (config.darken > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = config.darken / 100f)))
}

@Composable
private fun MovingShaderBackdrop(blurred: Bitmap, clock: LyricsClock) {
    val shaderState = remember(blurred) {
        if (Build.VERSION.SDK_INT < 33) null
        else runCatching {
            val shader = RuntimeShader(SpicyCanvasShader.source())
            val bmpShader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
            }
            shader.setInputBuffer("u_previous", bmpShader)
            shader.setInputBuffer("u_current", bmpShader)
            shader.setFloatUniform("u_previousSize", blurred.width.toFloat(), blurred.height.toFloat())
            shader.setFloatUniform("u_currentSize", blurred.width.toFloat(), blurred.height.toFloat())
            shader.setFloatUniform("u_blend", 1f)
            val node = RenderNode("ShareBackdrop").apply { setUseCompositingLayer(true, null) }
            Triple(shader, Paint().apply { this.shader = shader }, node)
        }.getOrNull()
    }
    val step = rememberClockValue(clock) { it / 16L }
    Canvas(Modifier.fillMaxSize()) {
        val drawn = shaderState
        if (drawn == null || Build.VERSION.SDK_INT < 33) {
            drawRect(Color(0xFF14111B))
            return@Canvas
        }
        val (shader, paint, node) = drawn
        // As on the lyrics page, the soft picture is worked out small and enlarged: a full-size one takes most of the time of a frame.
        val scale = (BACKDROP_PX / size.maxDimension.coerceAtLeast(1f)).coerceAtMost(1f)
        val width = (size.width * scale).roundToInt().coerceAtLeast(1)
        val height = (size.height * scale).roundToInt().coerceAtLeast(1)
        shader.setFloatUniform("u_resolution", width.toFloat(), height.toFloat())
        shader.setFloatUniform("u_time", (step.longValue * 16L) / 1000f * 0.85f)
        node.setPosition(0, 0, width, height)
        node.beginRecording().drawPaint(paint)
        node.endRecording()
        scale(size.width / width, size.height / height, Offset.Zero) {
            drawIntoCanvas { it.nativeCanvas.drawRenderNode(node) }
        }
    }
}

/** The longer side of the moving background before it is enlarged, as in [com.music.spotui.lyrics.SpicyCanvas]. */
private const val BACKDROP_PX = 320f

private object NoOpStudioActions : StudioActions {
    override fun seek(ms: Long) = Unit
    override fun action(name: String) = Unit
    override fun setTiming(track: String, ms: Int) = Unit
    override fun saveSetting(key: String, value: Any) = Unit
    override fun importTtml() = Unit
    override fun removeTtml() = Unit
    override fun ttmlStatus(): String = "{}"
    override fun setCatalogKey(key: String) = Unit
    override fun openCatalogDashboard() = Unit
    override fun note(message: String) = Unit
    override fun applyLook(index: Int) = Unit
    override fun resetLook() = Unit
}
