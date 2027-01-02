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

package com.music.spotui.library

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.hide.ArtistSync
import com.music.spotui.stream.Tune
import com.music.spotui.ui.navigation.Routes
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The artists that never play: the one state behind the artist pages, "This song", the Never play
 * list and the linked computers. It is saved with the other choices of the listener ([Tune.prefs]).
 *
 * An artist is kept by name, as songs name their artists, together with the catalog id when it is
 * known. With an id, a song whose artist only has the same name still plays (see [SongArtists]).
 */
object BlockedArtists {
    /** A blocked artist: the [name] as it is shown and the catalog [id], or "" while only the name is known. */
    data class Blocked(val name: String, val id: String)

    private val _all = MutableStateFlow<Map<String, Blocked>>(emptyMap())

    /** Every blocked artist, by the name in lower case. Filled by [open]. */
    val all: StateFlow<Map<String, Blocked>> = _all

    private var watched: SharedPreferences? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, name ->
        // Without a name everything was removed at once, as when a backup is restored.
        if (name == null || name.startsWith(Tune.BLOCKED_ARTIST) || name.startsWith(Tune.ARTIST_ID)) read(prefs)
    }

    /** Reads what is saved, and follows every change from then on. */
    @Synchronized
    fun open(context: Context): Map<String, Blocked> {
        val prefs = Tune.prefs(context.applicationContext)
        if (prefs !== watched) {
            watched?.unregisterOnSharedPreferenceChangeListener(listener)
            watched = prefs
            takeOverIds(context.applicationContext, prefs)
            prefs.registerOnSharedPreferenceChangeListener(listener)
            read(prefs)
        }
        return _all.value
    }

    /** Reads everything again, as after a start of the app; for tests. */
    internal fun reopen(context: Context) {
        synchronized(this) { watched = null }
        open(context)
    }

    private fun read(prefs: SharedPreferences) {
        val saved = prefs.all
        _all.value = saved.keys.filter { it.startsWith(Tune.BLOCKED_ARTIST) }.associate { setting ->
            val key = setting.removePrefix(Tune.BLOCKED_ARTIST)
            key to Blocked(saved[setting]?.toString().orEmpty().ifBlank { key }, saved[Tune.ARTIST_ID + key]?.toString().orEmpty())
        }
    }

    /** Earlier versions kept the ids that a linked computer had named in a file of their own. */
    private fun takeOverIds(context: Context, prefs: SharedPreferences) {
        val earlier = context.getSharedPreferences("spotishit_desk_artists", Context.MODE_PRIVATE)
        val ids = earlier.all
        if (ids.isEmpty()) return
        val edit = prefs.edit()
        for ((key, id) in ids) if (!prefs.contains(Tune.ARTIST_ID + key)) edit.putString(Tune.ARTIST_ID + key, id.toString())
        edit.apply()
        earlier.edit().clear().apply()
    }

    /** Whether the artist with this catalog [id] and [name] never plays. Either can be empty. */
    @JvmStatic
    fun isBlocked(context: Context, id: String, name: String): Boolean = holds(open(context), id, name)

    /** [isBlocked] for the [artists] at hand, such as those of [all]. */
    fun holds(artists: Map<String, Blocked>, id: String, name: String): Boolean {
        if (id.isNotEmpty() && artists.values.any { it.id == id }) return true
        val named = artists[Tune.artistKey(name)] ?: return false
        return id.isEmpty() || named.id.isEmpty()
    }

    /** Whether one of the artists that [singer] names is blocked, going by the names alone. */
    @JvmStatic
    fun names(context: Context, singer: String?): Boolean = open(context).keys.any { names(singer.orEmpty(), it) }

    /**
     * Whether [song] stays out because of its artists. In the [list] of an artist's own page that
     * artist plays, because the listener chose it there.
     */
    @JvmStatic
    fun keepsOut(context: Context, song: SongsModel, list: PhoneList?): Boolean {
        val artists = open(context)
        if (artists.isEmpty()) return false
        for ((key, artist) in artists) {
            if (!names(song.singer, key) || isPageOf(list, key, artist.id)) continue
            // Without the ids of its artists the name decides; they are asked for, for the next time.
            val ids = if (artist.id.isEmpty()) null else SongArtists.idsOf(context, song.spotifyTrackId)
            if (ids == null || artist.id in ids) return true
        }
        return false
    }

    private fun isPageOf(list: PhoneList?, key: String, id: String): Boolean {
        if (list == null || !list.route.startsWith("${Routes.Artist.route}/")) return false
        val page = Uri.parse(list.route).getQueryParameter("id").orEmpty()
        return if (id.isNotEmpty() && page.isNotEmpty()) page == id else Tune.artistKey(list.name) == key
    }

    /**
     * Blocks the artist called [name], or allows it again. [id] is the catalog id, or "" when the
     * caller does not know it. A second artist of the same name leaves only the name, which then
     * stands for both. A change made [byListener] goes on to the account ([ArtistSync]).
     */
    @JvmStatic
    @JvmOverloads
    fun set(context: Context, id: String, name: String, blocked: Boolean, byListener: Boolean = true) {
        val key = Tune.artistKey(name)
        if (key.isEmpty()) return
        val before = open(context)
        val prefs = Tune.prefs(context.applicationContext)
        val edit = prefs.edit()
        if (blocked) {
            edit.putString(Tune.BLOCKED_ARTIST + key, name.trim())
            if (id.isNotEmpty()) {
                val other = before[key]?.id.orEmpty()
                edit.putString(Tune.ARTIST_ID + key, if (other.isEmpty() || other == id) id else "")
            }
        } else {
            edit.remove(Tune.BLOCKED_ARTIST + key)
            // An artist can have another name in another language; the id stays, for the linked computers.
            if (id.isNotEmpty()) before.forEach { (held, artist) -> if (artist.id == id) edit.remove(Tune.BLOCKED_ARTIST + held) }
        }
        edit.apply()
        read(prefs)
        if (byListener) ArtistSync.changed(context, id.ifEmpty { before[key]?.id.orEmpty() })
    }

    /** Replaces the whole list by [artists], names with their ids, when another account signs in. */
    internal fun replace(context: Context, artists: List<Pair<String, String>>) {
        val prefs = Tune.prefs(context.applicationContext)
        val edit = prefs.edit()
        open(context).keys.forEach { edit.remove(Tune.BLOCKED_ARTIST + it) }
        for ((name, id) in artists) {
            val key = Tune.artistKey(name).ifEmpty { null } ?: continue
            edit.putString(Tune.BLOCKED_ARTIST + key, name)
            if (id.isNotEmpty()) edit.putString(Tune.ARTIST_ID + key, id)
        }
        edit.apply()
        read(prefs)
    }

    /** Looks up which artist of the song [trackId] is the blocked [name], so that others of that name still play. */
    @JvmStatic
    fun learnId(context: Context, trackId: String?, name: String) {
        val key = Tune.artistKey(name)
        if (trackId.isNullOrEmpty() || !idOf(context, key).isNullOrEmpty()) return
        SongArtists.look(context, trackId) { artists ->
            val id = artists.firstOrNull { Tune.artistKey(it.name) == key }?.id
            if (!id.isNullOrEmpty() && open(context)[key]?.id == "") set(context, id, name, true)
        }
    }

    /** The catalog id known for the artist whose name in lower case is [key], also after it was allowed again. */
    fun idOf(context: Context, key: String): String? {
        open(context)
        return Tune.prefs(context.applicationContext).getString(Tune.ARTIST_ID + key, null)?.takeIf { it.isNotEmpty() }
    }

    /** The name in lower case under which the artist [id] is kept, or null when it is not known. */
    fun keyOf(context: Context, id: String): String? {
        open(context)
        return Tune.prefs(context.applicationContext).all.entries
            .firstOrNull { it.key.startsWith(Tune.ARTIST_ID) && it.value == id }?.key?.removePrefix(Tune.ARTIST_ID)
    }

    /** Whether [singer], the artists of a song in one line, names the one whose name in lower case is [key], blocked or not. */
    internal fun names(singer: String, key: String): Boolean {
        if (key.isEmpty()) return false
        val line = singer.trim().lowercase(Locale.ROOT)
        var at = line.indexOf(key)
        while (at >= 0) {
            if (BEFORE.containsMatchIn(line.substring(0, at)) && AFTER.containsMatchIn(line.substring(at + key.length))) return true
            at = line.indexOf(key, at + 1)
        }
        return false
    }

    /** What separates two names, at the end of what stands before one and at the start of what follows it. */
    private val BEFORE = Regex("^\\s*$|[,&;]\\s*$|\\s(?:feat\\.?|ft\\.?|x)\\s+$")
    private val AFTER = Regex("^\\s*$|^\\s*[,&;]|^\\s+(?:feat\\.?|ft\\.?|x)\\s")
}

