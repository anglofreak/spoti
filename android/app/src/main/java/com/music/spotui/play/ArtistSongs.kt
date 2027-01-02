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

import android.net.Uri
import android.util.Log
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.library.BlockedArtists
import com.music.spotui.stream.Tune
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull

/** Songs that follow a list after its own ones, whatever the Autoplay switch says. */
internal interface ListSource {
    /** True when no more songs will come. */
    val exhausted: Boolean

    /**
     * The next songs that [queue] does not hold; empty when none is left or the catalog does not
     * answer. It belongs on a background thread.
     */
    suspend fun next(repository: AppRepository, queue: List<SongsModel>): List<SongsModel>

    /** Why [song], one of the last answer of [next], follows; empty when there is nothing to say about it. */
    fun why(song: SongsModel): List<Reason> = emptyList()

    companion object {
        /** What follows [list], or null when it ends with its own songs. */
        fun after(list: PhoneList?): ListSource? = ArtistSongs.after(list) ?: TasteMix.after(list)
    }
}

/**
 * The songs that follow an artist's popular songs: those of the artist's popular releases, then of
 * all others, one release after the other. One object belongs to one started list and remembers
 * which releases it has read.
 */
internal class ArtistSongs(private val name: String, private val id: String) : ListSource {
    private var releases: List<AlbumsModel>? = null
    private var next = 0

    /** True when every release of the artist was read. */
    override val exhausted: Boolean get() = releases?.let { next >= it.size } == true

    /**
     * The songs of the next release that has any that [queue] does not hold; empty when no release
     * is left or the catalog does not answer. It belongs on a background thread.
     */
    override suspend fun next(repository: AppRepository, queue: List<SongsModel>): List<SongsModel> {
        val all = releases ?: read(repository).also { releases = it } ?: return emptyList()
        var unanswered = 0
        while (next < all.size) {
            val release = all[next++]
            val page = repository.provideAlbumPage(release.name, release.artists, release.spotifyId).answer()
            if (page == null) {
                // One release can be missing; without a connection none answers, and they are asked for again later.
                if (++unanswered == MAX_UNANSWERED) {
                    next -= unanswered
                    break
                }
                continue
            }
            unanswered = 0
            val fresh = ListEnd.unheard(page.songs.filter(::byTheArtist), queue)
            if (fresh.isNotEmpty()) return fresh
        }
        return emptyList()
    }

    private suspend fun read(repository: AppRepository): List<AlbumsModel>? {
        val page = repository.provideArtistOverview(name, id).answer { !it.discographyPending }
        if (page == null) Log.w(TAG, "the artist's releases are not known")
        return page?.let { (it.popularReleases + it.discography).filter { release -> release.spotifyId.isNotBlank() }.distinctBy(AlbumsModel::spotifyId) }
    }

    /** A compilation names other artists for some of its songs. */
    private fun byTheArtist(song: SongsModel): Boolean = BlockedArtists.names(song.singer, Tune.artistKey(name))

    /** The first answer that is [complete], or null after a failure. */
    private suspend fun <T : Any> Flow<Response<T>>.answer(complete: (T) -> Boolean = { true }): T? =
        (firstOrNull { it is Response.Error || it is Response.Success && complete(it.data) } as? Response.Success)?.data

    companion object {
        private const val TAG = "SpotishitArtistSongs"
        private const val MAX_UNANSWERED = 3

        /** The songs that follow [list], or null when it is not the list of an artist's page. */
        fun after(list: PhoneList?): ArtistSongs? {
            if (list == null || list.name.isBlank() || !list.route.startsWith("${Routes.Artist.route}/")) return null
            return ArtistSongs(list.name, Uri.parse(list.route).getQueryParameter("id").orEmpty())
        }
    }
}
