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

import android.view.TextureView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.home.following.CardButton
import com.music.spotui.home.following.Dimmed
import com.music.spotui.home.following.PreviewPill
import com.music.spotui.home.following.rememberCardColour
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.watch.CaptionLine
import com.music.spotui.podcast.watch.EpisodePreview
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.components.EpisodeSaveButton
import com.music.spotui.ui.components.PlaybackTransportGlyph
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.outline

/** What the parts of an episode's card do. */
@Stable
internal class EpisodeCardActions(
    val open: () -> Unit,
    val openShow: () -> Unit,
    val menu: () -> Unit,
    val play: () -> Unit,
    /** Plays the episode with its video in the player. */
    val watch: () -> Unit,
    val sound: () -> Unit,
)

/** The heading above a card of the feed. */
@Composable
internal fun FeedHeading(title: String, modifier: Modifier = Modifier) = Text(
    title,
    color = ZiroTextPrimary,
    fontSize = 20.sp,
    lineHeight = 25.sp,
    fontWeight = FontWeight.ExtraBold,
    modifier = modifier.semantics { heading() },
)

/**
 * An episode that can be watched: its picture across the page, on which the video runs without sound while the card
 * is the one in view, and below it the show, the title and the facts. [entry] is how much was heard of it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeVideoCard(
    episode: EpisodeInfo,
    entry: PodcastProgress.Entry?,
    preview: EpisodePreview,
    playing: Boolean,
    starting: Boolean,
    actions: EpisodeCardActions,
    modifier: Modifier = Modifier,
    outline: Shape = RectangleShape,
) {
    val active by remember(episode.id, preview) { derivedStateOf { preview.active == episode.id } }
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(PICTURE)
                .clip(outline)
                .combinedClickable(
                    interactionSource = null,
                    indication = null,
                    onLongClickLabel = Lang.t("More options"),
                    onLongClick = actions.menu,
                    onClickLabel = Lang.t("Play"),
                    onClick = actions.watch,
                ),
        ) {
            ResilientArtworkImage(
                url = episode.wide.ifBlank { episode.cover },
                modifier = Modifier.fillMaxSize(),
                highRes = true,
                contentDescription = "",
            )
            if (active) MovingPicture(preview, Modifier.matchParentSize())
            val shade = animateFloatAsState(if (active) 1f else 0f, tween(CONTROLS_MS), label = "card-shade")
            Box(Modifier.matchParentSize().drawBehind { if (shade.value > 0f) drawRect(ControlShade, alpha = shade.value) })
            TimeLeft(episode, entry, preview, active, Modifier.align(Alignment.TopStart).padding(16.dp, 12.dp))
            if (active) {
                Caption({ preview.caption }, Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 64.dp, bottom = 16.dp))
                PlaceLine(episode.durationMs, preview, Modifier.align(Alignment.BottomStart))
            }
            CardControls(episode, preview, active, playing, starting, actions, Modifier.align(Alignment.BottomEnd).padding(end = 5.dp, bottom = 5.dp))
        }
        // Beside other cards the facts begin at the edge of the picture, on a page of their own within its margin.
        Row(Modifier.fillMaxWidth().padding(start = if (outline == RectangleShape) 16.dp else 0.dp, top = 12.dp)) {
            ResilientArtworkImage(
                url = episode.showCover.ifBlank { episode.cover },
                modifier = Modifier.size(40.dp).clip(LookUi.round(4f)).clickable(role = Role.Button, onClickLabel = Lang.t("Go to podcast"), onClick = actions.openShow),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 8.dp)
                    .combinedClickable(interactionSource = null, indication = null, onLongClick = actions.menu, onClick = actions.open),
            ) {
                Text(
                    remember(episode) {
                        buildAnnotatedString {
                            if (episode.explicit) {
                                appendInlineContent(EXPLICIT, "E")
                                append(' ')
                            }
                            append(Lang.name(episode.title))
                        }
                    },
                    color = ZiroTextPrimary,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    inlineContent = if (episode.explicit) ExplicitInText else emptyMap(),
                )
                Text(
                    facts(Lang.name(episode.showName), episodeAge(episode.releaseDate)),
                    color = ZiroTextSecondary,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CardButton(Lang.t("More options"), actions.menu, Modifier.padding(end = 4.dp)) {
                Icon(ArtistGlyphs.Dots, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
            }
        }
    }
}

private const val EXPLICIT = "explicit"

/** The mark of explicit episodes as a part of a title. */
private val ExplicitInText = mapOf(EXPLICIT to InlineTextContent(Placeholder(15.sp, 15.sp, PlaceholderVerticalAlign.TextCenter)) { ExplicitMark() })

