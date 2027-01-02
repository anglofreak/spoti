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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/model/criteria/json.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.Locale

/** Reads and writes [Criteria] in the JSON form of Navidrome's smart playlists (.nsp files). */
object CriteriaJson {
    /** Groups inside of groups are read down to this depth. */
    private const val MAX_DEPTH = 32

    private val operators = Operator.entries.associateBy { it.key.lowercase(Locale.ROOT) }

    fun write(criteria: Criteria): String = element(criteria).toString()

    fun element(criteria: Criteria): JsonObject = buildJsonObject {
        when (val top = criteria.expression) {
            is AnyOf -> put("any", array(top.rules))
            // A file without a rule is refused when it is read. An empty group inside stands for "every song".
            is AllOf -> put("all", array(top.rules.ifEmpty { listOf(AllOf()) }))
            is Rule -> put("all", array(listOf(top)))
        }
        if (criteria.sort.isNotEmpty()) put("sort", JsonPrimitive(criteria.sort))
        if (criteria.order.isNotEmpty()) put("order", JsonPrimitive(criteria.order))
        if (criteria.limit != 0) put("limit", JsonPrimitive(criteria.limit))
        if (criteria.limitPercent != 0) put("limitPercent", JsonPrimitive(criteria.limitPercent))
        if (criteria.offset != 0) put("offset", JsonPrimitive(criteria.offset))
        if (criteria.refreshDelayMs > 0) put("refreshDelay", JsonPrimitive(RefreshDelay.format(criteria.refreshDelayMs)))
    }

    private fun array(rules: List<Expression>) = JsonArray(rules.map(::element))

    internal fun element(expression: Expression): JsonObject = when (expression) {
        is AllOf -> JsonObject(mapOf("all" to array(expression.rules)))
        is AnyOf -> JsonObject(mapOf("any" to array(expression.rules)))
        is Rule -> JsonObject(mapOf(expression.operator.key to JsonObject(expression.values)))
    }

    /** The rules in [text]. Throws a [CriteriaException] for a text that holds none. */
    fun read(text: String): Criteria {
        if (tooDeep(text)) throw CriteriaException("invalid criteria json: too many groups inside of groups")
        val json = try {
            Json.parseToJsonElement(text)
        } catch (error: SerializationException) {
            throw CriteriaException("invalid criteria json: ${error.message}")
        }
        return read(json as? JsonObject ?: throw CriteriaException("invalid criteria json: not an object"))
    }

    /** Whether brackets stand inside of brackets so often that reading them would need more stack than a thread has. */
    private fun tooDeep(text: String): Boolean {
        var depth = 0
        var quoted = false
        var index = 0
        while (index < text.length) {
            when (text[index]) {
                '\\' -> index++
                '"' -> quoted = !quoted
                '[', '{' -> if (!quoted && ++depth > 4 * MAX_DEPTH) return true
                ']', '}' -> if (!quoted) depth--
            }
            index++
        }
        return false
    }

    fun read(json: JsonObject): Criteria {
        // There is one group at the top. A file with both is refused, even when one of them is empty,
        // because one of the two would be lost without a word.
        if ("all" in json && "any" in json) {
            throw CriteriaException("invalid criteria json: 'all' and 'any' cannot both be used at the top level; nest one inside the other instead")
        }
        val any = json["any"]?.let { rules(it, 1) }.orEmpty()
        val all = json["all"]?.let { rules(it, 1) }.orEmpty()
        val top = when {
            any.isNotEmpty() -> AnyOf(any)
            all.isNotEmpty() -> AllOf(all)
            else -> throw CriteriaException("invalid criteria json. missing rules (key 'all' or 'any')")
        }
        return Criteria(
            expression = top,
            sort = text(json, "sort"),
            order = text(json, "order"),
            limit = whole(json, "limit"),
            limitPercent = whole(json, "limitPercent").coerceIn(0, 100),
            offset = whole(json, "offset"),
            refreshDelayMs = text(json, "refreshDelay").let { if (it.isEmpty()) 0 else RefreshDelay.parse(it) },
        )
    }

