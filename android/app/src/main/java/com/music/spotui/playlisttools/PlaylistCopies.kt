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
package com.music.spotui.playlisttools

import com.music.spotui.additions.AdditionRows
import com.music.spotui.additions.additionKey
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.ShuffleRules
import com.music.spotui.playlistedit.PlaylistEdit
import java.util.Collections
import java.util.IdentityHashMap

/** A row of a playlist that is another copy of [original], which stands in the same playlist and stays. */
internal data class SongCopy(val row: Int, val song: SongsModel, val original: SongsModel)

/**
 * Which of the [of] rows with the song [id] go from a playlist: those at [goes], counted from 0. When all of them
 * go, that is because the song [instead] is another copy of it, or a song added on this phone when that is empty.
 */
internal data class CopyRule(val id: String, val of: Int, val goes: Set<Int>, val instead: String) {
    /** How many of the rows stay. */
    val keep: Int get() = of - goes.size
}

/** Finds the songs that a playlist holds more than once, and says which rows go. */
internal object PlaylistCopies {
    /**
     * The rows of [songs], a playlist in its own order, that hold another copy of a song. What a copy is says
     * [ShuffleRules.withoutCopies]. The first copy stays, before all one that can still be played.
     */
    fun find(songs: List<SongsModel>): List<SongCopy> {
        val named = songs.filter { it.title.isNotBlank() && it.additionKey.isNotBlank() }
        val stay = ShuffleRules.withoutCopies(named, named.filterNot(AdditionRows::isGone))
        if (stay.size == named.size) return emptyList()
        val staying = Collections.newSetFromMap(IdentityHashMap<SongsModel, Boolean>(stay.size * 2)).apply { addAll(stay) }
        val byKey = stay.associateBy { it.additionKey }
        val byTitle = stay.groupBy(::titleOf)
        return songs.mapIndexedNotNull { row, song ->
            // Equal rows can be one object, which stays only where it stands first.
            if (song.title.isBlank() || song.additionKey.isBlank() || staying.remove(song)) return@mapIndexedNotNull null
            // The number that stands for a song could be that of another one, so the copy that stays is named.
            val original = byKey[song.additionKey] ?: byTitle[titleOf(song)]?.firstOrNull { ShuffleRules.sameSong(it, song) }
            original?.let { SongCopy(row, song, it) }
        }
    }

    private fun titleOf(song: SongsModel) = song.title.trim().lowercase()

    /**
     * What is to be done to [songs], the rows of a playlist as its service lists them, so that the rows [chosen] of
     * [find] go. [added] are the keys of songs that were added on this phone.
     */
    fun rules(songs: List<SongsModel>, chosen: List<SongCopy>, added: Set<String> = emptySet()): List<CopyRule> {
        val rows = songs.indices.groupBy { PlaylistEdit.listedId(songs[it]) }
        return chosen.groupBy { PlaylistEdit.listedId(it.song) }.mapNotNull { (id, copies) ->
            val listed = rows[id].orEmpty()
            val goes = copies.map { listed.indexOf(it.row) }.filterTo(HashSet()) { it >= 0 }
            if (id.isEmpty() || goes.isEmpty()) return@mapNotNull null
            val original = copies.first().original
            CopyRule(id, listed.size, goes, if (original.additionKey in added) "" else PlaylistEdit.listedId(original))
        }
    }

    /**
     * The places in [ids], the songs of a playlist in its order, whose rows go by [rules]. When a song has not as
     * many rows as before, because the playlist was changed meanwhile, its first ones stay. A song whose other copy
     * is no longer there stays as well, so none is lost. Applied to what is left it finds nothing more.
     */
    fun places(ids: List<String>, rules: List<CopyRule>): Set<Int> {
        if (rules.isEmpty()) return emptySet()
        val rows = ids.indices.groupBy(ids::get)
        return rules.flatMapTo(HashSet()) { rule ->
            val listed = rows[rule.id].orEmpty()
            val otherIsThere = rule.instead.isEmpty() || rule.instead != rule.id && rule.instead in rows
            when {
                rule.keep == 0 && !otherIsThere -> emptyList()
                listed.size == rule.of -> rule.goes.map(listed::get)
                else -> listed.drop(rule.keep)
            }
        }
    }

    /** [songs] without the rows that go by [rules]. */
    fun without(songs: List<SongsModel>, rules: List<CopyRule>): List<SongsModel> {
        val places = places(songs.map(PlaylistEdit::listedId), rules)
        return if (places.isEmpty()) songs else songs.filterIndexed { place, _ -> place !in places }
    }
}
