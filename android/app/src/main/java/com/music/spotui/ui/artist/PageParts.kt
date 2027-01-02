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

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.ArtworkSkeleton
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.artworkSkeleton
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary

/** The space above the heading of a section, and between the heading and what it stands over: a list or chips, or cards. */
internal val AboveHeading = 32.dp
internal val BelowHeading = 11.dp
internal val AboveCards = 15.dp

/** Headings are set a little tighter than running text. */
internal val HeadingSpacing = (-0.01).em

/** The heading of a section, with "Show all" at its end when [onShowAll] is given. */
@Composable
internal fun SectionHeading(title: String, above: Dp = AboveHeading, below: Dp = BelowHeading, onShowAll: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = above, end = 15.dp, bottom = below).heightIn(min = 24.dp),
    ) {
        Text(
            title,
            color = ZiroTextPrimary,
            fontSize = 20.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = HeadingSpacing,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (onShowAll != null) {
            val source = remember { MutableInteractionSource() }
            val press = rememberPress(source)
            Text(
                "Show all",
                color = PageGrey,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier
                    .clickable(source, indication = null, role = Role.Button, onClick = onShowAll)
                    .pressed(press, 0.9f, 0.6f)
                    .padding(start = 16.dp),
            )
        }
    }
}

/** A picture of [size] with small round corners, or round. */
@Composable
internal fun CoverPicture(url: String, size: Dp, modifier: Modifier = Modifier, round: Boolean = false) {
    GlideImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        requestBuilderTransform = LeanArtwork.transform,
        failure = placeholder(ArtworkSkeleton.failed),
        loading = placeholder(artworkSkeleton()),
        modifier = modifier.size(size).clip(if (round) CircleShape else LookUi.round(4f)),
    )
}

/**
 * A chip of an artist's page or list. The [chosen] one has the accent; another one is grey.
 * [icon] stands before the label.
 */
@Composable
internal fun PageChip(label: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val back by animateColorAsState(if (chosen) ZiroRed else ZiroTextPrimary.copy(alpha = 0.1f), tween(100, easing = LinearEasing), label = "chip")
    val front by animateColorAsState(if (chosen) onAccent() else ZiroTextPrimary, tween(100, easing = LinearEasing), label = "chip text")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .heightIn(min = PillHeight)
            .clip(CircleShape)
            .background(back)
            .semantics { selected = chosen }
            .clickable(remember { MutableInteractionSource() }, VeilPress(front), role = Role.Button, onClick = onClick)
            .padding(start = if (icon != null) 8.4.dp else 10.dp, end = 10.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = front, modifier = Modifier.size(16.dp))
        Text(label, color = front, fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** A row of chips that scrolls when the window is too narrow for all of them. */
@Composable
internal fun ChipRow(modifier: Modifier = Modifier, gap: Dp = 8.dp, content: @Composable () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) { content() }
}

/** The outlined pill in the middle below a list, such as "See more". */
@Composable
internal fun ListPill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // The touch area is taller than the pill, which stands 8 dp below the list.
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { OutlinedPill(label, onClick, bold = false) }
}

/** A card in a row of cards: a picture as wide as the card, and up to two lines under it, or room for one more with [spareLine]. */
@Composable
internal fun PageCard(
    cover: String,
    width: Dp,
    onClick: () -> Unit,
    title: String? = null,
    text: String = "",
    textLines: Int = 1,
    spareLine: Boolean = false,
    round: Boolean = false,
    textHeight: Dp = 0.dp,
) {
    val side = if (round) Alignment.CenterHorizontally else Alignment.Start
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Column(
        horizontalAlignment = side,
        modifier = Modifier
            .size(width = width, height = Dp.Unspecified)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .pressed(press, 0.967f, 0.6f),
    ) {
        CoverPicture(cover, width, round = round)
        Column(Modifier.heightIn(min = 12.dp + textHeight), horizontalAlignment = side) {
            if (title != null) {
                Text(
                    Lang.name(title),
                    color = ZiroTextPrimary,
                    fontSize = 13.sp,
                    lineHeight = 17.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            if (text.isNotBlank()) {
                Text(
                    Lang.name(text),
                    color = PageGrey,
                    fontSize = 13.sp,
                    lineHeight = 17.5.sp,
                    minLines = if (spareLine) textLines + 1 else 1,
                    maxLines = if (spareLine) textLines + 1 else textLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (title == null) 12.dp else 2.dp),
                )
            }
        }
    }
}

/** The width of a card in a page [page] wide: two and a half of them show at once on a phone. */
internal fun cardWidth(page: Dp): Dp = (page * 0.4f).coerceIn(132.dp, 180.dp)
