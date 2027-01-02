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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.library.FollowedArtists
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SongPeople
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** The group of a song's own artists, whose rows have a Follow button. */
private const val ARTISTS = "Artist"

/** Opens the credits of the song that plays from the card "Credits", which is no part of Compose. [CreditsSheetHost] draws them. */
object CreditsSheet {
    internal var song by mutableStateOf<SongsModel?>(null)
        private set

    /** Opens the credits of the song [trackId] of the queue. */
    fun open(trackId: String) {
        song = SongPlayer.currentState()?.queue?.value?.firstOrNull { it.spotifyTrackId == trackId || it.url.contains(trackId) }
            ?.copy(spotifyTrackId = trackId)
    }

    internal fun close() {
        song = null
    }
}

/** Draws the sheet that [CreditsSheet] opens. Placed once in the App shell; it closes when another page opens. */
@Composable
fun CreditsSheetHost(navController: NavController) {
    val page by navController.currentBackStackEntryAsState()
    DisposableEffect(page?.id) { onDispose { CreditsSheet.close() } }
    SongCreditsSheet(CreditsSheet.song ?: return, navController, onDismiss = CreditsSheet::close)
}

/** Everyone who worked on [song], by the part of the work, and the companies that say so. A name with a page opens it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongCreditsSheet(song: SongsModel, navController: NavController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var credits by remember(song.spotifyTrackId) { mutableStateOf<SongPeople.Credits?>(null) }
    var failed by remember(song.spotifyTrackId) { mutableStateOf(false) }
    var tries by remember(song.spotifyTrackId) { mutableIntStateOf(0) }
    LaunchedEffect(song.spotifyTrackId, tries) {
        failed = false
        val found = SongPeople.credits(song.spotifyTrackId)
        credits = found
        failed = found == null || found.groups.isEmpty()
        FollowedArtists.look(context, found?.groups.orEmpty().firstOrNull { it.name == ARTISTS }?.people.orEmpty().map { it.artistId })
    }
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MenuSurface,
        scrimColor = MenuScrim,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle(below = 14.dp) },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(TALL)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 11.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(Lang.name(song.title), color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Lang.name(song.singer), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider(color = ZiroTextPrimary.copy(alpha = 0.14f))
            val shown = credits
            when {
                failed -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    OutlinedPill(Lang.t("Try again"), onClick = { tries++ })
                }
                shown == null -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ZiroRed, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
                else -> LazyColumn(Modifier.fillMaxWidth()) {
                    shown.groups.forEach { group ->
                        item { GroupHeading(group.name) }
                        items(group.people) { person ->
                            CreditRow(person, followable = group.name == ARTISTS) {
                                onDismiss()
                                navController.navigate(artistRoute(person.name, person.artistId))
                            }
                        }
                    }
                    if (shown.sources.isNotEmpty()) {
                        item { GroupHeading("Sources") }
                        items(shown.sources) { source ->
                            Text(Lang.name(source), color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                        }
                    }
                    item { Box(Modifier.padding(bottom = 24.dp)) }
                }
            }
        }
    }
}

/** The part of the window's height that the sheet takes: it ends just below the status bar. */
private const val TALL = 0.95f

@Composable
private fun GroupHeading(name: String) {
    if (name.isEmpty()) return
    Text(
        Lang.t(name),
        color = ZiroTextPrimary,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 17.dp, bottom = 16.dp).semantics { heading() },
    )
}

/** What someone did, with each role in the app's language. */
private fun rolesText(roles: String): String = Lang.name(roles.split(" • ").joinToString(" • ") { Lang.t(it) })

@Composable
private fun CreditRow(person: SongPeople.Credit, followable: Boolean, onOpen: () -> Unit) {
    val known = person.artistId.isNotEmpty()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .clickable(remember { MutableInteractionSource() }, RowPress, enabled = known, role = Role.Button, onClick = onOpen)
            .padding(horizontal = 16.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(Lang.name(person.name), color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (person.roles.isNotEmpty()) {
                Text(rolesText(person.roles), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
            }
        }
        if (known && followable) FollowPill(person.artistId, person.name, Modifier.padding(start = 12.dp))
    }
}
