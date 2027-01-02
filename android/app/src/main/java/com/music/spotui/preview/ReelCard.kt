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

package com.music.spotui.preview

import android.graphics.Bitmap
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.awaitVisible
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.screens.OwnerPicture
import com.music.spotui.ui.window.uprightClip
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.video.halfSizePicture
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** What a card can ask for. Each call names the song it is about. */
internal class ReelActions(
    val togglePlay: () -> Unit,
    val like: (ReelItem) -> Unit,
    val save: (ReelItem) -> Unit,
    val share: (ReelItem) -> Unit,
    val menu: (ReelItem) -> Unit,
    val full: (ReelItem) -> Unit,
    val artists: (ReelItem) -> Unit,
    val follow: (SpotifyWatchFeed.Artist) -> Unit,
    val tag: (SpotifyWatchFeed.Tag) -> Unit,
    /** Null in the feed of a list the listener chose. */
    val notForMe: ((ReelItem) -> Unit)?,
)

/** The corners of a card, as in the official app. */
internal val ReelCardShape = RoundedCornerShape(28.dp)

/** The colour of a card whose picture is still being loaded. */
internal val ReelCardColor = Color(0xFF26232E)

/** What lies around the cards, and a card before anything of it is there. */
internal val ReelGround = Color(0xFF121212)

/** Frames until what was drawn last is certainly on screen. */
internal const val FRAMES_TO_SCREEN = 3

/** The longest wait for the last picture of a video, and the time in which a card that was swiped away leaves the screen. */
private const val COPY_MS = 120L
private const val LEAVING_MS = 900L

/** Space a card keeps for the bar at its top. */
private val HeaderSpace = 54.dp

/** Space a card keeps for the artists, the tags and the song at its bottom. */
private val FooterSpace = 196.dp

/** In a low window the video or the cover stands at the side of the card, this wide for its height, and the song beside it. */
private const val SIDE_STAGE = 0.8f
private val SideGap = 8.dp

/**
 * One song of the feed as a card, in the layout of the official app: its Canvas video, or its
 * cover on a living backdrop with bars that move with the clip, and below it the artists, the tags
 * and the song itself. In a low window these stand beside the video or the cover.
 */
