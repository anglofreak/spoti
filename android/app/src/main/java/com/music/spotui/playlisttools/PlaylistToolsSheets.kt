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
package com.music.spotui.playlisttools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.additions.Replacements
import com.music.spotui.additions.SongEngine
import com.music.spotui.additions.SongEngines
import com.music.spotui.additions.additionKey
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.library.FindText
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.create.NamePlaylistScreen
import com.music.spotui.ui.screens.ChoiceRow
import com.music.spotui.ui.screens.FindAndSort
import com.music.spotui.ui.screens.PickerRow
import com.music.spotui.ui.screens.PlaylistSheetHandle
import com.music.spotui.ui.screens.PlaylistSheetShape
import com.music.spotui.ui.screens.SortChooser
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Draws the sheet of [PlaylistTools] that is open. Placed once at the root of the app. */
@Composable
fun PlaylistToolsHost() {
    PlaylistTools.merging?.let { MergeSheet(it) { PlaylistTools.merging = null } }
    PlaylistTools.cleaning?.let { DuplicatesSheet(it) { PlaylistTools.cleaning = null } }
    PlaylistTools.exporting?.let { ExportSheet(it) { PlaylistTools.exporting = null } }
}

/** The songs that are merged, and the name offered for them. */
private class Merged(val name: String, val songs: QueueTools.SaveableQueue)

/** Chooses the playlists whose songs become a new playlist with [first]; they follow each other in the order they were chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MergeSheet(first: ToolList, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var order by remember { mutableStateOf(PlaylistPicker.Order.RECENTS) }
    var sorting by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var playlists by remember { mutableStateOf<List<PlaylistPicker.Choice>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf(first.id) }
    var reading by remember { mutableStateOf(false) }
    var merged by remember { mutableStateOf<Merged?>(null) }
    LaunchedEffect(order) {
        withContext(Dispatchers.IO) { PlaylistPicker.held(context, order) }?.let { playlists = it }
        PlaylistPicker.read(context, order).onSuccess { playlists = it }.onFailure { failed = playlists == null }
    }

    fun merge() {
        if (reading) return
        reading = true
        scope.launch {
            val ids = chosen.toList()
            val songs = PlaylistTools.songsOfAll(context, ids)
            reading = false
            val saveable = songs?.let { QueueTools.saveableForPlaylist(it, episodes = true) }
            when {
                saveable == null -> AppNotice.error(Lang.t("Couldn't load the songs"))
                saveable.isEmpty -> AppNotice.warning(Lang.t("No songs yet"))
                saveable.size > PlaylistTools.MAX_SONGS -> AppNotice.error(Lang.t("Too many songs for one playlist"))
                else -> {
                    val names = playlists.orEmpty().associate { it.id to it.name } + (first.id to first.name)
                    merged = Merged(mergedName(ids.mapNotNull(names::get)), saveable)
                }
            }
        }
    }

    merged?.let { result ->
        NamePlaylistScreen(
            initial = result.name,
            onCreated = { id, name ->
                onDismiss()
                QueueTools.fillNewPlaylist(context, result.songs, id, name, own = true)
            },
            onDismiss = { merged = null },
            own = true,
        )
    }
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface, shape = PlaylistSheetShape, dragHandle = { PlaylistSheetHandle() }) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(SHEET_HEIGHT).navigationBarsPadding()) {
            Column(Modifier.fillMaxSize()) {
                SheetTitle(Lang.t("Merge playlists"))
                FindAndSort(query, enabled = true, { query = it }, onSort = { sorting = true })
                val own = playlists?.firstOrNull { it.id == first.id } ?: PlaylistPicker.Choice(first.id, first.name, first.cover, 0)
                val find = FindText(query.trim())
                val rows = (listOf(own) + playlists.orEmpty().filter { it.id != first.id }).filter { query.isBlank() || find.isIn(it.name) }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 88.dp)) {
                    items(rows, key = { it.id }) { choice ->
                        ChoiceRow(choice, choice.id in chosen, Modifier.animateItem()) {
                            if (!reading && !chosen.remove(choice.id)) chosen.add(choice.id)
                        }
                    }
                    if (playlists == null) item(key = "state") { if (failed) SheetText(Lang.t("Couldn't load your playlists.")) else SheetProgress() }
                }
            }
            SheetButton(Lang.t("Next"), visible = chosen.size > 1, busy = reading, onClick = ::merge)
            if (sorting) SortChooser(order, onPick = { order = it; sorting = false }, onDismiss = { sorting = false })
        }
    }
}

/** The name offered for a playlist made of those called [names]. */
internal fun mergedName(names: List<String>): String =
    names.map { it.trim() }.filter { it.isNotEmpty() }.take(2).joinToString(" + ").take(100)

