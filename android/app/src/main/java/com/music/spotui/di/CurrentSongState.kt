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

package com.music.spotui.di

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.AppContext
import com.music.spotui.MyApplication
import com.music.spotui.additions.Additions
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.QueueDetails
import com.music.spotui.data.preferences.addListeningHistory
import com.music.spotui.data.preferences.forgetLastPlayback
import com.music.spotui.data.preferences.saveLastPlayback
import com.music.spotui.dj.DjHook
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.library.AiArtists
import com.music.spotui.library.FirstArtists
import com.music.spotui.library.LibraryRecents
import com.music.spotui.play.KeptReasons
import com.music.spotui.play.LocalShuffle
import com.music.spotui.play.OfferedQueue
import com.music.spotui.play.RadioSource
import com.music.spotui.play.Reason
import com.music.spotui.play.WhySong
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.queue.SavedQueues
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlaybackTransport
import com.music.spotui.stream.SleepTimer
import com.music.spotui.stream.Tune
import com.music.spotui.threads.Workers
import com.music.spotui.tvsync.TvMode
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The repeat mode. [OFF] plays the list once and stops after its last song. [LIST] starts the
 * list again from its first playable song after the last one. [ONCE] replays the current song
 * one more time and then switches repeat off. [ON] replays the current song until repeat is
 * changed. The names are stored with the playback session and sent to a paired TV, so they are
 * kept as they are; builds that do not know [LIST] ignore it.
 */
enum class TrackRepeat(val label: String) {
    OFF("Repeat off"),
    LIST("Repeat list"),
    ONCE("Repeat once"),
    ON("Repeat track");

    /**
     * The next mode in the order the repeat button steps through: off, the list, the song until
     * repeat is changed, the song one more time. Repeating the song without end comes right after
     * the list, as in other players, so a listener who stops there keeps hearing the song.
     */
    fun next(): TrackRepeat = when (this) {
        OFF -> LIST
        LIST -> ON
        ON -> ONCE
        ONCE -> OFF
    }

    /** True when the current song plays again after it ends ([ONCE] or [ON]). */
    val repeatsTrack: Boolean get() = this == ONCE || this == ON
}

/**
 * The app-wide now-playing state: current track metadata, the queue it was started from,
 * shuffle, repeat and like flags, and the Spotify context the queue came from.
 *
 * Every field is observable through Compose [State]. Queue changes are forwarded to
 * [SongPlayer] so its resolvers know each track's query, Spotify id, explicit flag, duration
 * and metadata. Track changes are persisted by [saveLastPlayback] and recorded in the
 * listening history, and on a TV the lyrics are fetched in the background.
 */
@Singleton
class CurrentSongState @Inject constructor() {
    init {
        shared = this
    }

    companion object {
        /**
         * The app's instance, for drawing code outside dependency injection (the bars on the
         * current track row read [preparingState] from it). Null until the instance is created.
         */
        @Volatile
        var shared: CurrentSongState? = null
            private set
    }

    /** Whether the app shows its TV pages, asked once: it does not change while the app runs. */
    private val tvInterface by lazy { TvMode.isTv(MyApplication.instance) }

    private val _title: MutableState<String> = mutableStateOf("")
    val title: State<String> get() = _title

    private val _album: MutableState<String> = mutableStateOf("")
    /** What the song was started from: the name of its list, such as a playlist, or its album. */
    val album: State<String> get() = _album

    private val _songAlbum: MutableState<String> = mutableStateOf("")
    /** The album the song belongs to, for the media session, lyrics and the listening history. */
    val songAlbum: State<String> get() = _songAlbum

    private val _singer: MutableState<String> = mutableStateOf("")
    val singer: State<String> get() = _singer

    private val _coverUri: MutableState<String> = mutableStateOf("")
    val coverUri: State<String> get() = _coverUri

    private val _playingState: MutableState<Boolean> = mutableStateOf(false)
    val playingState: State<Boolean> get() = _playingState

    private val _preparingState: MutableState<Boolean> = mutableStateOf(false)
    val preparingState: State<Boolean> get() = _preparingState

    private val _songIndex: MutableState<Int> = mutableStateOf(0)
    val songIndex: State<Int> get() = _songIndex

    private val _songId: MutableState<Int> = mutableStateOf(0)
    val songId: State<Int> get() = _songId

    // The list the user is playing (album tracks, search results, liked songs, ...).
    // Next and previous operate on this list.
    private val _queue: MutableState<List<SongsModel>> = mutableStateOf(emptyList())
    val queue: State<List<SongsModel>> get() = _queue

    private val _spotifyPlaybackContext: MutableState<SpotifyPlaybackContext?> = mutableStateOf(null)
    val spotifyPlaybackContext: State<SpotifyPlaybackContext?> get() = _spotifyPlaybackContext

    private val _startedList: MutableState<SpotifyPlaybackContext?> = mutableStateOf(null)

    /**
     * The playlist or Liked Songs the queue was started from, or null when there is none.
     * [spotifyPlaybackContext] stands for the order of the queue as well, so it is empty while the
     * queue is shuffled or was edited; the list the music was started from stays the same then.
     */
    val startedFrom: SpotifyPlaybackContext? get() = _startedList.value ?: _spotifyPlaybackContext.value

    /** The list the current song belongs to; null as well while a song plays that Autoplay added after it. */
    val playingFrom: SpotifyPlaybackContext? get() = startedFrom.takeUnless { isRecommended(_songId.value) }

    private val _recommended: MutableState<Set<Int>> = mutableStateOf(emptySet())

    /** True when Autoplay added the song [id] after the end of the list. */
    fun isRecommended(id: Int): Boolean = id in _recommended.value

    /** Ids of songs added by Autoplay, for saving and restoring a queue. */
    internal fun recommendedIds(): Set<Int> = _recommended.value

    /** The reasons of the songs in the queue, for saving it. */
    internal fun keptReasons(): KeptReasons? = KeptReasons.of(reasons, _queue.value)

    /** Records that Autoplay adds [songs] after the end of the list. */
    fun noteRecommended(songs: List<SongsModel>) {
        _recommended.value += songs.map { it.id }
    }

    /** Why the app put songs into the queue, by the songs' ids (see [com.music.spotui.play.WhySong]). */
    @Volatile
    private var reasons: Map<Int, List<Reason>> = emptyMap()

    /** What is known of why the app put the song [id] into the queue. */
    fun reasonsOf(id: Int): List<Reason> = reasons[id].orEmpty()

    /** Keeps why the app adds each of [songs], until another list starts. */
    fun noteReasons(songs: List<SongsModel>, why: (SongsModel) -> List<Reason>) = noteReasons(songs.associate { it.id to why(it) })

