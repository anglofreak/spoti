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

package com.music.spotui.queue

import android.content.Context
import android.util.Log
import com.music.spotui.AppContext
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.QueueDetails
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.TrackRepeat
import com.music.spotui.di.holdsEverySong
import com.music.spotui.dj.DjHook
import com.music.spotui.play.KeptReasons
import com.music.spotui.play.LocalShuffle
import com.music.spotui.play.PrivateSession
import com.music.spotui.play.RadioSource
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.room.RoomGate
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.threads.Workers
import com.music.spotui.tvsync.TvCast
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.IntArraySerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/**
 * Keeps at most [MAX_SAVED] recently replaced queues on disk so the listener can return to an
 * earlier queue at the exact song and second from Queue > Edit > Saved queues.
 *
 * Nothing is held in memory between opens: [list] reads only the small index file when the sheet
 * opens, and [restore] streams one queue file off disk and applies it in one atomic queue change
 * while saving the outgoing queue in turn. Live radio stations and DJ sessions cannot be brought
 * back faithfully and are never stored.
 */
object SavedQueues {
    private const val TAG = "SavedQueues"
    private const val DIR = "saved-queues"
    private const val INDEX_FILE = "index.json"

    /** Maximum number of earlier queues kept on disk at once. */
    const val MAX_SAVED = 5

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val indexSerializer = ListSerializer(Entry.serializer())
    private val queueSerializer = ListSerializer(SongsModel.serializer())
    private val orderSerializer = IntArraySerializer()
    private val ioLock = Any()
    private val writer = Workers.single("spotishit-saved-queues", Thread.MIN_PRIORITY)

    /** Metadata for one saved queue; its songs live in [queueFile] until restored. */
    @Serializable
    data class Entry(
        val id: String,
        val title: String,
        val songTitle: String,
        val songArtist: String,
        val coverUri: String,
        val songCount: Int,
        val songIndex: Int,
        val positionMs: Long,
        val savedAt: Long,
        val queueFile: String,
        val shuffle: Boolean = false,
        val shuffleWire: String = "off",
        val trackRepeat: TrackRepeat = TrackRepeat.OFF,
        val spotifyContextKind: String? = null,
        val spotifyContextId: String? = null,
        val addedByHand: Int = 0,
        val radio: String? = null,
        val edited: Boolean = false,
        val recommended: Set<Int> = emptySet(),
        val phoneList: PhoneList? = null,
        val reasons: KeptReasons? = null,
        val sources: List<RadioSource> = emptyList(),
        val song: SongsModel,
    )

    /** A queue with all that belongs to it, as [capture] found it and [put] brings it back. */
    @Serializable
    data class Snapshot(
        val title: String,
        val song: SongsModel,
        val queue: List<SongsModel>,
        val songIndex: Int,
        val positionMs: Long,
        val shuffle: Boolean,
        val shuffleWire: String,
        val trackRepeat: TrackRepeat,
        val context: SpotifyPlaybackContext?,
        val details: QueueDetails,
        val savedAt: Long = System.currentTimeMillis(),
    )

    /**
     * Whether a queue whose current song is [song] can be restored cleanly later. Live radio
     * streams and DJ sessions depend on live state that cannot be brought back at the same second.
     */
    fun canSave(song: SongsModel?, djOwnsList: Boolean = DjHook.ownsList()): Boolean {
        if (song == null || song.title.isBlank() || song.url.isBlank()) return false
        if (djOwnsList) return false
        if (RadioDirectory.isRadio(song.url) || song.url.startsWith("dj:")) return false
        return true
    }

    /** Fast check for whether any saved queue exists on disk without reading the queues into RAM. */
    fun hasAny(context: Context): Boolean {
        val file = indexFile(context)
        return file.isFile && file.length() > 4L
    }

    /**
     * The queue of [state] when [incoming] is about to replace it and it is worth returning to,
     * else null. Called before anything of the state changes; [keep] writes it afterwards. Nothing
     * is kept during a private session.
     */
    fun replacedBy(state: CurrentSongState, incoming: List<SongsModel>, context: SpotifyPlaybackContext?): Snapshot? {
        if (state.queue.value.isEmpty() || state.title.value.isBlank()) return null
        // The songs of a room that a guest hears are the host's.
        if (PrivateSession.active() || RoomGate.isGuest) return null
        val own = ownSongs(state)
        if (!worthKeeping(state, own) || isSameList(state, own, incoming, context)) return null
        return capture(state)
    }