    private fun text(json: JsonObject, name: String): String = when (val value = json[name]) {
        null, JsonNull -> ""
        is JsonPrimitive if value.isString -> value.content
        else -> throw CriteriaException("invalid criteria json: '$name' is not a text")
    }

    private fun whole(json: JsonObject, name: String): Int = when (val value = json[name]) {
        null, JsonNull -> 0
        else -> (value as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
            ?: throw CriteriaException("invalid criteria json: '$name' is not a whole number")
    }

    internal fun rules(json: JsonElement, depth: Int = 1): List<Expression> {
        if (json is JsonNull) return emptyList()
        if (depth > MAX_DEPTH) throw CriteriaException("invalid criteria json: too many groups inside of groups")
        val list = json as? JsonArray ?: throw CriteriaException("invalid criteria json: a group is not a list")
        return list.flatMap { entry ->
            val expressions = entry as? JsonObject ?: throw CriteriaException("invalid criteria json: a rule is not an object")
            expressions.map { (name, value) -> expression(name, value, depth) }
        }
    }

    private fun expression(name: String, value: JsonElement, depth: Int): Expression {
        val key = name.lowercase(Locale.ROOT)
        if (key == "all") return AllOf(rules(value, depth + 1))
        if (key == "any") return AnyOf(rules(value, depth + 1))
        val operator = operators[key]
        if (operator == null || value !is JsonObject) throw CriteriaException("invalid expression key '$key'")
        return Rule(operator, withBooleans(operator, value))
    }

    /** Yes and no may be written as texts or as 1 and 0. A value that is neither stays as it is, for [CriteriaMatcher] to refuse. */
    private fun withBooleans(operator: Operator, values: JsonObject): Map<String, JsonElement> {
        val always = operator == Operator.IS_MISSING || operator == Operator.IS_PRESENT
        return values.mapValues { (name, value) ->
            val asked = always || CriteriaField.lookup(name)?.kind == CriteriaField.Kind.FLAG
            if (asked) toBool(value)?.let { JsonPrimitive(it) } ?: value else value
        }
    }

    /** Yes or no: a boolean, a text for one, or the numbers 1 and 0. Null for everything else. */
    internal fun toBool(value: JsonElement): Boolean? {
        if (value !is JsonPrimitive || value is JsonNull) return null
        if (!value.isString) {
            return when (value.content) {
                "true" -> true
                "false" -> false
                else -> when (value.content.toDoubleOrNull()) {
                    1.0 -> true
                    0.0 -> false
                    else -> null
                }
            }
        }
        return when (value.content) {
            "1", "t", "T", "true", "TRUE", "True" -> true
            "0", "f", "F", "false", "FALSE", "False" -> false
            else -> null
        }
    }
}

/** The time between two calculations as files write it, such as "1d" or "1h30m". */
internal object RefreshDelay {
    private val units = listOf("w" to 604_800_000L, "d" to 86_400_000L, "h" to 3_600_000L, "m" to 60_000L, "s" to 1000L, "ms" to 1L)
    private val part = Regex("(\\d+(?:\\.\\d+)?)(ms|[wdhms])")

    fun parse(text: String): Long {
        var at = 0
        var sum = 0.0
        while (at < text.length) {
            val found = part.matchAt(text, at) ?: throw CriteriaException("invalid refreshDelay: $text")
            sum += found.groupValues[1].toDouble() * units.first { it.first == found.groupValues[2] }.second
            at = found.range.last + 1
        }
        return sum.toLong()
    }

    fun format(ms: Long): String {
        var rest = ms
        return buildString {
            for ((name, length) in units) {
                if (rest >= length) append(rest / length).append(name)
                rest %= length
            }
        }
    }
}
