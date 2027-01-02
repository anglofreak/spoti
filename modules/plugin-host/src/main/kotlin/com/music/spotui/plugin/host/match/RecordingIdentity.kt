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
package com.music.spotui.plugin.host.match

import android.os.Bundle
import com.music.spotui.plugin.api.v1.TrackDescriptor

/**
 * Judges whether the recording a source found can be the requested track, from the title and
 * artists the source reports for it.
 *
 * Every source that searches by title and artist does its own matching. The host applies this
 * check to all of them, because some were written elsewhere and it only sees what they report. It
 * therefore refuses a result only when its own title or artists say that it is another recording;
 * anything the host cannot tell is left to the source.
 */
object RecordingIdentity {

    /**
     * What is known of a recording. Entries of [artists] may hold several names joined with ", ".
     * [explicit] is null when the source or caller does not state whether the recording is explicit.
     */
    data class Recording(
        val title: String,
        val artists: List<String>,
        val isrc: String? = null,
        val album: String? = null,
        val explicit: Boolean? = null,
    )

    /**
     * TrackDescriptor extra that says whether the other explicit state may be returned when a source
     * has nothing else. The host sets it to true on a last-resort pass and for a track whose state is
     * not known for certain, and to false for a source it names itself. Without it, a source that the
     * listener chose for the track may return the other one.
     */
    const val EXTRA_ALLOW_EXPLICIT_MISMATCH: String = "spotishit.match.allow_explicit_mismatch"

    /** MatchResult extra carrying the matched recording's known explicit state; omitted when unknown. */
    const val EXTRA_MATCHED_EXPLICIT: String = "spotishit.match.explicit"

    /** MatchResult or StreamResult extra set when a source declined solely because only the other explicit state existed. */
    const val EXTRA_EXPLICIT_MISMATCH: String = "spotishit.match.explicit_mismatch"

    /** Error message marker recognised by the host as a clean/explicit decline rather than a missing track. */
    const val EXPLICIT_MISMATCH_MARKER: String = "explicit mismatch"

    /** TrackDescriptor extra that marks `explicitTrack` as the catalogue's own statement, also when it is false. */
    private const val EXTRA_EXPLICIT_STATED: String = "spotishit.match.explicit_stated"

    /** TrackDescriptor extra set beside [EXTRA_ALLOW_EXPLICIT_MISMATCH] by [forSource]. */
    private const val EXTRA_EXPLICIT_UNKNOWN: String = "spotishit.match.explicit_unknown"

    /**
     * [track] after the catalogue stated whether it is [explicit]. A source that was allowed to
     * return either only because that was not known (see [forSource]) then looks for that one.
     */
    fun stating(track: TrackDescriptor, explicit: Boolean): TrackDescriptor {
        val extras = Bundle(track.extras).apply {
            putBoolean(EXTRA_EXPLICIT_STATED, true)
            if (getBoolean(EXTRA_EXPLICIT_UNKNOWN, false)) {
                remove(EXTRA_EXPLICIT_UNKNOWN)
                putBoolean(EXTRA_ALLOW_EXPLICIT_MISMATCH, false)
            }
        }
        return track.copy(explicitTrack = explicit, extras = extras)
    }

    /**
     * Whether [track] is explicit, or null when that is not known: a track that is described as not
     * explicit may only have been described without the flag.
     */
    fun statedExplicit(track: TrackDescriptor): Boolean? =
        track.explicitTrack.takeIf { it || track.extras.getBoolean(EXTRA_EXPLICIT_STATED, false) }

    /** Whether a source may answer a request for [track] with the other explicit state. */
    fun allowsOtherVersion(track: TrackDescriptor): Boolean =
        track.extras.getBoolean(EXTRA_ALLOW_EXPLICIT_MISMATCH, track.pinned)

    /** [track] with [EXTRA_ALLOW_EXPLICIT_MISMATCH] set to [allowed]. */
    fun allowingOtherVersion(track: TrackDescriptor, allowed: Boolean): TrackDescriptor =
        track.copy(extras = Bundle(track.extras).apply { putBoolean(EXTRA_ALLOW_EXPLICIT_MISMATCH, allowed) })

