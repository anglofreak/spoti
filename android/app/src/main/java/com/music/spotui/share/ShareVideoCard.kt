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
package com.music.spotui.share

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.lyrics.studio.LyricsClock
import com.music.spotui.lyrics.studio.StudioLine
import com.music.spotui.lyrics.studio.StudioShareStage
import com.music.spotui.lyrics.studio.StudioUiState
import com.music.spotui.share.video.ClipPart
import com.music.spotui.share.video.LyricClipRange
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.shrinkingTap
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Live muted preview of the lyric video inside the share sheet, drawn with the exact
 * [StudioShareStage] composable scaled into the card bounds so the preview matches the exported MP4.
 */
@Composable
internal fun ShareVideoCard(
    uiState: StudioUiState,
    clip: LyricClipRange.Clip,
    speed: Float,
    portrait: Boolean,
    hasAudio: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val clock = remember(uiState.trackId, clip.startMs) { LyricsClock(clip.startMs) }

    // Loops the chosen clip silently only while the Video tab is active and visible.
    LaunchedEffect(active, clip.startMs, clip.endMs, uiState.trackId, speed) {
        if (!active) return@LaunchedEffect
        val span = (clip.endMs - clip.startMs).coerceAtLeast(1_000L)
        var startNanos = 0L
        clock.moveTo(clip.startMs)
        while (true) {
            awaitFrameStep { frameNanos ->
                if (startNanos == 0L) startNanos = frameNanos
                val elapsedMs = ((frameNanos - startNanos) / 1_000_000.0 * speed).toLong() % span
                clock.moveTo(clip.startMs + elapsedMs)
            }
        }
    }

    val aspect = if (portrait) 9f / 16f else 16f / 9f
    val baseConfig = LocalConfiguration.current
    BoxWithConstraints(
        modifier = modifier
            .aspectRatio(aspect, matchHeightConstraintsFirst = portrait)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF101014)),
        contentAlignment = Alignment.Center,
    ) {
        val targetWidthDp = if (portrait) 432f else 768f
        val targetHeightDp = if (portrait) 768f else 432f
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val previewDensity = (widthPx / targetWidthDp).coerceAtLeast(0.25f)
        val previewConfig = remember(baseConfig, portrait) {
            Configuration(baseConfig).apply {
                screenWidthDp = targetWidthDp.toInt()
                screenHeightDp = targetHeightDp.toInt()
                smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                orientation = if (portrait) Configuration.ORIENTATION_PORTRAIT else Configuration.ORIENTATION_LANDSCAPE
            }
        }
        CompositionLocalProvider(
            LocalDensity provides Density(previewDensity, fontScale = 1f),
            LocalConfiguration provides previewConfig,
        ) {
            StudioShareStage(
                state = uiState,
                clock = clock,
                landscape = !portrait,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Crossed-out speaker badge when none of the listener's sources has the song for its sound.
        if (!hasAudio) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f))
                    .semantics { contentDescription = Lang.t("No audio") },
                contentAlignment = Alignment.Center,
            ) {
                MutedSpeakerGlyph(Color.White, Modifier.size(16.dp))
            }
        }
    }
}

/**
 * The part of the song that the video shows, on a bar as long as the song, and a landscape/portrait
 * switch. A handle moves one end, the part between them moves the whole clip. Both ends rest at the
 * bounds of lyric lines, at most 60 seconds apart.
 */
