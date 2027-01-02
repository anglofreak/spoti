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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/operators_test.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class OperatorsTest {
    private fun list(vararg values: Any) = JsonArray(values.map { if (it is Number) JsonPrimitive(it) else JsonPrimitive(it.toString()) })

    private fun read(json: String) = CriteriaJson.rules(Json.parseToJsonElement(json))

    @Test
    fun `each operator is written and read`() {
        mapOf(
            Rule(Operator.IS, "title", "Low Rider") to """{"is":{"title":"Low Rider"}}""",
            Rule(Operator.IS, "loved", false) to """{"is":{"loved":false}}""",
            // A field that is not yes or no keeps its text.
            Rule(Operator.IS, "title", "true") to """{"is":{"title":"true"}}""",
            Rule(Operator.IS_NOT, "title", "Low Rider") to """{"isNot":{"title":"Low Rider"}}""",
            Rule(Operator.GT, "playCount", 10) to """{"gt":{"playCount":10}}""",
            Rule(Operator.LT, "playCount", 10) to """{"lt":{"playCount":10}}""",
            Rule(Operator.CONTAINS, "title", "Low Rider") to """{"contains":{"title":"Low Rider"}}""",
            Rule(Operator.NOT_CONTAINS, "title", "Low Rider") to """{"notContains":{"title":"Low Rider"}}""",
            Rule(Operator.STARTS_WITH, "title", "Low Rider") to """{"startsWith":{"title":"Low Rider"}}""",
            Rule(Operator.ENDS_WITH, "title", "Low Rider") to """{"endsWith":{"title":"Low Rider"}}""",
            Rule(Operator.IN_THE_RANGE, "year", list(1980, 1990)) to """{"inTheRange":{"year":[1980,1990]}}""",
            Rule(Operator.IN_THE_RANGE, "lastPlayed", list("2021-10-01", "2021-11-01")) to
                """{"inTheRange":{"lastPlayed":["2021-10-01","2021-11-01"]}}""",
            Rule(Operator.BEFORE, "lastPlayed", "2021-10-01") to """{"before":{"lastPlayed":"2021-10-01"}}""",
            Rule(Operator.AFTER, "lastPlayed", "2021-10-01") to """{"after":{"lastPlayed":"2021-10-01"}}""",
            Rule(Operator.IN_THE_LAST, "lastPlayed", 30) to """{"inTheLast":{"lastPlayed":30}}""",
            Rule(Operator.NOT_IN_THE_LAST, "lastPlayed", 30) to """{"notInTheLast":{"lastPlayed":30}}""",
            Rule(Operator.IN_PLAYLIST, "id", "deadbeef-dead-beef") to """{"inPlaylist":{"id":"deadbeef-dead-beef"}}""",
            Rule(Operator.NOT_IN_PLAYLIST, "id", "deadbeef-dead-beef") to """{"notInPlaylist":{"id":"deadbeef-dead-beef"}}""",
            Rule(Operator.IS_MISSING, "genre", true) to """{"isMissing":{"genre":true}}""",
            Rule(Operator.IS_MISSING, "genre", false) to """{"isMissing":{"genre":false}}""",
            Rule(Operator.IS_PRESENT, "genre", true) to """{"isPresent":{"genre":true}}""",
            Rule(Operator.IS_PRESENT, "genre", false) to """{"isPresent":{"genre":false}}""",
        ).forEach { (rule, json) ->
            assertEquals("""{"all":[$json]}""", CriteriaJson.element(AllOf(rule)).toString())
            assertEquals(listOf(rule), read("[$json]"))
        }
    }

    @Test
    fun `yes and no may be written as text or number`() {
        mapOf(
            """[{"is":{"loved":"true"}}]""" to Rule(Operator.IS, "loved", true),
            """[{"is":{"loved":"false"}}]""" to Rule(Operator.IS, "loved", false),
            """[{"is":{"loved":1}}]""" to Rule(Operator.IS, "loved", true),
            """[{"is":{"loved":0}}]""" to Rule(Operator.IS, "loved", false),
            """[{"isMissing":{"genre":"true"}}]""" to Rule(Operator.IS_MISSING, "genre", true),
            """[{"isPresent":{"genre":1}}]""" to Rule(Operator.IS_PRESENT, "genre", true),
            """[{"any":[{"is":{"loved":"true"}}]}]""" to AnyOf(Rule(Operator.IS, "loved", true)),
        ).forEach { (json, rule) -> assertEquals(listOf(rule), read(json)) }
    }

    @Test
    fun `operators are read in upper and lower case`() =
        assertEquals(listOf(Rule(Operator.NOT_IN_THE_LAST, "lastplayed", 3)), read("""[{"NOTINTHELAST":{"lastplayed":3}}]"""))

    @Test
    fun toBool() {
        mapOf(
            JsonPrimitive(true) to true,
            JsonPrimitive(false) to false,
            JsonPrimitive("true") to true,
            JsonPrimitive("false") to false,
            JsonPrimitive("1") to true,
            JsonPrimitive("yes") to null,
            JsonPrimitive(1.0) to true,
            JsonPrimitive(0.0) to false,
            JsonPrimitive(2.0) to null,
            JsonArray(listOf(JsonPrimitive(true))) to null,
            JsonNull to null,
        ).forEach { (value, expected) -> assertEquals(value.toString(), expected, CriteriaJson.toBool(value)) }
    }
}
