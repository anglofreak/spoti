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
package com.music.spotui.home.following

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.SavedEpisodes
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A release of somebody the listener follows. [facts] is what its songs tell, once they were read. */
data class FollowedRelease(
    val id: String,
    val name: String,
    /** The kind of release in lower case, such as "single". */
    val type: String,
    /** The release date as the catalog gives it. */
    val date: String,
    val cover: String,
    val artists: List<AlbumArtist>,
    val facts: ReleaseFacts? = null,
) {
    val artistLine: String get() = artists.joinToString(", ") { it.name }
}

/** What a release holds: the player's [songs], the names of the [first] ones, and the song its preview is of. */
data class ReleaseFacts(
    val songs: List<Int>,
    val first: List<String>,
    val explicit: Boolean,
    val previewId: String,
    val previewMs: Int,
)

/**
 * What "Following" shows beside Music and Podcasts on Home: the latest releases of the artists and
 * the latest episodes of the shows that the account follows. Each is one request, which is made only
 * when its page is opened and the last answer is older than [FRESH_MS]. An answer belongs to one
 * account: it is stored in that account's offline catalog, shown again at once the next time, and
 * dropped from memory with the account's other data ([clear]).
 */
object FollowingFeed {
    private const val TAG = "SpotishitFollowing"
    private const val FRESH_MS = 5 * 60 * 1000L

    /** The account's feed is still empty for a moment after the first follow, so such an answer is soon asked for again. */
    private const val EMPTY_MS = 20 * 1000L
    private const val VERSION = 1

    /** How many entries one answer holds, and how old they are at most, as in the official app. */
    private const val ENTRIES = 50
    internal const val RELEASE_DAYS = 60L
    internal const val EPISODE_DAYS = 60L

    /** One of the two lists: what of it is in memory, how it is stored, and where it comes from. */
    class Part<T : Any> internal constructor(
        private val name: String,
        private val write: (T) -> JSONObject,
        private val read: (JSONObject) -> T?,
        @Volatile internal var source: suspend (Context) -> List<T>?,
    ) {
        /** A page that shows the entries follows this, also when another account signs in. */
        private var held by mutableStateOf<Pair<Long, List<T>>?>(null)

        /** One change after the other, because the cards of a page learn their songs at the same time. */
        private val changes = Mutex()

        /** The entries in memory, or null when there are none yet. An empty list is an answer too. */
        val cached: List<T>? get() = held?.second

        /** Whether the entries need not be asked for again yet. */
        val fresh: Boolean get() = held?.let { (at, items) -> System.currentTimeMillis() - at in 0 until if (items.isEmpty()) EMPTY_MS else FRESH_MS } == true

        /** Has the entries asked for again the next time they are shown, because somebody was followed or no longer is. */
        internal fun outdate() {
            held = held?.let { 0L to it.second }
        }

        internal fun forget() {
            held = null
        }

        /** The entries in memory, or the stored ones of the signed-in account. Reads from disk off the main thread. */
        suspend fun restore(context: Context): List<T>? = withContext(Dispatchers.IO) {
            held?.let { return@withContext it.second }
            val app = context.applicationContext
            val scope = HomeCache.scope(app)
            if (scope.key.isBlank()) return@withContext null
            val stored = runCatching { HomeCache.persistent(app).extra(scope.key, name)?.let(::decode) }.getOrNull() ?: return@withContext null
            HomeCache.publish(app, scope.key, scope.generation) { if (held == null) held = stored }
            cached
        }

        /** Asks for the entries. Null when there was no answer, or when another account signed in meanwhile. */
        suspend fun load(context: Context): List<T>? = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val scope = HomeCache.scope(app)
            val found = source(app) ?: return@withContext null
            changes.withLock { keep(app, scope, System.currentTimeMillis(), found) }
        }

