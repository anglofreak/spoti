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
 * Adapted from Navidrome
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/persistence/criteria_sql_test.go),
 * whose cases are checked here by the songs that they match,
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class CriteriaMatcherTest {
    private val zone = ZoneId.of("America/New_York")
    private val now = ZonedDateTime.of(2026, 11, 10, 23, 30, 0, 0, zone)

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0) =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun list(vararg values: Any) = JsonArray(values.map { if (it is Number) JsonPrimitive(it) else JsonPrimitive(it.toString()) })

    private fun matches(rule: Expression, song: SongFacts) = CriteriaMatcher(Criteria(rule), now).matches(song)

    private fun plays(count: Int) = SongFacts("$count", "song", plays = count)
    private fun title(title: String) = SongFacts(title, title)
    private fun tagged(vararg tags: String) = SongFacts("t", "song", tags = tags.toList())
    private fun by(vararg artists: String) = SongFacts("a", "song", artists = artists.toList())
    private fun heard(at: Long?) = SongFacts("h", "song", lastPlayed = at)

    private fun check(rule: Rule, matching: List<SongFacts>, others: List<SongFacts>) {
        matching.forEach { assertTrue("$rule matches ${it.id}", matches(rule, it)) }
        others.forEach { assertFalse("$rule does not match ${it.id}", matches(rule, it)) }
    }

    @Test
    fun `yes and no`() {
        val liked = SongFacts("liked", "a", loved = true)
        val other = SongFacts("other", "a")
        check(Rule(Operator.IS, "loved", true), listOf(liked), listOf(other))
        check(Rule(Operator.IS, "loved", false), listOf(other), listOf(liked))
        check(Rule(Operator.IS_NOT, "loved", true), listOf(other), listOf(liked))
        check(Rule(Operator.GT, "loved", false), listOf(liked), listOf(other))
        check(Rule(Operator.IS, "loved", JsonArray(listOf(JsonPrimitive(true)))), listOf(liked), listOf(other))
    }

    @Test
    fun `a song that was never played has 0 plays`() {
        check(Rule(Operator.IS, "playCount", 3), listOf(plays(3)), listOf(plays(0), plays(4)))
        check(Rule(Operator.IS, "playCount", 0), listOf(plays(0)), listOf(plays(1)))
        check(Rule(Operator.GT, "playCount", 0), listOf(plays(1)), listOf(plays(0)))
        check(Rule(Operator.GT, "playCount", -1), listOf(plays(0), plays(1)), emptyList())
        check(Rule(Operator.LT, "playCount", 0), emptyList(), listOf(plays(0)))
        check(Rule(Operator.LT, "playCount", 5), listOf(plays(0), plays(4)), listOf(plays(5)))
        check(Rule(Operator.IS_NOT, "playCount", 3), listOf(plays(0)), listOf(plays(3)))
        check(Rule(Operator.IS_NOT, "playCount", 0), listOf(plays(1)), listOf(plays(0)))
        check(Rule(Operator.IN_THE_RANGE, "playCount", list(-1, 5)), listOf(plays(0), plays(5)), listOf(plays(6)))
        check(Rule(Operator.IN_THE_RANGE, "playCount", list(1, 5)), listOf(plays(1), plays(5)), listOf(plays(0)))
        check(Rule(Operator.IS, "playCount", list(0, 3)), listOf(plays(0), plays(3)), listOf(plays(1)))
        check(Rule(Operator.IS_NOT, "playCount", list(0, 3)), listOf(plays(1)), listOf(plays(0), plays(3)))
        check(Rule(Operator.CONTAINS, "playCount", 0), listOf(plays(0), plays(10)), listOf(plays(3)))
        check(Rule(Operator.STARTS_WITH, "playCount", 5), listOf(plays(5), plays(51)), listOf(plays(15)))
        check(Rule(Operator.NOT_CONTAINS, "playCount", 0), listOf(plays(3)), listOf(plays(0), plays(10)))
        check(Rule(Operator.GT, "playCount", "9"), listOf(plays(10)), listOf(plays(9)))
    }

    @Test
    fun `text in any case and with any accent`() {
        check(Rule(Operator.IS, "title", "low rider"), listOf(title("Low Rider")), listOf(title("Low Riders")))
        check(Rule(Operator.IS, "title", list("One", "two")), listOf(title("one"), title("Two")), listOf(title("three")))
        check(Rule(Operator.CONTAINS, "title", "beyonce"), listOf(title("The Beyoncé Song")), listOf(title("Beyond")))
        check(Rule(Operator.STARTS_WITH, "title", "low"), listOf(title("Low Rider")), listOf(title("So Low")))
        check(Rule(Operator.ENDS_WITH, "title", "low"), listOf(title("So Low")), listOf(title("Low Rider")))
        check(Rule(Operator.CONTAINS, "title", "50%_off\\"), listOf(title("now 50%_off\\ today")), listOf(title("50 percent off"), title("50%xoff\\")))
    }

    @Test
    fun `a song without a value matches no comparison`() {
        val without = SongFacts("n", "a")
        listOf(Operator.IS, Operator.IS_NOT, Operator.GT, Operator.LT).forEach {
            check(Rule(it, "bpm", 100), emptyList(), listOf(without))
            check(Rule(it, "album", "x"), emptyList(), listOf(without))
        }
        check(Rule(Operator.BEFORE, "lastplayed", "2026"), emptyList(), listOf(heard(null)))
        check(Rule(Operator.IN_THE_RANGE, "bpm", list(0, 300)), listOf(SongFacts("b", "a", bpm = 120.5)), listOf(without))
    }

    @Test
    fun `one of several values is enough, and none may match a negation`() {
        check(Rule(Operator.IS, "tag", "gym"), listOf(tagged("car", "Gym")), listOf(tagged(), tagged("gymnastics")))
        check(Rule(Operator.IS_NOT, "tag", "gym"), listOf(tagged(), tagged("car")), listOf(tagged("car", "gym")))
        check(Rule(Operator.NOT_CONTAINS, "tag", "gym"), listOf(tagged(), tagged("car")), listOf(tagged("car", "gymnastics")))
        check(Rule(Operator.NOT_CONTAINS, "artist", "u2"), listOf(by("Brian Eno")), listOf(by("Brian Eno", "U2")))
        check(Rule(Operator.IS, "artist", "u2"), listOf(by("Brian Eno", "U2")), listOf(by("U2 Tribute")))
        // One value has to lie between both ends.
        check(Rule(Operator.IN_THE_RANGE, "tag", list("c", "f")), listOf(tagged("a", "d")), listOf(tagged("a", "z")))
    }

    @Test
    fun `playlists by id and by file name`() {
        val inside = SongFacts("in", "a", playlists = listOf("deadbeef", "x.nsp"))
        val outside = SongFacts("out", "a")
        check(Rule(Operator.IN_PLAYLIST, "id", "deadbeef"), listOf(inside), listOf(outside))
        check(Rule(Operator.NOT_IN_PLAYLIST, "id", "deadbeef"), listOf(outside), listOf(inside))
        check(Rule(Operator.IN_PLAYLIST, mapOf("id" to JsonPrimitive(""), "path" to JsonPrimitive("x.nsp"))), listOf(inside), listOf(outside))
        // A playlist that is gone holds nothing.
        check(Rule(Operator.IN_PLAYLIST, "id", "gone"), emptyList(), listOf(inside, outside))
        check(Rule(Operator.NOT_IN_PLAYLIST, "id", "gone"), listOf(inside, outside), emptyList())
    }

    @Test
    fun `missing and present`() {
        val without = SongFacts("without", "a")
        val with = SongFacts("with", "a", album = "b", artists = listOf("c"), bpm = 1.0, lastPlayed = 5, tags = listOf("d"))
        listOf("album", "artist", "bpm", "lastplayed", "tag").forEach { field ->
            check(Rule(Operator.IS_MISSING, field, true), listOf(without), listOf(with))
            check(Rule(Operator.IS_MISSING, field, false), listOf(with), listOf(without))
            check(Rule(Operator.IS_PRESENT, field, true), listOf(with), listOf(without))
            check(Rule(Operator.IS_PRESENT, field, false), listOf(without), listOf(with))
        }
        check(Rule(Operator.IS_MISSING, "album", true), listOf(SongFacts("empty", "a", album = "")), emptyList())
    }

    @Test
    fun `dates in every form`() {
        check(Rule(Operator.BEFORE, "lastplayed", "2024-01-01"), listOf(heard(at(2024, 1, 1) - 1)), listOf(heard(at(2024, 1, 1))))
        check(Rule(Operator.BEFORE, "lastplayed", "2024"), listOf(heard(at(2024, 1, 1) - 1)), listOf(heard(at(2024, 1, 1))))
        check(Rule(Operator.AFTER, "lastplayed", "2024-03"), listOf(heard(at(2024, 3, 1) + 1)), listOf(heard(at(2024, 3, 1))))
        listOf("2024-01-01 12:00:00", "2024-01-01T12:00:00", "2024-01-01T17:00:00Z", "2024-01-01T14:00:00-03:00", "2024-01-01 14:00:00-03:00").forEach {
            check(Rule(Operator.AFTER, "lastplayed", it), listOf(heard(at(2024, 1, 1, 12) + 1)), listOf(heard(at(2024, 1, 1, 12))))
        }
        check(
            Rule(Operator.IN_THE_RANGE, "lastplayed", list("2024-01-01", "2024-02-01")),
            listOf(heard(at(2024, 1, 1)), heard(at(2024, 2, 1))), listOf(heard(at(2024, 2, 1) + 1), heard(null)),
        )
        check(Rule(Operator.IS, "lastplayed", list("2024-01-01", "2024-02")), listOf(heard(at(2024, 2, 1))), listOf(heard(at(2024, 1, 2))))
    }

    @Test
    fun `the last days are whole days`() {
        // Ten days after the clocks were changed, half an hour before midnight.
        assertEquals(ZonedDateTime.of(2026, 10, 31, 0, 0, 0, 0, zone), CriteriaMatcher.startOfPeriod(10, now))
        val start = at(2026, 10, 31)
        for (days in listOf(JsonPrimitive(10), JsonPrimitive("10"))) {
            check(Rule(Operator.IN_THE_LAST, "lastplayed", days), listOf(heard(start)), listOf(heard(start - 1), heard(null)))
            check(Rule(Operator.NOT_IN_THE_LAST, "lastplayed", days), listOf(heard(start - 1), heard(null)), listOf(heard(start)))
        }
        check(Rule(Operator.IN_THE_LAST, "lastplayed", Long.MAX_VALUE), listOf(heard(1)), emptyList())
    }

    @Test
    fun `rules that make no sense are errors`() {
        mapOf(
            Rule(Operator.ENDS_WITH, "unknown", "value") to "invalid field in criteria: unknown",
            Rule(Operator.IS, "random", "value") to "invalid field in criteria: random",
            Rule(Operator.IS_MISSING, "playcount", true) to "isMissing/isPresent operator is not supported for field",
            Rule(Operator.IS_MISSING, "tag", "hello") to "invalid boolean value for 'missing' expression",
            Rule(Operator.IN_PLAYLIST, "path", "") to "playlist id or path not given",
            Rule(Operator.BEFORE, "dateadded", "01/02/2024") to "invalid date \"01/02/2024\"",
            Rule(Operator.IN_THE_RANGE, "lastplayed", list("2024-01-01", "01/02/2024")) to "invalid date \"01/02/2024\"",
            Rule(Operator.STARTS_WITH, "dateadded", "2025-03") to "text matching is not supported for date field: dateadded",
            Rule(Operator.IN_THE_RANGE, "playCount", list(1, 2, 3)) to "must be a [min, max] pair",
            Rule(Operator.IN_THE_LAST, "lastplayed", "soon") to "invalid number of days",
            Rule(Operator.IN_THE_LAST, "title", 3) to "days can only be counted for a date field",
            Rule(Operator.GT, "playcount", "many") to "invalid value for playcount",
        ).forEach { (rule, message) ->
            val error = assertThrows("$rule", CriteriaException::class.java) { matches(rule, plays(1)) }
            assertTrue(error.message, message in error.message.orEmpty())
        }
    }

    @Test
    fun `a rule that cannot be used matches nothing when problems are collected`() {
        val bad = Rule(Operator.IS, "genre", "Rock")
        val problems = mutableListOf<Rule>()
        val either = CriteriaMatcher(Criteria(AnyOf(bad, Rule(Operator.IS, "title", "a"))), now) { rule, _ -> problems += rule }
        assertTrue(either.matches(title("a")))
        assertFalse(either.matches(title("b")))
        assertFalse(CriteriaMatcher(Criteria(AllOf(bad, Rule(Operator.IS, "title", "a"))), now) { _, _ -> }.matches(title("a")))
        assertEquals(listOf(bad), problems)
    }

    @Test
    fun `groups inside of groups`() {
        val rule = AllOf(Rule(Operator.IS, "loved", true), AnyOf(Rule(Operator.GT, "playcount", 9), Rule(Operator.IS, "tag", "gym")))
        assertTrue(matches(rule, SongFacts("1", "a", loved = true, plays = 10)))
        assertTrue(matches(rule, SongFacts("2", "a", loved = true, tags = listOf("gym"))))
        assertFalse(matches(rule, SongFacts("3", "a", loved = true)))
        assertFalse(matches(rule, SongFacts("4", "a", plays = 10)))
        assertTrue(matches(AllOf(), title("a")))
        assertFalse(matches(AnyOf(), title("a")))
    }

    private fun sorted(sort: String, vararg songs: SongFacts, seed: String = "", order: String = ""): List<String> {
        val criteria = Criteria(AllOf(), sort = sort, order = order)
        return criteria.arrange(songs.filter(CriteriaMatcher(criteria, now)::matches), seed).map { it.id }
    }

    @Test
    fun `an album is turned round as a whole`() {
        fun track(album: String, place: Int) = SongFacts("$album/$place", "$album$place", album = album, albumPlace = place)
        val songs = arrayOf(track("B", 1), track("A", 2), track("B", 2), track("A", 1))
        assertEquals(listOf("A/1", "A/2", "B/1", "B/2"), sorted("album", *songs))
        assertEquals(listOf("B/2", "B/1", "A/2", "A/1"), sorted("-album", *songs))
    }

    @Test
    fun `a later field breaks the ties of an album`() {
        val z = SongFacts("z", "a", album = "A", albumPlace = 1, addedAt = 5)
        val b = SongFacts("b", "b", album = "A", albumPlace = 2, addedAt = 5)
        assertEquals(listOf("b", "z"), sorted("album,-title", z, b))
        assertEquals(listOf("z", "b"), sorted("dateadded,title", b, z))
    }

    @Test
    fun `songs without a value stand last in both directions`() {
        val songs = arrayOf(SongFacts("none", "x"), SongFacts("fast", "x", bpm = 180.0), SongFacts("slow", "x", bpm = 80.0))
        assertEquals(listOf("slow", "fast", "none"), sorted("bpm", *songs))
        assertEquals(listOf("fast", "slow", "none"), sorted("-bpm", *songs))
        assertEquals(listOf("fast", "slow", "none"), sorted("bpm", *songs, order = "desc"))
    }

    @Test
    fun `a random order stays until its seed changes`() {
        val songs = Array(100) { SongFacts("song$it", "x") }
        val first = sorted("random", *songs, seed = "monday")
        assertEquals(first, sorted("random", *songs.reversedArray(), seed = "monday"))
        assertNotEquals(first, sorted("random", *songs, seed = "tuesday"))
        assertNotEquals(songs.map { it.id }, first)
        assertEquals(songs.map { it.id }.toSet(), first.toSet())
    }

    @Test
    fun `limit, share and offset`() {
        val songs = List(20) { SongFacts("$it", "x", plays = it) }
        fun select(criteria: Criteria) = criteria.arrange(songs.filter(CriteriaMatcher(criteria, now)::matches)).map { it.plays }
        val played = Rule(Operator.GT, "playcount", 9)
        assertEquals(listOf(19, 18, 17), select(Criteria(played, sort = "-playcount", limit = 3)))
        assertEquals("a share of what matches", listOf(19), select(Criteria(played, sort = "-playcount", limitPercent = 10)))
        assertEquals(listOf(17, 16), select(Criteria(played, sort = "-playcount", limit = 2, offset = 2)))
        assertEquals(10, select(Criteria(played)).size)
    }
}
