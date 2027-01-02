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

package com.music.spotui.ui.radio

import android.content.Context
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.RadioBuilder
import com.music.spotui.play.RadioSource
import com.music.spotui.playlistedit.AddMark
import com.music.spotui.playlistedit.AddSearchField
import com.music.spotui.playlistedit.EditPageTopBar
import com.music.spotui.playlistedit.Message
import com.music.spotui.playlistedit.NameChip
import com.music.spotui.playlistedit.PlaceholderRow
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.QuietDialogWindow
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.glassBackdrop
import com.music.spotui.ui.components.rememberGlassArea
import com.music.spotui.ui.components.rememberGlassBackdrop
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.navigation.PageInOwnWindow
import com.music.spotui.ui.screens.QueueMuted
import com.music.spotui.ui.screens.QueueTileColor
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.DialogBarSignsOver
import com.music.spotui.ui.window.insideWindow
import com.music.spotui.update.NetworkNotice
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The page that adds artists and songs to a radio. */
object AddToRadio {
    /** What the page adds to: the radio with the playlist [list], or the one that plays when it is null. */
    internal data class Target(val list: String?)

    internal var target by mutableStateOf<Target?>(null)
        private set

    /** Opens the page for the radio with the playlist [list], or without one for the radio that plays. */
    fun open(list: String? = null) {
        target = Target(list)
    }

    internal fun close() {
        target = null
    }
}

/** Draws the page while it is open. Placed once in the App shell. */
@Composable
fun AddToRadioHost() {
    AddToRadio.target?.let { AddToRadioPage(it.list) }
}

/** An artist or a song that can be added. */
internal data class Addable(val source: RadioSource, val detail: String, val cover: String, val isArtist: Boolean)

private enum class Kind(val label: String) { ARTISTS("Artists"), SONGS("Songs") }

/** What can be added: before anything is typed what the listener plays most, then what the search finds. */
internal class AddableLists(
    private val mostPlayed: suspend (Context) -> Pair<List<Addable>, List<Addable>> = ::played,
    private val search: suspend (Context, String) -> Pair<List<Addable>, List<Addable>> = ::searched,
) {
    private var first: Pair<List<Addable>, List<Addable>>? = null

    /** The artists and the songs for the text [query]. */
    suspend fun find(context: Context, query: String): Result<Pair<List<Addable>, List<Addable>>> = try {
        Result.success(if (query.isBlank()) first ?: mostPlayed(context).also { first = it } else search(context, query.trim()))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w("SpotishitRadio", "nothing to add: ${error.javaClass.simpleName}")
        Result.failure(error)
    }
}

private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

private fun ofArtist(id: String, name: String, cover: String) = Addable(RadioSource.artist(id, name), "", cover, isArtist = true)

private suspend fun played(context: Context): Pair<List<Addable>, List<Addable>> = withContext(Dispatchers.IO) {
    if (NetworkNotice.isOffline(context)) throw java.io.IOException("offline")
    if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@withContext emptyList<Addable>() to emptyList()
    val lately = Spotify.userTopContent("SHORT_TERM", artistLimit = 30, trackLimit = 50).getOrNull()
    val always = Spotify.userTopContent("LONG_TERM", artistLimit = 30, trackLimit = 0).getOrNull()
    val artists = (lately?.artists.orEmpty() + always?.artists.orEmpty()).filter { it.id.isNotBlank() }.distinctBy { it.id }
        .map { ofArtist(it.id, it.name, it.images.firstOrNull()?.url.orEmpty()) }
    val recent = PlaylistEdit.recentCandidates(context).getOrNull().orEmpty().map { Addable(RadioSource.song(it.id, it.title), it.artists, it.cover, isArtist = false) }
    val top = lately?.tracks.orEmpty().filter { it.id.isNotBlank() }.map { track ->
        Addable(RadioSource.song(track.id, track.name), track.artists.joinToString(", ") { it.name }, track.album?.images?.firstOrNull()?.url.orEmpty(), isArtist = false)
    }
    artists to (top + recent).distinctBy { it.source.uri }
}

private suspend fun searched(context: Context, query: String): Pair<List<Addable>, List<Addable>> {
    if (NetworkNotice.isOffline(context)) throw java.io.IOException("offline")
    val answer = RadioBuilder.repositoryOf(context.applicationContext).searchEverything(query).flowOn(Dispatchers.IO).first { it !is Response.Loading }
    val found = (answer as? Response.Success)?.data ?: throw java.io.IOException("no answer")
    val artists = found.artists.filter { CATALOG_ID.matches(it.id) }.map { artist: ArtistsModel -> ofArtist(artist.id, artist.name, artist.coverUri) }
    val songs = found.songs.filter { CATALOG_ID.matches(it.spotifyTrackId) && !it.url.startsWith("episode:") }
        .map { song: SongsModel -> Addable(RadioSource.song(song.spotifyTrackId, song.title), song.singer, song.coverUri, isArtist = false) }
    return artists to songs
}

/**
 * "Add to this radio": chips for artists and songs, a list below them where a tap adds one, and a search
 * field that floats over the end of the list. The names of what the radio is made of stand below the
 * title. A second tap takes one out again that was added.
 */
