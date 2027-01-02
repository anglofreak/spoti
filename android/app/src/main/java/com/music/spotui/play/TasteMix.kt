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
import com.music.spotui.MyApplication
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjReelTaste
import com.music.spotui.library.Offered
import com.music.spotui.stream.Lang
import com.music.spotui.ui.repository.AppRepository
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * The songs of "Your mix", an endless list that goes through all the styles the listener usually
 * plays. A song radio stays with the style of one song; this list takes a song of each style in turn.
 *
 * A style is one of the listener's own songs together with the songs that the catalog recommends for
 * it. Songs whose recommendations come from the same artists are one style. A style that has given
 * [SONGS_OF_STYLE] songs makes room for the next one, and one of its songs is asked for its own
 * recommendations later, so the list does not come to an end.
 *
 * [favourites] gives the ids of the listener's songs, the ones that count most first, and [alike] the
 * songs recommended for an id. One object belongs to one started list.
 */
internal class TasteMix(
    private val favourites: suspend () -> List<String>,
    private val alike: suspend (repository: AppRepository, id: String) -> List<SongsModel>,
    private val random: Random = Random.Default,
    private val about: (id: String) -> List<Reason> = { listOf(Reason.radio("", it)) },
) : ListSource {
    private class Style(val seed: String, val artists: Set<String>, val songs: ArrayDeque<SongsModel>, var given: Int = 0)

    private val styles = ArrayList<Style>()

    /** The songs whose styles come next, or null before the first request. */
    private var waiting: ArrayDeque<String>? = null

    override val exhausted: Boolean get() = false

    /** The titles of songs that were given, which can become seeds later. */
    private val titles = HashMap<String, String>()

    /** The song that each of the last answer was recommended for. */
    private val seedOf = HashMap<Int, String>()

    /** The song of the listener that led to it, and that they play its artist often when they do. */
    override fun why(song: SongsModel): List<Reason> {
        val seed = seedOf[song.id] ?: return emptyList()
        return titles[seed]?.let { listOf(Reason.radio(it, seed)) } ?: about(seed)
    }

    /** The next songs, [ROUNDS] of each open style; empty when the catalog does not answer. */
    override suspend fun next(repository: AppRepository, queue: List<SongsModel>): List<SongsModel> {
        val seeds = waiting ?: ArrayDeque(favourites()).also { found ->
            // The song that the listener started the list with brings its own style.
            queue.lastOrNull { it.spotifyTrackId.isNotBlank() }?.let {
                found.addFirst(it.spotifyTrackId)
                titles[it.spotifyTrackId] = it.title
            }
            waiting = found
        }
        openStyles(repository, seeds)
        val fresh = ArrayList<SongsModel>()
        seedOf.clear()
        repeat(ROUNDS) {
            for (style in styles.shuffled(random)) take(style, queue + fresh)?.let { song ->
                fresh += song
                seedOf[song.id] = style.seed
            }
        }
        styles.filter { it.given >= SONGS_OF_STYLE || it.songs.isEmpty() }.forEach { done ->
            styles.remove(done)
            done.songs.randomOrNull(random)?.let {
                seeds.addLast(it.spotifyTrackId)
                titles[it.spotifyTrackId] = it.title
            }
        }
        return fresh
    }

    /** The next song of [style] that [heard] does not hold. */
    private fun take(style: Style, heard: List<SongsModel>): SongsModel? {
        while (true) {
            val song = style.songs.removeFirstOrNull() ?: return null
            if (ListEnd.unheard(listOf(song), heard).isEmpty()) continue
            style.given++
            return song
        }
    }

    /** Asks for the recommendations of [seeds] until [STYLES] different styles are open. */
    private suspend fun openStyles(repository: AppRepository, seeds: ArrayDeque<String>) {
        val doubles = ArrayList<Style>()
        for (attempt in 1..ATTEMPTS) {
            val room = STYLES - styles.size
            if (room <= 0 || seeds.isEmpty()) break
            val asked = List(minOf(room, seeds.size)) { seeds.removeFirst() }
            val answers = coroutineScope { asked.map { id -> async { alike(repository, id) } }.awaitAll() }
            if (answers.all { it.isEmpty() }) {
                // Without a connection nothing answers; the same songs are asked for again later.
                asked.asReversed().forEach(seeds::addFirst)
                break
            }
            for ((seed, songs) in asked.zip(answers)) {
                if (songs.isEmpty()) continue
                val style = Style(seed, songs.mapTo(HashSet()) { PlayHistory.lead(it.singer) }, ArrayDeque(songs.shuffled(random)))
                if (styles.any { it.artists.sharesMuchWith(style.artists) }) doubles += style else styles += style
            }
        }
        // Whoever plays one kind of music only still gets songs from several of its corners.
        while (styles.size < FEWEST_STYLES) styles += doubles.removeFirstOrNull() ?: break
    }

    private fun Set<String>.sharesMuchWith(other: Set<String>): Boolean =
        count { it in other } > SAME_STYLE * minOf(size, other.size)

    companion object {
        private const val TAG = "SpotishitMix"

        /** Styles that are open at the same time, and the fewest to start with. */
        private const val STYLES = 6
        private const val FEWEST_STYLES = 3

        /** Songs that each open style adds at a time, and until another style takes its place. */
        private const val ROUNDS = 2
        private const val SONGS_OF_STYLE = 6

        /** How many times more recommendations are asked for while the styles found are the same ones. */
        private const val ATTEMPTS = 3

        /** Styles that share more than this part of their artists are the same style. */
        private const val SAME_STYLE = 0.35

        /** Songs of the listener that are looked at, and how many of them are put in another order together. */
        private const val MOST_PLAYED = 200
        private const val ORDER_GROUP = 12

        /** The longest the listener's most played songs are waited for. */
        private const val TASTE_TIMEOUT_MS = 6_000L

        /** Names the list; it has no page of its own. */
        const val ROUTE = "mix"

        /** Whether [list] is a mix. */
        @JvmStatic
        fun isMix(list: PhoneList?): Boolean = list?.route == ROUTE

        /** The songs that follow [list], or null when it is not a mix. */
        fun after(list: PhoneList?): TasteMix? {
            if (!isMix(list)) return null
            val first = SongPlayer.currentState()?.queue?.value?.firstOrNull()?.spotifyTrackId
            var taste: DjReelTaste? = null
            val seeds = HashMap<String, List<Reason>>()
            return TasteMix(
                favourites = {
                    taste = runCatching { DjReelTaste.load(MyApplication.instance, TASTE_TIMEOUT_MS) }.getOrNull()
                    favourites(taste, seeds).also { Log.i(TAG, "a mix from ${it.size} songs") }
                },
                alike = { repository, id ->
                    val found = runCatching { repository.provideRecommendations(listOf(id)) }.getOrNull().orEmpty()
                        .filter { taste?.banned(it.spotifyTrackId) != true }
                    // The listener chose the song that the mix begins with, whoever made it.
                    Offered.songs(MyApplication.instance, found, asItIs = id == first)
                },
                about = { id -> seeds[id] ?: listOf(Reason.radio("", id)) },
            )
        }

        /** Plays [song] and lets the listener's mix follow it. */
        fun start(context: Context, song: SongsModel) {
            val state = SongPlayer.currentState() ?: return
            state.replaceQueueByUser(listOf(song))
            state.nameStartedList(PhoneList(Lang.t("Your mix"), ROUTE))
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, context)
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
            ListEnd.topUp(state, context)
        }

        /**
         * The listener's songs, one of each artist: played a lot lately, favourites, played last, liked.
         * [about] receives what can be said of the first two kinds, by the songs.
         */
        private fun favourites(taste: DjReelTaste?, about: MutableMap<String, List<Reason>>): List<String> {
            val latest = taste?.repeatSeeds(MOST_PLAYED).orEmpty()
            val favourite = taste?.favouriteSeeds(MOST_PLAYED).orEmpty()
            for (song in latest + favourite) about[song.id] = listOfNotNull(Reason.radio(song.title, song.id), taste?.often(song))
            val lately = latest.map { it.id to it.artist }
            val always = favourite.map { it.id to it.artist }
            val played = PlayHistory.recentLiked(MOST_PLAYED).asReversed().filter { PlayHistory.weight(it) > 0 }.map { it.sid to it.artist }
            val liked = HomeCache.likedSongs.orEmpty().map { it.spotifyTrackId to it.singer }.shuffled().take(MOST_PLAYED)
            return onePerArtist(woven(lately, always) + played + liked).chunked(ORDER_GROUP).flatMap { it.shuffled() }
        }

        /** The entries of [first] and [second] in turn. */
        internal fun <T> woven(first: List<T>, second: List<T>): List<T> =
            (0 until maxOf(first.size, second.size)).flatMap { listOfNotNull(first.getOrNull(it), second.getOrNull(it)) }

        /** The first id that [songs], pairs of an id and its artists, has for each artist. */
        internal fun onePerArtist(songs: List<Pair<String, String>>): List<String> =
            songs.filter { it.first.isNotBlank() }.distinctBy { PlayHistory.lead(it.second) }.map { it.first }.distinct()
    }
}
