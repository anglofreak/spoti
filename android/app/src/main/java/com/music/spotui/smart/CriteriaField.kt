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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/fields.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import java.util.Locale

/** What a smart playlist can ask about a song. [key] is the name in the JSON form, in lower case. */
enum class CriteriaField(
    val key: String,
    val kind: Kind,
    /** Whether a song can be without a value, so that isMissing and isPresent can be asked. */
    val nullable: Boolean = false,
) {
    TITLE("title", Kind.TEXT),
    ARTIST("artist", Kind.VALUES, nullable = true),
    ALBUM("album", Kind.TEXT, nullable = true),
    LOVED("loved", Kind.FLAG),
    DATE_LOVED("dateloved", Kind.TIME, nullable = true),
    DATE_ADDED("dateadded", Kind.TIME, nullable = true),
    PLAY_COUNT("playcount", Kind.NUMBER),
    LAST_PLAYED("lastplayed", Kind.TIME, nullable = true),
    DURATION("duration", Kind.NUMBER, nullable = true),
    BPM("bpm", Kind.NUMBER, nullable = true),

    /** A value for sorting only: a new order for each seed. */
    RANDOM("random", Kind.TEXT),

    // The fields below are Spotishit's own.

    /** The listener's own tags of a song. */
    TAG("tag", Kind.VALUES, nullable = true),
    /** The seconds for which a song was heard. */
    PLAY_TIME("playtime", Kind.NUMBER),
    /** Whether a song was ever played; sorts songs without a last play before or behind the others. */
    HEARD("heard", Kind.FLAG),
    EXPLICIT("explicit", Kind.FLAG),
    DOWNLOADED("downloaded", Kind.FLAG),
    /** Whether a song is a file of the phone. */
    ON_PHONE("onphone", Kind.FLAG),
    ;

    enum class Kind {
        TEXT,
        NUMBER,
        FLAG,
        /** A moment. A date without an hour is the start of its day. */
        TIME,
        /** Any number of texts, of which one has to match. */
        VALUES,
    }

    companion object {
        private val byKey = entries.associateBy { it.key }

        /** The field called [name] in upper or lower case, or null. */
        fun lookup(name: String): CriteriaField? = byKey[name.lowercase(Locale.ROOT)]
    }
}

/** What is known of one song. [id] stands for the recording; a value that is null is not known. */
class SongFacts(
    val id: String,
    val title: String,
    /** The names of the artists and, where there are several, the whole credit. */
    val artists: List<String> = emptyList(),
    val album: String? = null,
    /** The place of the song on its album, for sorting by album. */
    val albumPlace: Int = 0,
    val loved: Boolean = false,
    val lovedAt: Long? = null,
    val addedAt: Long? = null,
    val plays: Int = 0,
    val playedMs: Long = 0,
    val lastPlayed: Long? = null,
    val tags: Collection<String> = emptyList(),
    /** Those of the playlists named in the rules that hold the song. */
    val playlists: Collection<String> = emptyList(),
    val downloaded: Boolean = false,
    val onPhone: Boolean = false,
    val durationMs: Long? = null,
    val bpm: Double? = null,
    val explicit: Boolean = false,
) {
    internal fun text(field: CriteriaField): String? = when (field) {
        CriteriaField.TITLE -> title
        CriteriaField.ALBUM -> album?.ifEmpty { null }
        CriteriaField.ARTIST -> artists.lastOrNull()
        CriteriaField.TAG -> tags.minWithOrNull(String.CASE_INSENSITIVE_ORDER)
        else -> null
    }

    internal fun number(field: CriteriaField): Double? = when (field) {
        CriteriaField.PLAY_COUNT -> plays.toDouble()
        CriteriaField.PLAY_TIME -> playedMs / 1000.0
        CriteriaField.DURATION -> durationMs?.let { it / 1000.0 }
        CriteriaField.BPM -> bpm
        CriteriaField.DATE_LOVED -> lovedAt?.toDouble()
        CriteriaField.DATE_ADDED -> addedAt?.toDouble()
        CriteriaField.LAST_PLAYED -> lastPlayed?.toDouble()
        CriteriaField.LOVED -> flag(loved)
        CriteriaField.HEARD -> flag(lastPlayed != null)
        CriteriaField.EXPLICIT -> flag(explicit)
        CriteriaField.DOWNLOADED -> flag(downloaded)
        CriteriaField.ON_PHONE -> flag(onPhone)
        else -> null
    }

    internal fun values(field: CriteriaField): Collection<String> = if (field == CriteriaField.TAG) tags else artists

    private fun flag(on: Boolean) = if (on) 1.0 else 0.0
}
