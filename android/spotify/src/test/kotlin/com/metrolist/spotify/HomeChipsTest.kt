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

import com.metrolist.spotify.models.SpotifyHomeChip
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Reads the filter chips of the Home feed, in which a chip can hold others. */
class HomeChipsTest {
    private fun chips(json: String) = HomeCatalog.parseHomeChips(Json.parseToJsonElement(json).jsonArray.map { it.jsonObject })

    @Test
    fun aChipInsideAnotherNamesIt() {
        val read = chips("""[
            {"id":"music-chip","label":{"transformedLabel":"Music"},"subChips":[
                {"id":"music-following-chip","label":{"transformedLabel":"Following"},"subChips":[]}]},
            {"id":"podcasts-chip","label":{"transformedLabel":"Podcasts"}}]""")
        assertEquals(
            listOf(
                SpotifyHomeChip("music-chip", "Music"),
                SpotifyHomeChip("music-following-chip", "Following", parent = "music-chip"),
                SpotifyHomeChip("podcasts-chip", "Podcasts"),
            ),
            read,
        )
    }

    @Test
    fun aChipWithoutIdOrNameIsLeftOut() {
        val read = chips("""[{"label":{"text":"Nameless"},"subChips":null},{"id":"a","label":{}},{"id":"b","label":{"text":"B"},"subChips":[{"id":"c"}]}]""")
        assertEquals(listOf(SpotifyHomeChip("b", "B")), read)
    }
}
