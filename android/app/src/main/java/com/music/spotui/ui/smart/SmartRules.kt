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
import com.music.spotui.smart.Expression
import com.music.spotui.smart.Operator
import com.music.spotui.smart.Rule
import com.music.spotui.smart.RuleGroup
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** What is typed or chosen as the value of a rule. */
internal enum class ValueKind { NONE, TEXT, NUMBER, TIME, TAG, PLAYLIST }

/** How the editor compares a field with a value. */
internal enum class Condition(val label: String) {
    CONTAINS("Contains"),
    LACKS("Doesn't contain"),
    STARTS("Starts with"),
    IS("Is"),
    IS_NOT("Is not"),
    AT_LEAST("At least"),
    AT_MOST("At most"),
    IN_LAST("In the last"),
    NOT_IN_LAST("Not in the last"),
    NEVER("Never"),
}

private val TEXTS = listOf(Condition.CONTAINS, Condition.LACKS, Condition.STARTS, Condition.IS, Condition.IS_NOT)
private val TIMES = listOf(Condition.IN_LAST, Condition.NOT_IN_LAST)
private val CHOICES = listOf(Condition.IS, Condition.IS_NOT)
private val BOUNDS = listOf(Condition.AT_LEAST, Condition.AT_MOST)

/**
 * What the editor offers a rule about. [key] is the name of the field in the criteria. A field without
 * [conditions] is a switch. A number is typed in [unit]s of the field's own and begins with [start].
 */
internal enum class RuleField(
    val key: String,
    val label: String,
    val kind: ValueKind,
    val conditions: List<Condition> = emptyList(),
    val unit: Int = 1,
    val start: String = "",
) {
    LIKED("loved", "Liked", ValueKind.NONE),
    PLAYS("playcount", "Plays", ValueKind.NUMBER, BOUNDS + Condition.IS, start = "10"),
    LAST_PLAYED("lastplayed", "Last played", ValueKind.TIME, listOf(Condition.NOT_IN_LAST, Condition.IN_LAST, Condition.NEVER), start = "3"),
    DATE_LIKED("dateloved", "Date liked", ValueKind.TIME, TIMES, start = "3"),
    DATE_ADDED("dateadded", "Date added", ValueKind.TIME, TIMES, start = "3"),
    TAG("tag", "Tags", ValueKind.TAG, CHOICES),
    PLAYLIST("id", "Playlist", ValueKind.PLAYLIST, CHOICES),
    ARTIST("artist", "Artist", ValueKind.TEXT, TEXTS),
    TITLE("title", "Title", ValueKind.TEXT, TEXTS),
    ALBUM("album", "Album", ValueKind.TEXT, TEXTS),
    DURATION("duration", "Duration", ValueKind.NUMBER, BOUNDS, unit = 60, start = "5"),
    BPM("bpm", "BPM", ValueKind.NUMBER, BOUNDS, start = "120"),
    DOWNLOADED("downloaded", "Downloaded", ValueKind.NONE),
    ON_PHONE("onphone", "On this phone", ValueKind.NONE),
    EXPLICIT("explicit", "Explicit", ValueKind.NONE),
}

/** A line of the editor. [id] tells it from the others while they move. */
internal sealed interface RuleRow {
    val id: Int
}

