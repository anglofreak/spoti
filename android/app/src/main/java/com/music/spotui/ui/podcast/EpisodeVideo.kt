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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.YourEpisodes
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.podcast.npv.Transcript
import com.music.spotui.podcast.npv.chapterAt
import com.music.spotui.podcast.npv.chapterGaps
import com.music.spotui.podcast.npv.rememberEpisodeClock
import com.music.spotui.podcast.rememberEpisodeSaved
import com.music.spotui.podcast.watch.EpisodeWatching
import com.music.spotui.podcast.watch.subtitleAt
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.pressed
import com.music.spotui.ui.artist.rememberPress
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.screens.CustomSlider
import com.music.spotui.ui.screens.MusicVideoSurface
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.vibes.KitSwitch
import com.music.spotui.video.MusicVideoActivity
import com.music.spotui.video.MusicVideoEngine
import com.music.spotui.video.MusicVideoMode
import com.music.spotui.video.VideoIcons
import java.util.Locale

// The video of an episode: on Now Playing, on the whole screen, and what can be set for it.

/** The page behind an episode that is watched. */
internal val WatchedPage = Color(0xFF121212)

private val Subdued = Color(0xFFB3B3B3)

/** The controls over the picture stay this long after the last touch while the episode plays. */
private const val CONTROLS_MS = 3_000L

/** Whether the controls over a picture are shown. */
@Stable
internal class VideoControls(shown: Boolean) {
    var shown by mutableStateOf(shown)
        private set
    var touches by mutableIntStateOf(0)
        private set

    fun toggle() {
        shown = !shown
        touches++
    }

    fun touch() {
        touches++
    }

    fun hide() {
        shown = false
    }
}

/** Controls that go by themselves while the episode is [playing] and nothing is [held] open from them. */
@Composable
private fun rememberVideoControls(shown: Boolean, playing: Boolean, held: Boolean): VideoControls {
    val controls = remember { VideoControls(shown) }
    LaunchedEffect(controls.shown, controls.touches, playing, held) {
        if (!controls.shown || !playing || held) return@LaunchedEffect
        visibleDelay(CONTROLS_MS)
        controls.hide()
    }
    return controls
}

/**
 * The picture of the episode that plays, across the width it is given. A tap shows its controls: subtitles, the
 * settings of the video and the whole screen. After the episode has ended its picture, or its [cover], takes the place
 * of the last frame, which is black in most videos.
 */
@Composable
internal fun EpisodeVideoStage(active: MusicVideoMode.Active, cover: String, transcript: Transcript?, playing: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(false) }
    val controls = rememberVideoControls(shown = false, playing, held = settings)
    val stage = active.aspect.coerceIn(1f, 2.4f)
    val ended = !playing && SongPlayer.waitsAfterListEnd(active.query)
    val still = if (ended) EpisodePages.known(active.episodeId)?.episode?.wide?.ifBlank { null } ?: cover else ""
    VideoPicture(
        active, controls, MusicVideoEngine.PRIORITY_NOW_PLAYING, modifier.fillMaxWidth().aspectRatio(stage), stage, shade = 0.45f, still = still,
        subtitles = { Subtitles(transcript, playing, 14.sp, Modifier.align(Alignment.BottomCenter)) },
    ) { alpha ->
        ControlsLayer(controls, alpha) {
            Row(Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 11.dp)) {
                SubtitlesMark(transcript, controls)
                MarkButton(PodcastGlyphs.Gear, "Video settings", { settings = true }, size = 44.dp)
            }
            MarkButton(
                PodcastGlyphs.Expand, "Full screen", { MusicVideoActivity.open(context) },
                Modifier.align(Alignment.BottomEnd).padding(bottom = 8.dp, end = 11.dp), size = 44.dp, iconSize = 21.dp,
            )
        }
    }
    if (settings) VideoSettingsSheet(active, transcript != null) { settings = false }
}

/** The picture, or the [still] one in its place, with its [subtitles], a [shade] over both that comes with the [controls], and what is drawn [over] it. */
@Composable
private fun VideoPicture(
    active: MusicVideoMode.Active,
    controls: VideoControls,
    priority: Int,
    modifier: Modifier,
    room: Float,
    shade: Float,
    still: String = "",
    subtitles: @Composable BoxScope.() -> Unit,
    over: @Composable BoxScope.(alpha: () -> Float) -> Unit,
) {
    val alpha by animateFloatAsState(if (controls.shown) 1f else 0f, tween(200), label = "video controls")
    val label = Lang.t(if (controls.shown) "Hide controls" else "Show controls")
    Box(
        modifier
            .background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = label) { controls.toggle() },
        contentAlignment = Alignment.Center,
    ) {
        MusicVideoSurface(priority, Modifier.aspectRatio(active.aspect.coerceAtLeast(0.1f), matchHeightConstraintsFirst = active.aspect < room))
        if (still.isNotBlank()) ResilientArtworkImage(still, Modifier.fillMaxSize(), highRes = true)
        subtitles()
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = shade * alpha) })
        over { alpha }
    }
}

