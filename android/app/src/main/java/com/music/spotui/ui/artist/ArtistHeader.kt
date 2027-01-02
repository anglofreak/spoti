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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.artist

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.TITLE_FROM
import com.music.spotui.ui.components.TITLE_TO
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pictureAlignment
import kotlin.math.max
import kotlin.math.roundToInt

/** The height of the bar at the top of an artist's page below the status bar. */
internal val BarHeight = 56.dp

/** The height of the row of tabs. */
internal val TabHeight = 48.dp

/**
 * Where the parts of an artist's header are, in pixels, and how far the page is scrolled. Everything
 * that moves or fades with the page reads this while it is placed or drawn, so scrolling composes
 * nothing again. [photo] is the height of the picture and [bar] that of the bar with the status bar.
 * [measured] holds what the header itself has told. It outlives the page, because a page to which the
 * listener comes back can stand far below its header, which is then not measured again.
 */
@Stable
internal class HeaderPlaces(val photo: Int, val bar: Int, private val list: LazyListState, private val measured: Measured = Measured()) {
    /** The measures of a header. */
    class Measured(nameTop: Int = 0, height: Int = 0) {
        val nameTop = mutableIntStateOf(nameTop)
        val height = mutableIntStateOf(height)

        companion object {
            val Saver = listSaver<Measured, Int>({ listOf(it.nameTop.intValue, it.height.intValue) }, { Measured(it[0], it[1]) })
        }
    }

    /** Where the name begins. */
    var nameTop: Int
        get() = measured.nameTop.intValue.takeIf { it > 0 } ?: (photo * 7 / 10)
        set(value) { measured.nameTop.intValue = value }

    /** Where the header ends and the tabs, or the first list, begin. Unknown, and 0, before it is measured. */
    var height by measured.height

    /** How far the page is scrolled. Below the header this is only known to be far. */
    val scroll: Float
        get() = if (list.firstVisibleItemIndex > 0) FAR else list.firstVisibleItemScrollOffset.toFloat()

    /** The whole way that the header moves until only the bar is left. */
    val way: Int get() = max(1, height - bar)

    /** How much of the way from [from] to [to] the page is scrolled, between 0 and 1. */
    fun part(from: Float, to: Float): Float = ((scroll - from) / max(1f, to - from)).coerceIn(0f, 1f)

    private companion object {
        const val FAR = 1_000_000f
    }
}

/** The grey in place of a picture's own colour for an artist without a picture. */
private const val NO_PICTURE = 0xFF535353.toInt()

/** The lightest tone that a header's colour has, on the scale from 0 (black) to 100. */
private const val DARKEST_TONE = 28f

/** The colour behind an artist's page: that of the [picture], as dark as white text on it needs. */
internal fun headerColor(picture: Int?): Color {
    val raw = picture ?: NO_PICTURE
    val parts = FloatArray(3)
    ColorUtils.colorToM3HCT(raw, parts)
    return if (parts[2] <= DARKEST_TONE) Color(raw) else Color(ColorUtils.M3HCTToColor(parts[0], parts[1], DARKEST_TONE))
}

/**
 * What lies behind an artist's page: the [photo], which stays in its place, the picture's [color]
 * below it, and the page's background, which rises over both while the page is scrolled.
 */