    /** Writes [snapshot] off the main thread, when there is one. */
    fun keep(snapshot: Snapshot?) {
        val app = AppContext.get() ?: return
        if (snapshot != null) saveAsync(app, snapshot)
    }

    /** The songs of the list that plays, without those that the listener, Autoplay or smart shuffle added. */
    private fun ownSongs(state: CurrentSongState): List<SongsModel> {
        val before = if (state.shuffle.value) LocalShuffle.orderBefore() else null
        val recommended = state.recommendedIds()
        val songs = before ?: PlaybackQueue.list(state)
        return if (recommended.isEmpty()) songs else songs.filterNot { it.id in recommended }
    }

    /**
     * A single song, such as a tap in the search results with the suggestions that follow it, is
     * only worth keeping once the listener went on to the songs after it or added some by hand.
     */
    private fun worthKeeping(state: CurrentSongState, own: List<SongsModel>): Boolean =
        own.size > 1 || state.songIndex.value > 0 || PlaybackQueue.active(state) ||
            state.queue.value.firstOrNull()?.let(::isSpoken) == true

    /**
     * Whether [incoming] is the list that plays already, also when it was sorted or has loaded more
     * rows, or is the same book or show from another chapter or episode on.
     */
    private fun isSameList(
        state: CurrentSongState,
        own: List<SongsModel>,
        incoming: List<SongsModel>,
        context: SpotifyPlaybackContext?,
    ): Boolean {
        val playing = state.startedFrom
        if (playing != null && context != null) return playing == context
        val first = incoming.first()
        if (isSpoken(first)) {
            val now = state.queue.value.getOrNull(state.songIndex.value)
            return now != null && isSpoken(now) && now.album.isNotBlank() && now.album == first.album
        }
        return own.isNotEmpty() && (own.size > 1 || incoming.size == 1) && holdsEverySong(incoming, own)
    }

    private fun isSpoken(song: SongsModel): Boolean =
        EpisodeNow.episodeId(song.url) != null || FreeAudiobooks.isChapter(song.url)

    /** Captures the active queue of [state] into a [Snapshot], or null if ineligible or empty. */
    fun capture(state: CurrentSongState, positionMs: Long = SongPlayer.getCurrentPosition().coerceAtLeast(0L)): Snapshot? =
        snapshot(state, positionMs)?.takeIf { canSave(it.song) }

    /** The active queue of [state], also one that [canSave] leaves out, or null when nothing is selected. */
    internal fun snapshot(state: CurrentSongState, positionMs: Long = SongPlayer.getCurrentPosition().coerceAtLeast(0L)): Snapshot? {
        val queue = state.queue.value
        if (queue.isEmpty()) return null
        val index = state.songIndex.value.takeIf { it in queue.indices && queue[it].id == state.songId.value }
            ?: queue.indexOfFirst { it.id == state.songId.value }.takeIf { it >= 0 }
            ?: return null
        val song = queue[index]
        val shuffleNow = state.shuffle.value
        val ordered = state.spotifyPlaybackContext.value
        val context = if (shuffleNow) state.startedFrom else ordered ?: state.startedFrom
        val title = queueTitle(state, song)
        val details = QueueDetails(
            before = if (shuffleNow) LocalShuffle.orderBefore() else null,
            addedByHand = PlaybackQueue.snapshot(state).pending.size,
            radio = state.radio,
            edited = !shuffleNow && ordered == null && context != null,
            recommended = state.recommendedIds(),
            phoneList = state.phoneList,
            reasons = state.keptReasons(),
            sources = state.sources,
        )
        return Snapshot(
            title = title,
            song = song,
            queue = ArrayList(queue),
            songIndex = index,
            positionMs = positionMs.coerceAtLeast(0L),
            shuffle = shuffleNow,
            shuffleWire = LocalShuffle.wire(),
            trackRepeat = state.keptRepeat,
            context = context,
            details = details,
        )
    }

    private fun queueTitle(state: CurrentSongState, song: SongsModel): String {
        val fromLink = runCatching { PlayerContextLink.title(state.album.value, song.id) }.getOrDefault("")
        if (fromLink.isNotBlank()) return fromLink
        state.phoneList?.name?.takeIf { it.isNotBlank() }?.let { return it }
        if (isSpoken(song) && song.album.isNotBlank()) return song.album
        return state.album.value.ifBlank { song.album.ifBlank { song.title } }
    }