/** The controls fade as one and cannot be touched while they are away. */
@Composable
private fun ControlsLayer(controls: VideoControls, alpha: () -> Float, content: @Composable BoxScope.() -> Unit) {
    val there by remember { derivedStateOf { alpha() > 0f } }
    if (controls.shown || there) Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha() }, content = content)
}

@Composable
private fun SubtitlesMark(transcript: Transcript?, controls: VideoControls, size: Int = 44) {
    if (transcript == null) return
    val context = LocalContext.current
    val on = EpisodeWatching.subtitles(context)
    MarkButton(
        if (on) PodcastGlyphs.SubtitlesOn else PodcastGlyphs.Subtitles,
        if (on) "Turn off subtitles" else "Turn on subtitles",
        {
            EpisodeWatching.setSubtitles(context, !on)
            controls.touch()
        },
        size = size.dp,
    )
}

/** What is spoken, in up to two lines on black, while the listener wants to read along over the picture. */
@Composable
private fun Subtitles(transcript: Transcript?, playing: Boolean, size: TextUnit, modifier: Modifier) {
    if (transcript == null || !EpisodeWatching.subtitles(LocalContext.current)) return
    val clock = rememberEpisodeClock(playing, 120L)
    val lines by remember(transcript, clock) { derivedStateOf { transcript.subtitleAt(clock.value) } }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        for (line in lines) {
            Text(
                Lang.name(line),
                color = Color.White,
                fontSize = size,
                lineHeight = size * 1.28f,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.background(Color.Black).padding(horizontal = 2.dp),
            )
        }
    }
}

/** What can be set for the video of an episode: its subtitles and how sharp the picture is. */
@Composable
internal fun VideoSettingsSheet(active: MusicVideoMode.Active, spoken: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var quality by remember { mutableStateOf(false) }
    if (quality) {
        QualitySheet(active, onDismiss)
        return
    }
    EpisodeSheetFrame(Lang.t("Video settings"), onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
            if (spoken) {
                val on = EpisodeWatching.subtitles(context)
                SettingRow(
                    PodcastGlyphs.Subtitles, Lang.t("Subtitles"), "",
                    Modifier.toggleable(on, role = Role.Switch) { EpisodeWatching.setSubtitles(context, it) },
                ) { KitSwitch(on, accent = ZiroRed) }
            }
            SettingRow(
                PodcastGlyphs.Video, Lang.t("Video quality"), qualityNow(),
                Modifier.clickable(role = Role.Button) { quality = true },
            ) { Icon(ArtistGlyphs.Forward, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp)) }
        }
    }
}

/** "Auto • 720p", or the height that was chosen. */
@Composable
private fun qualityNow(): String {
    val shown = MusicVideoEngine.activeHeight.takeIf { it > 0 }?.let { "${it}p" }.orEmpty()
    return if (MusicVideoEngine.heldHeight > 0) shown else facts(Lang.t("Auto"), shown)
}

@Composable
private fun SettingRow(icon: ImageVector, title: String, about: String, modifier: Modifier, end: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().then(modifier).heightIn(min = 72.dp).padding(horizontal = 24.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
    Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
        Text(title, color = Color.White, fontSize = 16.sp, lineHeight = 22.sp)
        if (about.isNotEmpty()) Text(about, color = Subdued, fontSize = 13.sp, lineHeight = 19.sp)
    }
    end()
}