@Composable
internal fun ArtistBackdrop(photo: String, color: Color, places: HeaderPlaces, modifier: Modifier = Modifier) {
    val page = AppBackground
    // On a light page the name still stands on the photo in white, so the photo is darkened there.
    val shade = if (page.luminance() > 0.4f) Color.Black else page
    val height = with(LocalDensity.current) { places.photo.toDp() }
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(height).clipToBounds().background(if (photo.isBlank()) Color.Black else color)) {
            if (photo.isNotBlank()) {
                GlideImage(
                    model = photo,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = pictureAlignment().let { if (it == Alignment.Center) Alignment.TopCenter else it },
                    requestBuilderTransform = LeanArtwork.transform,
                    // Nothing of it is seen any more once the page covers its place.
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        alpha = if (places.scroll >= places.height) 0f else 1f
                        scaleX = PHOTO_SCALE
                        scaleY = PHOTO_SCALE
                    },
                )
            }
        }
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val nameTop = places.nameTop.toFloat()
                val photoEnd = places.photo.toFloat()
                val end = max(places.height.toFloat(), photoEnd + 1f)
                val upper = Brush.verticalGradient(listOf(shade.copy(alpha = 0f), shade.copy(alpha = OVER_PHOTO_END)), nameTop, photoEnd)
                val lower = Brush.verticalGradient(listOf(page.copy(alpha = AT_PHOTO_END), page), photoEnd, end)
                onDrawBehind {
                    val scroll = places.scroll
                    if (scroll >= end) {
                        drawRect(page)
                        return@onDrawBehind
                    }
                    val tint = (scroll / nameTop).coerceIn(0f, 1f)
                    if (tint > 0f) drawRect(color, size = Size(size.width, photoEnd), alpha = tint)
                    if (end - scroll > photoEnd) drawRect(color, Offset(0f, photoEnd), Size(size.width, end - scroll - photoEnd))
                    translate(top = -scroll) {
                        drawRect(upper, Offset(0f, nameTop), Size(size.width, photoEnd - nameTop))
                        drawRect(lower, Offset(0f, photoEnd), Size(size.width, end - photoEnd))
                    }
                    drawRect(page, Offset(0f, end - scroll), Size(size.width, max(0f, size.height - end + scroll)))
                }
            },
        )
    }
}

/** How much of the photo, and of its colour below it, the page's background covers at the photo's lower edge. */
private const val OVER_PHOTO_END = 0.75f
private const val AT_PHOTO_END = 0.7f

/** The photo is a little larger than its place, by the same amount on every side. */
private const val PHOTO_SCALE = 1.038f

/**
 * The name of an artist and the badge below it, at the lower edge of the photo. [width] is the room
 * for the name and [room] the height above the badge that it may take.
 */
@Composable
internal fun ArtistTitle(name: String, verified: Boolean, width: Int, room: Int, onBadge: () -> Unit, modifier: Modifier = Modifier) {
    val base = LocalTextStyle.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = remember(name, base, width, room, density) {
        val largest = NameSizes.first()
        fun sized(size: Float, line: Float = size) =
            base.merge(TextStyle(fontSize = size.sp, lineHeight = (line * 1.2f).sp, fontWeight = FontWeight.Black, letterSpacing = NameSpacing))
        val alone = measurer.measure(name, sized(largest), density = density).size.width
        val narrower = largest * width / alone.coerceAtLeast(1)
        // A name that is only a little too wide for one line gets smaller instead of a second line.
        if (narrower < largest && narrower >= largest * ONE_LINE_PART) return@remember sized(narrower * 0.995f, largest)
        NameSizes.map { size -> sized(size) }
            .firstOrNull { style ->
                val laid = measurer.measure(name, style, constraints = Constraints(maxWidth = width), density = density)
                // No word may be broken in the middle, so the longest one has to fit too.
                laid.lineCount <= 2 && laid.size.height <= room && laid.multiParagraph.minIntrinsicWidth <= width
            } ?: sized(NameSizes.last())
    }
    Column(modifier.padding(horizontal = 16.dp)) {
        Text(
            Lang.name(name),
            style = style,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (verified) VerifiedRow(onBadge) else Spacer(Modifier.height(8.dp))
    }
}

/** The sizes of an artist's name, largest first: the first with which it stands in two lines is taken. */
private val NameSizes = floatArrayOf(40f, 36f, 32f, 28f, 24f, 20f, 16f).toList()

private val NameSpacing = (-0.02).em

/**
 * How far a name may shrink to stay in one line. The letters of the app's fonts are up to an eighth
 * wider than those the page was measured with, so without it names took two lines that need one.
 */
private const val ONE_LINE_PART = 0.88f

/** The badge with its words. A tap says what it stands for. */
@Composable
private fun VerifiedRow(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 1.dp, bottom = 9.dp)
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(end = 8.dp),
    ) {
        VerifiedMark(size = 16.dp, label = null, overPhoto = true)
        Text("Verified by Spotify", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp))
    }
}

