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

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.additions.Additions
import com.music.spotui.additions.AdditionRows
import com.music.spotui.additions.additionKey
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.smart.SmartResults
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.create.PlaylistCsv
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.smart.SmartFiles
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import com.music.spotui.update.NetworkNotice
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException

/** A playlist that one of the [PlaylistTools] was opened for. */
data class ToolList(val id: String, val name: String, val cover: String, val owner: String = "")

/** A file format a playlist can be saved in. */
internal enum class ExportFormat(val label: String, val extension: String, val type: String) {
    CSV("CSV", "csv", "text/csv"),
    M3U("M3U", "m3u8", "audio/x-mpegurl"),

    /** The rules of a smart playlist, as Navidrome reads them. Android would add an ending of its own for a type of text. */
    NSP("NSP", "nsp", "application/octet-stream"),
    ;

    /** Whether the playlist [id] can be saved so. */
    fun fits(id: String): Boolean = this != NSP || SmartPlaylists.isSmart(id)
}

/** The songs of a playlist in its own order: the rows [read] from the service and all rows with those added on this phone. */
internal class ToolSongs(val read: List<SongsModel>, val all: List<SongsModel>, val addedKeys: Set<String>)

/**
 * What can be done with whole playlists: merging several into a new one, taking out songs that are in it twice, and
 * saving one as a file. Each is a row of a playlist's menu that opens a sheet ([PlaylistToolsHost]).
 */
object PlaylistTools {
    private const val TAG = "SpotishitPlaylistTools"

    /** The most songs a playlist can hold. */
    internal const val MAX_SONGS = 10_000

    internal var merging by mutableStateOf<ToolList?>(null)
    internal var cleaning by mutableStateOf<ToolList?>(null)
    internal var exporting by mutableStateOf<ToolList?>(null)

    fun mergeOption(list: ToolList) = MenuOption(MenuGlyphs.Merge, Lang.t("Merge playlists")) { merging = list }

    fun duplicatesOption(list: ToolList) = MenuOption(MenuGlyphs.Copies, Lang.t("Remove duplicates")) { cleaning = list }

    fun exportOption(list: ToolList) = MenuOption(MenuGlyphs.Export, Lang.t("Export")) { exporting = list }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Songs {
        fun repository(): AppRepository
    }

