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

package com.music.spotui.ui.podcast

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SleepTimer
import com.music.spotui.stream.SpeedsAndEffects
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.pressed
import com.music.spotui.ui.artist.rememberPress
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.screens.SleepTimerChanges
import com.music.spotui.ui.screens.SleepTimerSheet
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The surface of the sheets that belong to an episode's player, and what is less important on them. */
internal val EpisodeSheet = Color(0xFF1F1F1F)
private val Subdued = Color(0xFFB3B3B3)

/** A labelled button of an episode's player, above its title. */
@Composable
internal fun EpisodePill(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, back: Color = Color.White.copy(alpha = 0.12f), tint: Color = Color.White) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Row(
        modifier
            .pressed(press, 0.96f, 0.7f)
            .height(32.dp)
            .clip(CircleShape)
            .background(back)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 15.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(start = 9.dp))
    }
}

/** Shows how fast podcasts play and opens the sheet that changes it. */
@Composable
internal fun EpisodeSpeedButton(colour: Color = Color.White) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(SpeedsAndEffects.episodeSpeed(context, SongPlayer.currentRequest)) }
    val label = Lang.format("Playback speed {}", speedLabel(speed))
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(source, indication = null, role = Role.Button) { open = true }
            .pressed(press, 0.95f, 0.6f)
            .clearAndSetSemantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(speedLabel(speed), color = colour, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 4.dp))
    }
    if (open) EpisodeSpeedSheet(onDismiss = { open = false }) { speed = it }
}

/** The sheet that changes how fast podcasts play; [onSpeed] follows each choice. */
@Composable
internal fun EpisodeSpeedSheet(onDismiss: () -> Unit, onSpeed: (Float) -> Unit = {}) {
    val context = LocalContext.current
    var speed by remember { mutableFloatStateOf(SpeedsAndEffects.episodeSpeed(context, SongPlayer.currentRequest)) }
    SpeedSheet(speed, onDismiss) {
        speed = it
        SpeedsAndEffects.setEpisodeSpeed(context, SongPlayer.currentRequest, it)
        onSpeed(it)
    }
}

/** "1×", "1.25×". */
internal fun speedLabel(speed: Float): String = String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

/** Moves back or forward within the episode by the length chosen in Settings, which stands in the arrow's ring. */
@Composable
internal fun EpisodeSkipButton(forward: Boolean, colour: Color = Color.White, size: Dp = 32.dp) {
    val context = LocalContext.current
    val seconds = ((if (forward) PodcastExtras.skipForwardMs(context) else PodcastExtras.skipBackMs(context)) / 1000).toInt()
    val label = Lang.format(if (forward) "Forward {} seconds" else "Back {} seconds", seconds)
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    // The ring opens at a fixed side whatever the reading direction is: forward stays clockwise.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .size(size + 20.dp)
                .clickable(source, indication = null, role = Role.Button) { PodcastExtras.skip(context, forward) }
                .pressed(press, 0.92f, 0.6f)
                .clearAndSetSemantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(size)) {
                Icon(if (forward) PodcastGlyphs.SkipForward else PodcastGlyphs.SkipBack, contentDescription = null, tint = colour, modifier = Modifier.size(size))
                val text = with(LocalDensity.current) { (size * 0.56f).toSp() }
                Text(
                    seconds.toString(),
                    color = colour,
                    fontSize = text,
                    lineHeight = text,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = text * -0.04f,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.align(if (forward) Alignment.BottomEnd else Alignment.BottomStart),
                )
            }
        }
    }
}

/** Opens the sleep timer; the watch is lit while a timer runs. */
@Composable
internal fun EpisodeSleepButton(colour: Color = Color.White, lit: Color = AppPalette) {
    var open by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(SleepTimer.mode() != SleepTimer.OFF) }
    LaunchedEffect(open, SleepTimerChanges.count) {
        on = SleepTimer.mode() != SleepTimer.OFF
        while (on) {
            visibleDelay(1_000L)
            on = SleepTimer.mode() != SleepTimer.OFF
        }
    }
    MarkButton(PodcastGlyphs.Timer, "Sleep timer", { open = true }, tint = if (on) lit else colour)
    if (open) EpisodeTimerSheet { open = false }
}

/** The frame of the sheets of an episode's player: a handle, the [title] in the middle and a line below it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeSheetFrame(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AppModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = EpisodeSheet,
    dragHandle = { MenuSheetHandle(below = 14.dp) },
) {
    Text(
        title,
        color = Color.White,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.CenterHorizontally).padding(start = 24.dp, end = 24.dp, bottom = 15.dp).semantics { heading() },
    )
    HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.16f))
    content()
}

/** The lengths of the sleep timer in minutes, and after what an episode ends. */
private val TIMES = listOf(5, 10, 15, 30, 45, 60)

/** The sleep timer of an episode's player: a length, the end of the episode or a time of the listener's own. */
@Composable
internal fun EpisodeTimerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var own by remember { mutableStateOf(false) }
    var left by remember { mutableLongStateOf(SleepTimer.remainingMs()) }
    val mode = SleepTimer.mode()
    LaunchedEffect(mode) {
        while (mode == SleepTimer.MINUTES) {
            visibleDelay(1_000L)
            left = SleepTimer.remainingMs()
        }
    }
    if (own) {
        SleepTimerSheet(onDismiss)
        return
    }
    EpisodeSheetFrame(Lang.t("Sleep timer"), onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 12.dp)) {
            if (mode != SleepTimer.OFF) {
                TimerRow(Lang.t("Turn off timer"), if (mode == SleepTimer.MINUTES) SleepTimer.clock(left) else Lang.t("End of episode")) {
                    SleepTimer.off(context)
                    onDismiss()
                }
            }
            for (minutes in TIMES) TimerRow(if (minutes == 60) Lang.t("1 hour") else Lang.format("{} minutes", minutes)) {
                SleepTimer.start(context, minutes)
                onDismiss()
            }
            TimerRow(Lang.t("End of episode")) {
                SleepTimer.endOfSong(context)
                onDismiss()
            }
            TimerRow(Lang.t("Your own time")) { own = true }
        }
    }
}

