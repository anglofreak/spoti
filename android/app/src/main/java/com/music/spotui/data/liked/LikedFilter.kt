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
package com.music.spotui.data.liked

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyTags
import com.metrolist.spotify.SpotifyTags.Filter
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.cache.AccountLists
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.tags.SongTags
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The genre and mood filter of the Liked Songs page.
 *
 * The genres on offer are read when the page opens. The songs' tags are only read once the listener
 * opens the filter, a few hundred songs per request, and are then kept on the phone, so a chosen
 * genre stays chosen and works without a connection. Everything here belongs to the signed-in
 * account. [scope] runs on the main thread, where all changes of [state] are made.
 */
internal class LikedFilter(context: Context, private val scope: CoroutineScope) {

    /**
     * What the page shows: the [filters] on offer and the [chosen] one, or null while all songs are listed. The
     * listener's own tags are offered as [ownTags]. Of these [ownTag] is the chosen one, and [tagged] are its songs.
     */
    data class State(
        val known: LikedTags = LikedTags(),
        val chosen: Filter? = null,
        val ownTags: List<String> = emptyList(),
        val ownTag: String? = null,
        val tagged: Set<String> = emptySet(),
    ) {
        val filters: List<Filter> get() = known.filters

        /** [songs] as the page lists them. All of them are listed until the first tags are known. */
        fun of(songs: List<SongsModel>): List<SongsModel> = when {
            ownTag != null -> songs.filter { SongTags.keyOf(it) in tagged }
            chosen == null || known.songs.isEmpty() -> songs
            else -> known.matching(songs, chosen.tag)
        }
    }

    private val app = context.applicationContext
    private val choice = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val reading = Mutex()
    private var looking: Job? = null

    private val _state = MutableStateFlow<State?>(null)

    /**
     * The filter as it is now. Null for the moment in which a genre chosen earlier is being read
     * from storage; the page waits for it, so it does not show all songs first.
     */
    val state: StateFlow<State?> = _state

    init {
        if (choice.getString(CHOSEN, null) == null && choice.getString(CHOSEN_OWN, null) == null) _state.value = State()
        scope.launch { open() }
    }

    private suspend fun open() = reading.withLock {
        val stored = withContext(Dispatchers.IO) {
            runCatching { AccountLists.read(app, STORE)?.let(LikedTags::fromJson) }
                .onFailure { Log.w(TAG, "the stored tags are not readable: ${it.message}") }.getOrNull()
        } ?: LikedTags()
        val tag = choice.getString(CHOSEN, null)
        val own = choice.getString(CHOSEN_OWN, null)
        val tagged = if (own == null) emptySet() else withContext(Dispatchers.IO) { SongTags.songsWith(app, own) }
        if (tagged.isNotEmpty()) {
            _state.value = State(stored, ownTags = listOfNotNull(own), ownTag = own, tagged = tagged)
        } else {
            _state.value = State(stored)
            if (tag != null || own != null) choose(stored.filters.firstOrNull { it.tag == tag })
        }
    }

    /** Forgets the filter of the account that was signed in before, and starts over. */
    fun reset() {
        choice.edit().remove(CHOSEN).remove(CHOSEN_OWN).apply()
        _state.value = State()
    }

    /** Lists only the songs of [filter], or all songs again when it is null. */
    fun choose(filter: Filter?) {
        val now = _state.value ?: return
        _state.value = now.copy(chosen = filter, ownTag = null, tagged = emptySet())
        choice.edit().putString(CHOSEN, filter?.tag).remove(CHOSEN_OWN).apply()
    }

    /** Lists only the songs with the listener's own [tag], or all songs again when it is null. */
    fun chooseOwn(tag: String?) {
        if (tag == null) return choose(null)
        scope.launch {
            reading.withLock {
                val tagged = withContext(Dispatchers.IO) { SongTags.songsWith(app, tag) }
                val now = _state.value ?: return@withLock
                if (tagged.isEmpty()) return@withLock
                _state.value = now.copy(chosen = null, ownTag = tag, tagged = tagged)
                choice.edit().remove(CHOSEN).putString(CHOSEN_OWN, tag).apply()
            }
        }
    }

