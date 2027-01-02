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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.toArtistModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The card of a "Following" page for a listener who follows nobody, as in the official app: five
 * [pictures] behind each other, two lines and a [button]. Pictures that are still read are gray.
 */
@Composable
internal fun NobodyFollowed(pictures: List<String>, title: String, button: String, round: Boolean = false, onClick: () -> Unit) = Column(
    Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(LookUi.round(11f)).background(GridBackground).padding(start = 24.dp, end = 24.dp, top = 21.dp, bottom = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    val shown = remember(pictures) { pictures.filter { it.isNotBlank() }.distinct().take(ROW.size) }
    Box(Modifier.fillMaxWidth().height(ROW.last().size.dp), contentAlignment = Alignment.Center) {
        ROW.forEach { place ->
            val shape = if (round) CircleShape else LookUi.round(4f)
            val modifier = Modifier.offset(x = place.x.dp).size(place.size.dp).shadow(6.dp, shape).clip(shape).background(EMPTY)
            val picture = shown.getOrNull(place.picture)
            if (picture == null) Box(modifier) else ResilientArtworkImage(url = picture, modifier = modifier, highRes = false, compact = true, contentDescription = "")
        }
    }
    Text(
        Lang.t(title).replace('\'', '’'),
        color = ZiroTextPrimary,
        // As wide as 20 sp of the official app's font, so that the lines break at the same word.
        fontSize = 17.5.sp,
        lineHeight = 24.5.sp,
        fontWeight = FontWeight.ExtraBold,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 16.dp),
    )
    Text(
        Lang.t("Follow your favorites to stay up to date."),
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
    )
    Box(Modifier.height(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(
            Lang.t(button),
            color = Color.Black,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.clip(CircleShape).background(Color.White).padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Where a picture stands: its number, its distance from the middle and its size in dp. */
private class Place(val picture: Int, val x: Int, val size: Int)

/** From the back to the front. The first picture is the one in the middle. */
private val ROW = listOf(Place(3, -68, 45), Place(4, 68, 45), Place(1, -38, 59), Place(2, 38, 59), Place(0, 0, 72))
private val EMPTY = Color(0xFF3A3A3A)

/** The covers on the card for podcasts, which are the same for every listener, as in the official app. */
internal val WellKnownShows = listOf(
    "a569a1bf1fa2a0a1f3e91d3e", // Dissect
    "ce6737d721152c35d2932a24", // Call Her Daddy
    "040482ced4007d69e64ca442", // anything goes with emma chamberlain
    "f9bd7049cea88c23693d1d1d", // Acquired
    "9ad158f746c0f755d9ba5299", // The Diary Of A CEO
).map { "https://i.scdn.co/image/ab67656300005f1f$it" }

/**
 * Pictures of artists for [NobodyFollowed]: those on Home, else the ones the listener hears most, else
 * artists like the one of the first song in the most played playlist, for an account that is still new.
 */
@Composable
internal fun rememberArtistFaces(onHome: List<String>): List<String> {
    val enough = onHome.size >= ROW.size
    var found by remember { mutableStateOf(HomeCache.artists.orEmpty().map { it.coverUri }) }
    LaunchedEffect(enough) { if (!enough && found.size < ROW.size) found = moreFaces(found) }
    return remember(onHome, found) { (onHome + found).filter { it.isNotBlank() }.distinct() }
}

private suspend fun moreFaces(known: List<String>): List<String> {
    val heard = Spotify.userTopContent("MID_TERM", artistLimit = 20, trackLimit = 0).getOrNull()?.artists.orEmpty()
    val faces = (known + heard.map { it.toArtistModel().coverUri }).filter { it.isNotBlank() }.distinct()
    if (faces.size >= ROW.size) return faces
    val like = heard.firstOrNull()?.id
        ?: Spotify.playlistTracks(TOP_HITS, limit = 1).getOrNull()?.items?.firstOrNull()?.track?.artists?.firstOrNull()?.id
        ?: return faces
    return (faces + Spotify.artistRelatedArtists(like).getOrNull().orEmpty().map { it.toArtistModel().coverUri }).filter { it.isNotBlank() }.distinct()
}

private const val TOP_HITS = "37i9dQZF1DXcBWIGoYBM5M"