@Composable
internal fun VideoTrimControls(
    sungLines: List<StudioLine>,
    clip: LyricClipRange.Clip,
    speed: Float,
    portrait: Boolean,
    songDurationMs: Long,
    onClipChange: (LyricClipRange.Clip) -> Unit,
    onTogglePortrait: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = sungLines.size
    if (count == 0) return
    val total = remember(sungLines, songDurationMs) { maxOf(songDurationMs, LyricClipRange.lineEndMs(sungLines, count - 1, songDurationMs), 1L) }
    val shown by rememberUpdatedState(clip)
    val report by rememberUpdatedState(onClipChange)
    fun change(next: LyricClipRange.Clip) {
        if (next != shown) report(next)
    }

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val sec = (clip.durationMs / speed / 1_000f).roundToInt()
            Text(
                text = "${formatShortTime(clip.startMs)} – ${formatShortTime(clip.endMs)} · ${Lang.format("{}s", sec)}",
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            // Compact toggle between sideways (16:9) and upright (9:16 for stories).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .shrinkingTap(0.95f, onClick = onTogglePortrait)
                    .clip(CircleShape)
                    .background(ZiroSurfaceRaised)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                OrientationGlyph(portrait, ZiroTextPrimary, Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = Lang.t(if (portrait) "Portrait" else "Landscape"),
                    color = ZiroTextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        val startFrac = (clip.startMs.toFloat() / total).coerceIn(0f, 1f)
        val endFrac = (clip.endMs.toFloat() / total).coerceIn(startFrac, 1f)
        val trackColor = ZiroTextPrimary.copy(alpha = 0.16f)
        val handleColor = Color.White

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .pointerInput(sungLines, songDurationMs) {
                    val pad = BAR_INSET.toPx()
                    fun timeAt(x: Float) = ((x - pad) / (size.width - pad * 2).coerceAtLeast(1f)).coerceIn(0f, 1f) * total
                    fun placeOf(ms: Long) = pad + ms.toFloat() / total * (size.width - pad * 2)
                    detectTapGestures { offset ->
                        val now = shown
                        val toStart = abs(offset.x - placeOf(now.startMs)) <= abs(offset.x - placeOf(now.endMs))
                        change(LyricClipRange.moved(sungLines, now, if (toStart) ClipPart.START else ClipPart.END, timeAt(offset.x).toLong(), songDurationMs))
                    }
                }
                // The gesture outlives the changes that it makes, so it reads the clip as it is now.
                .pointerInput(sungLines, songDurationMs) {
                    val pad = BAR_INSET.toPx()
                    fun wide() = (size.width - pad * 2).coerceAtLeast(1f)
                    var part = ClipPart.WHOLE
                    var grabbed = shown
                    var moved = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            grabbed = shown
                            moved = 0f
                            val start = abs(offset.x - pad - grabbed.startMs.toFloat() / total * wide())
                            val end = abs(offset.x - pad - grabbed.endMs.toFloat() / total * wide())
                            val inside = offset.x - pad in grabbed.startMs.toFloat() / total * wide()..grabbed.endMs.toFloat() / total * wide()
                            part = when {
                                inside && minOf(start, end) > HANDLE_REACH.toPx() -> ClipPart.WHOLE
                                start <= end -> ClipPart.START
                                else -> ClipPart.END
                            }
                        },
                        onHorizontalDrag = { change, by ->
                            change.consume()
                            moved += by
                            val from = if (part == ClipPart.END) grabbed.endMs else grabbed.startMs
                            change(LyricClipRange.moved(sungLines, grabbed, part, from + (moved / wide() * total).toLong(), songDurationMs))
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val padX = BAR_INSET.toPx()
                val usable = (size.width - padX * 2).coerceAtLeast(1f)
                val barTop = 6.dp.toPx()
                val barHeight = size.height - barTop * 2
                // Background track with subtle line ticks.
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(padX, barTop),
                    size = Size(usable, barHeight),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                val sx = padX + startFrac * usable
                val ex = (padX + endFrac * usable).coerceAtLeast(sx + 10.dp.toPx())
                // Selected clip span.
                drawRoundRect(
                    color = ZiroRed.copy(alpha = 0.35f),
                    topLeft = Offset(sx, barTop),
                    size = Size((ex - sx).coerceAtLeast(4f), barHeight),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                drawRoundRect(
                    color = ZiroRed,
                    topLeft = Offset(sx, barTop),
                    size = Size((ex - sx).coerceAtLeast(4f), barHeight),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx()),
                )
                // Two grab handles.
                val handleW = 8.dp.toPx()
                val handleH = barHeight + 6.dp.toPx()
                drawRoundRect(
                    color = handleColor,
                    topLeft = Offset(sx - handleW / 2f, barTop - 3.dp.toPx()),
                    size = Size(handleW, handleH),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
                drawRoundRect(
                    color = handleColor,
                    topLeft = Offset(ex - handleW / 2f, barTop - 3.dp.toPx()),
                    size = Size(handleW, handleH),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
        }
    }
}

/** The space at both ends of the bar, in which its handles stand out, and how far from a handle a drag still takes it. */
private val BAR_INSET = 10.dp
private val HANDLE_REACH = 14.dp

/** Simple crossed-out speaker icon for videos exported without audio. */
@Composable
private fun MutedSpeakerGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()
        // Speaker cone.
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.14f, h * 0.38f)
            lineTo(w * 0.34f, h * 0.38f)
            lineTo(w * 0.56f, h * 0.18f)
            lineTo(w * 0.56f, h * 0.82f)
            lineTo(w * 0.34f, h * 0.62f)
            lineTo(w * 0.14f, h * 0.62f)
            close()
        }
        drawPath(path, color = color, style = Stroke(stroke))
        // Diagonal mute slash.
        drawLine(color, Offset(w * 0.16f, h * 0.16f), Offset(w * 0.86f, h * 0.86f), stroke, StrokeCap.Round)
    }
}

/** Simple rectangle glyph indicating portrait (9:16) or landscape (16:9). */
@Composable
private fun OrientationGlyph(portrait: Boolean, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val rw = if (portrait) size.width * 0.58f else size.width * 0.90f
        val rh = if (portrait) size.height * 0.90f else size.height * 0.58f
        val left = (size.width - rw) / 2f
        val top = (size.height - rh) / 2f
        drawRoundRect(
            color = color,
            topLeft = Offset(left, top),
            size = Size(rw, rh),
            cornerRadius = CornerRadius(2.dp.toPx()),
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

private fun formatShortTime(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
