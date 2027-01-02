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

package com.music.spotui.ui.podcast

import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** What stands between two facts of an episode. */
internal const val FACT = " • "

/**
 * The day of [iso] as the lists name it: "Today", "Yesterday", "Mon" within a week, "Dec 3" this year and
 * "Dec 3, 2024" before. As in the official app it is the day that the catalog names (UTC) everywhere; west of it
 * that can be tomorrow, which counts as today.
 */
internal fun episodeDay(iso: String, today: LocalDate = LocalDate.now()): String {
    val date = runCatching { LocalDate.parse(iso.take(10)) }.getOrNull() ?: return ""
    val locale = runCatching { Locale.forLanguageTag(Lang.tag()) }.getOrDefault(Locale.getDefault())
    return when {
        date == today || date == today.plusDays(1) -> Lang.t("Today")
        date == today.minusDays(1) -> Lang.t("Yesterday")
        date < today && date >= today.minusDays(7) -> DateText.of(date, "EEE", locale)
        date.year == today.year -> DateText.of(date, "MMMd", locale)
        else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }
}

/** When an episode of a feed came out: "3 hours ago", "Yesterday", "2 days ago", "3 weeks ago", and its day after a month. */
internal fun episodeAge(iso: String, now: Long = System.currentTimeMillis()): String {
    val at = runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
    // A release that names only its day is said to be at midnight, which tells nothing about the hour.
    val hourKnown = at != null && at % (24 * 3_600_000L) != 0L
    val days = if (at == null || now < at) 0L else (now - at) / (24 * 3_600_000L)
    return if (at != null && now >= at && (if (days == 0L) hourKnown else days in 2 until 30)) agoText(iso, now) else episodeDay(iso, Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate())
}

/** A length to the nearest minute: "54min", "1h 4m", "2h"; one below a minute in seconds. */
internal fun episodeMinutes(ms: Long): String {
    if (ms in 1 until 59_500L) return Lang.format("{}s", (ms + 500L) / 1000L)
    val total = ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
    return when {
        total < 60 -> Lang.format("{}min", total)
        total % 60 == 0L -> Lang.format("{}h", total / 60)
        else -> Lang.format("{}h {}m", total / 60, total % 60)
    }
}

/** How long [episode] is, how much of it is left, or that it was heard to its end. */
internal fun episodeLength(episode: EpisodeInfo, entry: PodcastProgress.Entry?): String = when {
    entry?.played == true -> facts(if (episode.durationMs > 0) episodeMinutes(episode.durationMs) else "", Lang.t("Finished"))
    entry != null && entry.positionMs > 0 && episode.durationMs > 0 -> Lang.format("{} left", episodeMinutes(episode.durationMs - entry.catalogMs))
    episode.durationMs > 0 -> episodeMinutes(episode.durationMs)
    else -> ""
}

/** The given facts in one line, without the empty ones. */
internal fun facts(vararg parts: String): String = parts.filter { it.isNotBlank() }.joinToString(FACT)

/** "Dec 3 • 54min", "Dec 3 • 12min left" or "Dec 3 • 54min • Finished". */
internal fun episodeMeta(episode: EpisodeInfo, entry: PodcastProgress.Entry?): String = facts(episodeDay(episode.releaseDate), episodeLength(episode, entry))

/** A time as a clock shows it: "07:38", "1:07:38". */
internal fun clockText(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val hours = total / 3600
    val rest = String.format(Locale.ROOT, "%02d:%02d", total % 3600 / 60, total % 60)
    return if (hours > 0) "$hours:$rest" else rest
}
