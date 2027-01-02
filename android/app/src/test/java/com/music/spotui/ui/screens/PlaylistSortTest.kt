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

package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the reverse order of the sort sheet. */
class PlaylistSortTest {
    private val newest = PlaylistSort(PlaylistSortField.ADDED, descending = true)
    private val oldest = PlaylistSort(PlaylistSortField.ADDED, descending = false)

    @Test
    fun theSheetStaysOpenWhileOnlyTheDirectionTurns() {
        assertTrue(sortSheetStays(newest, oldest))
        assertTrue(sortSheetStays(oldest, newest))
        assertFalse(sortSheetStays(newest, newest))
        assertFalse(sortSheetStays(newest, PlaylistSort(PlaylistSortField.TITLE)))
    }

    @Test
    fun theDirectionSaysWhichSongsComeLast() {
        assertEquals("Newest first", newest.directionText())
        assertEquals("Oldest first", oldest.directionText())
    }

    private fun songs(vararg added: Long?) = added.mapIndexed { i, at ->
        com.music.spotui.data.entity.SongsModel(i, "Song $i", "Album", "Artist", "", "", spotifyTrackId = "$i", addedAt = at)
    }

    private fun ids(songs: List<com.music.spotui.data.entity.SongsModel>) = songs.map { it.id }

    @Test
    fun likedSongsTurnAroundWithAndWithoutDates() {
        for (list in listOf(songs(null, null, null), songs(null, 30L, 20L), songs(30L, 20L, 10L), songs(30L, null, null))) {
            assertEquals(listOf(0, 1, 2), ids(sortPlaylistSongs(list, newest, newestFirst = true)))
            assertEquals(listOf(2, 1, 0), ids(sortPlaylistSongs(list, oldest, newestFirst = true)))
        }
    }

    @Test
    fun aPlaylistTurnsAroundWhenNoDateTellsItsSongsApart() {
        for (list in listOf(songs(null, null, null), songs(5L, 5L, 5L))) {
            assertEquals(listOf(0, 1, 2), ids(sortPlaylistSongs(list, newest)))
            assertEquals(listOf(2, 1, 0), ids(sortPlaylistSongs(list, oldest)))
        }
        assertEquals(listOf(1, 2, 0), ids(sortPlaylistSongs(songs(1L, 3L, 2L), newest)))
        assertEquals(listOf(0, 2, 1), ids(sortPlaylistSongs(songs(1L, 3L, 2L), oldest)))
        assertEquals(listOf(0, 2, 1), ids(sortPlaylistSongs(songs(1L, null, 2L), oldest)))
        assertTrue(sortPlaylistSongs(emptyList(), oldest).isEmpty())
    }

    @Test
    fun songsWithoutATempoComeLastInBothDirections() {
        val list = songs(null, null, null, null, null)
        val tempos = mapOf(1 to 128f, 3 to 90f, 4 to 128f)
        fun order(descending: Boolean) =
            ids(sortPlaylistSongs(list, PlaylistSort(PlaylistSortField.BPM, descending), number = { tempos[it.id] }))
        assertEquals(listOf(3, 1, 4, 0, 2), order(descending = false))
        assertEquals(listOf(1, 4, 3, 0, 2), order(descending = true))
        assertEquals("nothing known", listOf(0, 1, 2, 3, 4), ids(sortPlaylistSongs(list, PlaylistSort(PlaylistSortField.BPM))))
        assertTrue(sortPlaylistSongs(emptyList(), PlaylistSort(PlaylistSortField.BPM)).isEmpty())
    }

    @Test
    fun theSongsPlayedMostAndLeastKeepTheOrderOfThePlaylistWhereEqual() {
        val list = songs(null, null, null, null)
        val plays = mapOf(0 to 2f, 1 to 0f, 2 to 9f, 3 to 2f)
        assertEquals(listOf(2, 0, 3, 1), ids(sortPlaylistSongs(list, PlaylistSort(PlaylistSortField.MOST_PLAYED, true), number = { plays[it.id] })))
        assertEquals(listOf(1, 0, 3, 2), ids(sortPlaylistSongs(list, PlaylistSort(PlaylistSortField.LEAST_PLAYED), number = { plays[it.id] })))
    }

    @Test
    fun theSheetOffersTheTempoOnlyWhereAutomixKnowsOne() {
        val custom = PlaylistSort(PlaylistSortField.CUSTOM)
        assertFalse(PlaylistSortField.BPM in sortSheetFields(album = false, current = custom))
        assertTrue(PlaylistSortField.BPM in sortSheetFields(album = false, current = custom, tempos = true))
        assertTrue("the chosen one stays visible", PlaylistSortField.BPM in sortSheetFields(false, PlaylistSort(PlaylistSortField.BPM)))
        for (album in listOf(true, false)) {
            assertTrue(sortSheetFields(album, custom).containsAll(listOf(PlaylistSortField.MOST_PLAYED, PlaylistSortField.LEAST_PLAYED)))
        }
        assertEquals("after those that were there", PlaylistSortField.CUSTOM, sortSheetFields(false, custom).first())
    }

    @Test
    fun theOrdersAreKeptUnderTheirNames() {
        for (field in PlaylistSortField.entries) for (down in listOf(true, false)) {
            assertEquals(PlaylistSort(field, down), PlaylistSort.fromKey(PlaylistSort(field, down).key()))
        }
    }

    @Test
    fun tenThousandSongsAreInOrderQuickly() {
        val list = songs(*arrayOfNulls<Long>(10_000))
        val start = System.nanoTime()
        val sorted = sortPlaylistSongs(list, PlaylistSort(PlaylistSortField.MOST_PLAYED, true), number = { (it.id * 7919 % 10_007).toFloat() })
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(10_000, sorted.toSet().size)
        assertTrue("$ms ms", ms < 1_000)
    }
}