/** A rule that the editor can change. */
internal data class EditedRule(
    override val id: Int,
    val field: RuleField,
    val condition: Condition? = field.conditions.firstOrNull(),
    val value: String = field.start,
    /** Whether a time is counted in months instead of days. */
    val months: Boolean = true,
    /** The state of a switch. */
    val on: Boolean = true,
) : RuleRow {
    /** The rule for the criteria, or null while its value is missing. */
    fun rule(): Rule? {
        val text = value.trim()
        val number = text.toIntOrNull()
        return when (field.kind) {
            ValueKind.NONE -> Rule(Operator.IS, field.key, on)
            ValueKind.TIME -> when {
                condition == Condition.NEVER -> Rule(Operator.IS_MISSING, field.key, true)
                number == null || number < 1 -> null
                else -> Rule(
                    if (condition == Condition.IN_LAST) Operator.IN_THE_LAST else Operator.NOT_IN_THE_LAST,
                    field.key,
                    if (months) number * MONTH else number,
                )
            }
            ValueKind.NUMBER -> when {
                number == null -> null
                condition == Condition.AT_LEAST -> Rule(Operator.GT, field.key, number * field.unit - 1)
                condition == Condition.AT_MOST -> Rule(Operator.LT, field.key, number * field.unit + 1)
                else -> Rule(Operator.IS, field.key, number)
            }
            ValueKind.PLAYLIST -> text.takeIf { it.isNotEmpty() }
                ?.let { Rule(if (condition == Condition.IS) Operator.IN_PLAYLIST else Operator.NOT_IN_PLAYLIST, field.key, it) }
            ValueKind.TEXT, ValueKind.TAG -> text.takeIf { it.isNotEmpty() }?.let { Rule(comparing(condition), field.key, it) }
        }
    }

    private fun comparing(condition: Condition?) = when (condition) {
        Condition.CONTAINS -> Operator.CONTAINS
        Condition.LACKS -> Operator.NOT_CONTAINS
        Condition.STARTS -> Operator.STARTS_WITH
        Condition.IS_NOT -> Operator.IS_NOT
        else -> Operator.IS
    }

    companion object {
        /** Days in a month, as the time of a rule counts them. */
        const val MONTH = 30

        /** The line for [rule], or null when the editor has no such line. A line that is changed back gives the same rule. */
        fun of(id: Int, rule: Rule): EditedRule? {
            val (key, given) = rule.values.entries.singleOrNull() ?: return null
            val value = given as? JsonPrimitive ?: return null
            val field = RuleField.entries.firstOrNull { it.key == key.lowercase() } ?: return null
            val row = when (field.kind) {
                ValueKind.NONE -> EditedRule(id, field, on = value.booleanOrNull ?: return null)
                ValueKind.TIME -> timeOf(id, field, rule.operator, value)
                ValueKind.NUMBER -> numberOf(id, field, rule.operator, value)
                ValueKind.PLAYLIST -> when (rule.operator) {
                    Operator.IN_PLAYLIST -> EditedRule(id, field, Condition.IS, value.contentOrNull.orEmpty())
                    Operator.NOT_IN_PLAYLIST -> EditedRule(id, field, Condition.IS_NOT, value.contentOrNull.orEmpty())
                    else -> null
                }
                ValueKind.TEXT, ValueKind.TAG -> when (rule.operator) {
                    Operator.CONTAINS -> Condition.CONTAINS
                    Operator.NOT_CONTAINS -> Condition.LACKS
                    Operator.STARTS_WITH -> Condition.STARTS
                    Operator.IS -> Condition.IS
                    Operator.IS_NOT -> Condition.IS_NOT
                    else -> null
                }?.takeIf { it in field.conditions }?.let { EditedRule(id, field, it, value.contentOrNull.orEmpty()) }
            }
            // A rule that would come out differently, such as one about seconds, stays as it was written.
            return row?.takeIf { it.rule()?.let { made -> made.operator == rule.operator && sameValue(made, value) } == true }
        }

        private fun timeOf(id: Int, field: RuleField, operator: Operator, value: JsonPrimitive): EditedRule? {
            if (operator == Operator.IS_MISSING && field == RuleField.LAST_PLAYED) return EditedRule(id, field, Condition.NEVER)
            val condition = when (operator) {
                Operator.IN_THE_LAST -> Condition.IN_LAST
                Operator.NOT_IN_THE_LAST -> Condition.NOT_IN_LAST
                else -> return null
            }
            val days = value.contentOrNull?.toIntOrNull() ?: return null
            val months = days > 0 && days % MONTH == 0
            return EditedRule(id, field, condition, (if (months) days / MONTH else days).toString(), months)
        }

        private fun numberOf(id: Int, field: RuleField, operator: Operator, value: JsonPrimitive): EditedRule? {
            val number = value.contentOrNull?.toIntOrNull() ?: return null
            val (condition, shown) = when (operator) {
                Operator.GT -> Condition.AT_LEAST to number + 1
                Operator.LT -> Condition.AT_MOST to number - 1
                Operator.IS -> Condition.IS to number
                else -> return null
            }
            if (condition !in field.conditions || shown < 0) return null
            return EditedRule(id, field, condition, (shown / field.unit).toString())
        }

        private fun sameValue(rule: Rule, value: JsonPrimitive): Boolean {
            val made = rule.values.values.single() as JsonPrimitive
            return made.contentOrNull == value.contentOrNull || made.doubleOrNull != null && made.doubleOrNull == value.doubleOrNull
        }
    }
}

