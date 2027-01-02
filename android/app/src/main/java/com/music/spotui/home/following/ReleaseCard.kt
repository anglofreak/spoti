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
package com.music.spotui.home.following

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.core.graphics.ColorUtils
import com.music.spotui.di.Palette
import com.music.spotui.home.releaseAge
import com.music.spotui.home.releaseWhen
import com.music.spotui.preview.EqualizerBars
import com.music.spotui.preview.PreviewClips
import com.music.spotui.preview.ReelItem
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.components.PlaybackTransportGlyph
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.scrollingText
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.outline
import java.time.LocalDate
import kotlin.math.min
import kotlinx.coroutines.flow.first

/** What the parts of a release's card do. */
internal class ReleaseCardActions(
    val open: () -> Unit,
    val menu: () -> Unit,
    val play: () -> Unit,
    val save: () -> Unit,
    val preview: (PreviewClips.Clip) -> Unit,
)

internal val Dimmed = Color.White.copy(alpha = 0.7f)

/** The height of a line of the card. */
private val LINE = 20.sp

/**
 * A release of a followed artist: cover, artists, title and age, what is on it, and the buttons for its
 * preview, the library and playback, on the cover's own dark colour. Texts and marks are white in every
 * design, because the card brings its own background. The whole card opens the release.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReleaseCard(
    release: FollowedRelease,
    saved: Boolean,
    playing: Boolean,
    starting: Boolean,
    previewing: Boolean,
    quiet: Boolean,
    actions: ReleaseCardActions,
    modifier: Modifier = Modifier,
) {
    val colour = rememberCardColour(release.cover, quiet)
    val shape = LookUi.round(8f)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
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
                url = release.cover,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp).size(88.dp).shadow(6.dp, outline).clip(outline),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
            // Artists and title share four lines, so a long title has three beside one line of artists.
            val lines = with(LocalDensity.current) { LINE.toDp() * 4 }
            Column(Modifier.weight(1f).padding(start = 16.dp, top = 16.dp).heightIn(max = lines + 1.dp)) {
                ArtistsLine(release)
                Text(
                    listOfNotNull(Lang.name(release.name), releaseAgo(release.date)).joinToString(" • "),
                    color = Dimmed,
                    fontSize = 14.sp,
                    lineHeight = LINE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CardButton(Lang.t("More options"), actions.menu, Modifier.padding(end = 4.dp)) {
                Icon(ArtistGlyphs.Dots, contentDescription = null, tint = Dimmed, modifier = Modifier.size(24.dp))
            }
        }
        SongsLine(release.facts)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                val clip = rememberClip(release)
                if (clip != null) {
                    PreviewPill(
                        label = Lang.t(previewWord(release.type)),
                        line = "${Lang.name(release.artistLine)} - ${Lang.name(release.facts?.first?.firstOrNull() ?: release.name)}",
                        playing = previewing,
                        quiet = quiet,
                    ) { actions.preview(clip) }
                }
            }
            SaveButton(saved, item = release.id, size = 24.dp, touch = 48.dp, onClick = actions.save)
            CardButton(Lang.t(if (playing) "Pause" else "Play"), actions.play) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                    PlaybackTransportGlyph(loading = starting, playing = playing, tint = Color.Black, size = 15.dp, stroke = 2.dp)
                }
            }
        }
    }
}

/** A mark on a card with a touch area of 48 dp around it. */
@Composable
internal fun CardButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(48.dp)
            .semantics { contentDescription = label }
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick),
    ) { content() }
}

