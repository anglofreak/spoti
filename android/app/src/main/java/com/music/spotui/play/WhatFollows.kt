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

import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifySuggestions
import com.music.spotui.AppContext
import com.music.spotui.stream.CatalogReads
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.api.toSongModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.library.Offered
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.preview.ReelTaste
import com.music.spotui.stream.Tune
import com.music.spotui.suggest.SongRanking
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Chooses the songs that Autoplay adds after a list. Several songs of it are asked for songs like
 * them, at the catalog's radio and at its recommender, and a playlist for songs that go with it as a
 * whole. [SongRanking] puts the answers together: what several of them name comes first, and an artist
 * does not come again soon. What was heard lately is left out, and artists whose songs the listener
 * passed over go to the back.
 */
internal object WhatFollows {
    /** Songs that are added at a time. What the listener does with them counts for the next ones. */
    const val PART = 25

    /** Songs heard within so many plays do not come again. */
    private const val HEARD = 200

    /** One answer of the catalog: [songs], the best first, why they are there, and how much they count. */
    class Answer(val reason: Reason, val songs: List<SongsModel>, val weight: Double)

    /**
     * Songs that go on with [queue], each with its reason. [seeds] are ids of its songs, the most
     * important first, [list] is what it was started from, and [passed] are songs that the listener
     * just passed over. A source without an answer is left out.
     */
    suspend fun after(
        repository: AppRepository,
        seeds: List<Pair<String, Reason>>,
        list: SpotifyPlaybackContext?,
        queue: List<SongsModel>,
        passed: List<SongsModel>,
    ): List<Pair<SongsModel, Reason>> {
        val app = AppContext.get() ?: return emptyList()
        if (NetworkNotice.isPoorOrOffline(app) || !SpotifyTokenProvider.ensurePublicCatalogToken(app)) return emptyList()
        val answers = coroutineScope {
            val alike = seeds.flatMapIndexed { place, (id, reason) ->
                val weight = 1 / (1 + place * 0.25)
                listOf(
                    async { answer(reason, weight) { repository.provideRecommendations(listOf(id)) } },
                    async { answer(reason, weight / 2) { Spotify.recommendedTracks(id).getOrThrow().map { it.toSongModel(app) } } },
                )
            }
            val whole = list?.takeIf { it.kind == "playlist" }?.let {
                async {
                    answer(Reason(Reason.LIKE, uri = "spotify:playlist:${it.id}"), 0.8) {
                        val ids = queue.map { song -> song.spotifyTrackId }.filter(String::isNotBlank)
                        val name = CatalogReads.playlist(it.id)?.name.orEmpty()
                        SpotifySuggestions.songsFor(it.id, name, ids, emptySet(), PART * 2).getOrThrow().map { song -> song.toSongModel(app) }
                    }
                }
            }
            (alike + listOfNotNull(whole)).awaitAll()
        }
        val found = answers.flatMap { it.songs }.distinctBy { it.spotifyTrackId }
        val allowed = Offered.songs(app, found, asItIs = true).filterNot { Tune.neverPlays(app, it) }.mapTo(HashSet()) { it.spotifyTrackId }
        return mix(answers.map { Answer(it.reason, it.songs.filter { song -> song.spotifyTrackId in allowed }, it.weight) }, queue, PlayHistory.recentSids(HEARD), Taste(PlayHistory.artistAffinity(emptySet()), passed))
    }

    private suspend fun answer(reason: Reason, weight: Double, ask: suspend () -> List<SongsModel>): Answer {
        val songs = runCatching { ask() }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        return Answer(reason, songs, weight)
    }

    /** The first [PART] songs of [answers] that [queue] does not hold; those in [heard] only when there are no others. */
    fun mix(answers: List<Answer>, queue: List<SongsModel>, heard: Set<String>, taste: ReelTaste): List<Pair<SongsModel, Reason>> {
        val found = HashMap<String, Pair<SongsModel, Reason>>()
        for (answer in answers.sortedByDescending { it.weight }) for (song in answer.songs) found.putIfAbsent(song.spotifyTrackId, song to answer.reason)
        val sources = answers.map { SongRanking.Source(it.songs.map(::candidate), it.weight) }
        val present = queue.mapTo(HashSet()) { it.spotifyTrackId }
        fun without(ids: Set<String>) = SongRanking.order(sources, ids, queue.map { it.title to it.singer }, emptyList(), taste)
        val best = (without(present + heard) + without(present)).distinctBy { it.id }.take(PART).toMutableList()
        // The artist that is heard last does not go on with the next song either.
        val last = PlayHistory.lead(queue.lastOrNull()?.singer.orEmpty())
        val other = best.indexOfFirst { PlayHistory.lead(it.artists) != last }
        if (other > 0) best.add(0, best.removeAt(other))
        return best.map { found.getValue(it.id) }
    }

    private fun candidate(song: SongsModel) = AddCandidate(song.spotifyTrackId, song.title, song.singer, song.coverUri, song.durationMs, song.explicit)

    /**
     * What plays say about artists: [plays] is above zero for those that are heard to the end and
     * below for those that are passed over, and each of the songs [passed] just now counts as well.
     * Liking counts for less, so that Autoplay still brings new artists.
     */
    class Taste(private val plays: Map<String, Double>, private val passed: List<SongsModel>) : ReelTaste {
        override fun artistAffinity(artist: String): Double {
            val lead = PlayHistory.lead(artist)
            val sum = (plays[lead] ?: 0.0) - passed.count { PlayHistory.lead(it.singer) == lead }
            return if (sum > 0) 0.3 * sum / (1 + sum) else (sum / 2).coerceAtLeast(-1.0)
        }

        override fun banned(id: String): Boolean = passed.any { it.spotifyTrackId == id }
    }
}