/** The running video over the still picture; it is clear until its first frame is drawn. */
@Composable
internal fun MovingPicture(preview: EpisodePreview, modifier: Modifier) {
    val shown = animateFloatAsState(if (preview.seen) 1f else 0f, tween(220), label = "card-video")
    Box(modifier.graphicsLayer { alpha = shown.value }.background(Color.Black), contentAlignment = Alignment.Center) {
        val shape = preview.aspect
        AndroidView(
            factory = { TextureView(it).also(preview::draw) },
            modifier = Modifier.aspectRatio(shape, matchHeightConstraintsFirst = shape < PICTURE),
            onRelease = preview::leave,
        )
    }
}

/** How much of the episode is left. It counts down while the picture runs. */
@Composable
private fun TimeLeft(episode: EpisodeInfo, entry: PodcastProgress.Entry?, preview: EpisodePreview, active: Boolean, modifier: Modifier) {
    if (episode.durationMs <= 0L) return
    val left = episode.durationMs - if (active) preview.second * 1000L else entry.heardMs()
    Text(
        clockText(left),
        color = Color.White,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = modifier.clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

/** Where a preview of the episode begins: where the listener stopped, or at its beginning. */
internal fun PodcastProgress.Entry?.heardMs(): Long = this?.takeIf { !it.played }?.catalogMs ?: 0L

/** The buttons over the picture, which come in when the card is the one in view. */
@Composable
private fun CardControls(
    episode: EpisodeInfo,
    preview: EpisodePreview,
    active: Boolean,
    playing: Boolean,
    starting: Boolean,
    actions: EpisodeCardActions,
    modifier: Modifier,
) {
    val there = animateFloatAsState(if (active) 1f else 0f, tween(CONTROLS_MS, easing = FastOutSlowInEasing), label = "card-controls")
    val seen by remember { derivedStateOf { there.value > 0f } }
    if (!seen) return
    val inward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    Column(
        modifier.graphicsLayer {
            alpha = there.value
            translationX = (1f - there.value) * 16.dp.toPx() * inward
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EpisodeSaveButton(episode.song, size = 22.dp, touch = 48.dp)
        SoundButton(preview, active, actions.sound)
        CardButton(Lang.t(if (playing) "Pause" else "Play"), actions.play) { PlayMark(starting, playing) }
    }
}

@Composable
private fun SoundButton(preview: EpisodePreview, active: Boolean, onClick: () -> Unit) {
    val on = preview.loud && active
    CardButton(Lang.t(if (on) "Mute" else "Unmute"), onClick) {
        Icon(if (on) PodcastGlyphs.Sound else PodcastGlyphs.Mute, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
    }
}

/** The white button that plays an episode. */
@Composable
internal fun PlayMark(starting: Boolean, playing: Boolean, enabled: Boolean = true) = Box(
    Modifier.size(32.dp).clip(CircleShape).background(if (enabled) Color.White else Color.White.copy(alpha = 0.3f)),
    contentAlignment = Alignment.Center,
) {
    PlaybackTransportGlyph(loading = starting, playing = playing, tint = Color.Black, size = 15.dp, stroke = 2.dp)
}

/** The words that are spoken: what was said is white, the rest of the line grey. */
@Composable
internal fun Caption(line: () -> CaptionLine?, modifier: Modifier) {
    val now = line() ?: return
    Text(
        spokenLine(now, Color.White, Color.White.copy(alpha = 0.55f)),
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

private fun spokenLine(line: CaptionLine, said: Color, coming: Color) = buildAnnotatedString {
    withStyle(SpanStyle(color = said)) { append(line.text.take(line.lit)) }
    withStyle(SpanStyle(color = coming)) { append(line.text.drop(line.lit)) }
}

/** The line at the lower edge of the picture that shows where in the episode it is. */
@Composable
private fun PlaceLine(durationMs: Long, preview: EpisodePreview, modifier: Modifier) {
    if (durationMs <= 0L) return
    val colour = ZiroRed
    Box(
        modifier.fillMaxWidth().size(LINE).drawBehind {
            val rtl = layoutDirection == LayoutDirection.Rtl
            val gone = (preview.second * 1000f / durationMs).coerceIn(0f, 1f) * size.width
            drawRect(Color.White.copy(alpha = 0.35f))
            drawRect(colour, Offset(if (rtl) size.width - gone else 0f, 0f), Size(gone, size.height))
            drawCircle(colour, 5.5.dp.toPx(), Offset(if (rtl) size.width - gone else gone, size.height / 2f))
        },
    )
}

private val LINE = 2.dp

/**
 * An episode that is only heard: cover, title, facts and the first line of its description on the cover's own dark
 * colour. While the card is the one in view, the words that are spoken stand in place of the description.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeSoundCard(
    episode: EpisodeInfo,
    entry: PodcastProgress.Entry?,
    preview: EpisodePreview,
    quiet: Boolean,
    playing: Boolean,
    starting: Boolean,
    actions: EpisodeCardActions,
    modifier: Modifier = Modifier,
) {
    val active by remember(episode.id, preview) { derivedStateOf { preview.active == episode.id } }
    val colour = rememberCardColour(episode.cover, quiet)
    Column(
        modifier
            .fillMaxWidth()
            .clip(LookUi.round(8f))
            .drawBehind { drawRect(colour()) }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClickLabel = Lang.t("More options"),
                onLongClick = actions.menu,
                onClick = actions.open,
            )
            .padding(bottom = 8.dp),
    ) {
        Row {
            val outline = PageStyles.current.homeCovers.outline(4f)
            ResilientArtworkImage(
                url = episode.cover,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp).size(88.dp).shadow(6.dp, outline).clip(outline),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
            Column(Modifier.weight(1f).padding(start = 16.dp, top = 16.dp)) {
                Text(Lang.name(episode.title), color = Color.White, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    facts(Lang.name(episode.showName), episodeDay(episode.releaseDate), episodeLength(episode, entry)),
                    color = Dimmed,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CardButton(Lang.t("More options"), actions.menu, Modifier.padding(end = 4.dp)) {
                Icon(ArtistGlyphs.Dots, contentDescription = null, tint = Dimmed, modifier = Modifier.size(24.dp))
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 6.dp).heightIn(min = 22.dp), contentAlignment = Alignment.CenterStart) {
            SpokenOrAbout(episode, active) { preview.caption }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                PreviewPill(
                    label = Lang.t("Preview episode"),
                    line = facts(Lang.name(episode.title), Lang.name(episode.showName)),
                    playing = active && preview.loud,
                    quiet = quiet,
                    bright = active,
                    onClick = actions.sound,
                )
            }
            EpisodeSaveButton(episode.song, size = 24.dp, touch = 48.dp)
            CardButton(Lang.t(if (playing) "Pause" else "Play"), actions.play) { PlayMark(starting, playing, episode.playable) }
        }
    }
}

@Composable
private fun SpokenOrAbout(episode: EpisodeInfo, active: Boolean, caption: () -> CaptionLine?) {
    val now = if (active) caption() else null
    if (now != null) {
        Text(
            spokenLine(now, Color.White, Dimmed.copy(alpha = 0.5f)),
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.35f)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    } else {
        Text(Lang.name(remember(episode.description) { episode.description.oneLine() }), color = Dimmed, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A description without its line breaks. */
internal fun String.oneLine(): String = trim().replace(Regex("\\s+"), " ")

private const val PICTURE = 16f / 9f
private const val CONTROLS_MS = 200

/** A soft shade under the buttons and the words, which are white over any picture. */
private val ControlShade = Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.45f))