    /**
     * Every song of the playlist [id], read as its page reads it. Null when it could not be read as a whole; without a
     * connection the list kept on this phone is taken.
     */
    internal suspend fun songs(context: Context, id: String): ToolSongs? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (SmartPlaylists.isSmart(id)) {
            val found = SmartPlaylists.find(app, id)?.let { SmartResults.find(app, it) }
            return@withContext found?.let { ToolSongs(it, it, emptySet()) }
        }
        var last: Response<List<SongsModel>>? = null
        try {
            EntryPointAccessors.fromApplication(app, Songs::class.java).repository().providePlaylistSongs(id).collect { last = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "reading $id failed: ${error.javaClass.simpleName}")
            return@withContext null
        }
        val rows = (last as? Response.Success)?.data ?: return@withContext null
        val scope = HomeCache.scope(app)
        val stored = HomeCache.persistent(app)
        // Only a list that was read to its end has a signature in the store.
        val whole = HomeCache.isComplete("playlist:$id", rows) || stored.playlistSignature(scope.key, id).orEmpty().isNotEmpty() ||
            NetworkNotice.isOffline(app) && !stored.isPlaylistIncomplete(scope.key, id)
        if (!whole) return@withContext null
        Additions.load(app)
        val additions = Additions.of(id)
        ToolSongs(rows, AdditionRows.join(rows, additions, whole = true), AdditionRows.keysOutside(rows, additions))
    }

    /** The songs of the playlists [ids], one after the other in this order, or null when one of them could not be read. */
    internal suspend fun songsOfAll(context: Context, ids: List<String>): List<SongsModel>? = coroutineScope {
        ids.chunked(READ_AT_ONCE).flatMap { some ->
            some.map { id -> async { songs(context, id) } }.awaitAll().map { it?.all ?: return@coroutineScope null }
        }.flatten()
    }

    /** Removes the copies [chosen] of songs in the playlist [id] and offers to undo it. */
    internal fun removeCopies(context: Context, id: String, songs: ToolSongs, chosen: List<SongCopy>) {
        if (chosen.isEmpty()) return
        val app = context.applicationContext
        val (here, listed) = chosen.partition { it.song.additionKey in songs.addedKeys }
        val rules = PlaylistCopies.rules(songs.read, listed, songs.addedKeys)
        val additions = Additions.of(id)
        if (here.isNotEmpty()) PlaylistEdit.inBackground {
            withContext(Dispatchers.IO) { Additions.remove(app, id, here.mapTo(HashSet()) { it.song.additionKey }) }
        }
        val removal = if (rules.isEmpty()) null else PlaylistEdit.removeCopies(app, id, rules, songs.read)
        val text = if (chosen.size == 1) Lang.t("1 song removed") else Lang.format("{} songs removed", chosen.size)
        AppNotice.show(text, AppNoticeKind.DELETED, UNDO_SHOWN_MS, Lang.t("Undo")) {
            removal?.undo()
            if (here.isNotEmpty()) PlaylistEdit.inBackground { withContext(Dispatchers.IO) { Additions.restore(app, id, additions) } }
        }
    }

    /** Whether Spotify no longer plays [song], which had a name. A file of the listener's own in a playlist was never there. */
    internal fun hasVanished(song: SongsModel): Boolean =
        song.title.isNotBlank() && AdditionRows.isGone(song) && !SpotifyLocalFile.isAddress(song.url)

    /** The name offered for the file of the playlist [name]. */
    internal fun fileName(name: String, format: ExportFormat): String {
        val safe = name.replace(UNSAFE, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.').take(80).trim()
        return safe.ifEmpty { Lang.t("Playlist") } + "." + format.extension
    }

    /** The text of the file for [songs] of the playlist [name]. */
    internal fun content(format: ExportFormat, name: String, songs: List<SongsModel>): String {
        // A row whose song has no name says nothing to another player.
        val named = songs.filterNot(PlaybackTransitionGuard::blank)
        return when (format) {
            ExportFormat.CSV -> PlaylistCsv.export(name, named)
            ExportFormat.M3U -> M3uManager.exportPlaylist(name, named)
            ExportFormat.NSP -> error("rules hold no songs")
        }
    }

    /** Writes the playlist [list] into the file [target], which the listener chose. */
    internal suspend fun export(context: Context, list: ToolList, format: ExportFormat, target: Uri) {
        val saved = withContext(Dispatchers.IO) {
            val text = if (format == ExportFormat.NSP) {
                SmartPlaylists.find(context, list.id)?.let(SmartFiles::write)
            } else {
                songs(context, list.id)?.let { content(format, list.name, it.all) }
            }
            save(context.contentResolver, target, text)
        }
        if (!saved) AppNotice.error(Lang.t("Couldn't save the file"))
    }

    /**
     * Writes [text] into [target], or returns false. Android has made the file already, so one that could not be written
     * is deleted: an empty one would look like a saved playlist. An older file that was chosen to be written over stays
     * when nothing was written.
     */
    internal fun save(resolver: ContentResolver, target: Uri, text: String?): Boolean {
        var opened = false
        val saved = text != null && runCatching {
            val stream = resolver.openOutputStream(target, "wt") ?: throw IOException("no stream")
            opened = true
            stream.use { it.write(text.toByteArray()) }
        }.onFailure { Log.w(TAG, "saving a playlist failed: ${it.javaClass.simpleName}") }.isSuccess
        if (!saved) runCatching {
            if (opened || resolver.openFileDescriptor(target, "r")?.use { it.statSize } == 0L) DocumentsContract.deleteDocument(resolver, target)
        }
        return saved
    }

    private const val READ_AT_ONCE = 3

    /** The Undo leaves a little before the request is sent. */
    private const val UNDO_SHOWN_MS = PlaylistEdit.UNDO_MS - 1_500L
    private val UNSAFE = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+")
}
