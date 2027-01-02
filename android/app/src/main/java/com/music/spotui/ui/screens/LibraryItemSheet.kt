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

package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SnapshotEdits
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.drive.DriveLists
import com.music.spotui.library.FollowedArtists
import com.music.spotui.play.RadioBuilder
import com.music.spotui.play.RadioSeed
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.playlisttools.PlaylistTools
import com.music.spotui.playlisttools.ToolList
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.SavedEpisodes
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.followOption
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.extensions.OrpheonMenuEntries
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.showSettingsRoute
import com.music.spotui.ui.podcast.PodcastGlyphs
import com.music.spotui.ui.podcast.shareShow
import com.music.spotui.ui.radio.AddToRadio
import com.music.spotui.ui.smart.SmartItemSheet
import com.music.spotui.ui.smart.rememberSmartPlaylists
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What a Library row is, for choosing the actions its menu offers, and what the service calls it in addresses. */
private enum class RowKind(val type: String?) { SHORTCUT(null), PLAYLIST("playlist"), ALBUM("album"), ARTIST("artist"), SHOW("show") }

private fun kindOf(item: LibraryUiItem): RowKind = when (item) {
    // Folders have a menu of their own (FolderFlow).
    is LibraryUiItem.Folder, is LibraryUiItem.Missing, is LibraryUiItem.NewEpisodes, is LibraryUiItem.AddPodcasts -> RowKind.SHORTCUT
    is LibraryUiItem.Artist -> RowKind.ARTIST
    is LibraryUiItem.Show -> RowKind.SHOW
    is LibraryUiItem.Entry -> when {
        canTogglePin(item) || item.value.spotifyId == DJ_ENTRY_ID || SavedEpisodes.isList(item.value.spotifyId) -> RowKind.SHORTCUT
        item.value.isPlaylist -> RowKind.PLAYLIST
        else -> RowKind.ALBUM
    }
}

/** Id of the DJ row that the DJ adds to the Library. */
private const val DJ_ENTRY_ID = "spotishit-dj"

/** The owner name in a playlist subtitle such as "Playlist • Name". */
private fun ownerOf(item: LibraryUiItem.Entry): String =
    item.value.subtitle.substringAfter('•', "").trim()

/** The id of the album, playlist, artist or podcast of a row, or nothing when it has none. */
private fun idOf(item: LibraryUiItem): String = when (item) {
    is LibraryUiItem.Entry -> item.value.spotifyId
    is LibraryUiItem.Artist -> item.value.id
    is LibraryUiItem.Show -> item.value.id
    else -> ""
}

/** Which page of the playlist editor a Library action opens. */
private enum class EditPage { ADD, REORDER, DETAILS, COVER }

/**
 * Long-press menu of a Library row, in the layout of the official app's: the row's artwork, name
 * and owner, then the actions that apply to it, in the sheet that rises when pulled
 * ([OptionsMenuSheet]). A playlist offers what its own options menu offers (share, download, add
 * songs, edit, name and details, cover art, delete or remove, pin, add to another playlist,
 * invite collaborators, make public or private, and a Spotify Code for a public playlist), in the
 * official app's order, with the Library's own Reorder after Pin; albums and artists offer what
 * applies to them.
 *
 * Changes are sent to the account through [scope], which outlives the sheet, and shown in the list
 * at once through [viewModel]. [onMessage] receives a short confirmation for the notice pill.
 * [onAddToPlaylist] opens the Add to playlist sheet for a playlist's songs once they are read.
 */