@Composable
private fun ArtistsLine(release: FollowedRelease) {
    Row {
        if (release.facts?.explicit == true) {
            Text(
                "E",
                color = Color.Black,
                fontSize = 9.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .padding(top = 3.5.dp, end = 6.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Dimmed)
                    .padding(horizontal = 4.dp)
                    .semantics { contentDescription = Lang.t("Explicit") },
            )
        }
        Text(
            Lang.name(release.artistLine),
            color = Color.White,
            fontSize = 14.sp,
            lineHeight = LINE,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** How many songs a release has and what the first ones are called. The line keeps its place while they are read. */
@Composable
private fun SongsLine(facts: ReleaseFacts?) {
    val text = remember(facts) {
        buildAnnotatedString {
            if (facts == null) return@buildAnnotatedString
            val count = facts.songs.size
            withStyle(SpanStyle(color = Color.White)) { append(if (count == 1) Lang.t("1 song") else Lang.format("{} songs", count)) }
            append(" • " + Lang.name(facts.first.joinToString(", ")))
        }
    }
    Text(
        text,
        color = Dimmed,
        fontSize = 14.sp,
        lineHeight = LINE,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 6.dp),
    )
}

/**
 * The button that plays a preview and says [label]. While it is heard, the pill is as wide as its place
 * allows and shows moving bars and the [line] with what is heard. The growing is drawn, so nothing is measured
 * on the way. Without [bright] it is dimmed, as on a card that is not the one in view.
 */
@Composable
internal fun PreviewPill(label: String, line: String, playing: Boolean, quiet: Boolean, bright: Boolean = true, onClick: () -> Unit) {
    val grown = animateFloatAsState(if (playing) 1f else 0f, if (quiet) snap() else spring(1f, PILL_SPRING), label = "preview-pill")
    val song = animateFloatAsState(
        if (playing) 1f else 0f,
        if (quiet) snap() else tween(if (playing) 100 else 70, easing = LinearEasing),
        label = "preview-song",
    )
    val word = animateFloatAsState(
        if (playing) 0f else 1f,
        if (quiet || playing) snap() else tween(350, easing = LinearOutSlowInEasing),
        label = "preview-word",
    )
    val pill = remember { PillSize() }
    // The bars and the scrolling line are there only while they are seen.
    var songThere by remember { mutableStateOf(playing) }
    if (playing) songThere = true
    LaunchedEffect(playing) {
        if (!playing) {
            snapshotFlow { song.value }.first { it == 0f }
            songThere = false
        }
    }
    val light = animateFloatAsState(if (bright || playing) 1f else 0f, if (quiet) snap() else tween(200), label = "preview-light")
    Layout(
        content = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.layoutId("word").graphicsLayer { alpha = if (playing) 0f else lerp(0.6f, 1f, word.value) * lerp(0.35f, 1f, light.value) }.padding(start = 8.dp, end = 12.dp),
            ) {
                Icon(PreviewMark, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(4.dp))
                Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (songThere) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .layoutId("song")
                        .drawWithContent {
                            val hidden = size.width - pill.width(grown.value)
                            val rtl = layoutDirection == LayoutDirection.Rtl
                            clipRect(left = if (rtl) hidden else 0f, right = if (rtl) size.width else size.width - hidden) { this@drawWithContent.drawContent() }
                        }
                        .graphicsLayer { alpha = song.value }
                        .padding(start = 12.dp, end = 12.dp),
                ) {
                    EqualizerBars(playing, Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        line,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (quiet) Modifier else Modifier.redrawnAlone(room = 4.dp).scrollingText(line, rounds = if (playing) ROUNDS else 0),
                    )
                }
            }
        },
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = if (playing) Lang.t("Stop") else null,
                role = Role.Button,
                onClick = onClick,
            )
            .clearAndSetSemantics { contentDescription = if (playing) line else label }
            .drawBehind {
                val width = pill.width(grown.value)
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                val height = pill.height.toFloat()
                drawRoundRect(Color.Black.copy(alpha = lerp(0.2f, 0.5f, light.value)), Offset(left, (size.height - height) / 2f), Size(width, height), CornerRadius(height / 2f))
            },
    ) { measurables, constraints ->
        val height = maxOf(32.dp.roundToPx(), measurables.first { it.layoutId == "word" }.minIntrinsicHeight(Constraints.Infinity))
        val room = constraints.maxWidth
        val word = measurables.first { it.layoutId == "word" }.measure(Constraints(maxWidth = room, minHeight = height, maxHeight = height))
        pill.small = word.width
        pill.large = min(room, PILL_WIDTH.roundToPx())
        pill.height = height
        val song = measurables.firstOrNull { it.layoutId == "song" }?.measure(Constraints.fixed(pill.large, height))
        val touch = maxOf(height, 48.dp.roundToPx())
        layout(if (playing) pill.large else pill.small, touch) {
            word.placeRelative(0, (touch - height) / 2)
            song?.placeRelative(0, (touch - height) / 2)
        }
    }
}

