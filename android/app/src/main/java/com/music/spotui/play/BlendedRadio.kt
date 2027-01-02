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
import com.metrolist.spotify.Spotify
import com.music.spotui.AppContext
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.api.toSongModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.library.Offered
import com.music.spotui.stream.CatalogReads
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Tune
import com.music.spotui.ui.repository.AppRepository
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable

/**
 * What a radio is made of: a song, an artist, an album, the playlist of one of the catalog's radios
 * whose origin is not known, or the listener's mix. [uri] is its address in the catalog, or [MIX].
 */
@Serializable
data class RadioSource(val uri: String, val name: String = "") {
    /** The name as it is shown; the mix has none of its own. */
    val shownName: String get() = if (isMix) Lang.t("Your mix") else name
    val isMix: Boolean get() = uri == MIX

    /** The name of a radio that begins with this source. */
    val title: String get() = if (isMix || isList) shownName.ifBlank { Lang.t("Radio") } else RadioSeed(RadioSeed.Kind.SONG, "", name).title
    val isList: Boolean get() = uri.startsWith(LIST)

    /** Why its songs are there. A playlist whose origin is not known has a whole name, which says that it is a radio. */
    internal val reason: Reason get() = Reason(if (isList && name.isNotBlank()) Reason.IN else Reason.RADIO, name, uri)
    val id: String get() = uri.substringAfterLast(':')
    internal val seed: RadioSeed?
        get() = RadioSeed.Kind.entries.firstOrNull { uri.startsWith("spotify:${it.type}:") }?.let { RadioSeed(it, id, name) }

    companion object {
        const val MIX = "mix"
        private const val LIST = "spotify:playlist:"

        fun song(id: String, title: String) = RadioSource("spotify:track:$id", title)
        fun artist(id: String, name: String) = RadioSource("spotify:artist:$id", name)
        fun list(id: String, name: String = "") = RadioSource("$LIST$id", name)
        internal fun of(seed: RadioSeed) = RadioSource("spotify:${seed.kind.type}:${seed.id}", seed.name)
    }
}

/**
 * The songs of a radio with several [sources]. The sources take turns; a song counts once by its id and
 * by its title with the first artist, and the same artist does not play twice in a row while there is a
 * choice. Each source goes on with songs that suit its own ones, so the radio does not end. A source
 * that does not answer is left out until the next time.
 *
 * [before] is the radio that this one takes the place of; what its sources gave is not asked for again.
 */
