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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/criteria.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Rules that cannot be read or used, with what is wrong about them. */
class CriteriaException(message: String) : Exception(message)

/** A rule, or a group of rules. */
sealed interface Expression

/** Several rules that count as one. */
sealed interface RuleGroup : Expression {
    val rules: List<Expression>
}

/** Matches what every one of its [rules] matches; without a rule it matches everything. */
data class AllOf(override val rules: List<Expression>) : RuleGroup {
    constructor(vararg rules: Expression) : this(rules.toList())
}

/** Matches what one of its [rules] matches; without a rule it matches nothing. */
data class AnyOf(override val rules: List<Expression>) : RuleGroup {
    constructor(vararg rules: Expression) : this(rules.toList())
}

/** What a [Rule] asks of a value. [key] is its name in the JSON form. */
enum class Operator(val key: String) {
    IS("is"),
    IS_NOT("isNot"),
    GT("gt"),
    LT("lt"),
    CONTAINS("contains"),
    NOT_CONTAINS("notContains"),
    STARTS_WITH("startsWith"),
    ENDS_WITH("endsWith"),
    IN_THE_RANGE("inTheRange"),
    BEFORE("before"),
    AFTER("after"),
    IN_THE_LAST("inTheLast"),
    NOT_IN_THE_LAST("notInTheLast"),
    IN_PLAYLIST("inPlaylist"),
    NOT_IN_PLAYLIST("notInPlaylist"),
    IS_MISSING("isMissing"),
    IS_PRESENT("isPresent"),
}

/** One rule: an [operator] and the names of fields with the value that each is compared with. Nearly always there is one field. */
data class Rule(val operator: Operator, val values: Map<String, JsonElement>) : Expression {
    constructor(operator: Operator, field: String, value: JsonElement) : this(operator, mapOf(field to value))
    constructor(operator: Operator, field: String, value: String) : this(operator, field, JsonPrimitive(value))
    constructor(operator: Operator, field: String, value: Number) : this(operator, field, JsonPrimitive(value))
    constructor(operator: Operator, field: String, value: Boolean) : this(operator, field, JsonPrimitive(value))
}

/**
 * The rules of a smart playlist with the order and the number of its songs. [CriteriaJson] reads and
 * writes them, [CriteriaMatcher] applies them.
 */
data class Criteria(
    val expression: Expression,
    /** Names of fields with commas between them; a minus before a name turns its direction round. */
    val sort: String = "",
    /** "asc", or "desc" to turn all directions round. */
    val order: String = "",
    /** The most songs, or 0 for all of them. */
    val limit: Int = 0,
    /** The most songs in percent of those that match; [limit] comes before it. */
    val limitPercent: Int = 0,
    val offset: Int = 0,
    /** Kept for files that have it. Spotishit calculates when a list is opened. */
    val refreshDelayMs: Long = 0,
) {
    /** The most songs for [totalCount] that match, or 0 when there is no limit. A share is never less than one song. */
    fun effectiveLimit(totalCount: Int): Int = when {
        limit > 0 -> limit
        limitPercent !in 1..100 || totalCount <= 0 -> 0
        else -> (totalCount.toLong() * limitPercent / 100).toInt().coerceAtLeast(1)
    }

    /** The same rules with a share of [totalCount] turned into a number of songs. */
    fun withResolvedLimit(totalCount: Int): Criteria =
        if (isPercentageLimit) copy(limit = effectiveLimit(totalCount)) else this

    /** Whether the order, or a part of it, is a random one. */
    val isRandom: Boolean get() = sortFields().any { it.field == CriteriaField.RANDOM }

    val isPercentageLimit: Boolean get() = limit == 0 && limitPercent in 1..100

    /** The ids of the playlists that the rules name. */
    fun childPlaylistIds(): List<String> = childPlaylists("id")

    /** The file names of the playlists that the rules name, as other players write them. */
    fun childPlaylistPaths(): List<String> = childPlaylists("path")

    private fun childPlaylists(name: String): List<String> {
        val found = sortedSetOf<String>()
        if (expression !is RuleGroup) return emptyList()
        expression.walk { part ->
            if (part is Rule && (part.operator == Operator.IN_PLAYLIST || part.operator == Operator.NOT_IN_PLAYLIST)) {
                (part.values[name] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.let { found += it.content }
            }
        }
        return found.toList()
    }
}

/** Calls [visit] for this expression and then for everything inside it, from the top down. */
fun Expression.walk(visit: (Expression) -> Unit) {
    visit(this)
    if (this is RuleGroup) rules.forEach { it.walk(visit) }
}

/** The fields that a rule compares; null for a group. */
fun Expression.fields(): Map<String, JsonElement>? = (this as? Rule)?.values