    /** Writes [snapshot] off the main thread, in place of the entry [replaces] when that is not null. */
    private fun saveAsync(context: Context, snapshot: Snapshot, replaces: String? = null) {
        val app = context.applicationContext ?: context
        writer.execute {
            runCatching { saveBlocking(app, snapshot, replaces) }
                .onFailure { Log.w(TAG, "Saving queue failed: ${it.message}") }
        }
    }

    /**
     * Writes [snapshot] to disk. An earlier entry of the same list goes, as does the entry
     * [replaces], and at most [MAX_SAVED] stay.
     */
    @OptIn(ExperimentalSerializationApi::class)
    internal fun saveBlocking(context: Context, snapshot: Snapshot, replaces: String? = null): Entry? {
        if (!canSave(snapshot.song, djOwnsList = false) || snapshot.queue.isEmpty()) return null
        val app = context.applicationContext ?: context
        synchronized(ioLock) {
            val dir = storageDir(app)
            if (!dir.exists() && !dir.mkdirs()) return null
            val id = UUID.randomUUID().toString()
            val fileName = "sq-$id.json"
            val target = File(dir, fileName)
            val written = runCatching {
                AtomicFiles.write(target) { out ->
                    json.encodeToStream(queueSerializer, snapshot.queue, out)
                }
                true
            }.onFailure { Log.w(TAG, "Writing saved queue $fileName failed: ${it.message}") }
                .getOrDefault(false)
            if (!written) return null
            if (snapshot.shuffle && snapshot.details.before != null) {
                writeOrder(dir, fileName, snapshot.queue, snapshot.details.before)
            }
            val entry = Entry(
                id = id,
                title = snapshot.title.ifBlank { snapshot.song.title },
                songTitle = snapshot.song.title,
                songArtist = snapshot.song.singer,
                coverUri = snapshot.song.coverUri,
                songCount = snapshot.queue.size,
                songIndex = snapshot.songIndex.coerceIn(0, snapshot.queue.lastIndex),
                positionMs = snapshot.positionMs.coerceAtLeast(0L),
                savedAt = snapshot.savedAt,
                queueFile = fileName,
                shuffle = snapshot.shuffle,
                shuffleWire = snapshot.shuffleWire,
                trackRepeat = snapshot.trackRepeat,
                spotifyContextKind = snapshot.context?.kind,
                spotifyContextId = snapshot.context?.id,
                addedByHand = snapshot.details.addedByHand,
                radio = snapshot.details.radio,
                edited = snapshot.details.edited,
                recommended = snapshot.details.recommended,
                phoneList = snapshot.details.phoneList,
                reasons = snapshot.details.reasons,
                sources = snapshot.details.sources,
                song = snapshot.song,
            )
            val existing = readIndexLocked(app)
            val deduped = existing.filterNot { it.id == replaces || sameEntry(it, entry) }
            val kept = (listOf(entry) + deduped).take(MAX_SAVED)
            val keptFiles = kept.mapTo(HashSet()) { it.queueFile }
            writeIndexLocked(app, kept)
            pruneFilesLocked(dir, keptFiles)
            return entry
        }
    }

    /** Reads the saved queue metadata list from disk without retaining it in memory. */
    fun list(context: Context): List<Entry> {
        val app = context.applicationContext ?: context
        synchronized(ioLock) {
            val dir = storageDir(app)
            return readIndexLocked(app).filter { File(dir, it.queueFile).isFile }
        }
    }

    /** Removes one saved queue by [id] from disk. */
    fun delete(context: Context, id: String) {
        val app = context.applicationContext ?: context
        synchronized(ioLock) {
            val dir = storageDir(app)
            val kept = readIndexLocked(app).filterNot { it.id == id }
            writeIndexLocked(app, kept)
            pruneFilesLocked(dir, kept.mapTo(HashSet()) { it.queueFile })
        }
    }

    /** A saved queue loaded off disk and ready to apply on the main thread. */
    data class Loaded(
        val entry: Entry,
        val queue: List<SongsModel>,
        val before: List<SongsModel>?,
    )