/**
 * The catalog artists of songs, asked for only when a song names a blocked artist and it has to be
 * known whether it is the same one. The latest answers are kept for the session.
 */
internal object SongArtists {
    private const val TAG = "SpotishitBlocked"
    private const val KEPT = 256

    /** Rows of a queue are looked at one after the other; those of one moment are asked for together. */
    private const val TOGETHER_MS = 60L

    data class Artist(val id: String, val name: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val known = object : LinkedHashMap<String, List<Artist>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<Artist>>): Boolean = size > KEPT
    }
    private val waiting = LinkedHashMap<String, MutableList<(List<Artist>) -> Unit>>()

    /** Reads several tracks; tests replace it. */
    internal var reader: suspend (ids: List<String>) -> Result<List<SpotifyTrack>> = Spotify::tracksMetadata

    /** The ids of the artists of the song [trackId], or null when they are not known yet. They are then asked for. */
    fun idsOf(context: Context, trackId: String): Set<String>? {
        if (trackId.isEmpty()) return null
        synchronized(known) { known[trackId] }?.let { artists -> return artists.mapTo(HashSet()) { it.id } }
        look(context, trackId) {}
        return null
    }

    /** Calls [found] with the artists of the song [trackId] once they are known. Without an answer it is not called. */
    fun look(context: Context, trackId: String, found: (List<Artist>) -> Unit) {
        synchronized(known) { known[trackId] }?.let(found)?.let { return }
        val app = context.applicationContext
        val first = synchronized(waiting) {
            waiting.getOrPut(trackId) { ArrayList(1) } += found
            waiting.size == 1
        }
        if (first) scope.launch { answer(app) }
    }

    private suspend fun answer(app: Context) {
        delay(TOGETHER_MS)
        val asked = synchronized(waiting) { waiting.toMap().also { waiting.clear() } }
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(app)) return
        for ((track, artists) in read(asked.keys)) asked[track].orEmpty().forEach { it(artists) }
    }

    /** Asks for the artists of the [tracks] and keeps them. Those without an answer are missing in the result. */
    internal suspend fun read(tracks: Collection<String>): Map<String, List<Artist>> {
        val found = HashMap<String, List<Artist>>()
        for (ids in tracks.chunked(Spotify.TRACKS_PER_DECORATE)) {
            val answer = reader(ids).onFailure { Log.w(TAG, "the artists of ${ids.size} songs are not known: ${it.message}") }
            for (track in answer.getOrNull().orEmpty()) {
                val artists = track.artists.mapNotNull { artist -> artist.id?.takeIf { it.isNotEmpty() }?.let { Artist(it, artist.name) } }
                if (artists.isNotEmpty()) found[track.id] = artists
            }
        }
        found.forEach(::keep)
        return found
    }

    internal fun keep(trackId: String, artists: List<Artist>) {
        synchronized(known) { known[trackId] = artists }
    }

    /** Forgets every answer; for tests. */
    internal fun clear() {
        synchronized(known) { known.clear() }
        synchronized(waiting) { waiting.clear() }
    }
}
