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

package com.music.spotui.stream

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Who made a song: its artists, and everyone named in its credits. Asked for when a listener opens one of the lists. */
object SongPeople {
    /** An artist of a song. [image] is empty as long as the picture is not known. */
    data class Artist(val id: String, val name: String, val image: String)

    /** Someone who worked on a song. [roles] names what they did; [artistId] is empty without a page in the catalog. */
    data class Credit(val name: String, val roles: String, val artistId: String)

    /** The people of one part of the work, such as "Performers". */
    data class Group(val name: String, val people: List<Credit>)

    /** The credits of a song and the companies they come from. */
    data class Credits(val groups: List<Group>, val sources: List<String>)

    /** The artists of the song [trackId] in their order, or null when they could not be read. */
    suspend fun artists(trackId: String): List<Artist>? = read {
        PlaybackArtistsData.load(trackId).map { Artist(it.id, it.name, it.image) }.ifEmpty { null }
    }

    /** The address of the picture of [artist], or an empty text when there is none. */
    suspend fun picture(artist: Artist): String = artist.image.ifEmpty {
        read {
            val entry = PlaybackArtistsData.Entry(artist.id, artist.name, "")
            PlaybackArtistsData.portrait(entry)
            entry.image
        }.orEmpty()
    }

    /** The credits of the song [trackId], or null when they could not be read. */
    suspend fun credits(trackId: String): Credits? = read {
        PlaybackTrackInfo.find(trackId)?.let { info ->
            Credits(
                groups = info.groups.map { group ->
                    Group(group.name, group.people.map { Credit(it.name, it.role.replace(", ", " • "), it.artistId) })
                },
                sources = info.sources.toList(),
            )
        }
    }

    private suspend fun <T> read(block: () -> T?): T? = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
