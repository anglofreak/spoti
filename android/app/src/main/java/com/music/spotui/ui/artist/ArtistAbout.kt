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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackTrackInfo
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.window.pagePadding
import java.text.NumberFormat

/** [count] with every digit, grouped as the app's language does it. */
internal fun fullCount(count: Long): String = Lang.name(NumberFormat.getIntegerInstance().format(count))

/** "38.9M monthly listeners", or nothing when their number is not known. */
internal fun listenersText(count: Long?): String = if (count == null) "" else PlaybackTrackInfo.listeners(count)

/**
 * The card "About" of an artist's page: a picture, the place among all artists, the name, the
 * listeners and the start of the text. A tap opens the whole text. [width] is the width of the card.
 */
@Composable
internal fun AboutCard(artist: ArtistOverviewModel, width: Dp, onOpen: () -> Unit) {
    val picture = artist.gallery.firstOrNull().orEmpty().ifBlank { artist.avatarImage }
    val text = artist.biography.orEmpty()
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .themedBackground(ZiroSurfaceRaised)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onOpen),
    ) {
        if (picture.isNotBlank()) {
            GlideImage(
                model = picture,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                requestBuilderTransform = LeanArtwork.transform,
                modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3f),
            )
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = if (picture.isBlank()) 12.7.dp else 16.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    artist.worldRank?.let { rank ->
                        Text(Lang.format("#{} in Top Artists", fullCount(rank.toLong())), color = PageGrey, fontSize = 13.sp, lineHeight = 17.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    NameWithBadge(artist.name, artist.verified, 20, FontWeight.Bold, Modifier.padding(top = 3.6.dp, bottom = 4.dp), lines = 2)
                    Text(listenersText(artist.monthlyListeners), color = PageGrey, fontSize = 13.sp, lineHeight = 17.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (artist.id.isNotBlank()) FollowPill(artist.id, artist.name)
            }
            if (text.isNotBlank()) ShortText(text, width - 32.dp, Modifier.padding(top = 16.dp))
        }
    }
}

/** An artist's [name] with the badge right after its last word when they are [verified]. */
@Composable
internal fun NameWithBadge(name: String, verified: Boolean, size: Int, weight: FontWeight, modifier: Modifier = Modifier, lines: Int = 1) {
    if (!verified) {
        Text(Lang.name(name), color = ZiroTextPrimary, fontSize = size.sp, fontWeight = weight, letterSpacing = HeadingSpacing, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            Lang.name(name),
            color = ZiroTextPrimary,
            fontSize = size.sp,
            fontWeight = weight,
            letterSpacing = HeadingSpacing,
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        VerifiedMark(Modifier.padding(start = 4.dp), size = 16.dp)
    }
}

/** The first lines of [text], ending with "see more" when there is more of it. [width] is the room for them. */
@Composable
private fun ShortText(text: String, width: Dp, modifier: Modifier = Modifier) {
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = 13.sp, lineHeight = 17.5.sp, textDirection = TextDirection.Content))
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val more = Lang.t("see more")
    val strong = SpanStyle(color = ZiroTextPrimary, fontWeight = FontWeight.Bold)
    val shown = remember(text, width, style, density, more, strong) {
        shorten(text.trim().replace(BLANK_LINES, "\n"), more, strong, style, measurer, with(density) { width.roundToPx() }, density)
    }
    Text(shown, style = style, color = PageGrey, maxLines = SHORT_LINES, modifier = modifier.fillMaxWidth())
}

private const val SHORT_LINES = 3
private val BLANK_LINES = Regex("\\s*\\n\\s*")

/** As much of [text] as stands in [SHORT_LINES] lines together with "… [more]" after it, or all of it. */
private fun shorten(
    text: String,
    more: String,
    strong: SpanStyle,
    style: TextStyle,
    measurer: TextMeasurer,
    width: Int,
    density: Density,
): AnnotatedString {
    val room = Constraints(maxWidth = width.coerceAtLeast(1))
    // Three lines never hold more than this, so a long text is not laid out as a whole.
    val start = text.take(LONGEST_START)
    val laid = measurer.measure(start, style, constraints = room, density = density)
    if (laid.lineCount <= SHORT_LINES && start.length == text.length) return AnnotatedString(text)
    fun upTo(end: Int) = buildAnnotatedString {
        append(text.take(end).trimEnd(' ', ',', '.', '\n'))
        append("… ")
        withStyle(strong) { append(more) }
    }
    var end = if (laid.lineCount > SHORT_LINES) laid.getLineEnd(SHORT_LINES - 1) else start.length
    while (end > 0 && measurer.measure(upTo(end), style, constraints = room, density = density).lineCount > SHORT_LINES) end -= 3
    return upTo(end.coerceAtLeast(0))
}

private const val LONGEST_START = 600

/** The page behind the card "About": the pictures, the place among all artists, the listeners and the whole text. */
@Composable
fun ArtistAboutScreen(navController: NavController, artistName: String, artistId: String) {
    val model: ArtistViewModel = hiltViewModel()
    val overview by model.overview.collectAsState()
    LaunchedEffect(artistName, artistId) { model.loadArtistOverview(artistName, artistId) }
    SubPage(navController, artistName, overview, model, artistId) { artist ->
        val pictures = artist.gallery.ifEmpty { listOf(artist.avatarImage).filter { it.isNotBlank() } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = bottomChromeInset())) {
            if (pictures.isNotEmpty()) {
                item(key = "pictures") {
                    // One picture at a time; the next one waits outside the page.
                    HorizontalPager(
                        state = rememberPagerState { pictures.size },
                        contentPadding = PaddingValues(horizontal = PICTURE_SIDE),
                        pageSpacing = PICTURE_SIDE * 2,
                        modifier = Modifier.padding(top = 24.dp).fillMaxWidth(),
                    ) { place ->
                        GlideImage(
                            model = pictures[place],
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(PICTURE_HEIGHT).background(ZiroSurfaceRaised),
                        )
                    }
                }
            }
            item(key = "numbers") {
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 7.3.dp)) {
                    artist.worldRank?.let { BigNumber("#" + fullCount(it.toLong()), "in the world") }
                    artist.monthlyListeners?.let { BigNumber(fullCount(it), "monthly listeners") }
                }
            }
            item(key = "text") {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    if (!artist.biography.isNullOrBlank()) {
                        Text(
                            Lang.name(artist.biography),
                            color = ZiroTextPrimary,
                            fontSize = 16.sp,
                            lineHeight = 21.6.sp,
                            // The text is rarely in the app's language, so it runs in its own direction.
                            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                            modifier = Modifier.padding(top = 24.6.dp).fillMaxWidth(),
                        )
                    }
                    if (artist.ownBiography) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 19.dp)) {
                            ArtistPicture(artist.avatarImage, 40.dp)
                            Text(Lang.format("Posted by {}", artist.name), color = PageGrey, fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        }
    }
}

private val PICTURE_HEIGHT = 339.dp
private val PICTURE_SIDE = 32.dp

@Composable
private fun BigNumber(number: String, text: String) {
    Text(number, color = ZiroTextPrimary, fontSize = 41.sp, lineHeight = 40.6.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(top = 7.9.dp))
    Text(text, color = ZiroTextPrimary, fontSize = 13.sp, modifier = Modifier.offset(y = (-3.3).dp).padding(bottom = 0.7.dp))
}
