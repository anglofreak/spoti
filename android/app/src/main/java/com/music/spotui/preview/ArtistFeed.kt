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

package com.music.spotui.preview

import android.content.Context
import android.os.SystemClock
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Tune
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * What an artist's previews show: the preview service's own feed of the artist, or, when it has
 * none, the artist's popular songs with their clips.
 *
 * The service names this feed "artist". It holds the songs the artist takes part in that have a
 * clip, seven for some artists and more than seventy for others, the best known first and ten in an
 * answer. The answers are kept while the app runs, so a page that is opened again knows at once
 * whether it has previews.
 */
internal object ArtistFeed {
    /** What the previews of an artist consist of. */
    sealed interface Previews {
        /** The song shown on the card: its [cover] and its Canvas video, which is empty when it has none. */
        val cover: String
        val canvas: String

        /** The service's feed, beginning with [page]. */
        class Feed(val page: SpotifyWatchFeed.Page) : Previews {
            override val cover get() = page.items.first().cover
            override val canvas get() = page.items.first().canvas
        }

        /** Popular songs, of which the first has a clip. */
        class Clips(val songs: List<SongsModel>) : Previews {
            override val cover get() = songs.first().coverUri
            override val canvas get() = ""
        }

        /** The artist has no previews. */
        data object None : Previews {
            override val cover get() = ""
            override val canvas get() = ""
        }
    }

    /** How long an answer is used before the service is asked again. */
    private const val KEEP_MS = 30 * 60_000L
    private const val MOST_ARTISTS = 12

    /** How many popular songs are asked for a clip before the artist counts as having none. */
    private const val CLIPS_ASKED = 5

    private class Kept(val previews: Previews, val at: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val kept = object : LinkedHashMap<String, Kept>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Kept>) = size > MOST_ARTISTS
    }
    private val asked = HashMap<String, Deferred<SpotifyWatchFeed.Page?>>()

    /** Asks for the first answer of the artist's feed while the page is still loading, so its card is known when it shows. */
    fun prepare(context: Context, artistId: String) {
        if (ReelItem.validId(artistId) && known(artistId) == null && !NetworkNotice.isOffline(context)) page(context, artistId)
    }

    /** What is known of the artist's previews without a request, or null. */
    fun known(artistId: String): Previews? = synchronized(kept) { kept[artistId] }
        ?.takeIf { SystemClock.elapsedRealtime() - it.at < KEEP_MS }?.previews

    /**
     * The previews of the artist, whose popular songs are [songs]. Returns null when nothing could be
     * asked, as without a connection; that says nothing about the artist and is not kept.
     */
    suspend fun find(context: Context, artistId: String, songs: List<SongsModel>): Previews? {
        known(artistId)?.let { return it }
        if (!ReelItem.validId(artistId)) return Previews.None
        val page = page(context, artistId).await()
        val found = choose(page, songs) { song ->
            val item = ReelItem(song.spotifyTrackId, song.title, song.singer, song.album, song.coverUri, song.durationMs, song.explicit)
            PreviewClips.find(context, item) != null
        }
        if (found == Previews.None && NetworkNotice.isOffline(context)) return null
        // Without an answer of the service it is asked again on the next visit.
        if (page != null) synchronized(kept) { kept[artistId] = Kept(found, SystemClock.elapsedRealtime()) }
        return found
    }

    private fun page(context: Context, artistId: String): Deferred<SpotifyWatchFeed.Page?> = synchronized(asked) {
        asked[artistId]?.let { return it }
        val app = context.applicationContext
        scope.async {
            try {
                ReelDetails.page(app, SpotifyWatchFeed.ARTIST, artistId, null)
            } finally {
                synchronized(asked) { asked.remove(artistId) }
            }
        }.also { if (!it.isCompleted) asked[artistId] = it }
    }

    /**
     * Chooses between the service's feed ([page], null when there was no answer), the first of the popular
     * [songs] that [hasClip] with those after it, and nothing.
     */
    suspend fun choose(page: SpotifyWatchFeed.Page?, songs: List<SongsModel>, hasClip: suspend (SongsModel) -> Boolean): Previews {
        if (page != null && page.items.isNotEmpty()) return Previews.Feed(page)
        val popular = songs.filter { ReelItem.validId(it.spotifyTrackId) && it.spotifyPlayable != false }
        for ((i, song) in popular.take(CLIPS_ASKED).withIndex()) if (hasClip(song)) return Previews.Clips(popular.drop(i))
        return Previews.None
    }

    /** [previews] without the songs that [blocked] holds back, or null when nothing remains of them. */
    fun allowed(previews: Previews, blocked: (SongsModel) -> Boolean): Previews? = when (previews) {
        is Previews.Feed -> {
            val items = previews.page.items.filterNot { blocked(it.toSong()) }
            when {
                items.size == previews.page.items.size -> previews
                items.isEmpty() -> null
                else -> Previews.Feed(SpotifyWatchFeed.Page(items, previews.page.next, emptyList()))
            }
        }
        is Previews.Clips -> {
            val songs = previews.songs.filterNot(blocked)
            when {
                songs.size == previews.songs.size -> previews
                songs.isEmpty() -> null
                else -> Previews.Clips(songs)
            }
        }
        Previews.None -> null
    }

    /**
     * [allowed] by the listener's Never play list on the page of the artist [id] called [name]. That
     * artist plays there also while on the list, because the listener chose the page.
     */
    fun allowed(context: Context, previews: Previews, id: String, name: String): Previews? =
        allowed(previews) { Tune.neverPlaysOn(context, it, id, name) }

    /** The song of a feed's answer as the player and the Never play list know songs. */
    internal fun SpotifyWatchFeed.Item.toSong(): SongsModel =
        toReelItem().let { SongsModel(it.songId, title, album, artistLine, cover, "", spotifyTrackId = trackId) }
}

/** The song of an answer as a card of the feed. */
internal fun SpotifyWatchFeed.Item.toReelItem(): ReelItem = ReelItem(trackId, title, artistLine, album, cover, 0, false)