/** Lists the songs that the playlist [list] holds more than once. The checked ones are removed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DuplicatesSheet(list: ToolList, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var songs by remember { mutableStateOf<ToolSongs?>(null) }
    var copies by remember { mutableStateOf<List<SongCopy>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val kept = remember { mutableStateMapOf<Int, Boolean>() }
    LaunchedEffect(list.id) {
        PlaylistEdit.sendHiddenCopies(list.id)
        val read = PlaylistTools.songs(context, list.id)
        songs = read
        failed = read == null
        copies = read?.let { withContext(Dispatchers.Default) { PlaylistCopies.find(it.all) } }
    }
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface, shape = PlaylistSheetShape, dragHandle = { PlaylistSheetHandle() }) {
        Box(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Column(Modifier.fillMaxWidth()) {
                SheetTitle(Lang.t("Remove duplicates"))
                val found = copies
                when {
                    failed -> SheetText(Lang.t("Couldn't load the songs"))
                    found == null -> SheetProgress()
                    found.isEmpty() -> SheetText(Lang.t("No duplicates"))
                    else -> LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 88.dp)) {
                        items(found, key = { it.row }) { copy ->
                            SongRow(copy.song, listOf(copy.song.singer, copy.song.album), checked = kept[copy.row] != true) {
                                if (kept.remove(copy.row) == null) kept[copy.row] = true
                            }
                        }
                    }
                }
            }
            SheetButton(Lang.t("Remove"), visible = copies.orEmpty().any { kept[it.row] != true }) {
                val read = songs ?: return@SheetButton
                onDismiss()
                PlaylistTools.removeCopies(context, list.id, read, copies.orEmpty().filter { kept[it.row] != true })
            }
        }
    }
}

/** Asks for the format of the file, and then through Android for its place. */
@Composable
private fun ExportSheet(list: ToolList, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var format by rememberSaveable { mutableStateOf<ExportFormat?>(null) }
    // The sheet is closed while Android asks, and this stays to receive the answer.
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = result.data?.data
        val chosen = format
        if (target != null && chosen != null) {
            val app = context.applicationContext
            PlaylistEdit.inBackground { PlaylistTools.export(app, list, chosen, target) }
        }
        onDismiss()
    }
    if (format != null) return
    OptionsMenuSheet(onDismiss = onDismiss, header = { MenuSheetHeader(list.cover, list.name, Lang.name(list.owner)) }) {
        for (entry in ExportFormat.entries.filter { it.fits(list.id) }) {
            MenuOptionRow(MenuGlyphs.Export, Lang.name(entry.label)) {
                format = entry
                val ask = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    .setType(entry.type)
                    .putExtra(android.content.Intent.EXTRA_TITLE, PlaylistTools.fileName(list.name, entry))
                runCatching { save.launch(ask) }.onFailure {
                    AppNotice.error(Lang.t("No file picker available"))
                    onDismiss()
                }
            }
        }
    }
}

/** Another copy of a song, and the name of the engine that has it. */
private class Found(val song: AddCandidate, val engine: String)