    /** Reads the full queue for [id] off disk; call off the main thread. */
    @OptIn(ExperimentalSerializationApi::class)
    fun load(context: Context, id: String): Loaded? {
        val app = context.applicationContext ?: context
        synchronized(ioLock) {
            val entry = readIndexLocked(app).firstOrNull { it.id == id } ?: return null
            val dir = storageDir(app)
            val file = File(dir, entry.queueFile)
            if (!file.isFile) {
                delete(app, id)
                return null
            }
            val queue = runCatching {
                BufferedInputStream(FileInputStream(file)).use { input ->
                    json.decodeFromStream(queueSerializer, input)
                }
            }.onFailure { Log.w(TAG, "Reading saved queue ${entry.queueFile} failed: ${it.message}") }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: run {
                    delete(app, id)
                    return null
                }
            val before = if (entry.shuffle) readOrder(dir, entry.queueFile, queue) else null
            return Loaded(entry, queue, before)
        }
    }

    /**
     * Applies [loaded] to [state] as one change of the queue, returning to its exact song and
     * second, and saves the queue that was playing in turn. Main thread.
     */
    fun applyLoaded(
        context: Context,
        state: CurrentSongState,
        loaded: Loaded,
        startPlayback: Boolean = true,
    ): Boolean {
        val app = context.applicationContext ?: context
        val entry = loaded.entry
        val queue = loaded.queue.ifEmpty { return false }
        val index = entry.songIndex.takeIf { it in queue.indices && queue[it].id == entry.song.id }
            ?: queue.indexOfFirst { it.id == entry.song.id }.takeIf { it >= 0 }
            ?: 0
        val song = queue[index]

        // The queue that plays takes the place of the one that is restored. In a private session the
        // saved queues stay as they are.
        if (!PrivateSession.active()) {
            val outgoing = capture(state).takeIf { worthKeeping(state, ownSongs(state)) }
            if (outgoing != null) saveAsync(app, outgoing, replaces = entry.id) else writer.execute { delete(app, entry.id) }
        }

        // A paired TV that is the output plays the queue in the same modes.
        TvCast.forwardShuffleMode(if (entry.shuffle) entry.shuffleWire else "off")
        TvCast.forwardRepeatMode(entry.trackRepeat)
        val details = QueueDetails(
            before = loaded.before,
            addedByHand = entry.addedByHand,
            radio = entry.radio,
            edited = entry.edited,
            recommended = entry.recommended,
            phoneList = entry.phoneList,
            reasons = entry.reasons,
            sources = entry.sources,
        )
        val context = SpotifyPlaybackContext.from(entry.spotifyContextKind, entry.spotifyContextId)
        put(
            state,
            Snapshot(entry.title, song, queue, index, entry.positionMs, entry.shuffle, entry.shuffleWire, entry.trackRepeat, context, details),
            startPlayback,
        )
        SongPlayer.handOverStart(song.url, entry.positionMs)
        if (startPlayback) {
            SongPlayer.playChosen(song.url, app)
        }
        return true
    }

    /**
     * Makes [saved] the queue of [state] in one change. A song of another list that is [heard] at the
     * moment stays the current one, and the queue goes on after it with the song it was left at.
     * Starts nothing itself; [plays] is only what is shown. Main thread.
     */
    internal fun put(state: CurrentSongState, saved: Snapshot, plays: Boolean, heard: SongsModel? = null) {
        // Songs that still load for the queue before must not be added to this one.
        state.noteUserChoice()
        PlaybackQueue.discardSession(state)
        LocalShuffle.adoptRemote(if (saved.shuffle) saved.shuffleWire else "off")
        val own = saved.details
        val details = if (heard == null) own else own.copy(
            before = own.before?.let { before -> before.with(heard, before.indexOfFirst { it.id == saved.song.id }) },
            addedByHand = if (own.addedByHand > 0) own.addedByHand + 1 else 0,
            edited = true,
        )
        // The song that is heard is not the one that was repeated.
        val repeatsSong = saved.trackRepeat == TrackRepeat.ON || saved.trackRepeat == TrackRepeat.ONCE
        state.restoreQueue(
            songs = if (heard == null) saved.queue else saved.queue.with(heard, saved.songIndex),
            context = saved.context,
            shuffle = saved.shuffle,
            repeat = if (heard != null && repeatsSong) TrackRepeat.OFF else saved.trackRepeat,
            fromSavedSession = true,
            details = details,
        )
        val song = heard ?: saved.song
        state.updateSongState(song.coverUri, song.title, song.singer, plays, song.id, saved.songIndex, saved.title)
        if (heard != null && repeatsSong) state.repeatFromNextSong(saved.trackRepeat)
        if (details.addedByHand > 0) PlaybackQueue.restored(state, details.addedByHand)
    }