@Composable
internal fun ReelCard(
    item: ReelItem,
    details: SpotifyWatchFeed.Item?,
    clip: PreviewViewModel.ClipState?,
    liked: Boolean,
    followed: Boolean,
    active: Boolean,
    playing: Boolean,
    waiting: Boolean,
    full: PreviewViewModel.Full?,
    hasCanvas: Boolean,
    canvasUrl: String?,
    still: Bitmap?,
    video: ExoPlayer?,
    living: ReelLiving?,
    accent: Color,
    beat: (Long, FloatArray) -> Float,
    progressOf: (String) -> Float,
    actions: ReelActions,
) {
    val view = LocalView.current
    val bursts = remember { mutableStateListOf<HeartBurst>() }
    val base = remember(clip) {
        (clip as? PreviewViewModel.ClipState.Found)?.clip?.color?.takeIf { it != 0 }
            ?.let { Color(it) }?.let { Color(it.red * 0.6f, it.green * 0.6f, it.blue * 0.6f) } ?: ReelCardColor
    }
    val currentLiked by rememberUpdatedState(liked)
    val act by rememberUpdatedState(actions)
    var videoShown by remember(item.id) { mutableStateOf(false) }
    // The cover stands in when a video does not arrive in time.
    var videoLate by remember(item.id) { mutableStateOf(false) }
    if (hasCanvas && active && !videoShown && !videoLate) {
        LaunchedEffect(item.id) {
            delay(1_500)
            videoLate = true
        }
    }
    val withCover = !hasCanvas || (videoLate && !videoShown && still == null)
    val sounding = active && (full?.playing ?: playing)
    val beside = windowLayout().lowLandscape
    val stage = if (beside) Modifier.fillMaxHeight().aspectRatio(SIDE_STAGE, matchHeightConstraintsFirst = true) else Modifier.fillMaxSize()
    Box(
        Modifier
            .fillMaxSize()
            .uprightClip()
            .clip(ReelCardShape)
            .pointerInput(item.id) {
                detectTapGestures(
                    onTap = { act.togglePlay() },
                    onDoubleTap = { offset ->
                        bursts += HeartBurst(System.nanoTime(), offset.x, offset.y, (-16..16).random().toFloat())
                        reelHaptic(view, true)
                        if (!currentLiked) act.like(item)
                    },
                    onLongPress = {
                        reelHaptic(view, true)
                        act.menu(item)
                    },
                )
            },
    ) {
        val pulse = rememberReelPulse(active && !hasCanvas, sounding, beat)
        // The video lies below the window, so it appears as the backdrop above it fades. When it
        // ends, its surface stays until the frame with the full backdrop is on screen.
        var surfaceUrl by remember(item.id) { mutableStateOf(canvasUrl) }
        // A card that is swiped away keeps the picture at which its video stopped, until it is out of sight.
        var surface by remember(item.id) { mutableStateOf<SurfaceView?>(null) }
        var left by remember(item.id) { mutableStateOf<Bitmap?>(null) }
        var stopping by remember(canvasUrl) { mutableStateOf(canvasUrl == null && videoShown) }
        LaunchedEffect(canvasUrl) {
            if (canvasUrl != null) {
                surfaceUrl = canvasUrl
                return@LaunchedEffect
            }
            val view = surface
            if (stopping && view != null) left = withTimeoutOrNull(COPY_MS) { halfSizePicture(view) }?.asAndroidBitmap()
            stopping = false
            repeat(FRAMES_TO_SCREEN) { withFrameMillis {} }
            surfaceUrl = null
            delay(LEAVING_MS)
            left = null
        }
        if (beside && hasCanvas) Box(Modifier.fillMaxSize().background(base))
        surfaceUrl?.let { url ->
            if (video != null) Box(stage) { CanvasVideo(video, url, onSurface = { surface = it }, onShown = { videoShown = it }) }
        }
        val covered = animateFloatAsState(if (videoShown) 0f else 1f, tween(200), label = "backdrop")
        // A card with a video shows its first picture until it runs, or stays dark for the moment it takes.
        if (hasCanvas && !withCover) {
            Box(stage) { CanvasStill(left ?: still, opacity = { if (canvasUrl != null || stopping) covered.value else 1f }) }
        } else {
            ReelBackdrop(item.cover, base, pulse, living, opacity = { if (canvasUrl != null) covered.value else 1f })
        }
        if (!beside) Shade(videoShown || (hasCanvas && !withCover))
        Box(stage) {
            CoverStage(
                visible = withCover,
                cover = item.cover,
                pulse = pulse,
                accent = Color.White,
                resting = active && !playing && full == null,
                waiting = waiting && playing,
                alone = beside,
            )
        }
        // Beside the video or the cover: as wide as what these leave free.
        val texts = if (!beside) Modifier.fillMaxWidth() else Modifier.layout { measurable, constraints ->
            val free = constraints.maxWidth - (constraints.maxHeight * SIDE_STAGE).roundToInt()
            // The bars reach the edge of the cover's part, so the text keeps a little away from it.
            val gap = SideGap.roundToPx()
            val placed = measurable.measure(constraints.copy(minWidth = free - gap, maxWidth = free - gap, minHeight = 0))
            layout(free, placed.height) { placed.placeRelative(gap, 0) }
        }
        val corner = if (beside) Alignment.BottomEnd else Alignment.BottomCenter
        Column(Modifier.align(corner).then(texts).padding(bottom = 16.dp)) {
            if (item.reason.isNotBlank()) {
                ReelPill(
                    reasonText(item.reason),
                    icon = if (item.kind == LaneKind.GENRE) ReelIcons.Explore else null,
                    background = Color(0x52000000),
                    modifier = Modifier.padding(start = 16.dp, end = 64.dp, bottom = 9.dp),
                )
            }
            ArtistRow(item, details, followed, accent, actions)
            Spacer(Modifier.height(7.dp))
            TagRow(details?.tags.orEmpty(), actions.tag) { actions.menu(item) }
            Spacer(Modifier.height(14.dp))
            SongRow(item, clip, liked, full, accent, actions)
        }
        ReelProgress(
            active = active,
            moving = sounding && !hasCanvas,
            id = item.id,
            pulse = pulse,
            color = if (full != null) accent else Color.White,
            progressOf = progressOf,
            modifier = Modifier.align(corner).then(texts).padding(start = 29.dp, end = 29.dp, bottom = 5.dp),
        )
        HeartBursts(bursts, accent)
    }
}

