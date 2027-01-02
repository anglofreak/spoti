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

package com.music.spotui.play

import android.content.Context
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.dj.DjHook
import com.music.spotui.library.AiArtists
import com.music.spotui.library.FirstArtists
import com.music.spotui.library.Offered
import com.music.spotui.modes.AppModes
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.SleepTimer
import com.music.spotui.stream.Tune
import com.music.spotui.ui.screens.isPersonalPlaylist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Applies [Offered] to a playlist that plays. Whether its songs were chosen for the listener depends
 * on the list ([whose]). The songs that stay out leave the queue as hidden songs do
 * ([CurrentSongState.leaveOutHidden]), long before they would play, and a radio gets as many others.
 */
internal object OfferedQueue {
    private const val TAG = "SpotishitAiArtists"

    /** Whose choice the songs of a list are: the listener's own, somebody else's, or the catalog's for the listener. */
    enum class Whose { OWN, OTHERS, CHOSEN }

    /**
     * Playlists that the catalog makes for a listener from what they played most ("On Repeat", "Repeat
     * Rewind", "Your Top Songs"), and its "This Is" lists, which are the songs of the artist that was opened.
     */
    private val THEIRS = Regex("^37i9dQZF1(?:Ep|F|DZ06evO)")

    /** The playlists that the catalog's station service makes from a song, an artist or an album. */
    private val RADIO = Regex("^37i9dQZF1E[48]")

    /** Songs to come whose artists have to be known, and how many are asked for together. */
    private const val NEAR = 12
    private const val AHEAD = 50