    private fun List<SongsModel>.with(song: SongsModel, at: Int): List<SongsModel> =
        toMutableList().apply { add(at.coerceIn(0, size), song) }

    /** Formats a millisecond position as M:SS or H:MM:SS for the saved queues list. */
    fun formatPosition(positionMs: Long): String {
        val totalSec = (positionMs.coerceAtLeast(0L) / 1_000L)
        val hours = totalSec / 3_600L
        val minutes = (totalSec % 3_600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
    }

    /** Waits for pending background writes to finish. For unit tests. */
    internal fun drainForTest() {
        writer.submit {}.get()
    }

    /** Clears all saved queues on disk. For unit tests. */
    internal fun clearForTest(context: Context) {
        drainForTest()
        synchronized(ioLock) {
            storageDir(context.applicationContext ?: context).deleteRecursively()
        }
    }

    private fun sameEntry(a: Entry, b: Entry): Boolean {
        if (a.spotifyContextKind != null && a.spotifyContextKind == b.spotifyContextKind &&
            a.spotifyContextId != null && a.spotifyContextId == b.spotifyContextId
        ) {
            return true
        }
        if (a.phoneList != null && a.phoneList == b.phoneList) return true
        if (isSpoken(a.song) && isSpoken(b.song) && a.title == b.title) return true
        return a.title == b.title && a.songCount == b.songCount && a.song.id == b.song.id
    }

    private fun storageDir(context: Context): File = File(context.filesDir, DIR)

    private fun indexFile(context: Context): File = File(storageDir(context), INDEX_FILE)

    @OptIn(ExperimentalSerializationApi::class)
    private fun readIndexLocked(context: Context): List<Entry> {
        val file = indexFile(context)
        if (!file.isFile) return emptyList()
        return runCatching {
            BufferedInputStream(FileInputStream(file)).use { json.decodeFromStream(indexSerializer, it) }
        }.getOrDefault(emptyList())
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun writeIndexLocked(context: Context, entries: List<Entry>) {
        val file = indexFile(context)
        if (entries.isEmpty()) {
            file.delete()
            return
        }
        runCatching {
            AtomicFiles.write(file) { out ->
                json.encodeToStream(indexSerializer, entries, out)
            }
        }.onFailure { Log.w(TAG, "Writing saved queues index failed: ${it.message}") }
    }

    private fun pruneFilesLocked(dir: File, keptQueueFiles: Set<String>) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            val name = file.name
            if (name == INDEX_FILE) continue
            val base = name.removeSuffix(".order")
            if (base !in keptQueueFiles) file.delete()
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun writeOrder(dir: File, queueFile: String, queue: List<SongsModel>, before: List<SongsModel>) {
        val byId = HashMap<Int, ArrayDeque<Int>>(queue.size * 2)
        queue.forEachIndexed { index, song -> byId.getOrPut(song.id) { ArrayDeque() }.addLast(index) }
        val order = IntArray(before.size)
        var n = 0
        for (song in before) {
            val at = byId[song.id]?.removeFirstOrNull() ?: continue
            order[n++] = at
        }
        if (n == 0) return
        val packed = if (n == order.size) order else order.copyOf(n)
        runCatching {
            AtomicFiles.write(File(dir, "$queueFile.order")) { out ->
                json.encodeToStream(orderSerializer, packed, out)
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun readOrder(dir: File, queueFile: String, queue: List<SongsModel>): List<SongsModel>? {
        val file = File(dir, "$queueFile.order")
        if (!file.isFile) return null
        val indices = runCatching {
            BufferedInputStream(FileInputStream(file)).use { json.decodeFromStream(orderSerializer, it) }
        }.getOrNull() ?: return null
        if (indices.isEmpty()) return null
        val out = ArrayList<SongsModel>(indices.size)
        for (i in indices) {
            if (i !in queue.indices) return null
            out.add(queue[i])
        }
        return out
    }
}