/** The first picture of a card's video over the whole card, or the dark card while it is not there. */
@Composable
private fun CanvasStill(still: Bitmap?, opacity: () -> Float) {
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = opacity() }) {
        if (still == null) return@Canvas drawRect(ReelGround)
        // Cut to the shape of the card around its middle, as the video itself is.
        val scale = max(size.width / still.width, size.height / still.height)
        val part = IntSize((size.width / scale).roundToInt(), (size.height / scale).roundToInt())
        drawImage(
            still.asImageBitmap(),
            srcOffset = IntOffset((still.width - part.width) / 2, (still.height - part.height) / 2),
            srcSize = part,
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        )
    }
}

private fun shade(vararg stops: Pair<Float, Float>) =
    Brush.verticalGradient(*Array(stops.size) { stops[it].first to Color.Black.copy(alpha = stops[it].second) })

private val BackdropShade = listOf(shade(0f to 0.16f, 0.16f to 0f), shade(0.52f to 0f, 0.82f to 0.22f, 1f to 0.34f))
private val VideoShade = listOf(shade(0f to 0.2f, 0.19f to 0f), shade(0.57f to 0f, 0.69f to 0.1f, 0.77f to 0.21f, 0.84f to 0.32f, 0.91f to 0.44f, 1f to 0.42f))

/** Darkens the edges a text stands on: over a video as the official app does, measured on one frame of it, and less over the backdrop. */
@Composable
internal fun Shade(video: Boolean) {
    val strength by animateFloatAsState(if (video) 1f else 0f, tween(200), label = "shade")
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val s = strength
        if (s < 1f) for (shade in BackdropShade) drawRect(shade, alpha = 1f - s)
        if (s > 0f) for (shade in VideoShade) drawRect(shade, alpha = s)
    }
}