internal class BlendedRadio(
    val sources: List<RadioSource>,
    before: BlendedRadio? = null,
    private val songsOf: suspend (RadioSource, AppRepository) -> List<SongsModel> = ::songsOfSource,
    private val alike: suspend (trackId: String, AppRepository) -> List<SongsModel> = ::songsLike,
    private val stays: (SongsModel) -> Boolean = ::mayPlay,
    mix: () -> ListSource? = { TasteMix.after(PhoneList("", TasteMix.ROUTE)) },
) : ListSource {
    /** One source: all [found] songs, those of them that are left, and what further ones are asked for with. */
    private class Stream(val source: RadioSource, val mix: ListSource?) {
        val found = ArrayList<SongsModel>()
        val left = ArrayDeque<SongsModel>()
        val seeds = ArrayDeque<String>()
        var opened = false
        val why = HashMap<Int, List<Reason>>()
    }

    private val streams: List<Stream> = sources.map { source ->
        val known = before?.streams?.firstOrNull { it.source.uri == source.uri }
        Stream(source, if (source.isMix) known?.mix ?: mix() else null).also { stream ->
            if (known == null) return@also
            stream.found += known.found
            stream.left += known.found
            stream.seeds += known.seeds
            stream.opened = known.opened
            stream.why += known.why
        }
    }
    private var turn = 0
    private var reasons: Map<Int, List<Reason>> = emptyMap()

    override val exhausted: Boolean get() = false

    override fun why(song: SongsModel): List<Reason> = reasons[song.id].orEmpty()

    /** Lets the source [uri], which was just added, give the first of the next songs. */
    fun beginWith(uri: String) {
        turn = sources.indexOfFirst { it.uri == uri }.coerceAtLeast(0)
    }

    /** Whether the source [uri] has songs, which are asked for when it was not used before. */
    suspend fun answers(uri: String, repository: AppRepository, queue: List<SongsModel>): Boolean {
        val stream = streams.firstOrNull { it.source.uri == uri } ?: return false
        fill(stream, repository, queue, emptySet(), emptySet())
        return stream.left.isNotEmpty()
    }

    override suspend fun next(repository: AppRepository, queue: List<SongsModel>): List<SongsModel> {
        val ids = queue.mapTo(HashSet()) { it.id }
        val names = queue.mapTo(HashSet(), ListEnd::nameOf)
        coroutineScope { streams.map { async { fill(it, repository, queue, ids, names) } }.awaitAll() }
        fun isNew(song: SongsModel) = song.id !in ids && ListEnd.nameOf(song) !in names
        var last = PlayHistory.lead(queue.lastOrNull()?.singer.orEmpty())
        val answering = streams.filter { it.left.isNotEmpty() }
        val given = ArrayList<SongsModel>()
        val why = HashMap<Int, List<Reason>>()
        while (given.size < PART) {
            val inTurn = streams.indices.map { streams[(turn + it) % streams.size] }
            for (stream in inTurn) stream.left.retainAll(::isNew)
            val able = inTurn.filter { it.left.isNotEmpty() }
            // The others do not play alone while one of the sources still has to be asked for more.
            if (able.isEmpty() || given.size >= FEW && able.size < answering.size) break
            fun other(stream: Stream) = stream.left.indexOfFirst { PlayHistory.lead(it.singer) != last }
            val from = able.firstOrNull { other(it) >= 0 } ?: able.first()
            val song = from.left.removeAt(maxOf(0, other(from)))
            ids += song.id
            names += ListEnd.nameOf(song)
            last = PlayHistory.lead(song.singer)
            turn = (streams.indexOf(from) + 1) % streams.size
            given += song
            why[song.id] = from.why[song.id] ?: listOf(from.source.reason)
        }
        reasons = why
        return given
    }

    /** Asks for more songs of [stream] when few are left that are new to the queue. */
    private suspend fun fill(stream: Stream, repository: AppRepository, queue: List<SongsModel>, ids: Set<Int>, names: Set<Any>) {
        fun isNew(song: SongsModel) = song.id !in ids && ListEnd.nameOf(song) !in names
        stream.left.retainAll(::isNew)
        if (stream.left.size >= FEW) return
        try {
            for (attempt in 1..SEEDS) {
                val songs = when {
                    stream.mix != null -> stream.mix.next(repository, queue + stream.left).onEach { stream.why[it.id] = stream.mix.why(it) }
                    !stream.opened -> songsOf(stream.source, repository).also { stream.opened = it.isNotEmpty() }
                    stream.seeds.isEmpty() -> return
                    else -> {
                        val seed = stream.seeds.removeFirst()
                        alike(seed, repository).also { if (it.isEmpty()) stream.seeds.addLast(seed) }
                    }
                }.filter(stays)
                stream.found += songs
                val fresh = songs.filter(::isNew)
                stream.left += fresh
                if (stream.mix == null) stream.seeds += songs.filter { it.spotifyTrackId.isNotBlank() }.shuffled().take(SEEDS).map { it.spotifyTrackId }
                if (fresh.isNotEmpty() || !stream.opened) return
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "a source of the radio failed: ${error.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "SpotishitRadio"

        /** Songs that are given at a time, and the fewest that a source has left before it is asked for more. */
        const val PART = 40
        const val FEW = 12

        /** How many of its songs a source goes on with at a time. */
        private const val SEEDS = 3

        private fun mayPlay(song: SongsModel): Boolean = AppContext.get()?.let { Tune.neverPlays(it, song) } != true

        /** The songs of the radio of [source], beginning with the song itself. The listener chose the source, whoever made it. */
        private suspend fun songsOfSource(source: RadioSource, repository: AppRepository): List<SongsModel> {
            val app = AppContext.get() ?: return emptyList()
            val seed = source.seed
            if (seed?.kind == RadioSeed.Kind.SONG) {
                val alike = Offered.songs(app, repository.provideRecommendations(listOf(seed.id)), asItIs = true)
                val own = if (alike.isEmpty()) null else CatalogReads.song(seed.id)
                return listOfNotNull(own) + alike
            }
            val list = if (seed == null) source.id.takeIf { source.isList } else CatalogRadio.find(app, seed)
            if (list == null || !SpotifyTokenProvider.ensurePublicCatalogToken(app)) return emptyList()
            val tracks = Spotify.playlistTracks(list).getOrNull()?.items.orEmpty().mapNotNull { it.track }.filter { it.id.isNotBlank() }
            return HiddenSongs.without(HiddenSongs.playlist(list), Offered.of(app, tracks, asItIs = true).map { it.toSongModel(app) })
        }

        private suspend fun songsLike(trackId: String, repository: AppRepository): List<SongsModel> {
            val found = repository.provideRecommendations(listOf(trackId))
            return AppContext.get()?.let { Offered.songs(it, found) } ?: found
        }
    }
}
