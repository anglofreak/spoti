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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The playlist that the station service names for a song, an artist or an album. */
class RadioPlaylistTest {
    private fun read(answer: String) = TrackCatalog.readRadioPlaylist(SpotifyRequests.readObject(answer))

    @Test
    fun theRadioIsThePlaylistOfTheAnswer() {
        assertEquals("37i9dQZF1E4v1FeADrijBQ", read("""{"total": 1,"mediaItems": [{"uri": "spotify:playlist:37i9dQZF1E4v1FeADrijBQ"}]}"""))
    }

    /** For a playlist the service names a station with the id of that playlist, which would open the playlist itself. */
    @Test
    fun aStationIsNotTakenForAPlaylist() {
        assertNull(read("""{"total": 1,"mediaItems": [{"uri": "spotify:station:playlist:37i9dQZF1DXcBWIGoYBM5M"}]}"""))
    }

    @Test
    fun anEmptyAnswerNamesNone() {
        assertNull(read("""{"total": 0,"mediaItems": []}"""))
        assertNull(read("{}"))
    }
}