/**
 * The cover, two thirds of the card wide with its centre two fifths down, and the bars that run
 * behind it from edge to edge. Bars and cover move with [pulse]. Where nothing stands above and below
 * it, it is [alone] and in the middle.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun CoverStage(visible: Boolean, cover: String, pulse: ReelPulse, accent: Color, resting: Boolean, waiting: Boolean, alone: Boolean) {
    val shown by animateFloatAsState(if (visible) 1f else 0f, tween(200), label = "cover")
    if (shown == 0f && !visible) return
    val press by animateFloatAsState(if (resting) 0.94f else 1f, spring(dampingRatio = 0.7f, stiffness = 380f), label = "rest")
    Layout(
        content = {
            Canvas(Modifier.graphicsLayer { alpha = shown }) {
                pulse.frame
                val pitch = 21.dp.toPx()
                val thick = 5.6.dp.toPx()
                val low = 7.dp.toPx()
                val reach = size.height - low
                // The bars next to the cover follow the bass, those at the edges the treble.
                val edge = (size.height * STAGE_SHARE) / 2f
                var i = 0
                while (true) {
                    val away = edge + pitch * (i + 0.42f)
                    if (away > size.width / 2f + thick) break
                    val level = pulse.levels[min(i, pulse.levels.lastIndex)]
                    val h = low + reach * (0.72f * level + 0.28f * pulse.beat * (1f - i * 0.16f).coerceAtLeast(0f)).coerceIn(0f, 1f)
                    for (side in intArrayOf(-1, 1)) {
                        drawRoundRect(
                            accent,
                            topLeft = Offset(size.width / 2f + side * away - thick / 2f, (size.height - h) / 2f),
                            size = Size(thick, h),
                            cornerRadius = CornerRadius(thick / 2f),
                        )
                    }
                    i++
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.graphicsLayer {
                    pulse.frame
                    val s = press * (1f + 0.03f * pulse.beat)
                    scaleX = s
                    scaleY = s
                    alpha = shown
                    shape = RoundedCornerShape(8.dp)
                    clip = true
                },
            ) {
                Box(Modifier.fillMaxSize().background(Color(0x26FFFFFF)))
                if (cover.isNotBlank()) {
                    GlideImage(
                        model = cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = LeanArtwork.transform,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Box(contentAlignment = Alignment.Center) {
                if (waiting) LateSpinner()
                AnimatedVisibility(
                    visible = resting,
                    enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.6f),
                    exit = fadeOut(tween(120)) + scaleOut(targetScale = 1.25f),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp).clip(CircleShape).background(Color(0x80000000))) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = Lang.t("Play preview"), tint = Color.White, modifier = Modifier.size(46.dp))
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val top = if (alone) 0 else HeaderSpace.roundToPx()
        val bottom = if (alone) h else h - FooterSpace.roundToPx()
        val side = min((w * 0.66f).roundToInt(), bottom - top).coerceAtLeast(0)
        val centre = (h * if (alone) 0.5f else 0.4f).roundToInt().coerceIn(top + side / 2, (bottom - side / 2).coerceAtLeast(top + side / 2))
        val barsHeight = (side / STAGE_SHARE).roundToInt()
        val bars = measurables[0].measure(Constraints.fixed(w, barsHeight))
        val picture = measurables[1].measure(Constraints.fixed(side, side))
        val mark = measurables[2].measure(Constraints.fixed(side, side))
        layout(w, h) {
            bars.place(0, centre - barsHeight / 2)
            picture.place((w - side) / 2, centre - side / 2)
            mark.place((w - side) / 2, centre - side / 2)
        }
    }
}

/** The cover's side as a multiple of the tallest bar. */
private const val STAGE_SHARE = 3.6f

@Composable
private fun LateSpinner() {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(450)
        show = true
    }
    if (show) CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
}

/** The artists: their pictures, names and, for a single artist, the followers and a Follow button. */
@Composable
private fun ArtistRow(item: ReelItem, details: SpotifyWatchFeed.Item?, followed: Boolean, accent: Color, actions: ReelActions) {
    val artists = details?.artists.orEmpty()
    val single = artists.singleOrNull()
    val view = LocalView.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(40.dp).padding(end = 7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) { actions.artists(item) }
                    .padding(start = 16.dp),
            ) {
                if (artists.isNotEmpty()) {
                    ArtistPictures(artists, 31.dp)
                    Spacer(Modifier.width(9.dp))
                }
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        Lang.name(if (artists.isEmpty()) item.artist else artists.joinToString(", ") { it.name }),
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (single != null && single.followers.isNotBlank()) {
                        Text(single.followers, color = Color.White, fontSize = 11.5.sp, lineHeight = 14.sp, maxLines = 1)
                    }
                }
            }
            if (artists.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                FollowPill(followed && single != null) {
                    reelHaptic(view, false)
                    if (single != null) actions.follow(single) else actions.artists(item)
                }
            }
        }
        actions.notForMe?.let { reject ->
            GlyphButton(ReelIcons.ThumbDown, "Not for me", 21.dp) {
                reelHaptic(view, false)
                reject(item)
            }
        }
        GlyphButton(MenuGlyphs.Share, "Share", 23.dp) { actions.share(item) }
    }
}

/** Round pictures of [artists], each a little over the one before. */
@Composable
internal fun ArtistPictures(artists: List<SpotifyWatchFeed.Artist>, size: Dp, most: Int = 2) {
    Row(horizontalArrangement = Arrangement.spacedBy(-size * 0.24f)) {
        artists.take(most).forEach { OwnerPicture(it.image, it.name, size) }
    }
}