/**
 * The songs of a playlist that Spotify no longer plays. For each the engines are asked, once its row is on screen,
 * and the same recording is offered under its name; the check puts it in the song's place ([replace]). A tap on the
 * row searches by hand ([onFind]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VanishedSongsSheet(
    songs: List<SongsModel>,
    replace: (gone: SongsModel, song: AddCandidate) -> Unit,
    onFind: (SongsModel) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    // A song that was replaced stays in the list while it is open, with its check.
    val gone = remember { songs.filter(PlaylistTools::hasVanished).distinctBy { it.additionKey } }
    val found = remember { mutableStateMapOf<String, Found?>() }
    val replaced = remember { mutableStateMapOf<String, Boolean>() }
    var engines by remember { mutableStateOf<List<SongEngine>?>(null) }
    val gate = remember { Semaphore(2) }
    LaunchedEffect(Unit) { engines = withContext(Dispatchers.IO) { SongEngines.available(context.applicationContext) } }
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface, shape = PlaylistSheetShape, dragHandle = { PlaylistSheetHandle() }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            SheetTitle(Lang.t("Unavailable songs"))
            LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(gone, key = { it.additionKey }) { song ->
                    val key = song.additionKey
                    val asked = engines
                    LaunchedEffect(key, asked) {
                        if (asked != null && key !in found) found[key] = gate.withPermit { bestOf(song, asked) }
                    }
                    val match = found[key]
                    Column {
                        SongRow(song, listOf(song.singer, song.album)) { onFind(song) }
                        if (match != null) {
                            SongRow(
                                match.song.title, listOf(match.song.artists, match.engine), match.song.cover,
                                Modifier.padding(start = 28.dp), checked = replaced[key] == true,
                            ) {
                                if (replaced[key] != true) {
                                    replaced[key] = true
                                    replace(song, match.song)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The same recording as [gone] among what [engines] have, or null when none has it. */
private suspend fun bestOf(gone: SongsModel, engines: List<SongEngine>): Found? = coroutineScope {
    val text = Replacements.searchText(gone)
    val answers = engines.map { async { it to it.search(text, ASK_MS).getOrNull().orEmpty() } }.awaitAll()
    val best = Replacements.best(gone, answers.map { it.second }) ?: return@coroutineScope null
    Found(best, answers.first { (_, songs) -> songs.any { it.id == best.id } }.first.name)
}

@Composable
private fun SongRow(song: SongsModel, facts: List<String>, checked: Boolean? = null, onClick: () -> Unit) =
    SongRow(song.title, facts, song.coverUri, Modifier, checked, onClick)

@Composable
private fun SongRow(title: String, facts: List<String>, cover: String, modifier: Modifier, checked: Boolean?, onClick: () -> Unit) = PickerRow(
    title = title,
    subtitle = Lang.name(facts.filter { it.isNotBlank() }.joinToString(" • ")),
    onClick = onClick,
    modifier = modifier,
    checked = checked,
    tile = { ResilientArtworkImage(cover, Modifier.size(48.dp).clip(RoundedCornerShape(3.dp)), compact = true) },
)

@Composable
private fun SheetTitle(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp),
        color = ZiroTextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
    )
    HorizontalDivider(color = ZiroSurfaceRaised)
}

@Composable
private fun SheetText(text: String) {
    Text(text, color = ZiroTextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 20.dp))
}

@Composable
private fun SheetProgress() {
    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
    }
}

/** The button over the end of a sheet's list, as the Save sheet has it. */
@Composable
private fun BoxScope.SheetButton(text: String, visible: Boolean, busy: Boolean = false, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(140)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(110)) + slideOutVertically(tween(150)) { it / 2 },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
    ) {
        Box(
            Modifier
                .height(48.dp)
                .widthIn(min = 96.dp)
                .clip(RoundedCornerShape(50))
                .background(ZiroRed)
                .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                CircularProgressIndicator(color = onAccent(), strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            } else {
                Text(text, color = onAccent(), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** How much of the window the sheet that chooses playlists takes. */
private const val SHEET_HEIGHT = 0.9f

/** How long the engines may take, so that a slow one holds up no other. */
private const val ASK_MS = 6_000L
