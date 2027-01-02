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
package com.music.spotui.karaoke

import androidx.media3.datasource.DataSource

/**
 * How the player reads the songs of extensions that it was given last: the current one and the one
 * after it. A second reader of the same song, such as the sound of a lyric video, can then load a
 * part that the player has not reached, with the same address and headers.
 */
internal object PlayedSources {
    private const val KEPT = 2
    private val sources = LinkedHashMap<String, DataSource.Factory>()

    /** Remembers that the song stored under [key] is read through [source]. */
    fun keep(key: String, source: DataSource.Factory) = synchronized(sources) {
        sources.remove(key)
        sources[key] = source
        while (sources.size > KEPT) sources.remove(sources.keys.first())
    }

    fun of(key: String): DataSource.Factory? = synchronized(sources) { sources[key] }
}