    /** [noteReasons] by the ids of the songs. */
    fun noteReasons(why: Map<Int, List<Reason>>) {
        val found = why.filterValues { it.isNotEmpty() }
        if (found.isNotEmpty()) reasons = reasons + found
    }

    private val _radio: MutableState<String?> = mutableStateOf(null)

    /**
     * Set while the queue goes on with song radio at its end, whatever the Autoplay switch says:
     * the title of the song whose radio it is, or "" for a list started from the car.
     */
    val radio: String? get() = _radio.value

    private val _phoneList: MutableState<PhoneList?> = mutableStateOf(null)

    /** The list kept on the phone that the queue was started from, or null when it is no such list. */
    val phoneList: PhoneList? get() = _phoneList.value

    /** Names the list that was just started, one that is kept on the phone. */
    fun nameStartedList(list: PhoneList) {
        _phoneList.value = list
    }

    /**
     * Records that the queue is now the list [context], or no such list when it is null, and
     * whether it goes on with song [radio] (see [CurrentSongState.radio]).
     */
    fun noteStartedList(context: SpotifyPlaybackContext?, radio: String? = null) {
        _startedList.value = context?.takeIf { it.isSupported() }
        _phoneList.value = null
        _recommended.value = emptySet()
        reasons = emptyMap()
        _radio.value = radio
        _sources.value = emptyList()
        listWithHidden = null
        unoffered = emptySet()
        addedOut = emptySet()
        heard.clear()
        offersSeen = null
        refilled = 0
        DjHook.listStarted()
    }

    private val _sources: MutableState<List<RadioSource>> = mutableStateOf(emptyList())

    /** What the radio that plays is made of once the listener added something to it ([com.music.spotui.play.RadioBuilder]), else empty. */
    val sources: List<RadioSource> get() = _sources.value

    /**
     * Makes [songs] follow the song that plays and those added by hand, as the radio of [sources]. [why]
     * says why each of them is there. With [anew], what the radio began with was taken out, and the
     * queue is no longer that list. Main thread.
     */
    internal fun blend(sources: List<RadioSource>, songs: List<SongsModel>, anew: Boolean, why: (SongsModel) -> List<Reason>) {
        // That the song that plays came from the radio's own list stays true.
        val row = PlaybackQueue.row(this)
        val list = PlaybackQueue.list(this)
        list.getOrNull(row)?.let { song -> if (song.id == _songId.value) noteReasons(listOf(song)) { WhySong.of(this, it) } }
        if (anew) {
            _startedList.value = null
            _phoneList.value = null
            _radio.value = null
        }
        _sources.value = sources
        lastUserList = null
        listWithHidden = null
        unoffered = emptySet()
        offersSeen = null
        noteReasons(songs, why)
        PlaybackQueue.setList(this, list.take(row + 1) + songs, null, row, null)
        LocalShuffle.replacedOrder(PlaybackQueue.list(this))
        persistCurrentPlaybackSession()
    }

    /** Lets the list that was just started go on with song radio, as the radio of the song [title] when one is given. */
    fun continueWithRadio(title: String = "") {
        _radio.value = title
        persistCurrentPlaybackSession()
    }

    /** How many songs after the current one were added by hand; [PlaybackQueue] sets it with the queue. */
    @Volatile
    private var addedByHand = 0

    val shuffle: MutableState<Boolean> = mutableStateOf(false)
    private val _trackRepeat = mutableStateOf(TrackRepeat.OFF)
    val trackRepeat: State<TrackRepeat> get() = _trackRepeat
    /** True while the current song repeats ([TrackRepeat.ONCE] or [TrackRepeat.ON]); Repeat list does not count. */
    val repeat: State<Boolean> = derivedStateOf { _trackRepeat.value.repeatsTrack && (_replaysLeft.value > 0 || !playsEpisode()) }

    private val _replaysLeft = mutableStateOf(0)

    /** How often the current song still plays again after this time when the listener chose a number ([repeatTimes]), else 0. */
    val replaysLeft: State<Int> get() = _replaysLeft

    /** The mode to go back to after a chosen number of repeats or with the next song, or null. */
    @Volatile
    private var repeatBefore: TrackRepeat? = null

    /** The repeat mode the listener set for good, which a new list and the saved session keep. */
    val keptRepeat: TrackRepeat get() = repeatBefore ?: _trackRepeat.value

    /** True while Repeat list is on, so the end of the list starts it again. A list of podcast episodes ends. */
    val repeatList: Boolean
        get() = _trackRepeat.value == TrackRepeat.LIST && !(playsEpisode() && _queue.value.all { EpisodeNow.episodeId(it.url) != null })

    /**
     * Whether a podcast episode is current. The repeat mode belongs to music: the player of an
     * episode has no button for it, so an episode plays once whatever is set for songs.
     */
    private fun playsEpisode(): Boolean = EpisodeNow.episodeId(_queue.value.getOrNull(currentRow())?.url) != null

    val likeState: MutableState<Boolean> = mutableStateOf(false)

    // The queue in its original order, kept while shuffle is on, so that
    // [startOrdered] and [restoreQueue] can reset it.
    private var unshuffledQueue: List<SongsModel>? = null

    /** Sets whether the player is preparing a track. */
    fun updatePreparingState(preparing: Boolean) {
        // While a paired TV is the output the phone prepares nothing, so no spinner is shown.
        _preparingState.value = preparing && !com.music.spotui.tvsync.TvCast.active && !com.music.spotui.cast.SpeakerCast.active &&
            !com.music.spotui.connect.RemoteFollow.live
        com.music.spotui.room.RoomGate.notifyPlayerChanged()
    }

    /**
     * Starts playback of [songs] in their given order and returns the first song, or null when
     * [songs] is empty. The local shuffle tracker is notified with shuffle off. [list] names a list
     * that [context] cannot name. Songs hidden in the list are left out.
     */
    fun startOrdered(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null, list: PhoneList? = null): SongsModel? {
        // An empty list starts nothing: it is not counted as a choice, and the queue and the
        // shuffle tracker stay as they are.
        val shown = HiddenSongs.without(HiddenSongs.of(context, list), songs)
        val out = OfferedQueue.leftOut(AppContext.get(), context, shown, shuffled = false)
        val plays = shown.without(out).ifEmpty { shown }
        if (plays.isEmpty()) return null
        val replaced = SavedQueues.replacedBy(this, songs, context)
        countListChoice()
        noteStartedList(context)
        list?.let(::nameStartedList)
        unoffered = out
        listWithHidden = songs.takeIf { it !== plays }
        val first = startOrderedInternal(plays, context)
        LocalShuffle.noted(this, false, plays)
        SavedQueues.keep(replaced)
        return first
    }

