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

package com.music.spotui.ui.artist

import com.music.spotui.data.api.ArtistSong
import com.music.spotui.data.api.ArtistSongLists
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the lists of an artist's page hold, and in which order. */
class ArtistListsTest {
    private fun release(name: String, type: String, time: String) = AlbumsModel(0, "zx!", "", name, time, type = type, spotifyId = name)

    private val first = release("First", "album", "2019-02-01")
    private val second = release("second", "single", "2021-06-11")
    private val third = release("Älter", "ep", "2017-11-30")
    private val fourth = release("Fourth", "compilation", "2024")
    private val fifth = release("Fifth", "ALBUM", "2025-01-05")
    private val all = listOf(fifth, fourth, second, first, third)

    private fun names(releases: List<AlbumsModel>) = releases.joinToString(" ") { it.name }

    @Test
    fun theLeadingReleasesComeFirstAndThenTheNewest() {
        assertEquals("second First Fifth Fourth", names(shownReleases(listOf(second, first), all, null)))
        assertEquals("First Fifth", names(shownReleases(listOf(second, first), all, ReleaseKind.ALBUMS)))
        assertEquals("Älter", names(shownReleases(listOf(second, first), all, ReleaseKind.EPS)))
    }

    @Test
    fun onlyKindsWithReleasesHaveAChip() {
        assertEquals(ReleaseKind.entries, ReleaseKind.among(all))
        assertEquals(listOf(ReleaseKind.ALBUMS, ReleaseKind.EPS), ReleaseKind.among(listOf(third, first)))
    }

    @Test
    fun onlyAnAlbumOfTheLastDaysIsNew() {
        assertEquals(fifth, newAlbum(fifth, LocalDate.parse("2025-01-05")))
        assertEquals(fifth, newAlbum(fifth, LocalDate.parse("2025-02-04")))
        assertNull(newAlbum(fifth, LocalDate.parse("2025-02-05")))
        assertNull("not out yet", newAlbum(fifth, LocalDate.parse("2025-01-04")))
        assertNull("a single", newAlbum(second, LocalDate.parse("2021-06-11")))
        assertNull("only the year is known", newAlbum(release("Year", "album", "2025"), LocalDate.parse("2025-01-05")))
        assertNull(newAlbum(null))
    }

    @Test
    fun theDiscographyHasFiveOrdersAndEachCanBeTurned() {
        fun order(order: PageOrder, turned: Boolean = false) = names(ordered(all, listOf(second, first), order, turned))
        assertEquals("Fifth Fourth second First Älter", order(PageOrder.DEFAULT))
        assertEquals("Älter Fifth First Fourth second", order(PageOrder.ALPHABETICAL))
        assertEquals("Fifth Fourth second First Älter", order(PageOrder.NEWEST))
        assertEquals("Älter First second Fourth Fifth", order(PageOrder.OLDEST))
        assertEquals("second First Fifth Fourth Älter", order(PageOrder.POPULARITY))
        assertEquals("second Fourth First Fifth Älter", order(PageOrder.ALPHABETICAL, turned = true))
        assertEquals("Fifth Fourth second First Älter", order(PageOrder.DEFAULT, turned = true))
    }

    private fun song(title: String, plays: Long, released: String, seconds: Int = 200, explicit: Boolean = false) =
        ArtistSong(SongsModel(title.hashCode(), title, "", "zx!", "", released, explicit = explicit, durationMs = seconds * 1000), plays, released)

    @Test
    fun aSongOnSeveralReleasesIsListedOnceWithItsFirstRelease() {
        val list = ArtistSongLists.single(
            listOf(
                song("Hit", 90, "2021"),
                song("Hit", 90, "2020"),
                song("Hit", 5, "2022", seconds = 260),
                song("Hit", 40, "2020", explicit = true),
                song("Other", 100, "2019"),
            ),
        )
        assertEquals(listOf("Other 2019", "Hit 2020", "Hit 2020", "Hit 2022"), list.map { "${it.song.title} ${it.released}" })
        assertEquals(listOf(false, false, true, false), list.map { it.song.explicit })
    }

    @Test
    fun thePopularSongsStandFirstInTheirOwnOrder() {
        val all = listOf(song("Hit", 90, "2020"), song("Old", 80, "2010"), song("New", 5, "2026"))
        val list = popularFirst(listOf(song("New", 6, ""), song("Hit", 90, ""), song("Guest", 3, "")), all)
        assertEquals(listOf("New 2026", "Hit 2020", "Guest ", "Old 2010"), list.map { "${it.song.title} ${it.released}" })
        assertEquals("GuestNewHitOld", orderedSongs(list, PageOrder.OLDEST, turned = true).joinToString("") { it.song.title })
        assertEquals(list.take(3).map { it.song.title }, popularFirst(list.take(3), emptyList()).map { it.song.title })
    }

    @Test
    fun theSongsHaveTheSameOrders() {
        val songs = listOf(song("b", 9, "2020"), song("a", 5, "2022"), song("C", 1, "2018"))
        fun order(order: PageOrder, turned: Boolean = false) = orderedSongs(songs, order, turned).joinToString("") { it.song.title }
        assertEquals("baC", order(PageOrder.DEFAULT))
        assertEquals("baC", order(PageOrder.POPULARITY))
        assertEquals("Cab", order(PageOrder.POPULARITY, turned = true))
        assertEquals("abC", order(PageOrder.ALPHABETICAL))
        assertEquals("abC", order(PageOrder.NEWEST))
        assertEquals("Cba", order(PageOrder.OLDEST))
    }

    @Test
    fun aConcertMayHaveNoTimeOrNoZone() {
        val whole = checkNotNull(eventTime("2027-04-11T17:00+10:00"))
        assertEquals("2027-04-11 2027-04-11T17:00 true", "${whole.day} ${whole.time} ${whole.moment != null}")
        val local = checkNotNull(eventTime("2027-04-11T17:00:00"))
        assertEquals("2027-04-11 2027-04-11T17:00 false", "${local.day} ${local.time} ${local.moment != null}")
        val day = checkNotNull(eventTime("2027-04-11"))
        assertEquals("2027-04-11 null", "${day.day} ${day.time}")
        assertNull(eventTime(""))
        assertNull(eventTime("soon"))
    }

    @Test
    fun theLetterOfAnArtistWithoutAPictureIsTheFirstOneOfTheName() {
        assertEquals("Z", initialOf("zx!"))
        assertEquals("É", initialOf(" étoile"))
        assertEquals("S", initialOf("\uD83D\uDE00 smile"))
        assertEquals("!", initialOf("!!!"))
        assertEquals("", initialOf(""))
    }
}