/** The bar at the top of an artist's page: Back, the small name once the large one is gone, and the dots. */
@Composable
internal fun ArtistBar(name: String, color: Color, places: HeaderPlaces, onBack: () -> Unit, onMenu: (() -> Unit)?) {
    val status = with(LocalDensity.current) { places.bar.toDp() } - BarHeight
    val covers by remember(places) { derivedStateOf { places.height > 0 && places.scroll >= places.nameTop } }
    val shown by animateFloatAsState(if (covers) 1f else 0f, tween(90, easing = LinearEasing), label = "bar")
    Box(Modifier.fillMaxWidth().height(status + BarHeight)) {
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown }
                .backgroundToEdge(barBrush(color)),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.readFirst().keepsTaps { covers }.insidePage().padding(top = status).fillMaxWidth().height(BarHeight - 1.dp),
        ) {
            val out = with(LocalDensity.current) { 8.dp.toPx() }
            val moved: () -> Float = { if (places.height == 0) 0f else places.part(0f, places.way.toFloat()) }
            BarButton(ArtistGlyphs.Back, "Back", places, onBack, Modifier.padding(start = 12.dp).graphicsLayer { translationX = -out * moved() })
            Text(
                Lang.name(name),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .graphicsLayer { alpha = if (places.height == 0) 0f else places.part(places.way * TITLE_FROM, places.way * TITLE_TO) },
            )
            if (onMenu == null) Spacer(Modifier.width(60.dp))
            else BarButton(ArtistGlyphs.Dots, "More options", places, onMenu, Modifier.padding(end = 12.dp).graphicsLayer { translationX = out * moved() })
        }
    }
}

/** The colours of a bar over a page whose picture has the colour [color]. */
internal fun barBrush(color: Color): Brush =
    Brush.verticalGradient(listOf(mixed(0xFF323232, color, 0.5f), mixed(0xFF1F1F1F, color, 0.25f)))

/** [grey] with [part] of [color] in it, mixed channel by channel; Compose's own lerp takes another way between them. */
private fun mixed(grey: Long, color: Color, part: Float): Color = Color(ColorUtils.blendARGB(grey.toInt(), color.toArgb(), part))

/** A button on the photo, on a dark circle that fades with the photo. */
@Composable
private fun BarButton(icon: ImageVector, label: String, places: HeaderPlaces, onClick: () -> Unit, modifier: Modifier) {
    Box(modifier.size(TouchHeight), contentAlignment = Alignment.Center) {
        Spacer(
            Modifier.size(40.dp).drawBehind {
                val left = 1f - places.part(0f, places.nameTop.toFloat())
                if (left > 0f) drawCircle(Color.Black, alpha = 0.3f * left)
            },
        )
        MarkButton(icon, label, onClick, tint = Color.White, scale = if (label == "Back") 0.95f else 0.9f, dim = if (label == "Back") 0.6f else 1f)
    }
}

/**
 * The [tabs] of an artist's page. The row moves with the page below the header and stops under the
 * bar. [names] are the texts and [chosen] is the place of the open one.
 */
@Composable
internal fun ArtistTabs(names: List<String>, chosen: Int, places: HeaderPlaces, onChoose: (Int) -> Unit) {
    Box(
        Modifier
            .offset { IntOffset(0, max(places.bar, (places.height - places.scroll).roundToInt())) }
            .fillMaxWidth()
            .heightIn(min = TabHeight)
            .drawBehind { if (places.height - places.scroll <= places.bar) drawRect(AppBackground) },
    ) {
        Row(Modifier.insidePage().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            names.forEachIndexed { index, name -> Tab(name, index == chosen) { onChoose(index) } }
        }
    }
}

@Composable
private fun Tab(name: String, chosen: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(IntrinsicSize.Max)
            .widthIn(min = 48.dp)
            .heightIn(min = TabHeight)
            .semantics { selected = chosen }
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Tab, onClick = onClick),
    ) {
        Box(Modifier.height(TabHeight - TabLine), contentAlignment = Alignment.Center) {
            Text(
                name,
                color = if (chosen) ZiroTextPrimary else PageGrey,
                fontSize = 16.sp,
                fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
            )
        }
        Spacer(Modifier.fillMaxWidth().height(TabLine).background(if (chosen) ZiroRed else Color.Transparent))
    }
}

private val TabLine: Dp = 2.dp