    /**
     * Starts shuffled playback of [songs] and returns the first song of the shuffled queue, or null
     * when [songs] is empty. The local shuffle tracker is notified with shuffle on. See [startOrdered].
     */
    fun startShuffled(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null, list: PhoneList? = null): SongsModel? {
        // An empty list starts nothing (see startOrdered).
        val shown = HiddenSongs.without(HiddenSongs.of(context, list), songs)
        val out = OfferedQueue.leftOut(AppContext.get(), context, shown, shuffled = true)
        val plays = shown.without(out).ifEmpty { shown }
        if (plays.isEmpty()) return null
        val replaced = SavedQueues.replacedBy(this, songs, context)
        countListChoice()
        noteStartedList(context)
        list?.let(::nameStartedList)
        unoffered = out
        listWithHidden = songs.takeIf { it !== plays }
        val first = startShuffledInternal(plays, context)
        LocalShuffle.noted(this, true, plays)
        SavedQueues.keep(replaced)
        return first
    }

    /**
     * Records a shuffle change. The shuffle transition itself is handled by the local shuffle
     * tracker, so this method only forwards the request. [newShuffleState] is kept for callers.
     */
    @Suppress("UNUSED_PARAMETER")
    fun updateShuffleState(newShuffleState: Boolean) {
        LocalShuffle.legacy(this)
    }

