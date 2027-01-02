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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.play.SearchOverlay
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SongPeople
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Leads from a song to its artist. A song by one artist opens the page at once; one by several
 * opens the sheet "Artists", which asks for whom. Any code can call it on the main thread; the sheet
 * is drawn by [ArtistsSheetHost] in the App shell.
 */
object ArtistsSheet {
    /** [open] takes the address of the page that was chosen. */
    internal class Request(val id: Long, val trackId: String, val names: List<String>, val open: (route: String) -> Unit) {
        /** Whether the sheet is needed. A song that names one artist first asks who that is. */
        var shown by mutableStateOf(names.size > 1)
        var artists by mutableStateOf<List<SongPeople.Artist>?>(null)
        var failed by mutableStateOf(false)
    }

    private var nextId = 0L

    internal var request by mutableStateOf<Request?>(null)
        private set

    /** Opens the artist of the song [trackId], whose artists are named in [singer], or the sheet with all of them. */
    fun open(trackId: String, singer: String, open: (route: String) -> Unit) {
        val names = singer.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        if (names.size > 1) SearchOverlay.sheetOpening()
        request = Request(nextId++, trackId, names, open)
    }

    internal fun close() {
        request = null
    }

    internal fun choose(request: Request, route: String) {
        close()
        request.open(route)
    }
}

/** Finds the artists that [ArtistsSheet] asks for and draws its sheet. Placed once in the App shell; it closes when another page opens. */
@Composable
fun ArtistsSheetHost(navController: NavController) {
    val page by navController.currentBackStackEntryAsState()
    DisposableEffect(page?.id) { onDispose { ArtistsSheet.close() } }
    val request = ArtistsSheet.request ?: return
    key(request.id) {
        LaunchedEffect(request.failed) {
            if (request.failed) return@LaunchedEffect
            val found = SongPeople.artists(request.trackId)
            when {
                found?.size == 1 -> ArtistsSheet.choose(request, artistRoute(found[0].name, found[0].id))
                found != null -> {
                    request.artists = found
                    request.shown = true
                }
                request.shown -> request.failed = true
                // Without an answer, the page looks for the artist by name.
                else -> ArtistsSheet.choose(request, artistRoute(request.names.firstOrNull().orEmpty(), ""))
            }
        }
        if (request.shown) ArtistsPanel(request)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistsPanel(request: ArtistsSheet.Request) {
    AppModalBottomSheet(
        onDismissRequest = ArtistsSheet::close,
        containerColor = MenuSurface,
        scrimColor = MenuScrim,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle(below = 26.dp) },
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
            Text(
                "Artists",
                color = ZiroTextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).semantics { heading() },
            )
            // The names stand in their rows before the answer is there, so the sheet does not grow.
            val artists = request.artists ?: request.names.map { SongPeople.Artist("", it, "") }
            Column(
                Modifier
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * TALLEST).dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (request.failed) {
                    Text(
                        "Couldn't load artists. Tap to retry.",
                        color = ZiroTextSecondary,
                        fontSize = 16.sp,
                        modifier = Modifier.fillMaxWidth().clickable { request.failed = false }.padding(horizontal = 24.dp, vertical = 20.dp),
                    )
                } else {
                    artists.forEach { artist -> ArtistRow(artist) { ArtistsSheet.choose(request, artistRoute(artist.name, artist.id)) } }
                }
            }
        }
    }
}

/** The part of the window that the list may take before it scrolls. */
private const val TALLEST = 0.6f

@Composable
private fun ArtistRow(artist: SongPeople.Artist, onClick: () -> Unit) {
    val known = artist.id.isNotEmpty()
    val picture by produceState(artist.image, artist) { if (known) value = SongPeople.picture(artist) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clickable(remember { MutableInteractionSource() }, RowPress, enabled = known, role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp),
    ) {
        ArtistPicture(picture, 48.dp)
        Text(
            Lang.name(artist.name),
            color = ZiroTextPrimary,
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
    }
}

/** The round picture of an artist, with a person in its place when there is none. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ArtistPicture(url: String, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(ZiroTextPrimary.copy(alpha = 0.09f)), contentAlignment = Alignment.Center) {
        if (url.isBlank()) {
            Icon(MenuGlyphs.Artist, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(size / 2))
        } else {
            GlideImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = LeanArtwork.transform,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