@Composable
fun LibraryItemSheet(
    item: LibraryUiItem,
    accountName: String,
    viewModel: LibraryViewModel,
    navController: NavController,
    scope: CoroutineScope,
    onMessage: (String) -> Unit,
    onReorder: (() -> Unit)?,
    onAddToPlaylist: (songs: List<SongsModel>, fromId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (item is LibraryUiItem.Entry && SmartPlaylists.isSmart(item.value.spotifyId)) {
        val list = rememberSmartPlaylists().firstOrNull { it.id == item.value.spotifyId }
        if (list != null) SmartItemSheet(item, list, onReorder, onDismiss)
        return
    }
    val context = LocalContext.current
    val kind = kindOf(item)
    val playlistId = idOf(item).takeIf { kind == RowKind.PLAYLIST }
    val facts = remember(item.stableKey) { PlaylistFacts(playlistId, item, accountName) }
    LaunchedEffect(playlistId) { facts.readDetails(context) }
    LaunchedEffect(playlistId, "role") { facts.readRole(context) }
    LaunchedEffect(playlistId, "visibility") { facts.readVisibility(context) }

    var asksToRemove by remember { mutableStateOf(false) }
    if (asksToRemove) {
        DeleteQuestion(
            item.title,
            onDelete = {
                asksToRemove = false
                onDismiss()
                remove(context, item, kind, viewModel, onMessage, deleting = true)
            },
            onClose = { asksToRemove = false },
        )
        return
    }

    val player: PlayerViewModel = hiltViewModel()
    val menu = RowMenu(
        context, item, kind, facts, viewModel, navController, scope, onMessage, onReorder, onAddToPlaylist,
        onRemove = { asksToRemove = true },
        onRadio = { seed -> player.goToRadio(seed) { navController.navigate(it) } },
    )
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = item.libraryCover().orEmpty(),
                title = item.title,
                subtitle = secondLine(item, kind, facts),
                round = kind == RowKind.ARTIST,
                artwork = { LibraryArtwork(item, Modifier.fillMaxSize(), 3.dp, glyphSize = 22.dp) },
            )
        },
    ) {
        MenuOptionRows(menu.options(), onDismiss)
        val id = idOf(item)
        if (kind.type != null && id.isNotBlank()) {
            OrpheonMenuEntries(
                kind = kind.type,
                uri = "spotify:${kind.type}:$id",
                title = item.title,
                subtitle = item.subtitle,
                onDone = onDismiss,
            )
        }
    }
}