/** The measured size of a pill at rest and while its clip is heard, in pixels, for drawing it on the way. */
private class PillSize {
    var small = 0
    var large = 0
    var height = 0

    fun width(grown: Float) = lerp(small.toFloat(), large.toFloat(), grown)
}

private val PILL_WIDTH = 251.dp

/** Nine tenths of the way after 90 ms, without passing its end. */
private const val PILL_SPRING = 1870f

/** How often the song scrolls through the pill; a clip is half a minute long. */
private const val ROUNDS = 4

/** The clip of [release], once it is known that there is one. It is looked for when the card is first seen. */
@Composable
private fun rememberClip(release: FollowedRelease): PreviewClips.Clip? {
    val context = LocalContext.current
    val song = remember(release.id, release.facts) { previewOf(release) } ?: return null
    var clip by remember(song.id) { mutableStateOf(PreviewClips.cached(context, song)) }
    LaunchedEffect(song.id) { if (clip == null) clip = PreviewClips.find(context, song) }
    return clip
}

private fun previewOf(release: FollowedRelease): ReelItem? {
    val facts = release.facts?.takeIf { it.previewId.isNotBlank() } ?: return null
    return ReelItem(
        id = facts.previewId,
        title = facts.first.firstOrNull().orEmpty(),
        artist = release.artistLine,
        album = release.name,
        cover = release.cover,
        durationMs = facts.previewMs,
        explicit = facts.explicit,
    )
}

/** What the preview button of a release of [type] says. */
internal fun previewWord(type: String): String = when (type) {
    "single" -> "Preview single"
    "ep" -> "Preview EP"
    else -> "Preview album"
}

/** "Today", "3 days ago" or, from a week on, "2 weeks ago". */
internal fun releaseAgo(date: String, today: LocalDate = LocalDate.now()): String? {
    val days = releaseAge(date, today) ?: return null
    return when {
        days < 7 -> releaseWhen(date, today)
        days < 14 -> Lang.t("1 week ago")
        else -> Lang.format("{} weeks ago", days / 7)
    }
}

/** The colour of a card for a cover of the colour [tint]: dark enough for white text, grey for a cover without colour. */
internal fun cardColour(tint: Color): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(tint.toArgb(), hsl)
    if (hsl[1] < 0.12f) return PlainCard
    hsl[1] = hsl[1].coerceAtMost(0.4f)
    hsl[2] = 0.21f
    return Color(ColorUtils.HSLToColor(hsl))
}

internal val PlainCard = Color(0xFF333333)

/** The colour of the card with this [cover]. Only drawing reads it, so the card itself does not run again when it is known. */
@Composable
internal fun rememberCardColour(cover: String, quiet: Boolean): () -> Color {
    val context = LocalContext.current
    var tint by remember(cover) { mutableStateOf(Palette.known(cover)?.let(::cardColour)) }
    LaunchedEffect(cover) {
        if (tint == null && cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = cardColour(it) }
    }
    val colour = animateColorAsState(tint ?: PlainCard, if (quiet) snap() else tween(300, easing = FastOutSlowInEasing), label = "card-colour")
    return { colour.value }
}

/** A loudspeaker that is crossed out: the preview is silent until it is asked for. */
private val PreviewMark: ImageVector by lazy {
    ImageVector.Builder("preview", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(4f, 9.2f); lineTo(7.4f, 9.2f); lineTo(12.2f, 5.4f); lineTo(12.2f, 18.6f); lineTo(7.4f, 14.8f); lineTo(4f, 14.8f); close()
        }
        path(stroke = SolidColor(Color.White), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round) {
            moveTo(15.6f, 9.7f); lineTo(20.2f, 14.3f)
            moveTo(20.2f, 9.7f); lineTo(15.6f, 14.3f)
        }
    }.build()
}
