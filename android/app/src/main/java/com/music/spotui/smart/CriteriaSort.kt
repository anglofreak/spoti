/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from Navidrome
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/sort.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import java.util.Locale

/** A field that a list is sorted by. */
data class SortField(val field: CriteriaField, val descending: Boolean = false)

/** The order that the criteria ask for. Names of fields that do not exist are left out; without any other it is the title. */
fun Criteria.sortFields(): List<SortField> {
    val turned = order.trim().lowercase(Locale.ROOT) == "desc"
    val fields = sort.split(',').mapNotNull { part ->
        val name = part.trim()
        val down = name.startsWith('-')
        val field = CriteriaField.lookup(if (down || name.startsWith('+')) name.substring(1).trim() else name)
        field?.let { SortField(it, down != turned) }
    }
    return fields.ifEmpty { listOf(SortField(CriteriaField.TITLE)) }
}

/**
 * Sorts songs by several fields. A song without a value stands behind the others in both directions.
 * Songs of one album stay in the order of the album. [seed] makes a random order repeatable: the same
 * seed gives the same order.
 */
internal class CriteriaSort(private val fields: List<SortField>, private val seed: String) {
    private class Row(val song: SongFacts, val keys: Array<Comparable<Any>?>)

    fun sorted(songs: List<SongFacts>): List<SongFacts> {
        // The places on the album come after every field that was asked for, so a later field still breaks ties.
        val album = fields.firstOrNull { it.field == CriteriaField.ALBUM }
        val down = BooleanArray(fields.size + if (album != null) 1 else 0) { fields.getOrElse(it) { album!! }.descending }
        val rows = songs.map { song ->
            Row(song, Array(down.size) { if (it < fields.size) key(song, fields[it].field) else comparable(song.albumPlace) })
        }
        return rows.sortedWith { a, b -> compare(a.keys, b.keys, down) }.map { it.song }
    }

    private fun compare(a: Array<Comparable<Any>?>, b: Array<Comparable<Any>?>, down: BooleanArray): Int {
        for (index in down.indices) {
            val left = a[index]
            val right = b[index]
            val order = when {
                left == null || right == null -> (left == null).compareTo(right == null)
                down[index] -> right.compareTo(left)
                else -> left.compareTo(right)
            }
            if (order != 0) return order
        }
        return 0
    }

    private fun key(song: SongFacts, field: CriteriaField): Comparable<Any>? = when {
        field == CriteriaField.RANDOM -> comparable(shuffled(song.id))
        field.kind == CriteriaField.Kind.TEXT || field.kind == CriteriaField.Kind.VALUES ->
            song.text(field)?.let { comparable(CriteriaMatcher.fold(field, it)) }
        else -> song.number(field)?.let { comparable(it) }
    }

    /** Values of one field are all of one type, so they can be compared with each other. */
    @Suppress("UNCHECKED_CAST")
    private fun comparable(value: Comparable<*>): Comparable<Any> = value as Comparable<Any>

    /** A number for [id] that looks random and depends on the seed alone. */
    private fun shuffled(id: String): Long {
        var mixed = seed.hashCode().toLong() shl 32 xor id.hashCode().toLong()
        mixed = (mixed xor (mixed ushr 30)) * -0x40a7b892e31b1a47L
        mixed = (mixed xor (mixed ushr 27)) * -0x6b2fb644ecceee15L
        return mixed xor (mixed ushr 31)
    }
}

/** The songs [matching] in the order of the criteria, and not more than they ask for. */
internal fun Criteria.arrange(matching: List<SongFacts>, seed: String = ""): List<SongFacts> {
    val sorted = CriteriaSort(sortFields(), seed).sorted(matching)
    val most = effectiveLimit(matching.size)
    val page = if (offset > 0) sorted.drop(offset) else sorted
    return if (most > 0) page.take(most) else page
}