/** Asks before the playlist [title] is deleted. */
@Composable
private fun DeleteQuestion(title: String, onDelete: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = ZiroSurfaceRaised,
        title = {
            Text(
                Lang.format("Are you sure you want to delete {}?", title),
                color = ZiroTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        confirmButton = {
            TextButton(onClick = onDelete) { Text("Delete", color = ZiroRed, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text("Cancel", color = ZiroTextPrimary) }
        },
    )
}

/** What stands under the title: the owner and kind of a playlist, or what the row itself says. */
private fun secondLine(item: LibraryUiItem, kind: RowKind, facts: PlaylistFacts): String = when (kind) {
    RowKind.PLAYLIST -> buildString {
        if (facts.ownerName.isNotBlank()) append(Lang.format("by {}", facts.ownerName))
        val type = when {
            facts.collaborative -> Lang.t("Collaborative playlist")
            facts.visibility == PlaylistVisibility.PRIVATE -> Lang.t("Private playlist")
            facts.visibility == PlaylistVisibility.PUBLIC -> Lang.t("Public playlist")
            else -> ""
        }
        if (type.isNotBlank()) {
            if (isNotEmpty()) append(" • ")
            append(type)
        }
    }.ifBlank { Lang.t("Playlist") }
    RowKind.ALBUM -> (item as LibraryUiItem.Entry).value.subtitle
    // As in the menu of an artist's page, the name stands alone.
    RowKind.ARTIST -> ""
    RowKind.SHOW -> (item as LibraryUiItem.Show).value.publisher
    RowKind.SHORTCUT -> item.subtitle
}

/**
 * What is known of a playlist of the Library while its menu is open. Ownership is first guessed from the
 * row's second line, which names the owner, then confirmed from the playlist itself.
 */
@Stable
private class PlaylistFacts(private val id: String?, item: LibraryUiItem, accountName: String) {
    private val owner = (item as? LibraryUiItem.Entry)?.let(::ownerOf).orEmpty()

    private var owned by mutableStateOf(item is LibraryUiItem.Entry && accountName.isNotBlank() && owner.equals(accountName, ignoreCase = true))
    var description by mutableStateOf<String?>(null)
        private set
    var ownerName by mutableStateOf(owner)
        private set
    var collaborative by mutableStateOf(false)
        private set
    var role by mutableStateOf(id?.let { PlaylistEdit.knownRole(it) })
        private set
    private var answeredVisibility by mutableStateOf(id?.let { PlaylistEdit.knownVisibility(it) })

    /** Public or private, read with the listener's account; null until it is known. */
    val visibility: PlaylistVisibility? get() = id?.let { PlaylistEdit.shownVisibility(it) } ?: answeredVisibility
    val canEdit: Boolean get() = id != null && (owned || role?.canEdit == true)
    val canAdd: Boolean get() = id != null && (canEdit || role?.canAdd == true)

    suspend fun readDetails(context: Context) {
        val id = id ?: return
        runCatching {
            if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@runCatching
            coroutineScope {
                val playlist = async { Spotify.playlist(id).getOrNull() }
                val me = async { Spotify.userId().getOrNull() }
                val details = playlist.await() ?: return@coroutineScope
                description = details.description.orEmpty()
                collaborative = details.collaborative == true
                details.owner?.displayName?.takeIf { it.isNotBlank() }?.let { ownerName = it }
                val myId = me.await()
                if (!myId.isNullOrBlank() && !details.owner?.id.isNullOrBlank()) owned = details.owner?.id == myId
            }
        }
    }

    /**
     * Reads what the listener may do with the playlist. The playlist page's editing tools decide from the
     * same lookup, so a playlist that offers Edit there offers it here too, even when the row does not
     * name the account.
     */
    suspend fun readRole(context: Context) {
        val found = PlaylistEdit.role(context, id ?: return)
        role = found
        if (found.canEdit) owned = true
    }

    suspend fun readVisibility(context: Context) {
        PlaylistEdit.visibility(context, id ?: return)?.let { answeredVisibility = it }
    }
}

/** The actions that apply to the row [item]. [onRemove] asks first, in place of the menu. */
private class RowMenu(
    private val context: Context,
    private val item: LibraryUiItem,
    private val kind: RowKind,
    private val facts: PlaylistFacts,
    private val viewModel: LibraryViewModel,
    private val navController: NavController,
    private val scope: CoroutineScope,
    private val onMessage: (String) -> Unit,
    private val onReorder: (() -> Unit)?,
    private val onAddToPlaylist: (songs: List<SongsModel>, fromId: String) -> Unit,
    private val onRemove: () -> Unit,
    private val onRadio: (RadioSeed) -> Unit,
) {
    private val entry = item as? LibraryUiItem.Entry
    private val playlistId = entry?.value?.spotifyId?.takeIf { kind == RowKind.PLAYLIST }
    private val cover = item.libraryCover().orEmpty()

    /** Songs added to a playlist of somebody else stay on this phone. */
    private val keepsHere: Boolean
        get() = playlistId != null && !facts.canAdd && PlaylistEdit.knownRole(playlistId) != null &&
            !item.title.contains("discover weekly", ignoreCase = true)

    fun options(): List<MenuOption> = if (kind == RowKind.ARTIST) artistOptions() else if (item is LibraryUiItem.Show) showOptions(item.value) else buildList {
        share()
        if (playlistId != null) {
            download(playlistId)
            edits()
        }
        pin()
        if (onReorder != null) add(MenuOption(MenuGlyphs.Sort, Lang.t("Reorder"), close = false, onClick = onReorder))
        if (playlistId != null) playlist(playlistId)
        radio()
        artist()
        leave()
        code()
    }

    /** The rows of an artist: those of the official app in its order, and then ours. */
    private fun artistOptions(): List<MenuOption> = buildList {
        val artist = (item as LibraryUiItem.Artist).value
        if (artist.id.isNotBlank()) add(followOption(context, artist, following = true).copy(onClick = { remove(context, item, kind, viewModel, onMessage, deleting = false) }))
        pin()
        code()
        if (onReorder != null) add(MenuOption(MenuGlyphs.Sort, Lang.t("Reorder"), close = false, onClick = onReorder))
        share()
        radio()
    }

    /** The rows of a podcast. One that is no longer followed leaves the list, and comes back when the account refuses that. */
    private fun showOptions(show: ShowInfo): List<MenuOption> = buildList {
        add(MenuOption(MenuGlyphs.Share, Lang.t("Share")) { shareShow(show) })
        add(
            MenuOption(MenuGlyphs.Checked, Lang.t("Following"), tint = ZiroRed) {
                scope.launch { if (Podcasts.setFollowed(context, show, false)) LibraryPins.forget(context, item.stableKey) else onMessage("Couldn't update your library") }
            },
        )
        pin()
        code()
        if (onReorder != null) add(MenuOption(MenuGlyphs.Sort, Lang.t("Reorder"), close = false, onClick = onReorder))
        if (!show.audiobook) add(MenuOption(PodcastGlyphs.Gear, Lang.t("Settings")) { navController.navigate(showSettingsRoute(show.id)) })
    }

    private fun MutableList<MenuOption>.share() {
        shareLink(item, kind)?.let { link ->
            val shareKind = when (kind) {
                RowKind.ARTIST -> com.music.spotui.share.ShareTarget.KIND_ARTIST
                RowKind.PLAYLIST -> com.music.spotui.share.ShareTarget.KIND_PLAYLIST
                else -> com.music.spotui.share.ShareTarget.KIND_ALBUM
            }
            add(
                MenuOption(MenuGlyphs.Share, Lang.t("Share")) {
                    com.music.spotui.share.ShareSheet.openItem(
                        kind = shareKind,
                        title = item.title,
                        subtitle = item.subtitle,
                        coverUrl = cover,
                        link = link,
                    )
                },
            )
        }
    }

    private fun MutableList<MenuOption>.download(playlistId: String) {
        val kept = KeptDownloads.isKept(context, KeptDownloads.PLAYLIST, playlistId)
        add(
            MenuOption(
                if (kept) MenuGlyphs.Downloaded else MenuGlyphs.Download,
                Lang.t(if (kept) "Downloaded" else "Download"),
                tint = if (kept) ZiroRed else null,
            ) {
                withSongs { songs ->
                    DownloadPanel.show(
                        context, songs, null, KeptDownloads.PLAYLIST, playlistId, item.title, cover,
                    )
                }
            },
        )
        if (Drive.available(context)) {
            val inDrive = DriveLists.isKept(context, KeptDownloads.PLAYLIST, playlistId)
            add(
                MenuOption(DriveMenuGlyph, Lang.t("Download playlist"), tint = if (inDrive) ZiroRed else null) {
                    withSongs { songs -> DriveDownloads.show(context, songs, KeptDownloads.PLAYLIST, playlistId, item.title, cover) }
                },
            )
        }
    }

    private fun MutableList<MenuOption>.edits() {
        if (facts.canAdd || keepsHere) add(MenuOption(MenuGlyphs.PlusCircle, Lang.t("Add to this playlist")) { edit(EditPage.ADD) })
        if (facts.canEdit) {
            add(MenuOption(MenuGlyphs.Lines, Lang.t("Edit playlist")) { edit(EditPage.REORDER) })
            add(MenuOption(MenuGlyphs.Pencil, Lang.t("Name & details")) { edit(EditPage.DETAILS) })
            add(MenuOption(MenuGlyphs.CoverArt, Lang.t("Create cover art")) { edit(EditPage.COVER) })
            add(MenuOption(MenuGlyphs.Trash, Lang.t("Delete playlist"), close = false, onClick = onRemove))
        }
    }

    private fun MutableList<MenuOption>.pin() {
        if (!LibraryPins.canPin(item)) return
        val pinned = isPinnedItem(item)
        val label = when (kind) {
            RowKind.ARTIST -> Lang.t(if (pinned) "Unpin artist" else "Pin artist")
            RowKind.ALBUM -> Lang.t(if (pinned) "Unpin album" else "Pin album")
            RowKind.SHOW -> Lang.t(if (pinned) "Unpin podcast" else "Pin podcast")
            else -> Lang.t(if (pinned) "Unpin playlist" else "Pin playlist")
        }
        add(
            MenuOption(
                MenuGlyphs.Pin,
                label,
                tint = if (pinned) ZiroRed else null,
            ) { LibraryPins.togglePin(context, item) },
        )
    }

    private fun MutableList<MenuOption>.playlist(playlistId: String) {
        if (RadioBuilder.canAddTo(context, playlistId)) add(MenuOption(MenuGlyphs.Radio, Lang.t("Add to this radio")) { AddToRadio.open(playlistId) })
        add(MenuOption(MenuGlyphs.PlusCircle, Lang.t("Add to other playlist")) { withSongs(held = true) { onAddToPlaylist(it, playlistId) } })
        if (facts.canEdit) {
            add(MenuOption(MenuGlyphs.PersonPlus, Lang.t("Invite collaborators")) {
                scope.launch { PlaylistEdit.invite(context, playlistId, item.title) }
            })
        }
        add(MenuOption(MenuGlyphs.Folder, Lang.t("Move to folder")) { FolderFlow.movePlaylist(playlistId, item.title) })
        add(PlaylistTools.mergeOption(ToolList(playlistId, item.title, cover, facts.ownerName)))
        if (PlaylistEditLogic.offersVisibilityChange(facts.role, facts.visibility)) {
            val makePublic = facts.visibility == PlaylistVisibility.PRIVATE
            add(
                MenuOption(
                    if (makePublic) MenuGlyphs.Globe else MenuGlyphs.Lock,
                    Lang.t(if (makePublic) "Make public" else "Make private"),
                ) {
                    PlaylistEdit.finish { PlaylistEdit.setPublic(context, playlistId, makePublic) }
                },
            )
        }
    }

    private fun MutableList<MenuOption>.radio() {
        val id = idOf(item)
        if (id.isBlank()) return
        when (kind) {
            RowKind.ARTIST -> add(MenuOption(MenuGlyphs.Radio, Lang.t("Go to artist radio")) { onRadio(RadioSeed.artist(id, item.title)) })
            RowKind.ALBUM -> add(MenuOption(MenuGlyphs.Radio, Lang.t("Go to album radio")) { onRadio(RadioSeed.album(id, item.title)) })
            else -> Unit
        }
    }

    private fun MutableList<MenuOption>.artist() {
        if (kind == RowKind.ALBUM && entry != null && entry.value.artists.isNotBlank()) {
            add(MenuOption(MenuGlyphs.Artist, Lang.t("Go to artist")) {
                navController.navigate(entry.value.firstArtistRoute())
            })
        }
    }

    private fun MutableList<MenuOption>.leave() {
        when (kind) {
            RowKind.PLAYLIST -> if (!facts.canEdit) {
                add(MenuOption(MenuGlyphs.Checked, Lang.t("Remove from Your Library"), tint = ZiroRed) {
                    remove(context, item, kind, viewModel, onMessage, deleting = false)
                })
            }
            RowKind.ALBUM -> add(MenuOption(MenuGlyphs.Checked, Lang.t("Remove from Your Library"), tint = ZiroRed) {
                remove(context, item, kind, viewModel, onMessage, deleting = false)
            })
            RowKind.ARTIST, RowKind.SHOW, RowKind.SHORTCUT -> Unit
        }
    }

    private fun MutableList<MenuOption>.code() {
        val id = idOf(item)
        // As in the official app, a private playlist offers no Spotify Code: others could not open it.
        val privatePlaylist = kind == RowKind.PLAYLIST && facts.visibility != PlaylistVisibility.PUBLIC
        if (kind.type != null && id.isNotBlank() && !privatePlaylist) {
            add(MenuOption(MenuGlyphs.Code, Lang.t("Show Spotify Code")) {
                SpotifyCodeState.show("spotify:${kind.type}:$id", item.title, facts.ownerName, cover)
            })
        }
    }

    /**
     * Opens a page of the playlist editor for this row. The songs the Library holds for the
     * playlist are used when there are any; otherwise its first songs are read, so Add songs can
     * mark the songs already in it and the cover art editor can offer their artwork. Add songs
     * reads the others of a longer playlist while it is open.
     */
    private fun edit(page: EditPage) {
        val id = playlistId ?: return
        val current = entry ?: return
        scope.launch {
            val held = viewModel.heldPlaylistSongs(id)
            val details = if (facts.description == null) Spotify.playlist(id).getOrNull() else null
            val trackIds: List<String>
            val artwork: List<String>
            var rest: (suspend () -> List<String>)? = null
            if (held.isNotEmpty()) {
                trackIds = PlaylistEdit.heldIds(held).filter { it.isNotBlank() }
                artwork = held.asSequence().map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(12).toList()
            } else {
                val first = Spotify.playlistTracks(id, limit = 50).getOrNull()
                val tracks = first?.items.orEmpty().mapNotNull { it.track }
                if (first == null || first.total > first.items.size) {
                    rest = { PlaylistEdit.heldIds(viewModel.playlistSongs(id).orEmpty()) }
                }
                trackIds = tracks.map { it.id }.filter { it.isNotBlank() }
                artwork = tracks.asSequence()
                    .mapNotNull { track -> track.album?.images?.maxByOrNull { it.width ?: 0 }?.url }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(12)
                    .toList()
            }
            val target = PlaylistEdit.Target(
                id = id,
                name = current.value.name,
                description = facts.description ?: details?.description.orEmpty(),
                cover = current.value.coverUri,
                trackIds = trackIds,
                artwork = artwork,
                kept = keepsHere,
                rest = rest,
            )
            when (page) {
                EditPage.ADD -> PlaylistEdit.openAdd(target)
                EditPage.REORDER -> PlaylistEdit.openReorder(target, held)
                EditPage.DETAILS -> PlaylistEdit.openEdit(target)
                EditPage.COVER -> PlaylistEdit.openCoverEditor(target)
            }
        }
    }

    /**
     * Reads the playlist's songs, then runs [action] with them; says so when there are none or when
     * they cannot be read.
     * With [held], the list the playlist page last kept is used when there is one, so a sheet
     * that needs the songs opens at once instead of after the playlist is read again.
     */
    private fun withSongs(held: Boolean = false, action: (List<SongsModel>) -> Unit) {
        val id = playlistId ?: return
        scope.launch {
            val kept = if (held) runCatching { viewModel.heldJoinedPlaylistSongs(id) }.getOrNull().orEmpty() else emptyList()
            val songs = kept.ifEmpty { runCatching { viewModel.playlistSongs(id) }.getOrNull() }
            when {
                songs == null -> onMessage(Lang.t("Couldn't load the songs"))
                songs.isEmpty() -> onMessage(Lang.t("No songs yet"))
                else -> action(songs)
            }
        }
    }
}

/**
 * Removes a row from the Library at once and sends the change to the account. When the account
 * refuses it, or cannot be reached, the row comes back.
 */
private fun remove(
    context: Context,
    item: LibraryUiItem,
    kind: RowKind,
    viewModel: LibraryViewModel,
    onMessage: (String) -> Unit,
    deleting: Boolean,
) {
    val app = context.applicationContext
    when (item) {
        is LibraryUiItem.Artist -> {
            LibraryPins.forget(app, item.stableKey)
            FollowedArtists.set(app, item.value.id, item.title, false)
        }
        is LibraryUiItem.Entry -> {
            val id = item.value.spotifyId
            if (!deleting) viewModel.removeEntryLocally(id)
            fun answered(ok: Boolean) {
                if (!ok) {
                    viewModel.restoreEntryLocally(id)
                    onMessage(Lang.t("Couldn't remove it"))
                    return
                }
                LibraryPins.forget(app, item.stableKey)
                if (deleting) viewModel.removeEntryLocally(id)
            }
            if (kind != RowKind.PLAYLIST) {
                SpotifySync.setAlbumSaved(app, item.value, saved = false, ::answered)
                return
            }
            PlaylistEdit.finish {
                // Read before the request: the in-memory library changes only for this account.
                val account = HomeCache.scope(app)
                val ok = SpotifyTokenProvider.ensureToken(app) && Spotify.removePlaylist(id).isSuccess
                if (ok) {
                    com.music.spotui.library.LibraryFolders.playlistRemoved(app, id)
                    SnapshotEdits.editLibrary(app, account) { entries -> entries.filterNot { it.isPlaylist && it.spotifyId == id } }
                    SnapshotEdits.libraryChanged()
                }
                answered(ok)
            }
        }
        else -> Unit
    }
}

private fun shareLink(item: LibraryUiItem, kind: RowKind): String? = when {
    kind == RowKind.SHORTCUT -> null
    item is LibraryUiItem.Artist -> item.value.id.takeIf { it.isNotBlank() }?.let { "https://open.spotify.com/artist/$it" }
    item is LibraryUiItem.Show -> "https://open.spotify.com/show/${item.value.id}"
    item is LibraryUiItem.Entry -> item.value.spotifyId.let { id ->
        if (kind == RowKind.PLAYLIST) "https://open.spotify.com/playlist/$id" else "https://open.spotify.com/album/$id"
    }
    else -> null
}

/** A push pin, outlined or filled, for the pin and unpin actions and pinned rows. */
@Composable
fun PinGlyph(modifier: Modifier, color: Color, filled: Boolean = true) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = (w * 0.085f).coerceAtLeast(1.2f)
        // The pin leans to the right, like the official pin mark.
        val head = Path().apply {
            moveTo(w * 0.56f, h * 0.08f)
            lineTo(w * 0.92f, h * 0.44f)
            lineTo(w * 0.80f, h * 0.52f)
            lineTo(w * 0.64f, h * 0.50f)
            lineTo(w * 0.50f, h * 0.64f)
            lineTo(w * 0.52f, h * 0.82f)
            lineTo(w * 0.44f, h * 0.88f)
            lineTo(w * 0.12f, h * 0.56f)
            lineTo(w * 0.18f, h * 0.48f)
            lineTo(w * 0.36f, h * 0.50f)
            lineTo(w * 0.50f, h * 0.36f)
            lineTo(w * 0.48f, h * 0.20f)
            close()
        }
        if (filled) drawPath(head, color) else drawPath(head, color, style = Stroke(stroke, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.30f, h * 0.70f), Offset(w * 0.08f, h * 0.92f), stroke * 1.1f, StrokeCap.Round)
    }
}

/** The page of the first artist of a saved album. */
internal fun LibraryEntry.firstArtistRoute(): String =
    if (firstArtist.isNotBlank()) artistRoute(firstArtist, firstArtistId) else artistRoute(artists.substringBefore(',').trim(), "")