    /**
     * [track] as a source is asked for it. When its explicit state is not known, the source may
     * return either; the host then judges the answer. The permission is always stated, because a
     * source that finds none leaves that judgement to the host.
     */
    fun forSource(track: TrackDescriptor): TrackDescriptor {
        val allowed = allowsOtherVersion(track)
        if (statedExplicit(track) != null || allowed) return allowingOtherVersion(track, allowed)
        return allowingOtherVersion(track, true).apply { extras.putBoolean(EXTRA_EXPLICIT_UNKNOWN, true) }
    }

    /** True when [message] reports a decline due to differing explicit state. */
    fun isExplicitMismatchMessage(message: String?): Boolean =
        message?.contains(EXPLICIT_MISMATCH_MARKER, ignoreCase = true) == true

    /**
     * Why [found] has the wrong explicit state for [wanted], or null when they agree, either
     * side's explicit state is unknown, or an equal ISRC proves the same recording.
     */
    fun explicitMismatch(wanted: Recording, found: Recording): String? {
        if (!wanted.isrc.isNullOrBlank() && wanted.isrc.equals(found.isrc, ignoreCase = true)) return null
        val wantExplicit = wanted.explicit ?: return null
        val haveExplicit = when {
            VersionWords.isCleanVersion(found.title, wanted.title) -> false
            else -> found.explicit
        } ?: return null
        if (wantExplicit == haveExplicit) return null
        return if (wantExplicit) "it is the clean version" else "it is the explicit version"
    }

    /**
     * Why [found] is another recording than [wanted], or null when nothing says so.
     *
     * - An ISRC that is equal on both sides settles that it is the same recording.
     * - A word in the result's title that marks another version (see [VersionWords]), or a named
     *   version ("Twin Version"), is refused when the track's title does not carry it. A different
     *   cut of the same performance, such as a radio edit, is left to the source. So is a language
     *   that only one of the titles names; two different languages are two recordings.
     * - A known explicit state that differs from [wanted]'s (from metadata or a clean/edited title
     *   suffix) is refused unless [allowExplicitMismatch] is set.
     * - The result's artists must include one of the track's artists, also in another spelling (see
     *   [Spelling]), or its title must name one, as uploads often do. Names written in different
     *   scripts pass, because a stage name need not be spelled like the name in the other script.
     *
     * [complete] states that [found] is the full catalogue entry of a source that knows no ISRC.
     * Then the track's own version and the guests its title names must appear in the entry too, and
     * every performer the entry lists must be known from the track: an uploader's own version often
     * names the original artist first and the uploader second.
     */
    fun mismatch(
        wanted: Recording,
        found: Recording,
        complete: Boolean = false,
        allowExplicitMismatch: Boolean = false,
    ): String? {
        if (!wanted.isrc.isNullOrBlank() && wanted.isrc.equals(found.isrc, ignoreCase = true)) return null

        val wantedText = " ${VersionWords.fold(wanted.title)} "
        val foundText = " ${VersionWords.fold(found.title)} "
        val wantedNames = names(wanted.artists)
        val marks = VersionWords.compare(wanted.title, found.title, wantedNames)
        val added = marks.found - marks.wanted
        if (added.isNotEmpty()) return "its title marks another version (${added.joinToString()})"
        versionNames(found.title).firstOrNull { " $it " !in wantedText }?.let { return "it is the $it version" }
        if (VersionWords.languagesDiffer(titles(wanted), titles(found))) return "it is the version in another language"
        if (!allowExplicitMismatch) {
            explicitMismatch(wanted, found)?.let { return it }
        }
        if (complete) {
            missing(wanted, found)?.let { return it }
        }

        val expected = wantedNames.filter { VersionWords.fold(it).isNotEmpty() }
        val performers = names(found.artists).filter { VersionWords.fold(it).isNotEmpty() }
        if (expected.isEmpty() || performers.isEmpty()) return null
        // Performers the track does not name, among those whose names can be compared at all.
        val strangers = performers.filter { performer ->
            expected.none { isSameName(it, performer) } && expected.any { sameScript(it, performer) }
        }
        val credited = expected.any { name -> performers.any { isSameName(name, it) } || " ${VersionWords.fold(name)} " in foundText }
        return when {
            !credited && strangers.size == performers.size -> "its artist is ${found.artists.joinToString()}"
            complete -> strangers.firstOrNull { " ${VersionWords.fold(it)} " !in wantedText }?.let { "it lists another performer ($it)" }
            else -> null
        }
    }