@Composable
private fun QualitySheet(active: MusicVideoMode.Active, onDismiss: () -> Unit) = EpisodeSheetFrame(Lang.t("Video quality"), onDismiss) {
    val context = LocalContext.current
    val held = MusicVideoEngine.heldHeight
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
        for (height in listOf(0) + MusicVideoEngine.heights(active)) {
            val chosen = if (height == 0) held <= 0 else held == height
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(chosen, role = Role.RadioButton) {
                        MusicVideoEngine.setQuality(context, height)
                        onDismiss()
                    }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (height == 0) Lang.t("Auto") else "${height}p",
                    color = if (chosen) ZiroRed else Color.White,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                if (chosen) Icon(ArtistGlyphs.CheckSmall, contentDescription = null, tint = ZiroRed, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** The episode on the whole screen, with the controls of its player over the picture. */
@Composable
internal fun EpisodeFullscreen(active: MusicVideoMode.Active, onExit: () -> Unit) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val playing = MusicVideoEngine.playing
    val controls = rememberVideoControls(shown = true, playing, held = settings || dragging)
    val extras = EpisodeNow.known(active.episodeId)
    val transcript = extras?.transcript?.takeIf { it.spoken.isNotEmpty() }
    val window = LocalConfiguration.current
    VideoPicture(
        active, controls, MusicVideoEngine.PRIORITY_FULLSCREEN, Modifier.fillMaxSize(),
        room = window.screenWidthDp / window.screenHeightDp.coerceAtLeast(1).toFloat(), shade = 0.66f,
        subtitles = { Subtitles(transcript, playing, 21.sp, Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)) },
    ) { alpha ->
        ControlsLayer(controls, alpha) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
                Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(start = 48.dp, end = 36.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(Lang.name(active.title), color = Color.White, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Lang.name(active.artist), color = Subdued, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SubtitlesMark(transcript, controls, size = 48)
                    // The sheet belongs to the main screen, so the whole screen is left for it.
                    MarkButton(MenuGlyphs.Share, "Share", {
                        shareEpisode(active.episodeId, active.title, active.artist, SongPlayer.currentState()?.coverUri?.value.orEmpty())
                        onExit()
                    })
                    val saved = rememberEpisodeSaved(active.episodeId)
                    SaveButton(saved, item = active.episodeId, size = 24.dp, touch = 48.dp, off = Color.White) {
                        YourEpisodes.change(context, active.episodeId, !saved)
                        controls.touch()
                    }
                    MarkButton(PodcastGlyphs.Gear, "Video settings", { settings = true })
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(110.dp), verticalAlignment = Alignment.CenterVertically) {
                    EpisodeSkipButton(forward = false, size = 34.dp)
                    PlayRound(playing) {
                        SongPlayer.togglePlayback()
                        controls.touch()
                    }
                    EpisodeSkipButton(forward = true, size = 34.dp)
                }
                FullscreenSeek(active, extras, playing, Modifier.align(Alignment.BottomCenter).padding(start = 32.dp, end = 72.dp, bottom = 18.dp)) { dragging = it }
                MarkButton(PodcastGlyphs.Collapse, "Exit full screen", onExit, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 26.dp), iconSize = 22.dp)
            }
        }
    }
    if (settings) VideoSettingsSheet(active, transcript != null) { settings = false }
}

@Composable
private fun PlayRound(playing: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        Modifier
            .size(68.dp)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .pressed(press, 0.94f, 0.8f)
            .clip(CircleShape)
            .background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (playing) VideoIcons.pause else VideoIcons.play,
            contentDescription = Lang.t(if (playing) "Pause" else "Play"),
            tint = Color.Black,
            modifier = Modifier.size(32.dp),
        )
    }
}

/** The bar of the whole screen, split where chapters meet, with the times and the chapter below it. */
@Composable
private fun FullscreenSeek(active: MusicVideoMode.Active, extras: EpisodeNow.Extras?, playing: Boolean, modifier: Modifier, onDrag: (Boolean) -> Unit) {
    val clock = rememberEpisodeClock(playing, 250L)
    var dragged by remember { mutableFloatStateOf(-1f) }
    val length = active.videoDurationMs.coerceAtLeast(1L)
    val at = if (dragged >= 0f) (dragged * length).toLong() else clock.value
    val chapters = extras?.chapters.orEmpty()
    Column(modifier.fillMaxWidth()) {
        CustomSlider(
            value = (at.toFloat() / length).coerceIn(0f, 1f),
            onValueChange = {
                dragged = it
                onDrag(true)
            },
            onValueChangeFinished = {
                if (dragged >= 0f) SongPlayer.seekTo((dragged * length).toLong())
                dragged = -1f
                onDrag(false)
            },
            trackModifier = Modifier.chapterGaps(chapters, length),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(playerClock(at), color = Subdued, fontSize = 12.sp, maxLines = 1)
            Text(
                Lang.name(chapterAt(chapters, at)?.title.orEmpty()),
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            )
            Text(playerClock(length), color = Subdued, fontSize = 12.sp, maxLines = 1)
        }
    }
}

/** "4:07", and "1:04:07" from an hour on. */
internal fun playerClock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