@Composable
internal fun AddToRadioPage(list: String?, lists: AddableLists = remember { AddableLists() }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val player = remember { SongPlayer.currentState() }
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(Kind.ARTISTS) }
    var attempt by remember { mutableIntStateOf(0) }
    var found by remember { mutableStateOf<Result<Pair<List<Addable>, List<Addable>>>?>(null) }
    // What the radio is made of while nothing was added to it yet.
    var origin by remember { mutableStateOf(emptyList<RadioSource>()) }
    val sources by remember {
        derivedStateOf {
            val own = player?.sources.orEmpty()
            if (own.isNotEmpty() && (list == null || player?.startedFrom?.id == list)) own else origin
        }
    }
    var changing by remember { mutableStateOf<String?>(null) }
    val without = remember { mutableStateListOf<String>() }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(100, easing = LinearEasing)) }
    LaunchedEffect(attempt) {
        origin = RadioBuilder.named(context, if (list != null) listOf(RadioSource.list(list)) else RadioBuilder.playing(player))
    }
    LaunchedEffect(query, attempt) {
        if (query.isNotBlank()) delay(300)
        if (found?.isFailure == true) found = null
        found = lists.find(context, query)
    }

    fun change(one: Addable) {
        if (changing != null) return
        val uri = one.source.uri
        val there = sources.any { it.uri == uri }
        if (if (there) sources.size < 2 else sources.size >= RadioBuilder.MOST) return
        changing = uri
        without -= uri
        scope.launch {
            val done = if (there) RadioBuilder.remove(context, uri) else RadioBuilder.add(context, list, one.source)
            if (!done && !there) without += uri
            changing = null
        }
    }

    Dialog(
        onDismissRequest = AddToRadio::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        DialogBarSignsOver(AppBackground)
        CoversWindowsBelow()
        QuietDialogWindow()
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.fillMaxSize().background(AppBackground).graphicsLayer { alpha = appear.value }) {
            PageInOwnWindow {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().insideWindow()) {
                        EditPageTopBar(title = Lang.t("Add to this radio"), onBack = AddToRadio::close)
                        Box(Modifier.weight(1f).fillMaxWidth().imePadding()) {
                            Column(Modifier.fillMaxSize().glassBackdrop(backdrop)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    Kind.entries.forEach { one -> NameChip(Lang.t(one.label), selected = one == kind) { kind = one } }
                                    Text(
                                        sources.map { it.shownName }.filter { it.isNotBlank() }.joinToString(" · ") { Lang.name(it) },
                                        color = ZiroTextSecondary,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                                    )
                                }
                                key(kind, query.isBlank()) {
                                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = navBottom + 72.dp)) {
                                        val answer = found
                                        val rows = answer?.getOrNull()?.let { if (kind == Kind.ARTISTS) it.first else it.second }
                                        when {
                                            answer == null -> items(6, key = { "placeholder$it" }) { PlaceholderRow() }
                                            rows == null -> item(key = "failed") { Message(Lang.t("Check your connection and try again."), Lang.t("Try again")) { attempt++ } }
                                            rows.isEmpty() && query.isNotBlank() -> item(key = "none") { Message(Lang.format("No results found for “{}”", query.trim()), null, null) }
                                            else -> items(rows, key = { it.source.uri }) { one ->
                                                val there = sources.any { it.uri == one.source.uri }
                                                AddableRow(
                                                    one = one,
                                                    added = there,
                                                    changing = changing == one.source.uri,
                                                    detail = if (one.source.uri in without) Lang.t("Not available") else one.detail,
                                                    faded = !there && sources.size >= RadioBuilder.MOST,
                                                ) { change(one) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    AddSearchField(
                        focusRequester = remember { FocusRequester() },
                        query = query,
                        onChange = { query = it },
                        onSearch = { keyboard?.hide() },
                        glass = rememberGlassArea(backdrop),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .imePadding()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AddableRow(one: Addable, added: Boolean, changing: Boolean, detail: String, faded: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (faded) 0.4f else 1f }
            .clickable(enabled = !faded, role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 4.dp),
    ) {
        ResilientArtworkImage(url = one.cover, compact = true, modifier = Modifier.size(48.dp).clip(if (one.isArtist) CircleShape else RoundedCornerShape(2.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(Lang.name(one.source.name), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(Lang.name(detail), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (changing) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            }
        } else {
            AddMark(added, Lang.t(if (added) "Added" else "Add"), plus = 27.dp, check = 22.dp, Modifier.size(52.dp))
        }
    }
}

/** What the radio that plays is made of, as one line of names; each can be taken out. It is absent while there is only one. */
@Composable
internal fun RadioSourcesLine(sources: List<RadioSource>) {
    if (sources.size < 2) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
    ) {
        for (source in sources) {
            val remove = Lang.format("Remove {}", source.shownName)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(QueueTileColor)
                    .clickable(role = Role.Button, onClickLabel = remove) { scope.launch { RadioBuilder.remove(context, source.uri) } }
                    .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Text(
                    Lang.name(source.shownName),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                Icon(Icons.Filled.Close, contentDescription = null, tint = QueueMuted, modifier = Modifier.padding(start = 6.dp).size(16.dp))
            }
        }
        if (sources.size < RadioBuilder.MOST) AddToRadioButton()
    }
}

/** The plus that opens the page for the radio that plays. */
@Composable
internal fun AddToRadioButton() {
    val label = Lang.t("Add to this radio")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) { AddToRadio.open() }
            .semantics { contentDescription = label },
    ) { Icon(MenuGlyphs.PlusCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)) }
}