        /** Changes the entries at hand by [change] without asking again, or, when they are [outdated] now, not before they are shown next. */
        internal suspend fun edit(context: Context, outdated: Boolean = false, change: (List<T>) -> List<T>) = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val scope = HomeCache.scope(app)
            changes.withLock {
                val (at, items) = held ?: return@withLock
                val changed = change(items)
                if (outdated || changed != items) keep(app, scope, if (outdated) 0L else at, changed)
            }
        }

        private fun keep(app: Context, scope: HomeCache.Scope, at: Long, items: List<T>): List<T>? {
            if (!HomeCache.publish(app, scope.key, scope.generation) { held = at to items }) return null
            // The offline catalog refuses a save for any account but the signed-in one.
            if (scope.key.isNotBlank()) runCatching { HomeCache.persistent(app).saveExtra(scope.key, name, encode(at, items)) }
                .onFailure { Log.w(TAG, "$name was not stored", it) }
            return items
        }

        internal fun encode(at: Long, items: List<T>): JSONObject =
            JSONObject().put("version", VERSION).put("savedAt", at).put("items", JSONArray().apply { items.forEach { put(write(it)) } })

        /** The stored entries, without those that cannot be read; null for another form. */
        internal fun decode(json: JSONObject): Pair<Long, List<T>>? {
            if (json.optInt("version") != VERSION) return null
            val list = json.optJSONArray("items") ?: return null
            return json.optLong("savedAt") to (0 until list.length()).mapNotNull { at ->
                list.optJSONObject(at)?.let { runCatching { read(it) }.getOrNull() }
            }
        }
    }

    val releases = Part("home-following-music", ::releaseJson, ::release) { context ->
        if (!SpotifyTokenProvider.ensureToken(context)) return@Part null
        Spotify.newReleases(limit = ENTRIES).onFailure { Log.w(TAG, "releases not read: ${it.message}") }.getOrNull()
            ?.let { latest(it.albums?.items.orEmpty().map(::releaseOf), LocalDate.now()) }
            ?.let(::withKnownFacts)
    }

    val episodes = Part("home-following-podcasts", ::episodeJson, ::episode) { context ->
        if (!SpotifyTokenProvider.ensureToken(context)) return@Part null
        // The empty page says whether nobody is followed, or whether there is nothing new.
        Podcasts.refreshFollowed(context)
        Spotify.newEpisodes(ENTRIES).onFailure { Log.w(TAG, "episodes not read: ${it.message}") }.getOrNull()
            ?.let { list -> latestEpisodes(list, LocalDate.now()).map { Podcasts.infoOf(context, it) } }
    }

    /** Drops what belongs to the account. Called under the account data lock, so it does no disk work. */
    internal fun clear() {
        releases.forget()
        episodes.forget()
        SavedEpisodes.list.forget()
        account++
    }

    /** Counts how often the account's data was dropped, for a page that is open meanwhile. */
    var account by mutableIntStateOf(0)
        private set

    private fun releaseOf(album: SpotifyAlbum) = FollowedRelease(
        id = album.id,
        name = album.name,
        type = album.albumType.orEmpty().lowercase(),
        date = album.releaseDate.orEmpty(),
        cover = album.images.filter { (it.width ?: 0) >= COVER_PX }.minByOrNull { it.width ?: 0 }?.url ?: album.images.firstOrNull()?.url.orEmpty(),
        artists = album.artists.map { AlbumArtist(it.name, it.id.orEmpty()) },
    )

    /** The smallest picture that is sharp at the size of the card's cover. */
    private const val COVER_PX = 300

    /** Those of [found] that are out on [today] and not older than [RELEASE_DAYS], newest first, each once. */
    internal fun latest(found: List<FollowedRelease>, today: LocalDate): List<FollowedRelease> =
        found.filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.id }
            .mapNotNull { release -> dayOf(release.date)?.let { release to it } }
            .filter { (_, day) -> !day.isAfter(today) && !day.isBefore(today.minusDays(RELEASE_DAYS)) }
            .sortedByDescending { it.second }
            .map { it.first }

    internal fun latestEpisodes(found: List<SpotifyEpisodeDetails>, today: LocalDate): List<SpotifyEpisodeDetails> =
        found.filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.id }
            .filter { episode -> dayOf(episode.releaseDate)?.isBefore(today.minusDays(EPISODE_DAYS)) == false }
            .sortedByDescending { it.releaseDate }

    /** The day that the catalog names in a release date or time, or null for one without a day. */
    internal fun dayOf(date: String): LocalDate? = runCatching { LocalDate.parse(date.take(10)) }.getOrNull()

    /** The facts of a release do not change, so a new answer takes them over from the last one. */
    private fun withKnownFacts(found: List<FollowedRelease>): List<FollowedRelease> {
        val known = releases.cached.orEmpty().mapNotNull { release -> release.facts?.let { release.id to it } }.toMap()
        return found.map { release -> known[release.id]?.let { release.copy(facts = it) } ?: release }
    }

    /** Keeps what the [page] of the release [id] tells about its songs. */
    internal suspend fun learn(context: Context, id: String, page: AlbumPage) {
        val facts = factsOf(page) ?: return
        releases.edit(context) { list -> list.map { if (it.id == id) it.copy(facts = facts) else it } }
    }

    internal fun factsOf(page: AlbumPage): ReleaseFacts? {
        val songs = page.songs.ifEmpty { return null }
        val preview = songs.firstOrNull { it.spotifyTrackId.isNotBlank() }
        return ReleaseFacts(
            songs = songs.map { it.id },
            first = songs.take(NAMES).map { it.title },
            explicit = songs.any { it.explicit },
            previewId = preview?.spotifyTrackId.orEmpty(),
            previewMs = preview?.durationMs ?: 0,
        )
    }

    /** How many song names fit into the line of a card. */
    private const val NAMES = 4

    private fun releaseJson(release: FollowedRelease): JSONObject = JSONObject()
        .put("id", release.id).put("name", release.name).put("type", release.type).put("date", release.date).put("cover", release.cover)
        .put("artists", JSONArray().apply { release.artists.forEach { put(JSONObject().put("name", it.name).put("id", it.id)) } })
        .apply {
            val facts = release.facts ?: return@apply
            put("facts", JSONObject().put("songs", JSONArray(facts.songs)).put("first", JSONArray(facts.first)).put("explicit", facts.explicit)
                .put("previewId", facts.previewId).put("previewMs", facts.previewMs))
        }

    private fun release(json: JSONObject): FollowedRelease? {
        val id = json.optString("id").ifBlank { return null }
        val artists = json.optJSONArray("artists")
        val facts = json.optJSONObject("facts")
        return FollowedRelease(
            id = id,
            name = json.optString("name"),
            type = json.optString("type"),
            date = json.optString("date"),
            cover = json.optString("cover"),
            artists = (0 until (artists?.length() ?: 0)).mapNotNull { artists?.optJSONObject(it) }.map { AlbumArtist(it.optString("name"), it.optString("id")) },
            facts = facts?.let {
                val songs = it.getJSONArray("songs")
                val first = it.getJSONArray("first")
                ReleaseFacts(
                    songs = List(songs.length()) { at -> songs.getInt(at) },
                    first = List(first.length()) { at -> first.getString(at) },
                    explicit = it.optBoolean("explicit"),
                    previewId = it.optString("previewId"),
                    previewMs = it.optInt("previewMs"),
                )
            },
        )
    }

    internal fun episodeJson(episode: EpisodeInfo): JSONObject = JSONObject()
        .put("id", episode.id).put("title", episode.title).put("description", episode.description.take(DESCRIPTION)).put("durationMs", episode.durationMs)
        .put("date", episode.releaseDate).put("cover", episode.cover).put("showId", episode.showId).put("show", episode.showName)
        .put("explicit", episode.explicit).put("playable", episode.playable)
        .put("video", episode.video).put("wide", episode.wide).put("thumb", episode.thumb).put("showCover", episode.showCover)

    /** A row shows two lines of the description; the page of the episode asks for all of it. */
    private const val DESCRIPTION = 300

    internal fun episode(json: JSONObject): EpisodeInfo? {
        val id = json.optString("id").ifBlank { return null }
        val details = SpotifyEpisodeDetails(
            id = id,
            name = json.optString("title"),
            durationMs = json.optLong("durationMs"),
            showName = json.optString("show"),
            explicit = json.optBoolean("explicit"),
        )
        val cover = json.optString("cover")
        return EpisodeInfo(
            id = id,
            title = details.name,
            description = json.optString("description"),
            durationMs = details.durationMs,
            releaseDate = json.optString("date"),
            cover = cover,
            showId = json.optString("showId"),
            showName = details.showName,
            explicit = details.explicit,
            playable = json.optBoolean("playable", true),
            song = Podcasts.songOf(details, fallbackCover = cover),
            video = json.optBoolean("video"),
            wide = json.optString("wide"),
            thumb = json.optString("thumb"),
            showCover = json.optString("showCover"),
        )
    }
}
