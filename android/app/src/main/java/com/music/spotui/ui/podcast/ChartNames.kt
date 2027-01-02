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

import com.metrolist.spotify.models.SpotifyPodcastCharts
import com.music.spotui.stream.Lang
import java.util.Locale

/**
 * The names on a [page] of the podcast charts in the app's language. The service has them in some languages and
 * answers in English for the others; those names are looked up here, without the country that stands behind each.
 */
internal class ChartNames(private val page: SpotifyPodcastCharts) {
    private val english = Lang.t(page.title) != page.title

    val title: String = Lang.t(page.title)

    val region: String = if (page.region.isNotEmpty() && english) country(page.rows.firstNotNullOfOrNull { codeIn(it.uri) } ?: codeIn(page.uri), page.region) else page.region

    val about: String = when {
        !english || page.about.isEmpty() -> page.about
        page.title.startsWith("Trending") -> Lang.t("Trending podcasts, updated daily.")
        else -> Lang.t("Top podcasts, updated daily.")
    }

    fun of(row: SpotifyPodcastCharts.Row): String {
        if (!english) return row.title
        if (":region:" in row.uri) return country(codeIn(row.uri), row.title)
        val plain = row.title.removeSuffix(" ${page.region}")
        return Lang.t(plain).takeIf { it != plain } ?: row.title
    }

    private fun country(code: String?, name: String): String =
        code?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.forLanguageTag(Lang.tag())) }?.takeIf { it.isNotBlank() } ?: name

    /** The two letters of the country in an address such as "spotify:podcastcharts:chart:top:us". */
    private fun codeIn(uri: String): String? = uri.takeIf { "podcastcharts" in it }?.split(':')?.firstOrNull { it.length == 2 }
}
