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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/sort_test.go,
 * walk_test.go and fields_test.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SortWalkFieldsTest {
    private fun asc(field: CriteriaField) = SortField(field)
    private fun desc(field: CriteriaField) = SortField(field, true)
    private val title = CriteriaField.TITLE
    private val plays = CriteriaField.PLAY_COUNT

    @Test
    fun `the sort text is read`() {
        fun check(what: String, sort: String, order: String, vararg expected: SortField) =
            assertEquals(what, expected.toList(), Criteria(AllOf(), sort = sort, order = order).sortFields())
        check("title without a sort", "", "", asc(title))
        check("minus", "-playcount", "", desc(plays))
        check("plus", "+title", "", asc(title))
        check("several fields", "title,-playcount", "", asc(title), desc(plays))
        check("the order turns all round", "-dateadded,title", "desc", asc(CriteriaField.DATE_ADDED), desc(title))
        check("unknown fields are left out", "bogus,title", "", asc(title))
        check("title when all are unknown", "bogus,invalid", "", asc(title))
        check("random", "random", "", asc(CriteriaField.RANDOM))
        check("an unknown order is ignored", "-title", "invalid", desc(title))
        check("spaces", " title , -playcount ", "", asc(title), desc(plays))
        check("empty parts", "title,,playcount,", "", asc(title), asc(plays))
    }

    @Test
    fun `rules are visited from the top down`() {
        val visited = mutableListOf<String>()
        AllOf(Rule(Operator.CONTAINS, "title", "love"), AnyOf(Rule(Operator.IS, "album", "best of"), Rule(Operator.GT, "playcount", 3)))
            .walk { visited += (it as? Rule)?.operator?.key ?: it.javaClass.simpleName }
        assertEquals(listOf("AllOf", "contains", "AnyOf", "is", "gt"), visited)
    }

    @Test
    fun `a visit ends with an error of the visitor`() {
        val error = assertThrows(IllegalStateException::class.java) { AllOf(Rule(Operator.IS, "title", "a")).walk { error("stop") } }
        assertEquals("stop", error.message)
    }

    @Test
    fun `rules have fields, groups have none`() {
        assertEquals(mapOf("title" to JsonPrimitive("love")), Rule(Operator.CONTAINS, "title", "love").fields())
        assertNull(AllOf(Rule(Operator.CONTAINS, "title", "love")).fields())
    }

    @Test
    fun `fields are found in upper and lower case`() {
        assertEquals(title, CriteriaField.lookup("Title"))
        assertEquals(CriteriaField.LAST_PLAYED, CriteriaField.lookup("lastPlayed"))
        assertNull(CriteriaField.lookup("nosuch"))
    }
}