/** A group of rules, or a rule of another player, that the editor shows and keeps but does not change. */
internal data class KeptRule(override val id: Int, val expression: Expression) : RuleRow {
    /** The number of rules in it. */
    val rules: Int
        get() = count(expression)

    /** The rule as it was written, or "" for a group. */
    val text: String
        get() = (expression as? Rule)?.let { rule ->
            rule.values.entries.joinToString { (field, value) -> "$field ${rule.operator.key} ${(value as? JsonPrimitive)?.contentOrNull ?: value}" }
        }.orEmpty()

    private fun count(part: Expression): Int = if (part is RuleGroup) part.rules.sumOf(::count) else 1
}

/** The orders that the editor offers, with the fields of the criteria that make them. */
internal enum class SmartOrder(val label: String, val sort: String, val turns: Boolean = false) {
    MOST_PLAYED("Most played", "-playcount,-playtime,-lastplayed"),
    LEAST_PLAYED("Least played", "playcount,lastplayed,title"),
    RECENTLY_PLAYED("Recently played", "-lastplayed"),
    LONGEST_AGO("Least recently played", "heard,lastplayed,title"),
    RECENTLY_LIKED("Recently liked", "-dateloved"),
    RECENTLY_ADDED("Recently added", "-dateadded,playcount"),
    TITLE("Title", "title", turns = true),
    ARTIST("Artist", "artist,album", turns = true),
    ALBUM("Album", "album", turns = true),
    DURATION("Duration", "duration", turns = true),
    BPM("BPM", "bpm", turns = true),
    RANDOM("Random", "random"),
    ;

    companion object {
        /** The order that [criteria] has, or null for one that the editor does not offer. */
        fun of(criteria: Criteria): SmartOrder? {
            val sort = criteria.sort.replace(" ", "").lowercase()
            val order = entries.firstOrNull { it.sort == sort } ?: return null
            return order.takeIf { it.turns || !isTurned(criteria) }
        }

        fun isTurned(criteria: Criteria): Boolean = criteria.order.trim().equals("desc", ignoreCase = true)
    }
}

/** The rules that the editor shows. It keeps what the editor has no control for in [base]. */
internal data class SmartDraft(
    val rows: List<RuleRow> = emptyList(),
    /** Whether a song must match every rule instead of one of them. */
    val all: Boolean = true,
    private val base: Criteria = Criteria(AllOf(), sort = SmartOrder.MOST_PLAYED.sort),
) {
    /** The order, or null for one that only the file knows. */
    val order: SmartOrder? get() = SmartOrder.of(base)
    val turned: Boolean get() = SmartOrder.isTurned(base)

    /** The most songs, or 0 for all of them. */
    val limit: Int get() = base.limit

    /** The most songs in percent, which other players offer, or 0. */
    val percent: Int get() = if (base.isPercentageLimit) base.limitPercent else 0

    fun sorted(order: SmartOrder, turned: Boolean = false): SmartDraft =
        copy(base = base.copy(sort = order.sort, order = if (turned) "desc" else ""))

    fun limited(limit: Int): SmartDraft = copy(base = base.copy(limit = limit, limitPercent = 0, offset = 0))

    fun with(row: RuleRow): SmartDraft = copy(rows = rows.map { if (it.id == row.id) row else it })

    fun adding(field: RuleField): SmartDraft = copy(rows = rows + EditedRule((rows.maxOfOrNull { it.id } ?: 0) + 1, field))

    fun without(row: RuleRow): SmartDraft = copy(rows = rows.filterNot { it.id == row.id })

    /** The criteria. A rule whose value is missing is left out; without any rule every song matches. */
    fun criteria(): Criteria {
        val rules = rows.mapNotNull { row ->
            when (row) {
                is EditedRule -> row.rule()
                is KeptRule -> row.expression
            }
        }
        return base.copy(expression = if (all || rules.isEmpty()) AllOf(rules) else AnyOf(rules))
    }

    companion object {
        fun of(criteria: Criteria): SmartDraft {
            val top = criteria.expression
            // An empty group beside other rules, or alone, says nothing and has no line.
            val rules = if (top is RuleGroup) top.rules.filterNot { top is AllOf && it == AllOf() } else listOf(top)
            val rows = rules.mapIndexed { index, part -> (part as? Rule)?.let { EditedRule.of(index + 1, it) } ?: KeptRule(index + 1, part) }
            return SmartDraft(rows, all = top !is AnyOf, base = criteria)
        }
    }
}