    /** The songs that the catalog recommends for a song; tests replace it. */
    internal var alike: suspend (trackId: String) -> List<SongsModel> = { ListEnd.repository?.provideRecommendations(listOf(it)).orEmpty() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var learning: Pair<Long, Job>? = null
    private var asked: String = ""

    /**
     * Whose [list] it is. Albums, artist pages, Liked Songs and single songs are the listener's
     * choice, and so is everything about which nothing is known.
     */
    fun whose(list: SpotifyPlaybackContext?): Whose {
        if (list?.kind != "playlist") return Whose.OWN
        val role = PlaylistEdit.knownRole(list.id)
        return when {
            role?.canAdd == true || THEIRS.containsMatchIn(list.id) -> Whose.OWN
            isPersonalPlaylist(list.id) -> Whose.CHOSEN
            role == null -> Whose.OWN
            else -> Whose.OTHERS
        }
    }

    fun isRadio(list: SpotifyPlaybackContext?): Boolean = list?.kind == "playlist" && isRadio(list.id)

    /** Whether [playlistId] is one that the catalog's station service made. */
    fun isRadio(playlistId: String): Boolean = RADIO.containsMatchIn(playlistId)

    /** Whether the songs of [list] are chosen for the listener. Playing somebody else's list in its order is the listener's choice. */
    private fun chosen(list: SpotifyPlaybackContext?, shuffled: Boolean): Boolean = when (whose(list)) {
        Whose.OWN -> false
        Whose.OTHERS -> shuffled
        Whose.CHOSEN -> true
    }

    /**
     * The catalog ids of the [songs] of [list] that stay out of the queue. Those that are [kept] stay in
     * it: the song that the listener tapped, the one that plays, those that were heard, and the one after
     * which the music is to stop. Songs that were left out [before] stay out while nothing else is known
     * of them. When all of them but the [hidden] ones, which the queue does not get either, are by listed
     * artists, none is left out.
     */
    fun leftOut(
        context: Context?,
        list: SpotifyPlaybackContext?,
        songs: List<SongsModel>,
        shuffled: Boolean,
        kept: Set<String> = emptySet(),
        before: Set<String> = emptySet(),
        hidden: Set<String> = emptySet(),
        asks: Boolean = true,
    ): Set<String> {
        if (context == null || !AiArtists.isOn(context) || !chosen(list, shuffled)) return emptySet()
        if (asks) AiArtists.askIfOld(context)
        val judge = AiArtists.known(context) ?: return emptySet()
        val out = HashSet<String>()
        var others = false
        for (song in songs) {
            val track = song.spotifyTrackId
            if (track in hidden) continue
            val artist = FirstArtists.of(track)
            if (judge.leavesOut(artist) || artist == 0L && track in before) out += track else others = true
        }
        return if (!others || out.isEmpty()) emptySet() else out - kept
    }

    /**
     * Looks up the artists of the next songs that are not known, as after a restart or when a list was
     * shown from the phone's own copy, and compares the queue again. Main thread.
     */
    fun learn(context: Context, state: CurrentSongState) {
        val list = state.startedFrom
        val shuffled = state.shuffle.value
        val choice = state.latestUserChoice()
        if (learning?.let { (owner, job) -> owner == choice && job.isActive } == true) return
        val roleMissing = list?.kind == "playlist" && shuffled && PlaylistEdit.knownRole(list.id) == null && !isPersonalPlaylist(list.id) && asked != list.id
        val whole = state.sources.isEmpty() && chosen(list, shuffled)
        val songs = toCome(state).filter { whole || isAdded(state, it) }.map { it.spotifyTrackId }
        if (!roleMissing && FirstArtists.unknown(songs.take(NEAR)).isEmpty()) return
        learning = choice to scope.launch {
            val known = FirstArtists.revision
            withContext(Dispatchers.IO) {
                if (roleMissing) PlaylistEdit.role(context, list!!.id)
                FirstArtists.look(context, songs.take(AHEAD))
            }
            if (roleMissing) asked = list!!.id
            if (state.isLatestUserChoice(choice) && (roleMissing || FirstArtists.revision != known)) state.offersChanged()
        }
    }

    /** Learns the artists of [songs], the rows of the list that a page shows, before it is played. */
    suspend fun prepare(context: Context, list: SpotifyPlaybackContext?, songs: List<SongsModel>) {
        if (!AiArtists.isOn(context) || whose(list) != Whose.CHOSEN) return
        withContext(Dispatchers.IO) { FirstArtists.look(context, songs.take(AHEAD * 2).map { it.spotifyTrackId }) }
    }

    /** The songs of the list that follow the one that plays; those queued by hand are not among them. */
    private fun toCome(state: CurrentSongState): List<SongsModel> = PlaybackQueue.list(state).drop(PlaybackQueue.row(state) + 1)

    /**
     * Whether the app put [song] into the queue beside or after the listener's list: songs of a radio with
     * several sources, of the mix, Autoplay and Smart Shuffle. The DJ looks at its songs itself.
     */
    private fun isAdded(state: CurrentSongState, song: SongsModel): Boolean =
        !DjHook.playing() && (state.sources.isNotEmpty() || state.isRecommended(song.id) || state.reasonsOf(song.id).isNotEmpty())

    /**
     * The queue ids of the songs to come that the app added itself and that are by listed artists. When all
     * songs of one source are, or all that follow one song, the listener chose such an artist, and they stay.
     */
    fun leftOutOfAdded(context: Context, state: CurrentSongState): Set<Int> {
        val judge = AiArtists.known(context) ?: return emptySet()
        val added = toCome(state).filter { isAdded(state, it) }
        if (added.none { judge.leavesOut(FirstArtists.of(it.spotifyTrackId)) }) return emptySet()
        val sources = state.sources.mapTo(HashSet()) { it.uri }
        val first = PlaybackQueue.list(state).firstOrNull()?.spotifyTrackId.orEmpty()
        val mix = TasteMix.isMix(state.phoneList)
        val bySource = added.groupBy { song ->
            state.reasonsOf(song.id).firstOrNull()?.uri?.takeIf { uri ->
                when {
                    sources.isNotEmpty() -> uri in sources
                    // The songs of a mix come from many songs of the listener; only the one that was tapped was chosen.
                    mix -> first.isNotEmpty() && uri.endsWith(":$first")
                    else -> state.isRecommended(song.id) || state.radio != null
                }
            }
        }
        val out = HashSet<Int>()
        for ((source, songs) in bySource) {
            val listed = songs.filter { judge.leavesOut(FirstArtists.of(it.spotifyTrackId)) }
            if (source == null || listed.size < songs.size) listed.mapTo(out) { it.id }
        }
        // Without the song after which the listener lets the music stop, it would go on.
        SleepTimer.songAhead(state)?.let { out -= it.id }
        return out
    }

    /**
     * Adds [count] songs of the same kind to the end of the radio that plays, for those that were left
     * out. Calls [none] when there were no such songs. Main thread.
     */
    fun refill(context: Context, state: CurrentSongState, count: Int, none: () -> Unit) {
        if (count <= 0 || !AppModes.spotifyEnabled(context)) return
        val choice = state.latestUserChoice()
        val seeds = PlaybackQueue.list(state).map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct().shuffled().take(3)
        scope.launch {
            val fresh = ArrayList<SongsModel>()
            val why = HashMap<Int, List<Reason>>()
            for (seed in seeds) {
                if (fresh.size >= count) break
                val found = withContext(Dispatchers.IO) {
                    runCatching { Offered.songs(context, alike(seed)) }.getOrDefault(emptyList())
                        .filterNot { Tune.neverPlays(context, it) }
                }
                if (!state.isLatestUserChoice(choice)) return@launch
                val reason = listOf(Reason.like(PlaybackQueue.list(state).firstOrNull { it.spotifyTrackId == seed }?.title.orEmpty(), seed))
                val new = ListEnd.unheard(found, state.queue.value + fresh)
                new.associateTo(why) { it.id to reason }
                fresh += new
            }
            val added = fresh.take(count)
            if (added.isEmpty()) {
                Log.i(TAG, "no other songs for $count of the radio yet")
                none()
                return@launch
            }
            state.noteRecommended(added)
            state.noteReasons(added) { why[it.id].orEmpty() }
            PlaybackQueue.extend(state, added)
            Log.i(TAG, "${added.size} other songs for $count of the radio")
        }
    }
}