@Composable
private fun TimerRow(label: String, value: String = "", onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (value.isNotEmpty()) Text(value, color = ZiroRed, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
}

/** The speeds at the two ends of the scale, the distance between two of its marks, and those that one tap chooses. */
private const val SLOWEST = 0.5f
private const val STEP = 0.05f
private const val LAST = 60
private val QUICK = floatArrayOf(1f, 1.25f, 1.5f, 1.75f, 2f, 3f)

private fun markOf(speed: Float): Int = ((speed - SLOWEST) / STEP).roundToInt().coerceIn(0, LAST)
internal fun speedAt(mark: Int): Float = ((SLOWEST + mark * STEP) * 100f).roundToInt() / 100f

/** How fast podcasts play: a scale to drag, and round buttons for the usual speeds. */
@Composable
private fun SpeedSheet(speed: Float, onDismiss: () -> Unit, onSpeed: (Float) -> Unit) = EpisodeSheetFrame(Lang.t("Speed"), onDismiss) {
    val shown = String.format(Locale.ROOT, "%.2f", speed).let { if (it.endsWith("0")) it.dropLast(1) else it } + "×"
    Text(shown, color = ZiroRed, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp))
    SpeedScale(speed, onSpeed)
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        for (quick in QUICK) {
            val chosen = abs(quick - speed) < 0.001f
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (chosen) ZiroRed.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.14f))
                    .clickable(role = Role.RadioButton) { onSpeed(quick) },
                contentAlignment = Alignment.Center,
            ) { Text(speedLabel(quick).dropLast(1), color = if (chosen) ZiroRed else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
        }
    }
}

/** The scale of speeds, which the listener drags below its mark. It rests on a mark and ticks at each one. */
@Composable
private fun SpeedScale(speed: Float, onSpeed: (Float) -> Unit) {
    val step = with(LocalDensity.current) { 16.dp.toPx() }
    val at = remember { Animatable(markOf(speed).toFloat()) }
    var dragged by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val accent = ZiroRed
    fun choose(mark: Int) {
        if (mark == markOf(speed)) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onSpeed(speedAt(mark))
    }
    LaunchedEffect(speed) { if (!dragged) at.animateTo(markOf(speed).toFloat()) }
    val drag = rememberDraggableState { delta ->
        val next = (at.value - delta / step).coerceIn(0f, LAST.toFloat())
        scope.launch { at.snapTo(next) }
        choose(next.roundToInt())
    }
    val label = Lang.t("Playback speed")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(96.dp)
                .draggable(
                    drag,
                    Orientation.Horizontal,
                    onDragStarted = { dragged = true },
                    onDragStopped = { velocity ->
                        val rest = (at.value - velocity / step * 0.12f).roundToInt().coerceIn(0, LAST)
                        choose(rest)
                        at.animateTo(rest.toFloat())
                        dragged = false
                    },
                )
                .semantics {
                    contentDescription = label
                    stateDescription = speedLabel(speed)
                    progressBarRangeInfo = ProgressBarRangeInfo(speed, SLOWEST..speedAt(LAST), LAST - 1)
                    setProgress { target ->
                        choose(markOf(target))
                        true
                    }
                },
        ) {
            val middle = size.width / 2f
            val line = 38.dp.toPx()
            val tip = Path().apply {
                moveTo(middle - 7.dp.toPx(), 12.dp.toPx())
                lineTo(middle + 7.dp.toPx(), 12.dp.toPx())
                lineTo(middle, 19.dp.toPx())
                close()
            }
            drawPath(tip, accent)
            val reach = (middle / step).toInt() + 1
            val now = at.value
            for (mark in (now.toInt() - reach).coerceAtLeast(0)..(now.toInt() + reach).coerceAtMost(LAST)) {
                val x = middle + (mark - now) * step
                val near = (1f - abs(x - middle) / middle).coerceIn(0f, 1f)
                val half = mark % 10 == 0
                val high = (if (half) 23.dp else if (mark % 2 == 0) 16.dp else 11.dp).toPx()
                val chosen = mark == now.roundToInt()
                val alpha = (if (mark % 2 == 0) 0.25f + 0.75f * near else 0.12f + 0.5f * near).coerceAtMost(1f)
                drawLine(
                    if (chosen) accent else Color.White.copy(alpha = alpha),
                    Offset(x, line + (23.dp.toPx() - high) / 2f),
                    Offset(x, line + (23.dp.toPx() + high) / 2f),
                    1.75.dp.toPx(),
                )
                if (half) {
                    val text = measurer.measure(String.format(Locale.ROOT, "%.1f", speedAt(mark)), TextStyle(fontFamily = AppSans, fontSize = 12.sp, fontWeight = FontWeight.Medium))
                    drawText(text, if (chosen) Color.White else Subdued.copy(alpha = 0.4f + 0.6f * near), Offset(x - text.size.width / 2f, 72.dp.toPx()))
                }
            }
        }
    }
}
