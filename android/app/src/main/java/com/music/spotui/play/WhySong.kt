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

import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.stream.CatalogReads
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * One reason why the app put a song into the queue: the [rule] that found it, and the name and the
 * catalog address of the song, artist or list in it. An empty name is looked up when it is shown.
 */
@Serializable
data class Reason(val rule: String, val name: String = "", val uri: String = "") {
    companion object {
        /** From the radio of a song, an artist or an album. */
        const val RADIO = "radio"

        /** By an artist whom the listener plays often; the address is that of a song of the artist. */
        const val OFTEN = "often"

        /** The catalog recommends it for a song, or for an artist. */
        const val LIKE = "like"

        /** From a list of the listener. */
        const val IN = "in"

        /** Not played since the time in [name], in milliseconds. */
        const val AWAY = "away"

        /** The DJ's own words. */
        const val SAYS = "says"

        /** The rules that can be put into words; a queue kept by a later version can have others. */
        internal val RULES = setOf(RADIO, OFTEN, LIKE, IN, AWAY, SAYS)

        /** From two months on it is worth a word that a song was not played. */
        const val LONG_AWAY_MS = 61L * 24 * 3_600_000

        @JvmStatic
        fun like(title: String, trackId: String) = Reason(LIKE, title, trackUri(trackId))

        @JvmStatic
        fun radio(title: String, trackId: String) = Reason(RADIO, title, trackUri(trackId))

        private fun trackUri(id: String) = if (id.isBlank()) "" else "spotify:track:$id"
    }
}

/** A [Reason] as it is shown: a [text] and the [name] in it, which opens [uri] when there is one. */
data class ReasonLine(val rule: String, val text: String, val name: String = "", val uri: String = "")

/** The reasons of a stored queue: each reason once, and for the song of each id the places of its own. */
@Serializable
class KeptReasons(val all: List<Reason> = emptyList(), val of: Map<Int, List<Int>> = emptyMap()) {
    fun unpacked(): Map<Int, List<Reason>> =
        of.mapValues { (_, places) -> places.mapNotNull(all::getOrNull).filter { it.rule in Reason.RULES } }.filterValues { it.isNotEmpty() }

    companion object {
        /** Those of [reasons] that belong to a song of [queue], or null when there are none. */
        fun of(reasons: Map<Int, List<Reason>>, queue: List<SongsModel>): KeptReasons? {
            if (reasons.isEmpty()) return null
            val all = LinkedHashMap<Reason, Int>()
            val of = LinkedHashMap<Int, List<Int>>()
            for (song in queue) of[song.id] = (reasons[song.id] ?: continue).map { all.getOrPut(it) { all.size } }
            return if (of.isEmpty()) null else KeptReasons(all.keys.toList(), of)
        }
    }
}

/**
 * Why a song that the listener did not choose is in the queue. Only what the app knew when it chose
 * the song counts. Reasons stay with the queue and end with it; they are neither part of the listening
 * history nor sent anywhere.
 */
object WhySong {
    /** The reasons of [song] in the queue of [state]; empty when the listener chose it, or when nothing certain is known. */
    fun of(state: CurrentSongState?, song: SongsModel?): List<Reason> {
        if (state == null || song == null || song.spotifyTrackId.isBlank()) return emptyList()
        val current = song.id == state.songId.value
        if (current && PlaybackQueue.playsAdded(state)) return emptyList()
        if (!current && PlaybackQueue.snapshot(state).pending.any { it.song.id == song.id }) return emptyList()
        state.reasonsOf(song.id).takeIf { it.isNotEmpty() }?.let { return it }
        val list = state.startedFrom
        return if (OfferedQueue.isRadio(list) && !state.isRecommended(song.id)) listOf(Reason(Reason.RADIO, uri = "$PLAYLIST${list?.id}")) else emptyList()
    }

    private const val PLAYLIST = "spotify:playlist:"
    internal const val MONTH_MS = 30.44 * 24 * 3_600_000

    /**
     * [reasons] of [song] in words, at most two lines. Names that are missing are looked up. A reason whose name
     * is not found is left out while there is another one; without any only the kind is said.
     */
    suspend fun inWords(
        reasons: List<Reason>,
        song: SongsModel,
        now: Long = System.currentTimeMillis(),
        nameOf: suspend (Reason) -> Reason? = ::found,
    ): List<ReasonLine> {
        val said = reasons.mapNotNull { reason ->
            when (reason.rule) {
                Reason.SAYS -> reason.name.takeIf { it.isNotBlank() }?.let { ReasonLine(reason.rule, Lang.t(it)) }
                Reason.AWAY -> {
                    val months = ((now - (reason.name.toLongOrNull() ?: now)) / MONTH_MS).toInt()
                    if (months < 2) null else ReasonLine(reason.rule, Lang.format("Not played for {} months", months))
                }
                else -> {
                    val text = TEXTS[reason.rule] ?: return@mapNotNull null
                    // The name of a playlist is not what its radio was made from.
                    val whole = if (reason.name.isNotBlank()) reason else nameOf(reason)
                    whole?.takeIf { it.name.isNotBlank() }?.let { ReasonLine(it.rule, Lang.format(text, it.name), it.name, it.uri) }
                }
            }
        }
        if (said.isEmpty()) return reasons.firstNotNullOfOrNull { PLAIN[it.rule] }?.let { listOf(ReasonLine("", Lang.t(it))) }.orEmpty()
        // That a song is in its own radio says nothing while there is another reason.
        return said.filterNot { it.rule == Reason.RADIO && it.uri == "spotify:track:${song.spotifyTrackId}" }.ifEmpty { said }.take(2)
    }

    private val TEXTS = mapOf(
        Reason.RADIO to "{} Radio",
        Reason.OFTEN to "You play {} often",
        Reason.LIKE to "Similar to {}",
        Reason.IN to "Because it's in {}",
    )

    /** What is true of a song whose names cannot be looked up, as without a connection. */
    private val PLAIN = mapOf(Reason.RADIO to "Radio", Reason.LIKE to "Autoplay")

    /** [reason] with its name, or null when it cannot be found out. */
    private suspend fun found(reason: Reason): Reason? = withContext(Dispatchers.IO) {
        val (kind, id) = reason.uri.removePrefix("spotify:").split(':').takeIf { it.size == 2 } ?: return@withContext null
        when {
            kind == "collection" -> reason.copy(name = Lang.t("Liked Songs"))
            kind == "track" -> CatalogReads.track(id)?.name?.let { reason.copy(name = it) }
            kind == "artist" -> CatalogReads.artist(id)?.name?.let { reason.copy(name = it) }
            kind != "playlist" -> null
            reason.rule == Reason.RADIO -> {
                val seed = CatalogRadio.seedOf(MyApplication.instance, id)
                if (seed != null) Reason(Reason.RADIO, seed.name, "spotify:${seed.kind.type}:${seed.id}")
                else CatalogReads.playlist(id)?.name?.let { Reason(Reason.IN, it, reason.uri) }
            }
            else -> CatalogReads.playlist(id)?.name?.let { reason.copy(name = it) }
        }
    }
}