/** The outlined Follow button. */
@Composable
internal fun FollowPill(followed: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(26.dp)
            .clip(CircleShape)
            .border(1.dp, Color.White.copy(alpha = if (followed) 0.45f else 0.8f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
    ) {
        Text(Lang.t(if (followed) "Following" else "Follow"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** An icon with a touch area of the size a finger needs. */
@Composable
internal fun GlyphButton(icon: ImageVector, label: String, size: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(width = 48.dp, height = 40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
    ) { Icon(icon, contentDescription = Lang.t(label), tint = Color.White, modifier = Modifier.size(size)) }
}

/** The [tags] of a song or an episode; each opens the feed of that tag. */
@Composable
internal fun TagRow(tags: List<SpotifyWatchFeed.Tag>, onTag: (SpotifyWatchFeed.Tag) -> Unit, onMenu: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 10.dp, end = 7.dp)) {
        Row(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))) {
            tags.take(3).forEach { tag ->
                Text(
                    tag.title,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onTag(tag) }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        GlyphButton(ReelIcons.More, "More options", 24.dp, Modifier.height(36.dp), onMenu)
    }
}

/** The song itself: a tap plays all of it, the plus saves it. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SongRow(
    item: ReelItem,
    clip: PreviewViewModel.ClipState?,
    liked: Boolean,
    full: PreviewViewModel.Full?,
    accent: Color,
    actions: ReelActions,
) {
    val view = LocalView.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x21FFFFFF))
            .clickable(role = Role.Button, onClickLabel = Lang.t("Play the full song")) {
                reelHaptic(view, false)
                actions.full(item)
            }
            .padding(start = 8.dp, end = 4.dp),
    ) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x26FFFFFF))) {
            if (item.cover.isNotBlank()) {
                GlideImage(
                    model = item.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    requestBuilderTransform = LeanArtwork.transform,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (full != null) {
                    EqualizerBars(full.playing, accent)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    Lang.name(item.title),
                    color = if (full != null) accent else Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (clip == PreviewViewModel.ClipState.Missing && full == null) Lang.t("No preview for this song") else Lang.name(item.artist),
                color = Color(0xD9FFFFFF),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SaveButton(saved = liked, item = item.id, size = 27.dp, touch = 48.dp, on = accent) {
            if (!liked) reelHaptic(view, true)
            actions.save(item)
        }
    }
}

/** The reason on a card, translated: a template with "{}" for the song it mentions, or plain text. */
private fun reasonText(reason: String): String {
    val sep = reason.indexOf(PreviewViewModel.REASON_SEP)
    return if (sep < 0) Lang.t(reason) else Lang.format(reason.substring(0, sep), reason.substring(sep + 1))
}

/**
 * A thin line showing how far the clip (or the whole song) has played. It is drawn from the
 * player's position: along with the steps of [pulse] while the card is [moving] with it, so it asks for no
 * frames of its own, and otherwise ten times a second as long as the position changes.
 */
@Composable
internal fun ReelProgress(active: Boolean, moving: Boolean, id: String, color: Color, pulse: ReelPulse?, progressOf: (String) -> Float, modifier: Modifier) {
    val played = remember(id) { mutableFloatStateOf(0f) }
    LaunchedEffect(active, moving, id) {
        while (active && !moving) {
            if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) awaitVisible()
            played.floatValue = progressOf(id)
            delay(100)
        }
    }
    Box(
        modifier.fillMaxWidth().height(2.dp).redrawnAlone().drawBehind {
            if (moving) pulse?.frame else played.floatValue
            val r = CornerRadius(size.height / 2f)
            drawRoundRect(Color(0x4DFFFFFF), cornerRadius = r)
            val w = if (active) size.width * progressOf(id) else 0f
            if (w > 0f) drawRoundRect(color, size = Size(w, size.height), cornerRadius = r)
        },
    )
}