    /**
     * Updates the now-playing metadata for the track [songId] at [songIndex] of the queue.
     * [playingState] is the requested state, which [PlaybackTransport] may correct.
     * Listeners in [LocalShuffle], [PlaybackQueue] and [DjHook] are notified after the update.
     */
    fun updateSongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        applySongState(coverUri, title, singer, playingState, songId, songIndex, album)
        // While songs added by hand wait, the queue first has to learn which of its rows has started.
        if (!PlaybackQueue.active(this)) leaveOutHidden()
        LocalShuffle.onSong(this, songId)
        PlaybackQueue.started(this, songId)
        heard += songId
        followOffers(starts = playingState)
        leaveOutHidden()
        DjHook.song(this, songId)
    }

    /**
     * Replaces the artist line of the playing item [songId] without treating it as a new song.
     * Live radio uses it for the title a station sends with its stream. Does nothing when another
     * item is playing.
     */
    fun updateNowOnAir(songId: Int, singer: String) {
        if (_songId.value != songId || _singer.value == singer) return
        _singer.value = singer
    }

    /**
     * Replaces the queue with [songs] and forwards each track's metadata to [SongPlayer] and
     * [LyricsApi]. [context] is kept only when it is a supported Spotify context.
     */
    fun updateQueue(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null) {
        if (setQueue(songs, context)) persistCurrentPlaybackSession()
    }

    /**
     * Replaces the queue, the selected index (when [index] is 0 or more) and, when [shuffle] is
     * not null, the shuffle flag together, and saves the session once. The shuffle tracker uses
     * it, so a reordered queue and its flag are never stored in separate records. [songs] null
     * keeps the queue. The first [addedByHand] songs after the current one were added by hand.
     */
    fun applyQueueState(
        songs: List<SongsModel>?,
        context: SpotifyPlaybackContext?,
        index: Int,
        shuffle: Boolean?,
        addedByHand: Int = 0,
    ) {
        if (songs != null) setQueue(songs, context, addedByHand)
        if (index >= 0) _songIndex.value = index
        if (shuffle != null) this.shuffle.value = shuffle
        persistCurrentPlaybackSession()
    }

    /** The queue row of the song at [url], or -1. */
    fun rowOf(url: String): Int = row { it.url == url }

    /** The queue row of the current song, or -1. */
    fun currentRow(): Int = row { it.id == _songId.value }

    /** The selected row when [matches] is true for its song, because a list can hold a song more than once; else the first such row. */
    private inline fun row(matches: (SongsModel) -> Boolean): Int {
        val songs = _queue.value
        val selected = _songIndex.value
        return if (songs.getOrNull(selected)?.let(matches) == true) selected else songs.indexOfFirst(matches)
    }

    /** Selects the queue row [index] without saving the session, after the rows around it moved. */
    fun selectIndex(index: Int) {
        _songIndex.value = index
    }

    /** Sets the queue without saving the session. Returns false when nothing changed. */
    private fun setQueue(songs: List<SongsModel>, context: SpotifyPlaybackContext?, byHand: Int = 0): Boolean {
        addedByHand = byHand
        // Spotify is told of a playlist only while the queue holds nothing but its own songs.
        val nextContext = context?.takeIf { it.isSupported() && !Additions.touches(it.id, songs) && !LikedAdditions.touches(it, songs) }
        if (_queue.value === songs && _spotifyPlaybackContext.value == nextContext) return false
        // Remember known covers and fill any blank covers already known in memory. The list is
        // copied only when the first cover is filled.
        var enriched: MutableList<SongsModel>? = null
        songs.forEachIndexed { index, song ->
            val sid = ArtworkBackfill.extractSpotifyTrackId(song)
            if (song.coverUri.isNotBlank()) {
                if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, song.coverUri)
            } else if (sid.isNotEmpty()) {
                val known = ArtworkBackfill.peekMemory(sid)
                if (known.isNotEmpty()) {
                    val copy = enriched ?: songs.toMutableList().also { enriched = it }
                    copy[index] = song.copy(coverUri = known)
                }
            }
        }
        val finalSongs: List<SongsModel> = enriched ?: songs
        _queue.value = finalSongs
        _spotifyPlaybackContext.value = nextContext
        // The queue is indexed as a whole; its explicit flags, durations, metadata and
        // alternative keys are read from the indexed songs instead of separate copies.
        SongPlayer.registerQueue(finalSongs)
        LyricsApi.registerTracks(finalSongs)
        return true
    }

    /**
     * Patches a previously blank cover URL on the active song and matching queue entries once
     * [ArtworkBackfill] resolves it from local stores or Spotify track metadata.
     */
    internal fun updateMissingCover(songId: Int, spotifyTrackId: String, coverUrl: String) {
        val clean = coverUrl.trim()
        if (clean.isEmpty()) return
        val sid = spotifyTrackId.trim()
        if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, clean)
        patchQueue { item ->
            val matches = (songId != 0 && item.id == songId) ||
                (sid.isNotEmpty() && ArtworkBackfill.extractSpotifyTrackId(item) == sid)
            if (matches && item.coverUri.isBlank()) item.copy(coverUri = clean) else item
        }
        val currentMatches = (_songId.value == songId && songId != 0) ||
            (sid.isNotEmpty() && _queue.value.firstOrNull { it.id == _songId.value }?.let {
                ArtworkBackfill.extractSpotifyTrackId(it) == sid
            } == true)
        if (currentMatches) showMissingCover(clean)
    }

    /**
     * Gives queued songs that have no cover yet the one [covers] names for their address, and the
     * current song as well. Used when covers are read after the songs have started to play.
     */
    internal fun updateMissingCovers(covers: Map<String, String>) {
        patchQueue { item ->
            covers[item.url]?.takeIf { item.coverUri.isBlank() }?.let { item.copy(coverUri = it) } ?: item
        }
        _queue.value.firstOrNull { it.id == _songId.value }?.let { covers[it.url] }?.let(::showMissingCover)
    }

    /** Shows [cover] for the current song unless it has one. */
    private fun showMissingCover(cover: String) {
        if (_coverUri.value.isNotBlank()) return
        _coverUri.value = cover
        SongPlayer.setNowPlayingMeta(_title.value, _singer.value, cover, _songAlbum.value)
        persistCurrentPlaybackSession()
    }

    /** Replaces the details of queued songs with those [patch] returns; true when any of them changed. */
    private fun patchQueue(patch: (SongsModel) -> SongsModel): Boolean {
        val before = _queue.value
        val updated = before.map(patch)
        if (updated == before) return false
        _queue.value = updated
        // Lookups for queued songs are answered from the queue index, so it takes the
        // patched copies, and a shuffled order stays the one the shuffle tracker owns.
        SongPlayer.patchQueue(updated)
        LocalShuffle.replacedList(before, updated)
        PlaybackQueue.replacedList(this, before, updated)
        unshuffledQueue = unshuffledQueue?.map(patch)
        return true
    }

    /**
     * Fills the duration of every queued copy of [query] whose length is still unknown. Used when
     * the native player reports the length of the request it is playing. A known duration is kept.
     */
    internal fun updateMissingDuration(query: String, duration: Int) {
        if (duration <= 0) return
        val changed = patchQueue {
            if (it.url == query && it.durationMs <= 0) it.copy(durationMs = duration) else it
        }
        if (changed) persistCurrentPlaybackSession()
    }

    /**
     * Restores a saved queue together with its shuffle and repeat flags. The original order is
     * cleared because the saved list is already in its stored order. [fromSavedSession] is true
     * when the list is the stored playback session. A shuffled or edited queue is not in the
     * order of [context], which then only names the list it plays from.
     */
    fun restoreQueue(
        songs: List<SongsModel>,
        context: SpotifyPlaybackContext?,
        shuffle: Boolean,
        repeat: TrackRepeat,
        fromSavedSession: Boolean = false,
        details: QueueDetails = QueueDetails(),
    ) {
        restoringAdded = details.addedByHand > 0
        noteStartedList(context, details.radio)
        _phoneList.value = details.phoneList
        _recommended.value = details.recommended
        reasons = details.reasons?.unpacked().orEmpty()
        _sources.value = details.sources
        if (setQueue(songs, context.takeUnless { shuffle || details.edited })) persistCurrentPlaybackSession()
        this.shuffle.value = shuffle
        forgetCount()
        _trackRepeat.value = repeat
        unshuffledQueue = null
        // A saved shuffled queue is stored in its shuffled order; the shuffle tracker takes it as
        // its own before the first song notification, which would otherwise shuffle it again.
        // A new list (for example local files) is not adopted, so shuffle mixes it as usual.
        if (shuffle && fromSavedSession) LocalShuffle.adoptRestored(_queue.value, details.before)
    }

    /**
     * Forgets the song, its queue and the list it was started from, also in storage, as before the
     * first song. The repeat mode and the shuffle switch stay. Main thread.
     */
    fun forget(context: Context) {
        val app = context.applicationContext
        // Whatever was chosen and still loads its list is no longer waited for.
        countListChoice()
        synchronized(saveLock) {
            PlaybackQueue.discardSession(this)
            LocalShuffle.forget()
            noteStartedList(null)
            lastUserList = null
            unshuffledQueue = null
            restoringAdded = false
            // Without a title nothing is saved any more.
            _title.value = ""
            _album.value = ""
            _songAlbum.value = ""
            _singer.value = ""
            _coverUri.value = ""
            _playingState.value = false
            _preparingState.value = false
            likeState.value = false
            _songIndex.value = 0
            _songId.value = 0
            setQueue(emptyList(), null)
            pendingSave.set(null)
            saveGate.forgetRequest()
        }
        sessionWriter.execute {
            rejectedPosition = null
            saveGate.forgetWritten()
            if (!forgetLastPlayback(app)) android.util.Log.w("PlaybackSession", "The stored session could not be removed")
        }
        com.music.spotui.desk.DeskLink.playbackChanged()
        com.music.spotui.room.RoomGate.notifyPlayerChanged()
    }

    /**
     * Replaces the queue on a request from the user interface (a list, an album, search results).
     * [list] names a list that [context] cannot name. Songs hidden in the list leave the queue with
     * the start of its first song ([leaveOutHidden]), so callers count rows in the list they sent.
     */
    @JvmOverloads
    fun replaceQueueByUser(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null, list: PhoneList? = null) {
        // An empty list replaces nothing and is not counted (see startOrdered).
        if (songs.isEmpty()) return
        val replaced = SavedQueues.replacedBy(this, songs, context)
        countListChoice()
        noteStartedList(context)
        list?.let(::nameStartedList)
        unoffered = OfferedQueue.leftOut(AppContext.get(), context, songs, LocalShuffle.enabled(), hidden = hiddenInList)
        val plays = withoutHidden(songs)
        lastUserList = plays
        listWithHidden = songs.takeIf { it !== plays }
        lastUserListChoice = userChoices.get()
        // While shuffle is on, the list that is being shuffled keeps its shuffled order when a
        // screen sends it again (play or pause on a playing list, a row of it, more rows loaded).
        if (LocalShuffle.keep(this, plays, context)) return
        SavedQueues.keep(replaced)
        updateQueue(songs, context)
    }

    /**
     * Makes [songs] the queue when the play button of that list pauses or resumes one of its songs.
     * A queue that was started from the same list stays as it is, with the rows the listener
     * moved, removed or added.
     */
    fun continueList(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null, list: PhoneList? = null) {
        val started = lastUserList?.let { listWithHidden ?: it }
        val same = if (started == null) {
            // After a restart only the Spotify list is known.
            context != null && playingFrom == context
        } else {
            lastUserListChoice == userChoices.get() && started.size == songs.size &&
                started.indices.all { started[it].id == songs[it].id }
        }
        if (same) return
        replaceQueueByUser(songs, context, list)
        leaveOutHidden()
    }

    /** The songs of a list that was just named without those that stay out of its queue ([leftOut]). */
    private fun withoutHidden(songs: List<SongsModel>): List<SongsModel> = songs.without(leftOut)

    /** The ids of the songs that stay out of the queue of its list: those hidden in it, and those that are not chosen ([OfferedQueue]). */
    val leftOut: Set<String>
        get() {
            val hidden = hiddenInList
            return if (unoffered.isEmpty()) hidden else hidden + unoffered
        }

    private val hiddenInList: Set<String> get() = HiddenSongs.hiddenIn(HiddenSongs.listOf(this))

    /** The songs of the list that are not chosen for the listener, see [OfferedQueue]. */
    @Volatile
    private var unoffered: Set<String> = emptySet()

    /** The queue ids of songs to come that the app added beside the list and that are not chosen any more, until they left the queue. */
    private var addedOut: Set<Int> = emptySet()

    /** The queue ids of the songs that played since the list was started. */
    private val heard = HashSet<Int>()

    private fun heardOf(songs: List<SongsModel>): Set<String> = songs.mapNotNullTo(HashSet()) { song -> song.spotifyTrackId.takeIf { song.id in heard } }

    /** What [unoffered] was compared with last. */
    private var offersSeen: List<Any>? = null

    /** How many songs of a radio others came for. */
    private var refilled = 0

    /**
     * Compares the list with the artists whose songs are not chosen for the listener, after a song
     * started or something changed. Songs that are chosen again come back; those that were heard stay
     * where they are, so Previous goes back to them. Something is asked for only while music plays or
     * [starts]. Main thread.
     */
    private fun followOffers(starts: Boolean = false) {
        val app = AppContext.get() ?: return
        val on = AiArtists.isOn(app)
        val asks = starts || _playingState.value
        // The queue of another device that is shown here is that device's own.
        if (!on && unoffered.isEmpty() || restoringAdded || RemoteFollow.live) return
        if (on && asks) AiArtists.askIfOld(app)
        addedOut = if (on) OfferedQueue.leftOutOfAdded(app, this) else emptySet()
        if (sources.isNotEmpty()) {
            if (on && asks) OfferedQueue.learn(app, this)
            return
        }
        val now = _queue.value.getOrNull(currentRow())?.spotifyTrackId.orEmpty()
        val seen = listOf(userChoices.get(), shuffle.value, AiArtists.revision, FirstArtists.revision, now in unoffered)
        if (seen != offersSeen) {
            offersSeen = seen
            val whole = listWithHidden ?: lastUserList.takeIf { lastUserListChoice == userChoices.get() } ?: LocalShuffle.orderBefore() ?: PlaybackQueue.list(this)
            val before = unoffered
            unoffered = OfferedQueue.leftOut(app, startedFrom, whole, shuffle.value, heardOf(whole) + listOfNotNull(now, SleepTimer.songAhead(this)?.spotifyTrackId), before, hiddenInList, asks = false)
            if (before.any { it !in unoffered }) {
                val out = leftOut
                for (track in before) if (track !in out && track != now) PlaybackQueue.bringBack(this, whole, track)
                val plays = whole.without(out)
                listWithHidden = whole.takeIf { it !== plays }
                if (lastUserListChoice == userChoices.get()) lastUserList = plays
            }
        }
        if (!on || !asks) return
        OfferedQueue.learn(app, this)
        if (unoffered.size > refilled && OfferedQueue.isRadio(startedFrom)) {
            val missing = unoffered.size - refilled
            refilled = unoffered.size
            // Without an answer, as while the connection is gone, the next song that starts asks again.
            OfferedQueue.refill(app, this, missing) { refilled = maxOf(0, refilled - missing) }
        }
    }

    /** Looks at the queue again after the choice of songs changed, as with shuffle or the switch. Any thread. */
    fun offersChanged() {
        val app = AppContext.get() ?: return
        if (unoffered.isEmpty() && !AiArtists.isOn(app)) return
        mainHandler.post {
            if (_queue.value.isEmpty()) return@post
            followOffers()
            leaveOutHidden()
        }
    }

    /**
     * Takes the songs out of the queue that are hidden in the list it was started from. The song
     * that plays stays, and so do songs added by hand and those Autoplay added after the list.
     * Everything that looks ahead in the queue (transitions, preloading, other devices) then works
     * without them. Main thread.
     */
    fun leaveOutHidden() {
        if (com.music.spotui.room.RoomGate.suppressesQueueFilters()) return
        if (HiddenSongs.none && unoffered.isEmpty() && addedOut.isEmpty()) return
        // The queue of another device that is shown here is that device's own.
        if (restoringAdded || RemoteFollow.live) return
        val hidden = leftOut
        val added = addedOut
        addedOut = emptySet()
        if (hidden.isEmpty() && added.isEmpty()) return
        val sent = lastUserList.takeIf { lastUserListChoice == userChoices.get() }
        val whole = sent ?: PlaybackQueue.list(this)
        if (hidden.isNotEmpty() && whole.any { it.spotifyTrackId in hidden }) {
            // A list that no page sent, as after a restart, is known by the order it had before shuffling.
            if (listWithHidden == null) listWithHidden = sent ?: LocalShuffle.orderBefore() ?: whole
            if (sent != null) lastUserList = sent.filterNot { it.spotifyTrackId in hidden }
        }
        PlaybackQueue.leaveOut(this) { it.id in added || it.spotifyTrackId in hidden && !isRecommended(it.id) }
    }

    /** True from a restored queue until its songs added by hand are told from the list ([addedRestored]). */
    private var restoringAdded = false

    /** The songs added by hand of a restored queue are known, so the list can be looked at. */
    fun addedRestored() {
        if (!restoringAdded) return
        restoringAdded = false
        leaveOutHidden()
    }

    /** [leaveOutHidden] from any thread, after the hidden songs were read. */
    internal fun checkHidden() {
        if (HiddenSongs.hiddenIn(HiddenSongs.listOf(this)).isNotEmpty()) mainHandler.post(::leaveOutHidden)
    }

    /**
     * Follows the listener, who hid the song [trackId] in [list] or shows it there again. When the
     * hidden song plays from that list, the next one begins; a song that is shown again comes back
     * to its place, or while shuffle is on among the songs still to come. Main thread.
     */
    internal fun hiddenChanged(list: String, trackId: String, hidden: Boolean) {
        val playing = HiddenSongs.listOf(this)
        if (playing.isEmpty() || playing != list && !(playing == HiddenSongs.ANY_ALBUM && list.startsWith(HiddenSongs.ALBUM))) return
        if (!hidden) {
            val whole = listWithHidden ?: return
            PlaybackQueue.bringBack(this, whole, trackId)
            val plays = withoutHidden(whole)
            listWithHidden = whole.takeIf { it !== plays }
            if (lastUserListChoice == userChoices.get()) lastUserList = plays
            return
        }
        val now = _queue.value.getOrNull(currentRow())
        val byHand = PlaybackQueue.playsAdded(this)
        leaveOutHidden()
        // A paused song stays until the listener goes on, so that nothing starts by itself.
        if (now?.spotifyTrackId != trackId || byHand || isRecommended(now.id) || !_playingState.value) return
        if (_queue.value.size > 1) Tune.step(true) else SongPlayer.pauseByListener()
    }

    /** The list last sent by [replaceQueueByUser], for [followLoadedList] and [continueList]. */
    @Volatile
    private var lastUserList: List<SongsModel>? = null

    /** The list the queue was started from with the songs hidden in it, while there are any; else null. */
    @Volatile
    private var listWithHidden: List<SongsModel>? = null

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** The value of [userChoices] right after [lastUserList] was sent. */
    @Volatile
    private var lastUserListChoice = -1L

    /**
     * Extends the queue when the list it was started from has loaded more rows. Long playlists
     * and Liked Songs load in pages, and a list started before its last page arrived held only
     * the rows loaded so far. [loaded] is the screen's list as it is now; it is taken when it holds
     * every song of the list last sent by [replaceQueueByUser] and more, the current song is in
     * it, and no other list was started since. With shuffle on, the new songs are mixed into the
     * songs still to come; with shuffle off, the queue becomes the longer list in its order, as
     * long as it was not edited meanwhile. Returns true when the queue was extended.
     */
    fun followLoadedList(loaded: List<SongsModel>, context: SpotifyPlaybackContext? = null): Boolean {
        val started = lastUserList ?: return false
        if (loaded !== listWithHidden && lastUserListChoice == userChoices.get()) {
            val now = _queue.value.getOrNull(currentRow())?.spotifyTrackId.orEmpty()
            unoffered = OfferedQueue.leftOut(AppContext.get(), startedFrom, loaded, shuffle.value, heardOf(loaded) + now, unoffered, hiddenInList)
        }
        val songs = withoutHidden(loaded)
        if (started === songs || songs.size <= started.size) return false
        if (lastUserListChoice != userChoices.get()) return false
        if (!holdsEverySong(songs, started)) return false
        // Songs added by hand are not part of the list; they stay after the current song.
        val queue = PlaybackQueue.list(this)
        val at = PlaybackQueue.row(this)
        val currentId = queue.getOrNull(at)?.id ?: return false
        if (songs.none { it.id == currentId }) return false
        if (LocalShuffle.enabled()) {
            if (!LocalShuffle.keep(this, songs, context)) return false
        } else {
            // The queue must still be the list as it was sent (no songs moved or removed), so only
            // rows that were never queued are added.
            if (queue.size != started.size || queue.indices.any { queue[it].id != started[it].id }) return false
            val index = if (songs.getOrNull(at)?.id == currentId) at else songs.indexOfFirst { it.id == currentId }
            PlaybackQueue.setList(this, songs, context ?: PlaybackQueue.context(this), index, null)
        }
        lastUserList = songs
        listWithHidden = loaded.takeIf { it !== songs }
        return true
    }

    /**
     * Counts the lists the listener started: every list started through [replaceQueueByUser],
     * [startOrdered] or [startShuffled], and every [noteUserChoice]. Work that extends the
     * current list later (autoplay recommendations) compares it, so a list started meanwhile is
     * not extended, while Next or a row of the same list leaves it unchanged.
     */
    private val userChoices = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Counts every choice of the listener: the lists counted by [userChoices] plus every start
     * the listener asked for within a list ([noteUserSelection]: a queue row, Next, Previous,
     * the Now Playing pager, a widget queue jump, Replay, a media button or another device). A
     * choice that has to load its list first (a media browser pick, a widget list) compares it
     * before it starts, so it does not replace any choice made while it was loading.
     */
    private val anyChoices = java.util.concurrent.atomic.AtomicLong(0L)

    private fun countListChoice() {
        userChoices.incrementAndGet()
        anyChoices.incrementAndGet()
        selection++
        endCount()
    }

    /**
     * Records a choice that starts later, after its list has loaded, and returns its number for
     * [isLatestPendingChoice]. It also counts as a started list.
     */
    fun noteUserChoice(): Long {
        userChoices.incrementAndGet()
        selection++
        return anyChoices.incrementAndGet()
    }

    /** True while no other choice of any kind was made since [noteUserChoice] returned [choice]. */
    fun isLatestPendingChoice(choice: Long): Boolean = anyChoices.get() == choice

    /** Records a start the listener asked for within the current list; called by `SongPlayer.playSong`. */
    fun noteUserSelection() {
        selection++
        anyChoices.incrementAndGet()
    }

    /** True while no list was started since [latestUserChoice] returned [choice]. */
    fun isLatestUserChoice(choice: Long): Boolean = userChoices.get() == choice

    /**
     * The number of the latest choice, without recording a new one. Work that extends the
     * current list later (autoplay recommendations) compares it with [isLatestUserChoice] before
     * it changes the queue.
     */
    fun latestUserChoice(): Long = userChoices.get()

    /** Sets track repeat and persists the session. A paired TV that is the output gets it too. */
    fun setTrackRepeat(mode: TrackRepeat) {
        if (com.music.spotui.room.RoomGate.dimsRepeatAndShuffle() && !com.music.spotui.room.RoomGate.internalPlayerCall) return
        forgetCount()
        _trackRepeat.value = mode
        persistCurrentPlaybackSession()
        com.music.spotui.tvsync.TvCast.forwardRepeatMode(mode)
    }

    /** Takes the repeat mode reported by a paired TV that is the output, without sending it back. */
    fun adoptRemoteTrackRepeat(mode: TrackRepeat) {
        forgetCount()
        if (_trackRepeat.value == mode) return
        _trackRepeat.value = mode
        persistCurrentPlaybackSession()
    }

    /** Steps to the next mode. While a chosen number of repeats is counted, it ends the count and brings the mode before back. */
    fun cycleTrackRepeat() = setTrackRepeat(repeatBefore?.takeIf { _replaysLeft.value > 0 } ?: trackRepeat.value.next())

    /**
     * Plays the current song [times] more times after this one. Meanwhile it is [TrackRepeat.ON] for
     * everything else in the app, so nothing blends or loads ahead; then the queue goes on with the
     * mode that was set before. Another song, another list and another mode end the count.
     */
    fun repeatTimes(times: Int) {
        if (com.music.spotui.room.RoomGate.dimsRepeatAndShuffle() && !com.music.spotui.room.RoomGate.internalPlayerCall) return
        if (times <= 0) return
        repeatBefore = keptRepeat
        _replaysLeft.value = times
        _trackRepeat.value = TrackRepeat.ON
        persistCurrentPlaybackSession()
    }

    /** Ends the count of [repeatTimes] and brings the mode before back. */
    fun endRepeatCount() = endCount()

    private fun endCount() {
        val before = repeatBefore ?: return
        forgetCount()
        _trackRepeat.value = before
    }

    private fun forgetCount() {
        if (repeatBefore == null) return
        repeatBefore = null
        _replaysLeft.value = 0
    }

    /** The last of the counted plays begins, so the next song may already blend into its end. */
    private fun lastCountedPlay() {
        val before = repeatBefore ?: return
        // A mode that repeats the song would keep this one from ending; it comes back with the next song.
        if (before.repeatsTrack) _trackRepeat.value = TrackRepeat.OFF else endCount()
        persistCurrentPlaybackSession()
    }

    /** The current song plays once, and [mode] counts from the next one on. */
    fun repeatFromNextSong(mode: TrackRepeat) {
        repeatBefore = mode
        _trackRepeat.value = TrackRepeat.OFF
        persistCurrentPlaybackSession()
    }

    /** Consumes the one-time replay, or one of a chosen number, only after natural completion. */
    fun consumeTrackReplay(): Boolean {
        if (_replaysLeft.value > 0) {
            _replaysLeft.value -= 1
            if (_replaysLeft.value == 0) lastCountedPlay()
            return true
        }
        if (repeatBefore != null) {
            endCount()
            persistCurrentPlaybackSession()
            return false
        }
        if (playsEpisode()) return false
        return when (trackRepeat.value) {
            TrackRepeat.OFF, TrackRepeat.LIST -> false
            TrackRepeat.ONCE -> {
                setTrackRepeat(TrackRepeat.OFF)
                true
            }
            TrackRepeat.ON -> true
        }
    }

    /**
     * Sets the play/pause state. [PlaybackTransport] decides the value that is shown, which can
     * differ from [playing] when the player reports something else.
     */
    fun updatePlayingState(playing: Boolean) {
        // While a paired TV is the output, the shown state is the TV's; the phone's own player
        // stays paused and its updates would otherwise show "paused" while the TV plays.
        // The local check below also requires the phone's own player to be playing this track,
        // which it never is while a TV plays, so the TV's state is used as it is.
        val tv = com.music.spotui.tvsync.TvCast.isPlaying() ?: com.music.spotui.cast.SpeakerCast.isPlaying()
            ?: com.music.spotui.connect.RemoteFollow.isPlaying()
        val before = _playingState.value
        _playingState.value = tv ?: PlaybackTransport.observed(this, playing)
        // A restored queue is compared when it goes on.
        if (!before && _playingState.value) offersChanged()
        com.music.spotui.desk.DeskLink.playbackChanged()
        com.music.spotui.room.RoomGate.notifyPlayerChanged()
    }

    /** Sets the like flag for the current track. */
    fun updateLikeState(newLikeState: Boolean) {
        likeState.value = newLikeState
    }

    private fun startOrderedInternal(songs: List<SongsModel>, context: SpotifyPlaybackContext?): SongsModel? {
        if (songs.isEmpty()) return null
        unshuffledQueue = null
        shuffle.value = false
        // No save here: the caller selects the first song next, and that save stores the new
        // list with its selected row and shuffle flag together.
        setQueue(songs, context)
        return _queue.value.firstOrNull()
    }

    private fun startShuffledInternal(songs: List<SongsModel>, context: SpotifyPlaybackContext?): SongsModel? {
        if (songs.isEmpty()) return null
        // No save here (see startOrderedInternal), so the new list is never stored with the
        // previous selection and shuffle flag.
        setQueue(LocalShuffle.order(songs), context)
        unshuffledQueue = songs
        shuffle.value = true
        return _queue.value.firstOrNull()
    }

    private fun applySongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        val queueTrack = _queue.value.getOrNull(songIndex)?.takeIf { it.id == songId }
            ?: _queue.value.firstOrNull { it.id == songId }
        val sid = ArtworkBackfill.extractSpotifyTrackId(queueTrack)
        val effectiveCover = when {
            coverUri.isNotBlank() -> {
                if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, coverUri)
                coverUri
            }
            queueTrack != null && queueTrack.coverUri.isNotBlank() -> queueTrack.coverUri
            sid.isNotEmpty() -> ArtworkBackfill.peekMemory(sid)
            else -> ""
        }
        _coverUri.value = effectiveCover
        _title.value = title
        _album.value = album
        val songAlbum = queueTrack?.album ?: album
        _songAlbum.value = songAlbum
        _singer.value = singer
        _playingState.value = PlaybackTransport.playing(this, playingState, songId)
        if (songId != _songId.value || songIndex != _songIndex.value) {
            selection++
            endCount()
        }
        _songIndex.value = songIndex
        _songId.value = songId
        SongPlayer.setNowPlayingMeta(title, singer, effectiveCover, songAlbum)
        if (effectiveCover.isBlank() && (sid.isNotEmpty() || title.isNotBlank())) {
            ArtworkBackfill.resolveIfMissing(MyApplication.instance, this, songId, sid, title, singer)
        }
        persistCurrentPlaybackSession()
        if (!playingState || title.isBlank()) return
        // A live radio station is not a song: it has no lyrics and stays out of the listening history.
        // An audiobook chapter neither.
        if (com.music.spotui.radio.RadioDirectory.isRadio(queueTrack?.url)) return
        if (com.music.spotui.audiobook.FreeAudiobooks.isChapter(queueTrack?.url)) return
        // The TV player reads its lyrics from this cache, so they are ready when it is opened. The
        // phone's lyrics page loads its own.
        if (tvInterface) LyricsApi.prefetch(title, singer, songAlbum)
        if (!isRecommended(songId)) LibraryRecents.played(MyApplication.instance, startedFrom, phoneList)
        addListeningHistory(
            MyApplication.instance,
            HistoryEntry(
                ts = System.currentTimeMillis(),
                songId = songId,
                title = title,
                singer = singer,
                album = songAlbum,
                image = effectiveCover,
                url = queueTrack?.url.orEmpty(),
                trackId = sid,
            ),
        )
    }

    /**
     * Saves the current track, its queue position, Spotify context and shuffle and repeat flags.
     * The index is the stored song index when it still points at the current track, and otherwise
     * the first queue position holding the current track id. Nothing is saved when the title is
     * blank or the track is not in the queue.
     */
    private fun persistCurrentPlaybackSession() {
        com.music.spotui.desk.DeskLink.playbackChanged()
        com.music.spotui.room.RoomGate.notifyPlayerChanged()
        // Saves are requested from the main thread and, for some queue changes, from worker
        // threads. Reading the state, recording the request and publishing its write happen under
        // one lock, so the last request published always describes the state as it was after the
        // last change, and the gate's newest request is the one the writer receives.
        synchronized(saveLock) {
            if (!publishSessionSave()) return
        }
        sessionWriter.execute {
            val next = pendingSave.getAndSet(null) ?: return@execute
            runCatching { next.run() }
        }
    }

    /** Publishes the session save for the current state. Returns false when none is needed. */
    private fun publishSessionSave(): Boolean {
        if (_title.value.isBlank()) return false
        val queue = _queue.value
        val index = currentRow()
        val song = queue.getOrNull(index) ?: return false
        val shuffleNow = shuffle.value
        val ordered = _spotifyPlaybackContext.value
        val context = if (shuffleNow) startedFrom else ordered ?: startedFrom
        val details = QueueDetails(
            before = if (shuffleNow) LocalShuffle.orderBefore() else null,
            addedByHand = addedByHand,
            radio = radio,
            edited = !shuffleNow && ordered == null && context != null,
            recommended = _recommended.value,
            phoneList = phoneList,
            reasons = keptReasons(),
            sources = sources,
        )
        val repeatNow = keptRepeat
        val selectionNow = selection
        val signature = listOf(System.identityHashCode(queue), queue.size, song.id, index, context?.kind, context?.id, shuffleNow, repeatNow,
            System.identityHashCode(details.before), details.addedByHand, details.radio, details.edited, details.recommended, details.phoneList, System.identityHashCode(reasons), details.sources)
        beforePublishForTest?.invoke()
        if (!saveGate.request(signature)) return false
        // The session (including the whole queue) is serialized off the main thread; a newer
        // request replaces one that has not been written yet. The writer compares the newest
        // request with what it last wrote (see SessionSaveGate). A write that throws counts as a
        // failed write, so the same state is queued again by its next request.
        pendingSave.set(Runnable {
            if (!saveGate.needsWrite(signature)) return@Runnable
            val saved = try {
                saveLastPlayback(
                    MyApplication.instance,
                    song,
                    queue,
                    index,
                    context?.kind,
                    context?.id,
                    shuffleNow,
                    repeatNow.repeatsTrack,
                    repeatNow,
                    details,
                )
            } catch (error: Exception) {
                android.util.Log.w("PlaybackSession", "Session save failed", error)
                false
            }
            saveGate.finished(signature, saved)
            if (saved) flushRejectedPosition(song.url, selectionNow)
        })
        return true
    }

    private val saveLock = Any()

    /**
     * Called by [publishSessionSave] after it has read the state and before it records the
     * request. Tests use it to pause one publication while another thread changes the state.
     */
    @Volatile
    internal var beforePublishForTest: (() -> Unit)? = null

    /**
     * Stores the resume position of the track whose playback query is [query]. It runs on the
     * session writer after every session save queued before it, so a position always meets the
     * record of the track it was read from, and the session lock is never taken on the caller's
     * thread. A position for a track that is no longer the stored one is dropped.
     */
    fun persistPosition(query: String, positionMs: Long) {
        if (query.isBlank() || positionMs <= 0L) return
        val at = selection
        sessionWriter.execute {
            runCatching {
                val stored = com.music.spotui.data.preferences.saveLastPosition(MyApplication.instance, query, positionMs)
                // The stored session can name another track because the selected track's own
                // session write has not committed yet (it failed and waits for the next save).
                // The position is then kept for that write; a position of a track that is no
                // longer selected is dropped.
                rejectedPosition = if (!stored && query == selectedUrl()) RejectedPosition(query, positionMs, at) else null
            }
        }
    }

    /**
     * Counts song selections: [applySongState] with another song or row, and every choice of the
     * listener ([noteUserChoice], [noteUserSelection], a list started by the listener), which
     * callers record before they publish the song, so an explicit restart of the same row is a
     * new selection too. A repeat or a metadata change is not. A kept position belongs to the
     * selection it was read in, so it never reaches a later selection of the same song. Written
     * on the main thread.
     */
    @Volatile
    private var selection = 0L

    /** A position [persistPosition] could not store, with the [selection] it was read in. */
    private class RejectedPosition(val query: String, val positionMs: Long, val selection: Long)

    /**
     * The latest position [persistPosition] could not store for the selected track, written once
     * that track's session is committed (see [flushRejectedPosition]). Session writer thread only.
     */
    private var rejectedPosition: RejectedPosition? = null

    /**
     * Called on the session writer after a session for the track at [url], published in
     * selection [publishedIn], was committed: stores the kept position when it was read for that
     * track in that same selection, and drops it in any case.
     */
    private fun flushRejectedPosition(url: String, publishedIn: Long) {
        val kept = rejectedPosition ?: return
        rejectedPosition = null
        if (kept.query != url || kept.selection != publishedIn) return
        runCatching {
            com.music.spotui.data.preferences.saveLastPosition(MyApplication.instance, kept.query, kept.positionMs)
        }
    }

    /** The playback query of the selected row, or null. Any thread. */
    private fun selectedUrl(): String? {
        val queue = _queue.value
        val id = _songId.value
        return (queue.getOrNull(_songIndex.value)?.takeIf { it.id == id } ?: queue.firstOrNull { it.id == id })?.url
    }

    /** Which session saves are queued and written (see [SessionSaveGate]). */
    private val saveGate = SessionSaveGate()

    /** Saves the session after a change made outside this class, such as the shuffle flag. */
    fun persistSessionState() = persistCurrentPlaybackSession()

    private val pendingSave = java.util.concurrent.atomic.AtomicReference<Runnable?>(null)

    private val sessionWriter = Workers.single("spotishit-session-save")
}

/** These songs without the [tracks]; the same list when it has none of them. */
internal fun List<SongsModel>.without(tracks: Set<String>): List<SongsModel> =
    if (tracks.isEmpty() || none { it.spotifyTrackId in tracks }) this else filterNot { it.spotifyTrackId in tracks }

/** True when [list] holds every song of [part], copy for copy. */
internal fun holdsEverySong(list: List<SongsModel>, part: List<SongsModel>): Boolean {
    if (part.size > list.size) return false
    val counts = HashMap<Int, Int>(list.size * 2)
    for (song in list) counts[song.id] = (counts[song.id] ?: 0) + 1
    for (song in part) {
        val left = counts[song.id] ?: return false
        if (left == 0) return false
        counts[song.id] = left - 1
    }
    return true
}
