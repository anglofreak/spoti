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

package com.metrolist.spotify

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Reads the answers of the genre and tag services, built here as the services send them. */
class SpotifyTagsTest {
    private fun m(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()

    private val first = "3zOYmiNOuyDL0ClxJcEJ0T"
    private val second = "4HCOHRCSQelz2GPX8iTamO"

    @Test
    fun genresKeepTheirOrderAndTag() {
        val answer = """{"contentFilters":[{"title":"Glücklich","query":"tags contains happy"},
            {"title":"Dance Pop","query":"tags contains dance pop"},{"title":"New","query":"added after 5"}]}"""
        assertEquals(
            listOf(SpotifyTags.Filter("Glücklich", "happy"), SpotifyTags.Filter("Dance Pop", "dance pop")),
            SpotifyTags.parseFilters(answer),
        )
    }

    @Test
    fun anAnswerWithoutContentOffersNoGenres() {
        assertEquals(emptyList<SpotifyTags.Filter>(), SpotifyTags.parseFilters(""))
        assertEquals(emptyList<SpotifyTags.Filter>(), SpotifyTags.parseFilters("{}"))
    }

    @Test
    fun aRequestAsksForTheDescriptorsOfEverySong() {
        val expected = m {
            for (id in listOf(first, second)) {
                bytes(2, m { string(1, "spotify:track:$id"); bytes(2, byteArrayOf(0x08, 0x06)) })
            }
        }
        assertArrayEquals(expected, ExtendedMetadata.body(listOf("spotify:track:$first", "spotify:track:$second"), ExtendedMetadata.TRACK_DESCRIPTOR))
    }

    @Test
    fun chapterNamesAreReadByAddress() {
        fun chapter(id: String, name: String?) = m {
            bytes(1, m { varint(1, if (name == null) 404 else 200) })
            string(2, "spotify:podcast-chapter:$id")
            if (name != null) {
                bytes(3, m {
                    string(1, "type.googleapis.com/spotify.identitytrait.IdentityTrait")
                    bytes(2, m { string(1, "Chapter"); string(2, name); string(3, "About it") })
                })
            }
        }
        val answer = m {
            bytes(2, m {
                varint(2, ExtendedMetadata.IDENTITY)
                bytes(3, chapter(first, "Décryptage du programme 2027"))
                bytes(3, chapter(second, null))
            })
        }
        assertEquals(mapOf("spotify:podcast-chapter:$first" to "Décryptage du programme 2027"), PodcastCatalog.namesIn(answer))
        assertEquals(emptyMap<String, String>(), PodcastCatalog.namesIn(ByteArray(0)))
    }

    @Test
    fun tagsAreReadPerSong() {
        fun entity(id: String, vararg tags: String) = m {
            bytes(1, m { varint(1, 200) })
            string(2, "spotify:track:$id")
            bytes(3, m {
                string(1, "type.googleapis.com/spotify.descriptorextension.ExtensionDescriptorData")
                bytes(2, m { tags.forEach { tag -> bytes(1, m { string(1, tag); varint(3, 1); string(5, "translated") }) } })
            })
        }
        val answer = m {
            bytes(1, m {})
            bytes(2, m {
                bytes(1, m { varint(2, 3600) })
                varint(2, 6)
                bytes(3, entity(first, "pop", "dance pop"))
                bytes(3, entity(second))
            })
        }
        assertEquals(mapOf(first to listOf("pop", "dance pop"), second to emptyList()), SpotifyTags.parseTags(answer))
    }
}
