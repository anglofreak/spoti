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
 * Adapted from PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/test/java/com/pixel/player/data/playlist/SmartPlaylistBuilderTest.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt).
 */
package com.music.spotui.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

class ReadyMadeTest {
    private val now = 1_700_000_000_000L
    private fun daysAgo(days: Long) = now - TimeUnit.DAYS.toMillis(days)

    private fun song(id: String, plays: Int = 0, playedMs: Long = 0, lastPlayed: Long = 0, loved: Boolean = false, added: Long = 0) = SongFacts(
        id, id, plays = plays, playedMs = playedMs, lastPlayed = lastPlayed.takeIf { it > 0 }, loved = loved, addedAt = added.takeIf { it > 0 },
    )

    private fun ids(rule: ReadyMade, songs: List<SongFacts>, limit: Int = 10): List<String> {
        val criteria = CriteriaJson.read(CriteriaJson.write(rule.criteria(limit)))
        return criteria.arrange(songs.filter(CriteriaMatcher(criteria, Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC))::matches)).map { it.id }
    }

    @Test
    fun `empty library returns empty list`() = ReadyMade.entries.forEach { assertTrue(ids(it, emptyList()).isEmpty()) }

    @Test
    fun `TOP_PLAYED orders by play count then duration and drops unplayed`() = assertEquals(
        listOf("a", "b", "c"),
        ids(ReadyMade.TOP_PLAYED, listOf(song("d"), song("c", plays = 3, playedMs = 500), song("b", plays = 3, playedMs = 1000), song("a", plays = 5))),
    )

    @Test
    fun `limit is clamped between 1 and library size`() {
        val songs = listOf(song("a", plays = 5), song("b", plays = 3), song("c", plays = 1))
        assertEquals(listOf("a"), ids(ReadyMade.TOP_PLAYED, songs, limit = 0))
        assertEquals(listOf("a", "b", "c"), ids(ReadyMade.TOP_PLAYED, songs, limit = 99))
    }

    @Test
    fun `RECENTLY_PLAYED keeps only played songs newest first`() = assertEquals(
        listOf("a", "b"),
        ids(ReadyMade.RECENTLY_PLAYED, listOf(song("b", plays = 1, lastPlayed = 100), song("a", plays = 1, lastPlayed = 300), song("c"))),
    )

    @Test
    fun `FORGOTTEN_FAVORITES uses a strict 30-day threshold and only favorites`() = assertEquals(
        listOf("never", "older"),
        ids(
            ReadyMade.FORGOTTEN_FAVORITES,
            listOf(
                song("older", lastPlayed = daysAgo(31), loved = true),
                song("exactly", lastPlayed = daysAgo(30), loved = true),
                song("recent", lastPlayed = daysAgo(29), loved = true),
                song("never", loved = true),
                song("nonfav", lastPlayed = daysAgo(100)),
            ),
        ),
    )

    @Test
    fun `NEW_GEMS includes play count of exactly 2 but not 3, newest added first`() = assertEquals(
        listOf("y", "x", "w"),
        ids(ReadyMade.NEW_GEMS, listOf(song("z", plays = 3, added = 300), song("w", added = 50), song("y", plays = 2, added = 200), song("x", added = 100))),
    )
}
