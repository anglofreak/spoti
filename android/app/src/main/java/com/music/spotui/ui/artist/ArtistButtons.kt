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

package com.music.spotui.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.library.FollowedArtists
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary

/** The height of the outlined pills and of the area that takes their taps. */
internal val PillHeight = 32.dp
internal val TouchHeight = 48.dp

/** The outline of a pill: the text colour at a little less than half its strength. */
internal val PillOutline: Color @Composable get() = ZiroTextPrimary.copy(alpha = 0.45f)

/** How strong the outline of Follow is, which is fainter than that of the other pills. */
internal const val FOLLOW_OUTLINE = 0.34f

/**
 * An outlined pill with a short [label]. The pill shrinks and its text dims while it is pressed.
 * [description] is read out in place of the label.
 */
@Composable
internal fun OutlinedPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bold: Boolean = true,
    description: String? = null,
    outline: Color = PillOutline,
) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        modifier
            .heightIn(min = TouchHeight)
            .semantics { if (description != null) contentDescription = description }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.pressed(press, scale = 0.9f).heightIn(min = PillHeight).border(1.dp, outline, CircleShape).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = ZiroTextPrimary,
                fontSize = 13.sp,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.pressed(press, alpha = 0.6f).then(if (description != null) Modifier.clearAndSetSemantics { } else Modifier),
            )
        }
    }
}

/** Follow or Following: the button of the artist [name]. Every one of them shows and changes the same state. */
@Composable
fun FollowPill(artistId: String, name: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val following by rememberFollowing(artistId)
    OutlinedPill(
        label = Lang.t(if (following) "Following" else "Follow"),
        onClick = { FollowedArtists.set(context, artistId, name, !following) },
        modifier = modifier,
        description = Lang.format(if (following) "Unfollow {}" else "Follow {}", name),
        outline = ZiroTextPrimary.copy(alpha = FOLLOW_OUTLINE),
    )
}

/** Whether the artist is followed, now and after every change. The account is asked when that is not known. */
@Composable
internal fun rememberFollowing(artistId: String): androidx.compose.runtime.State<Boolean> {
    val context = LocalContext.current
    LaunchedEffect(artistId) { FollowedArtists.look(context, listOf(artistId)) }
    return remember(artistId) { FollowedArtists.followed(artistId) }.collectAsState(FollowedArtists.follows(artistId))
}

/** A mark of [iconSize] in a round touch area of [size] that shrinks to [scale] and dims to [dim] while it is pressed. */
@Composable
internal fun MarkButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = TouchHeight,
    iconSize: Dp = 24.dp,
    tint: Color = Color.White,
    scale: Float = 0.95f,
    dim: Float = 0.6f,
) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        modifier
            .size(size)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = Lang.t(label), tint = tint, modifier = Modifier.size(iconSize).pressed(press, scale, dim))
    }
}

/** The round play button of an artist. */
@Composable
internal fun PlayCircle(playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        modifier
            .size(48.dp)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .pressed(press, 0.95f, 0.8f)
            .clip(CircleShape)
            .background(ZiroRed),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (playing) ArtistGlyphs.Pause else ArtistGlyphs.Play,
            contentDescription = Lang.t(if (playing) "Pause" else "Play"),
            tint = onAccent(),
            modifier = Modifier.size(24.dp),
        )
    }
}

/** The shuffle button of an artist: with a dot below it, and in the accent, while shuffle is [on]. */
@Composable
internal fun ShuffleButton(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        modifier
            .size(48.dp)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().pressed(press, 0.95f, 0.6f), contentAlignment = Alignment.Center) {
            val tint = if (on) ZiroRed else ZiroTextPrimary
            Icon(
                ArtistGlyphs.Shuffle,
                contentDescription = Lang.t(if (on) "Disable shuffle" else "Enable shuffle"),
                tint = tint,
                modifier = Modifier.size(24.dp),
            )
            if (on) Box(Modifier.offset(y = 15.8.dp).size(3.4.dp).clip(CircleShape).background(tint))
        }
    }
}