    /**
     * What the title of [wanted] states that the entry [found] does not carry, or null when
     * nothing is missing: its kind of version, its named version, or the guests on it. Of several
     * named versions, as in "(10 Minute Version) (Taylor's Version)", one is enough with [oneName].
     */
    fun missing(wanted: Recording, found: Recording, oneName: Boolean = false): String? {
        val entry = " ${VersionWords.fold(found.title)} ${VersionWords.fold(found.album.orEmpty())} "
        val marks = VersionWords.compare(wanted.title, found.title, names(wanted.artists)).wanted
        if (marks.isNotEmpty() && marks.none { it in VersionWords.of(entry) }) return "it is not marked as ${marks.joinToString()}"
        val (stated, unstated) = versionNames(wanted.title).partition { " $it " in entry }
        if (unstated.isNotEmpty() && !(oneName && stated.isNotEmpty())) return "it is not the ${unstated.first()} version"
        val credits = entry + VersionWords.fold(found.artists.joinToString(" ")) + " "
        val guests = guests(wanted.title)
        return guests.firstOrNull()?.takeIf { guests.none { " $it " in credits } }?.let { "it is without $it" }
    }

    private fun titles(recording: Recording): List<String> = listOfNotNull(recording.title, recording.album)

    /** True when [name] is the name of [artist], perhaps in another spelling or script. */
    fun isSameName(artist: String, name: String): Boolean = VersionWords.isNameOf(artist, name) || Spelling.alike(artist, name)

    private fun names(artists: List<String>): List<String> =
        artists.flatMap { it.split(", ", "、") }
            .map { it.replace(VersionWords.BRACKETED, " ").trim() }
            .filter { it.isNotEmpty() }

    /** The names of the versions a title states, such as "twin" for "Cupid - Twin Ver.". */
    private fun versionNames(title: String): List<String> {
        val suffixes = VersionWords.BRACKETED.findAll(title).map { it.value } +
            title.replace(VersionWords.BRACKETED, " ").split(VersionWords.DASH).drop(1)
        return suffixes.mapNotNull { suffix ->
            val text = VersionWords.fold(suffix)
            NAMED_VERSION.matchEntire(text)?.groupValues?.get(1)
                ?.takeIf { !UNNAMED.matches(it) && (VersionWords.of(text) - VersionWords.CUTS).isEmpty() }
        }.toList()
    }

    /** The folded names of the guests a title states, as in "Stay (with Justin Bieber)". */
    private fun guests(title: String): List<String> {
        val clause = FEATURE.find(title)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return emptyList()
        return clause.split(NAME_SEPARATOR).map(VersionWords::fold).filter { it.isNotEmpty() }
    }

    /** True when both names have letters of the same script. */
    private fun sameScript(a: String, b: String): Boolean = scripts(a).any { it in scripts(b) }

    private fun scripts(text: String): Set<Character.UnicodeScript> =
        text.filter { it.isLetter() }.map { Character.UnicodeScript.of(it.code) }.toSet()

    private val FEATURE = Regex(
        "[(\\[]\\s*(?:feat|ft|featuring|with)\\b\\.?([^)\\]]*)[)\\]]|\\s(?:feat|ft|featuring)\\b\\.?\\s+(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val NAME_SEPARATOR = Regex(",|&|\\sand\\s", RegexOption.IGNORE_CASE)
    private val NAMED_VERSION = Regex("(.+) (?:version|ver)")

    /** Version names that say nothing about the recording (clean/edited is handled by [explicitMismatch]). */
    private val UNNAMED = Regex(
        "(?:(?:\\d{4}|the|full|full length|album|single|original|explicit|clean|edited|censored|radio|main|lp|studio|mono|stereo|standard|" +
            "official|hd|hq|mv|video|music|lyric|lyrics|audio|remaster|remastered|short|long|international|" +
            "us|uk|film|movie|soundtrack|tv|performance|dance|practice|choreography)(?: |$))+",
    )
}
