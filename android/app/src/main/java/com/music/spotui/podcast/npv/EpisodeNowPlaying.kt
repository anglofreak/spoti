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

package com.music.spotui.podcast.npv

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.ui.components.PlaybackProgressClock
import com.music.spotui.ui.components.visibleDelay

/**
 * The place of the playing episode on the timeline of the catalog, which its transcript and chapters use. While it
 * plays ([playing]) the time is counted every [intervalMs] and compared with the player every five seconds; while it
 * is paused only a seek changes it.
 */
@Composable
internal fun rememberEpisodeClock(playing: Boolean, intervalMs: Long = 90L): State<Long> {
    val clock = remember { PlaybackProgressClock() }
    val position = remember { mutableLongStateOf(InsertedAds.toCatalogMs(SongPlayer.getCurrentPosition().coerceAtLeast(0L))) }
    LaunchedEffect(clock, playing, intervalMs) {
        fun publish(now: Long) {
            position.longValue = InsertedAds.toCatalogMs(clock.positionAt(now))
        }
        clock.syncFromPlayer(playing)
        publish(SystemClock.uptimeMillis())
        while (playing) {
            visibleDelay(intervalMs)
            val now = SystemClock.uptimeMillis()
            if (clock.needsDriftResync(now, 5_000L)) clock.syncFromPlayer(playing, now)
            publish(now)
        }
    }
    LaunchedEffect(clock, playing) {
        SongPlayer.positionMs.collect {
            clock.syncFromPlayer(playing)
            position.longValue = InsertedAds.toCatalogMs(clock.positionAt(SystemClock.uptimeMillis()))
        }
    }
    return position
}

/** The chapter playing at [positionMs], or null before the first chapter or without chapters. */
fun chapterAt(chapters: List<Chapter>, positionMs: Long): Chapter? =
    chapters.lastOrNull { it.startMs <= positionMs }?.takeIf { positionMs < it.endMs || it == chapters.last() }

/**
 * Cuts small gaps into the seek bar's track where chapters meet, so it reads as one segment per
 * chapter. Applied to the track itself, so the thumb is drawn over it whole and the background
 * shows through each gap.
 */
fun Modifier.chapterGaps(chapters: List<Chapter>, durationMs: Long): Modifier =
    if (chapters.size < 2 || durationMs <= 0L) this else this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val gap = 2.5.dp.toPx()
            for (chapter in chapters.drop(1)) {
                val fraction = chapter.startMs.toFloat() / durationMs
                if (fraction <= 0f || fraction >= 1f) continue
                val x = size.width * fraction
                drawRect(Color.Black, topLeft = Offset(x - gap / 2f, 0f), size = Size(gap, size.height), blendMode = BlendMode.Clear)
            }
        }
