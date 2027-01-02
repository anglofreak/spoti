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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/criteria_test.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CriteriaTest {
    private val any = Rule(Operator.IS, "loved", true)

    private val complex = Criteria(
        AllOf(
            Rule(Operator.CONTAINS, "title", "love"),
            Rule(Operator.NOT_CONTAINS, "title", "hate"),
            AnyOf(
                Rule(Operator.IS_NOT, "artist", "u2"),
                Rule(Operator.IS, "album", "best of"),
            ),
            AllOf(
                Rule(Operator.STARTS_WITH, "comment", "this"),
                Rule(Operator.IN_THE_RANGE, "year", JsonArray(listOf(JsonPrimitive(1980), JsonPrimitive(1990)))),
                Rule(Operator.IS_NOT, "genre", "Rock"),
                Rule(Operator.GT, "albumrating", 3),
            ),
        ),
        sort = "title", order = "asc", limit = 20, offset = 10,
    )

    private val complexJson = """{"all":[{"contains":{"title":"love"}},{"notContains":{"title":"hate"}},""" +
        """{"any":[{"isNot":{"artist":"u2"}},{"is":{"album":"best of"}}]},""" +
        """{"all":[{"startsWith":{"comment":"this"}},{"inTheRange":{"year":[1980,1990]}},{"isNot":{"genre":"Rock"}},{"gt":{"albumrating":3}}]}],""" +
        """"sort":"title","order":"asc","limit":20,"offset":10}"""

    @Test
    fun `complex criteria are written as JSON`() = assertEquals(complexJson, CriteriaJson.write(complex))

    @Test
    fun `complex criteria are the same after reading them`() {
        assertEquals(complex, CriteriaJson.read(complexJson))
        assertEquals(complexJson, CriteriaJson.write(CriteriaJson.read(complexJson)))
    }

    @Test
    fun `two groups at the top are refused, also when one is empty`() {
        listOf(
            """{"any":[{"inPlaylist":{"path":"a.nsp"}}],"all":[{"notInPlaylist":{"path":"b.nsp"}}]}""",
            """{"any":[],"all":[{"is":{"loved":true}}]}""",
            """{"all":[],"any":[{"is":{"loved":true}}]}""",
            """{"any":null,"all":[{"is":{"loved":true}}]}""",
        ).forEach { json ->
            val message = assertThrows(CriteriaException::class.java) { CriteriaJson.read(json) }.message.orEmpty()
            assertTrue(message, "all" in message && "any" in message)
        }
    }

    @Test
    fun `a file without rules or with unknown ones is refused`() {
        listOf(
            "", "[]", "{}", "no json", """{"all":[]}""", """{"all":{}}""", """{"all":[1]}""", """{"all":[{"nosuch":{"title":"a"}}]}""",
            """{"all":[{"is":"a"}]}""", """{"all":[{"is":{"title":"a"}}],"limit":"x"}""",
        ).forEach { json -> assertThrows(json, CriteriaException::class.java) { CriteriaJson.read(json) } }
        assertThrows(CriteriaException::class.java) { CriteriaJson.read("""{"all":[""" + """{"all":[""".repeat(5000) + "]}".repeat(5001)) }
    }

    /** An editor can leave no rule. The file has to be readable all the same, here and in Navidrome. */
    @Test
    fun `criteria without a rule match every song and can be read again`() {
        val text = CriteriaJson.write(Criteria(AllOf(), sort = "-dateadded", limit = 25))
        assertEquals("""{"all":[{"all":[]}],"sort":"-dateadded","limit":25}""", text)
        val read = CriteriaJson.read(text)
        assertTrue(CriteriaMatcher(read).matches(SongFacts("a", "a")))
        assertEquals("-dateadded" to 25, read.sort to read.limit)
        assertEquals(text, CriteriaJson.write(read))
    }

    @Test
    fun `the limit in percent is written and read`() {
        val json = CriteriaJson.write(Criteria(AllOf(Rule(Operator.CONTAINS, "title", "love")), sort = "title", order = "asc", limitPercent = 10))
        assertTrue("\"limitPercent\":10" in json)
        assertFalse("\"limit\":" in json)
        assertEquals(10, CriteriaJson.read(json).limitPercent)
        assertEquals(0, CriteriaJson.read(json).limit)

        val fixed = CriteriaJson.write(Criteria(AllOf(any), limit = 50))
        assertTrue("\"limit\":50" in fixed)
        assertFalse("limitPercent" in fixed)
    }

    @Test
    fun `the limit in percent stays between 0 and 100`() {
        assertEquals(100, CriteriaJson.read("""{"all":[{"contains":{"title":"love"}}],"limitPercent":150}""").limitPercent)
        assertEquals(0, CriteriaJson.read("""{"all":[{"contains":{"title":"love"}}],"limitPercent":-5}""").limitPercent)
    }

    @Test
    fun effectiveLimit() {
        assertEquals("fixed limit", 50, Criteria(any, limit = 50, limitPercent = 10).effectiveLimit(1000))
        assertEquals("percentage", 45, Criteria(any, limitPercent = 10).effectiveLimit(450))
        assertEquals("at least 1", 1, Criteria(any, limitPercent = 1).effectiveLimit(5))
        assertEquals("nothing there", 0, Criteria(any, limitPercent = 10).effectiveLimit(0))
        assertEquals("no limit", 0, Criteria(any).effectiveLimit(1000))
        assertEquals("all", 450, Criteria(any, limitPercent = 100).effectiveLimit(450))
    }

    @Test
    fun resolveLimit() {
        assertEquals(45, Criteria(any, limitPercent = 10).withResolvedLimit(450).limit)
        assertEquals(50, Criteria(any, limit = 50, limitPercent = 10).withResolvedLimit(1000).limit)
        assertEquals(0, Criteria(any).withResolvedLimit(1000).limit)
        assertEquals(45, Criteria(any, limitPercent = 10).withResolvedLimit(450).withResolvedLimit(450).limit)
    }

    @Test
    fun isPercentageLimit() {
        assertTrue(Criteria(any, limitPercent = 10).isPercentageLimit)
        assertFalse(Criteria(any, limit = 50, limitPercent = 10).isPercentageLimit)
        assertFalse(Criteria(any).isPercentageLimit)
        assertFalse(Criteria(any, limitPercent = 150).isPercentageLimit)
    }

    @Test
    fun refreshDelay() {
        fun read(delay: String) = CriteriaJson.read("""{"all":[{"is":{"loved":true}}]$delay}""").refreshDelayMs
        assertEquals(86_400_000L, read(""","refreshDelay":"1d""""))
        assertEquals(7 * 86_400_000L, read(""","refreshDelay":"1w""""))
        assertEquals(0L, read(""))
        listOf("tomorrow", "-1h").forEach { delay ->
            val error = assertThrows(CriteriaException::class.java) { read(""","refreshDelay":"$delay"""") }
            assertTrue("refreshDelay" in error.message.orEmpty())
        }
        assertTrue("\"refreshDelay\":\"1d\"" in CriteriaJson.write(Criteria(AllOf(any), refreshDelayMs = 86_400_000L)))
        assertFalse("refreshDelay" in CriteriaJson.write(Criteria(AllOf(any))))
    }

    @Test
    fun `playlists in the rules are found at every depth, each once`() {
        fun within(id: String) = Rule(Operator.IN_PLAYLIST, "id", id)
        fun without(id: String) = Rule(Operator.NOT_IN_PLAYLIST, "id", id)
        val criteria = Criteria(
            AllOf(
                within("a"),
                Rule(Operator.IN_PLAYLIST, "path", "./test.nsp"),
                without("b"),
                AnyOf(within("c"), without("d"), Rule(Operator.NOT_IN_PLAYLIST, "path", "../not-in-playlist.m3u")),
                AllOf(within("e"), without("f")),
            ),
        )
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), criteria.childPlaylistIds())
        assertEquals(listOf("../not-in-playlist.m3u", "./test.nsp"), criteria.childPlaylistPaths())

        val deep = AnyOf(AnyOf(AllOf(AnyOf(within("a"), without("b"), AnyOf(AllOf(within("c"), without("d")))))))
        assertEquals(listOf("a", "b", "c", "d"), Criteria(deep).childPlaylistIds())
        assertEquals(listOf("x"), Criteria(AllOf(within("x"), AnyOf(within("x"), without("x")))).childPlaylistIds())
    }

    @Test
    fun `empty names of playlists and single rules name no playlist`() {
        val paths = AllOf(Rule(Operator.IN_PLAYLIST, "path", ""), Rule(Operator.NOT_IN_PLAYLIST, "path", ""))
        assertEquals(emptyList<String>(), Criteria(paths).childPlaylistPaths())
        val ids = AllOf(Rule(Operator.IN_PLAYLIST, "id", ""), Rule(Operator.NOT_IN_PLAYLIST, "id", ""))
        assertEquals(emptyList<String>(), Criteria(ids).childPlaylistIds())
        assertEquals(emptyList<String>(), Criteria(Rule(Operator.IS, "title", "Low Rider")).childPlaylistIds())
    }

    @Test
    fun `empty groups inside of a group are kept`() {
        listOf("""{"all":[{"all":[]}]}""", """{"all":[{"any":[]}]}""").forEach { assertEquals(it, CriteriaJson.write(CriteriaJson.read(it))) }
    }
}
