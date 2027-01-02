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
package com.music.spotui.ui.smart

import com.music.spotui.smart.AllOf
import com.music.spotui.smart.AnyOf
import com.music.spotui.smart.Criteria
import com.music.spotui.smart.CriteriaJson
import com.music.spotui.smart.Operator
import com.music.spotui.smart.ReadyMade
import com.music.spotui.smart.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRulesTest {

    @Test
    fun `liked, played ten times and not heard for three months takes three taps`() {
        val draft = SmartDraft().adding(RuleField.LIKED).adding(RuleField.PLAYS).adding(RuleField.LAST_PLAYED)
        assertEquals(
            AllOf(
                Rule(Operator.IS, "loved", true),
                Rule(Operator.GT, "playcount", 9),
                Rule(Operator.NOT_IN_THE_LAST, "lastplayed", 90),
            ),
            draft.criteria().expression,
        )
    }

    @Test
    fun `every line comes back from its rule as it was`() {
        for (field in RuleField.entries) {
            for (condition in field.conditions.ifEmpty { listOf(null) }) {
                val value = field.start.ifEmpty { if (field.kind == ValueKind.NONE) "" else "Some words" }
                val shown = if (condition == Condition.NEVER) field.start else value
                val row = EditedRule(1, field, condition, shown)
                assertEquals("$field $condition", row, EditedRule.of(1, row.rule()!!))
            }
        }
        val days = EditedRule(1, RuleField.LAST_PLAYED, Condition.IN_LAST, "7", months = false)
        assertEquals(days, EditedRule.of(1, days.rule()!!))
        val off = EditedRule(1, RuleField.DOWNLOADED, on = false)
        assertEquals(off, EditedRule.of(1, off.rule()!!))
    }

    @Test
    fun `ready-made rules open in the editor and are not changed by it`() {
        for (ready in ReadyMade.entries) {
            val criteria = ready.criteria()
            val draft = SmartDraft.of(CriteriaJson.read(CriteriaJson.write(criteria)))
            assertEquals(CriteriaJson.write(criteria), CriteriaJson.write(draft.criteria()))
            assertTrue(ready.label, draft.order != null)
            assertTrue("${ready.label} shows no rule as text", draft.rows.all { it is EditedRule })
        }
    }

    @Test
    fun `what the editor does not know stays as it was`() {
        val nested = AnyOf(Rule(Operator.IS, "loved", true), AllOf(Rule(Operator.GT, "playcount", 3)))
        val seconds = Rule(Operator.GT, "duration", 200)
        val foreign = Rule(Operator.GT, "year", 1999)
        val criteria = Criteria(AnyOf(nested, seconds, foreign), sort = "year,-title", order = "desc", limitPercent = 10, offset = 5, refreshDelayMs = 9)
        val draft = SmartDraft.of(criteria)
        assertEquals(criteria, draft.criteria())
        assertNull(draft.order)
        assertEquals(10, draft.percent)
        assertEquals(listOf(2, 1, 1), draft.rows.map { (it as KeptRule).rules })
        assertEquals(listOf("", "duration gt 200", "year gt 1999"), draft.rows.map { (it as KeptRule).text })
        // Another part can still be changed around them.
        val changed = draft.adding(RuleField.LIKED).limited(50)
        assertEquals(AnyOf(nested, seconds, foreign, Rule(Operator.IS, "loved", true)), changed.criteria().expression)
        assertEquals(0, changed.criteria().limitPercent)
    }

    @Test
    fun `a rule without a value is left out until it has one`() {
        val draft = SmartDraft(all = false).adding(RuleField.ARTIST)
        assertEquals(AllOf(), draft.criteria().expression)
        val row = draft.rows.single() as EditedRule
        assertEquals(AnyOf(Rule(Operator.CONTAINS, "artist", "Bea")), draft.with(row.copy(value = " Bea ")).criteria().expression)
        assertNull(EditedRule(1, RuleField.PLAYS, value = "").rule())
        assertNull(EditedRule(1, RuleField.LAST_PLAYED, value = "0").rule())
        assertEquals(emptyList<RuleRow>(), draft.without(row).rows)
    }

    @Test
    fun `an editor without a rule opens again as it was`() {
        val draft = SmartDraft().sorted(SmartOrder.RECENTLY_LIKED).limited(25)
        val opened = SmartDraft.of(CriteriaJson.read(CriteriaJson.write(draft.criteria())))
        assertEquals("no line for the group that stands for every song", emptyList<RuleRow>(), opened.rows)
        assertEquals(SmartOrder.RECENTLY_LIKED, opened.order)
        assertEquals(25, opened.limit)
        assertEquals(AllOf(Rule(Operator.IS, "loved", true)), opened.adding(RuleField.LIKED).criteria().expression)
    }

    @Test
    fun `a field is offered with a number that a song can have`() {
        assertEquals(Rule(Operator.LT, "duration", 301), EditedRule(1, RuleField.DURATION, Condition.AT_MOST).rule())
        assertEquals(Rule(Operator.LT, "playcount", 1), EditedRule(1, RuleField.PLAYS, Condition.AT_MOST, "0").rule())
    }

    @Test
    fun `an order can be turned around where that means something`() {
        val draft = SmartDraft().sorted(SmartOrder.TITLE, turned = true)
        assertEquals(SmartOrder.TITLE, draft.order)
        assertTrue(draft.turned)
        assertEquals("desc", draft.criteria().order)
        assertEquals("", draft.sorted(SmartOrder.RANDOM).criteria().order)
        assertNull(SmartOrder.of(Criteria(AllOf(), sort = "random", order = "desc")))
    }
}