    /**
     * Reads the listener's own tags again and offers those that a song in [songs] has. Without a tag this looks for
     * their file only.
     */
    fun lookForOwn(songs: List<SongsModel>) {
        // Liked Songs arrive in many steps, of which only the last one counts.
        looking?.cancel()
        looking = scope.launch {
            reading.withLock {
                if (_state.value == null) return@withLock
                val all = withContext(Dispatchers.IO) { if (SongTags.exist(app)) SongTags.all(app) else emptyMap() }
                val offered = if (all.isEmpty()) emptyList() else withContext(Dispatchers.Default) {
                    val liked = songs.mapTo(HashSet(songs.size * 2), SongTags::keyOf)
                    all.filterValues { tagged -> tagged.any(liked::contains) }.keys.toList()
                }
                val now = _state.value ?: return@withLock
                val tagged = now.ownTag?.let(all::get).orEmpty()
                if (now.ownTag == null || tagged.isNotEmpty()) {
                    val shown = if (now.ownTag == null || now.ownTag in offered) offered else offered + now.ownTag
                    _state.value = now.copy(ownTags = shown, tagged = tagged)
                } else {
                    // The last song has lost the chosen tag.
                    choice.edit().remove(CHOSEN_OWN).apply()
                    _state.value = now.copy(ownTags = offered, ownTag = null, tagged = emptySet())
                }
            }
        }
    }

    /** Reads the genres on offer again when they are old or in another language. */
    fun refresh() {
        scope.launch {
            reading.withLock {
                val known = _state.value?.known ?: return@withLock
                val language = Lang.acceptLanguage()
                val now = System.currentTimeMillis()
                if (language == known.language && now - known.filtersAt in 0 until FILTERS_FRESH_MS) return@withLock
                val filters = ask("the genres") { SpotifyTags.likedSongsFilters(language) } ?: return@withLock
                update { it.copy(filters = filters, language = language, filtersAt = now) }
            }
        }
    }

    /**
     * Looks up the tags of the songs in [songs] that are not known yet. When none can be read, a
     * genre that was just chosen is given up with a notice, since nothing can be listed for it.
     */
    fun look(songs: List<SongsModel>) {
        scope.launch {
            reading.withLock {
                val known = _state.value?.known ?: return@withLock
                val now = System.currentTimeMillis()
                val fresh = now - known.songsAt in 0 until SONGS_FRESH_MS
                val missing = (if (fresh) known else known.copy(songs = emptyMap())).missing(songs)
                if (missing.isEmpty()) return@withLock
                val found = HashMap<String, List<String>>()
                for (batch in missing.chunked(SpotifyTags.BATCH)) found += ask("the tags") { SpotifyTags.ofTracks(batch) } ?: break
                if (found.isNotEmpty()) {
                    // Reading every song again also drops those that are no longer liked.
                    val kept = if (fresh) known.songs else known.songs.filterKeys(missing.toSet()::contains)
                    update { it.copy(songs = kept + found, songsAt = if (fresh) it.songsAt else now) }
                } else if (known.songs.isEmpty() && _state.value?.chosen != null) {
                    choose(null)
                    AppNotice.error(Lang.t("Couldn't load results"))
                }
            }
        }
    }

    /** The answer of [request] for the account signed in now, or null when there is none. */
    private suspend fun <T> ask(what: String, request: suspend () -> Result<T>): T? {
        val account = HomeCache.scope(app)
        val answer = withContext(Dispatchers.IO) {
            if (SpotifyTokenProvider.ensureToken(app)) request() else Result.failure(Spotify.SpotifyException(401, "not signed in"))
        }.onFailure { Log.w(TAG, "reading $what of Liked Songs failed: ${it.message}") }
        return answer.getOrNull()?.takeIf { HomeCache.scope(app) == account }
    }

    /**
     * Applies [change] and stores the result. A chosen genre is named as in the new list, which can
     * be in another language, and dropped when it is no longer offered.
     */
    private suspend fun update(change: (LikedTags) -> LikedTags) {
        val before = _state.value ?: return
        val known = change(before.known)
        val chosen = before.chosen?.let { old -> known.filters.firstOrNull { it.tag == old.tag } }
        _state.value = before.copy(known = known, chosen = chosen)
        if (before.chosen != null && chosen == null) choose(null)
        val account = HomeCache.scope(app)
        withContext(Dispatchers.IO) { AccountLists.write(app, account, STORE, known.toJson()) }
    }

    private companion object {
        const val TAG = "SpotishitLiked"
        const val STORE = "liked-tags"
        const val PREFS = "spotishit_liked_filter"
        const val CHOSEN = "tag"
        const val CHOSEN_OWN = "own_tag"
        const val FILTERS_FRESH_MS = 10 * 60_000L

        /** Songs keep their tags for a long time; they are read again once a month. */
        const val SONGS_FRESH_MS = 30L * 24 * 60 * 60_000L
    }
}
