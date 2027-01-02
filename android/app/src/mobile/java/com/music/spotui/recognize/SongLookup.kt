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
package com.music.spotui.recognize

/** A song as a [SongLookup] names it. [cover] is the address of its picture; everything but the title may be empty. */
data class NamedSong(
    val title: String,
    val artist: String,
    val album: String = "",
    val isrc: String = "",
    val cover: String = "",
)

/** What a [SongLookup] answers. */
sealed interface LookupAnswer {
    data class Match(val song: NamedSong) : LookupAnswer

    data object NoMatch : LookupAnswer

    data class Failed(val why: Why) : LookupAnswer

    enum class Why {
        /** The service asks for a pause. */
        TOO_MANY,

        /** The service answered with an error. */
        SERVICE,

        /** There was no connection to the service. */
        UNREACHABLE,
    }
}

/**
 * A service that says which song an audio fingerprint belongs to. The page of the phone and the
 * watch app both ask [service], so this is the one place where another one is put in.
 */
fun interface SongLookup {
    /**
     * Asks for the song of the fingerprint [uri] (see RecognitionSignature.uri), which was made from
     * [sampleMs] of sound. Blocking; not for the main thread.
     */
    fun ask(uri: String, sampleMs: Long): LookupAnswer

    companion object {
        /** The service that answers. */
        val service: SongLookup get() = TagService
    }
}
