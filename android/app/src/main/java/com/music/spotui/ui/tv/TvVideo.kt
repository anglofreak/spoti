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

package com.music.spotui.ui.tv

import android.view.SurfaceView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.ui.screens.VideoPlace
import com.music.spotui.ui.screens.resolvedSpotifyTrackId
import com.music.spotui.video.MusicVideoEngine
import com.music.spotui.video.MusicVideoMode
import com.music.spotui.youtube.YouTubeTrackMatch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** How long a song plays before its video is looked for, so that songs skipped past ask for nothing. */
private const val SETTLE_MS = 900L

/** How often the player is asked whether it has taken over the song that the page already shows. */
private const val REQUEST_CHECK_MS = 250L

/** How much of the background covers the video while the page is dimmed. */
private const val DIMMED = 0.78f

/**
 * The music video behind the TV's Now Playing: its picture without sound, at the moment of the
 * song that sounds. The surface lies below the window, where the television shows the decoder's
 * frames without copying them.
 */
internal class TvVideo(private val place: VideoPlace, private val fade: State<Float>, private val found: Boolean) {
    /** Whether a video belongs to the page now; it stays until it has faded out. */
    val present: Boolean get() = found || fade.value > 0f

    /** How far the video has faded in, from 0 to 1. */
    val shown: Float get() = fade.value

    /** The picture over the whole page, cut at the edges, under [base] until it has faded in. */
    @Composable
    fun BoxScope.Surface(base: Color, dimmed: Boolean) {
        BoxWithConstraints(Modifier.matchParentSize().clipToBounds(), contentAlignment = Alignment.Center) {
            val aspect = MusicVideoEngine.aspect.coerceAtLeast(1f)
            val wider = maxHeight.value > 0f && aspect > maxWidth.value / maxHeight.value
            AndroidView(
                factory = { place.claim(SurfaceView(it), MusicVideoEngine.PRIORITY_NOW_PLAYING) },
                modifier = if (wider) Modifier.requiredSize(maxHeight * aspect, maxHeight) else Modifier.requiredSize(maxWidth, maxWidth / aspect),
                onRelease = { place.release() },
            )
            val least = if (dimmed) DIMMED else 0f
            Box(Modifier.fillMaxSize().drawBehind { drawRect(base, alpha = (1f - shown).coerceAtLeast(least)) })
        }
    }
}

/** Draws [video] as the first layer of the page; see [TvVideo.Surface]. */
@Composable
internal fun BoxScope.TvVideoLayer(video: TvVideo, base: Color, dimmed: Boolean) = with(video) { Surface(base, dimmed) }

/**
 * The music video of [song] while [on] and while the app is in view. A song without one, or one
 * whose video cannot be lined up with it, keeps the artwork.
 */
@Composable
internal fun rememberTvVideo(song: SongsModel?, on: Boolean): TvVideo {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val trackId = song.resolvedSpotifyTrackId()
    val wanted = on && trackId.isNotBlank() && EpisodeNow.episodeId(song?.url) == null
    LaunchedEffect(song?.id, trackId, wanted, lifecycle) {
        if (song == null || !wanted) return@LaunchedEffect
        val target = YouTubeTrackMatch.Target(trackId, song.title, song.singer, song.durationMs?.toLong() ?: 0L)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                delay(SETTLE_MS)
                while (!SongPlayer.holdsSong(song.id)) delay(REQUEST_CHECK_MS)
                if (MusicVideoMode.showBehind(context, SongPlayer.currentRequest, target)) awaitCancellation()
            } finally {
                MusicVideoMode.endBehind()
            }
        }
    }
    val place = remember { VideoPlace() }
    val found = wanted && MusicVideoMode.active?.let { it.phase == MusicVideoMode.Phase.BEHIND && it.trackId == trackId } == true
    val fade = animateFloatAsState(if (found && place.shown) 1f else 0f, tween(if (TvPerf.crossfadeBackdrops) 500 else 1), label = "tvVideo")
    return remember(place, fade, found) { TvVideo(place, fade, found) }
}
