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
 * (https://github.com/navidrome/navidrome/blob/3e8a534000/persistence/criteria_sql.go),
 * Copyright (C) the Navidrome contributors, GNU General Public License version 3
 * (licenses/navidrome/LICENSE.txt).
 */
package com.music.spotui.smart

import com.music.spotui.library.FindText
import com.music.spotui.smart.CriteriaField.Kind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.Year
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/**
 * Says which songs [criteria] match, with the meaning that Navidrome gives them in its database:
 *
 * - A song without a value does not match a comparison with it. Plays are 0 and "liked" is no for a
 *   song about which nothing is known, so those can always be compared. "Not in the last days" also
 *   matches a song that was never played.
 * - A field with several values, such as the tags, matches when one of them does. A range has to hold
 *   for one value. "Is not" and "does not contain" match when none of the values does the opposite.
 * - Upper and lower case make no difference, and neither do accents.
 *
 * A rule that cannot be used, because its field is unknown or its value makes no sense for the field,
 * ends in a [CriteriaException]. With [onProblem] it matches nothing instead and is reported there.
 */
class CriteriaMatcher(
    criteria: Criteria,
    private val now: ZonedDateTime = ZonedDateTime.now(),
    private val onProblem: ((Rule, CriteriaException) -> Unit)? = null,
) {
    private val whole: (SongFacts) -> Boolean = test(criteria.expression)

    fun matches(song: SongFacts): Boolean = whole(song)

    private fun test(expression: Expression): (SongFacts) -> Boolean = when (expression) {
        is AllOf -> expression.rules.map(::test).let { tests -> { song -> tests.all { it(song) } } }
        is AnyOf -> expression.rules.map(::test).let { tests -> { song -> tests.any { it(song) } } }
        is Rule -> try {
            test(expression)
        } catch (error: CriteriaException) {
            val report = onProblem ?: throw error
            report(expression, error)
            NOTHING
        }
    }

    private fun test(rule: Rule): (SongFacts) -> Boolean {
        if (rule.operator == Operator.IN_PLAYLIST || rule.operator == Operator.NOT_IN_PLAYLIST) {
            return playlist(rule.values, rule.operator == Operator.NOT_IN_PLAYLIST)
        }
        if (rule.values.isEmpty()) throw CriteriaException("invalid field in criteria: a rule without a field")
        val tests = rule.values.map { (name, value) ->
            val field = CriteriaField.lookup(name)?.takeIf { it != CriteriaField.RANDOM }
                ?: throw CriteriaException("invalid field in criteria: $name")
            test(rule.operator, field, value)
        }
        return tests.singleOrNull() ?: { song -> tests.all { it(song) } }
    }

    private fun test(operator: Operator, field: CriteriaField, value: JsonElement): (SongFacts) -> Boolean = when (operator) {
        Operator.IS -> comparison(field, value, EQUAL)
        Operator.IS_NOT -> if (field.kind == Kind.VALUES) not(comparison(field, value, EQUAL)) else comparison(field, value, UNEQUAL)
        Operator.GT, Operator.AFTER -> comparison(field, value, GREATER)
        Operator.LT, Operator.BEFORE -> comparison(field, value, LESS)
        Operator.IN_THE_RANGE -> range(field, value)
        Operator.CONTAINS -> text(field, value) { it.contains(this) }
        Operator.STARTS_WITH -> text(field, value) { it.startsWith(this) }
        Operator.ENDS_WITH -> text(field, value) { it.endsWith(this) }
        Operator.NOT_CONTAINS ->
            if (field.kind == Kind.VALUES) not(text(field, value) { it.contains(this) }) else text(field, value) { !it.contains(this) }
        Operator.IN_THE_LAST -> startOf(field, value).let { start -> { song -> song.number(field).let { it != null && it >= start } } }
        Operator.NOT_IN_THE_LAST -> startOf(field, value).let { start -> { song -> song.number(field).let { it == null || it < start } } }
        Operator.IS_MISSING -> missing(field, value, true)
        Operator.IS_PRESENT -> missing(field, value, false)
        Operator.IN_PLAYLIST, Operator.NOT_IN_PLAYLIST -> error("A playlist is not a field.")
    }

    /** How two values that were compared have to stand to each other. [any]: in a list one value is enough. */
    private class Order(val any: Boolean = true, val holds: (Int) -> Boolean)

    private fun comparison(field: CriteriaField, value: JsonElement, order: Order): (SongFacts) -> Boolean {
        val values = if (value is JsonArray) value.toList() else listOf(value)
        if (field.kind == Kind.TEXT || field.kind == Kind.VALUES) {
            val texts = values.map { folded(field, it) }
            fun holds(have: String) = if (order.any) texts.any { order.holds(have.compareTo(it)) } else texts.all { order.holds(have.compareTo(it)) }
            return texts(field, ::holds)
        }
        val numbers = values.map { number(field, it) }
        return { song ->
            val have = song.number(field)
            have != null && if (order.any) numbers.any { order.holds(have.compareTo(it)) } else numbers.all { order.holds(have.compareTo(it)) }
        }
    }

    /** One of the texts of a song in [field] has to pass [holds]; it gets them as [folded] writes them. */
    private fun texts(field: CriteriaField, holds: (String) -> Boolean): (SongFacts) -> Boolean =
        if (field.kind == Kind.VALUES) {
            { song -> song.values(field).any { holds(fold(field, it)) } }
        } else {
            { song -> song.text(field).let { it != null && holds(fold(field, it)) } }
        }

    private fun text(field: CriteriaField, value: JsonElement, holds: String.(String) -> Boolean): (SongFacts) -> Boolean {
        if (field.kind == Kind.TIME) throw CriteriaException("text matching is not supported for date field: ${field.key}")
        val part = folded(field, value)
        if (field.kind == Kind.TEXT || field.kind == Kind.VALUES) return texts(field) { part.holds(it) }
        return { song -> song.number(field).let { it != null && part.holds(plain(it)) } }
    }

    private fun range(field: CriteriaField, value: JsonElement): (SongFacts) -> Boolean {
        val ends = (value as? JsonArray)?.takeIf { it.size == 2 }
            ?: throw CriteriaException("range criteria for \"${field.key}\" must be a [min, max] pair, got: $value")
        if (field.kind == Kind.TEXT || field.kind == Kind.VALUES) {
            val from = folded(field, ends[0])
            val to = folded(field, ends[1])
            return texts(field) { it in from..to }
        }
        val from = number(field, ends[0])
        val to = number(field, ends[1])
        return { song -> song.number(field).let { it != null && it in from..to } }
    }

    private fun missing(field: CriteriaField, value: JsonElement, asksMissing: Boolean): (SongFacts) -> Boolean {
        val yes = (value as? JsonPrimitive)?.takeIf { !it.isString }?.let(CriteriaJson::toBool)
            ?: throw CriteriaException("invalid boolean value for 'missing' expression: ${field.key}: $value")
        if (!field.nullable) throw CriteriaException("isMissing/isPresent operator is not supported for field: ${field.key}")
        val wanted = asksMissing == yes
        return when (field.kind) {
            Kind.VALUES -> { song -> song.values(field).isEmpty() == wanted }
            Kind.TEXT -> { song -> song.text(field).isNullOrEmpty() == wanted }
            else -> { song -> (song.number(field) == null) == wanted }
        }
    }

    private fun playlist(values: Map<String, JsonElement>, negate: Boolean): (SongFacts) -> Boolean {
        fun name(key: String) = (values[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
        val playlist = name("id") ?: name("path") ?: throw CriteriaException("playlist id or path not given")
        return { song -> (playlist in song.playlists) != negate }
    }

    private fun startOf(field: CriteriaField, value: JsonElement): Double {
        if (field.kind != Kind.TIME) throw CriteriaException("days can only be counted for a date field: ${field.key}")
        val days = (value as? JsonPrimitive)?.content?.toLongOrNull()
            ?: throw CriteriaException("invalid number of days for ${field.key}: $value")
        return startOfPeriod(days, now).toInstant().toEpochMilli().toDouble()
    }

    private fun number(field: CriteriaField, value: JsonElement): Double {
        val primitive = (value as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: throw CriteriaException("invalid value for ${field.key}: $value")
        return when (field.kind) {
            Kind.FLAG -> CriteriaJson.toBool(primitive)?.let { if (it) 1.0 else 0.0 }
            Kind.TIME if primitive.isString -> try {
                moment(primitive.content, now.zone)
            } catch (error: CriteriaException) {
                throw CriteriaException("${field.key}: ${error.message}")
            }
            else -> primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }
        } ?: throw CriteriaException("invalid value for ${field.key}: $value")
    }

    private fun folded(field: CriteriaField, value: JsonElement): String {
        val primitive = (value as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: throw CriteriaException("invalid value for ${field.key}: $value")
        return fold(field, primitive.content)
    }

    companion object {
        private val NOTHING: (SongFacts) -> Boolean = { false }
        private val EQUAL = Order { it == 0 }
        private val UNEQUAL = Order(any = false) { it != 0 }
        private val GREATER = Order { it > 0 }
        private val LESS = Order { it < 0 }

        /** More days than any date needs. */
        private const val MOST_DAYS = 3_650_000L

        private fun not(test: (SongFacts) -> Boolean): (SongFacts) -> Boolean = { !test(it) }

        /** Tags are the listener's own words: two that differ in an accent are two tags. */
        internal fun fold(field: CriteriaField, text: String): String =
            if (field == CriteriaField.TAG) text.lowercase(Locale.ROOT) else FindText.fold(text)

        private fun plain(number: Double): String =
            if (number == Math.rint(number) && Math.abs(number) < 1e15) number.toLong().toString() else number.toString()

        /** The start of the day [days] calendar days before [from], so that a period counts whole days. */
        internal fun startOfPeriod(days: Long, from: ZonedDateTime): ZonedDateTime =
            from.toLocalDate().minusDays(days.coerceIn(-MOST_DAYS, MOST_DAYS)).atStartOfDay(from.zone)

        /** "2024-01-01 12:00:00", with a T between the parts as well, and with a zone or without. */
        private val dayAndHour = DateTimeFormatterBuilder()
            .append(DateTimeFormatter.ISO_LOCAL_DATE)
            .optionalStart().appendLiteral('T').optionalEnd()
            .optionalStart().appendLiteral(' ').optionalEnd()
            .append(DateTimeFormatter.ISO_LOCAL_TIME)
            .optionalStart().appendOffsetId().optionalEnd()
            .toFormatter(Locale.ROOT)

        /** Reads a date as the moment at which it starts, in milliseconds. Without a zone it is one of [zone]. */
        internal fun moment(text: String, zone: ZoneId): Double = try {
            when (text.length) {
                4 -> Year.parse(text).atDay(1).atStartOfDay(zone)
                7 -> YearMonth.parse(text).atDay(1).atStartOfDay(zone)
                10 -> LocalDate.parse(text).atStartOfDay(zone)
                else -> when (val read = dayAndHour.parseBest(text, OffsetDateTime::from, LocalDateTime::from)) {
                    is OffsetDateTime -> read.toZonedDateTime()
                    else -> (read as LocalDateTime).atZone(zone)
                }
            }.toInstant().toEpochMilli().toDouble()
        } catch (_: DateTimeException) {
            throw CriteriaException("invalid date \"$text\": use YYYY, YYYY-MM, YYYY-MM-DD, YYYY-MM-DD HH:MM:SS or RFC 3339")
        }
    }
}
