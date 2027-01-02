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

import android.app.Application
import com.metrolist.spotify.models.SpotifyPodcastCharts
import com.metrolist.spotify.models.SpotifyPodcastCharts.Row
import com.music.spotui.stream.SourceLanguageTables
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks the names of podcast charts in languages the service has and in those it answers in English, and the way to a chart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChartNamesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val top = Row("spotify:podcastcharts:chart:top:us", "Top Podcasts USA", "", "picture")
    private val comedy = Row("spotify:podcastcharts:chart:category:us:comedy", "Top Comedy Podcasts USA", "", "picture")
    private val countries = Row("spotify:podcastcharts:regions", "Podcast charts by country", "", "")
    private val home = SpotifyPodcastCharts("spotify:podcastcharts", "Podcast charts", "USA", rows = listOf(top, comedy, countries))
    private val chart = SpotifyPodcastCharts(
        "spotify:podcastcharts:chart:top:us", "Top Podcasts", "USA", "Top podcasts, updated daily.",
        rows = listOf(Row("spotify:show:1", "A show", "", "", place = 1)),
    )

    @Test
    fun englishNamesStayAsTheServiceWritesThem() {
        val names = ChartNames(home)
        assertEquals("Podcast charts", names.title)
        assertEquals("USA", names.region)
        assertEquals(listOf("Top Podcasts USA", "Top Comedy Podcasts USA", "Podcast charts by country"), home.rows.map(names::of))
        assertEquals("Top podcasts, updated daily.", ChartNames(chart).about)
    }

    @Test
    fun namesTheServiceHasOnlyInEnglishAreLookedUp() {
        SourceLanguageTables.inLanguage(app, "ru") {
            val names = ChartNames(home)
            assertEquals("Чарты подкастов", names.title)
            assertEquals("Соединенные Штаты", names.region)
            assertEquals(listOf("Топ подкастов", "Топ подкастов: юмор", "Чарты подкастов по странам"), home.rows.map(names::of))

            val own = ChartNames(chart)
            assertEquals("Топ подкастов", own.title)
            assertEquals("Соединенные Штаты", own.region)
            assertEquals("Лучшие подкасты, обновляется ежедневно.", own.about)

            val list = SpotifyPodcastCharts("spotify:podcastcharts:regions", "Podcast charts by country", rows = listOf(Row("spotify:podcastcharts:region:de", "Germany", "", "")))
            assertEquals("Германия", ChartNames(list).of(list.rows.single()))
        }
    }

    @Test
    fun translatedAnswersAreLeftAlone() {
        SourceLanguageTables.inLanguage(app, "de") {
            val page = home.copy(title = "Podcast-Charts", rows = listOf(top.copy(title = "Top-Podcasts – USA")))
            val names = ChartNames(page)
            assertEquals("Podcast-Charts", names.title)
            assertEquals("USA", names.region)
            assertEquals("Top-Podcasts – USA", names.of(page.rows.single()))
        }
    }

    @Test
    fun theChartOfTheListenersCountryIsFoundThroughItsPage() = runBlocking {
        val asked = ArrayList<String>()
        suspend fun read(uri: String): Result<SpotifyPodcastCharts> {
            asked += uri
            return Result.success(if (uri == PodcastChartPages.HOME) home else chart)
        }
        assertEquals(chart, PodcastChartPages.page(PodcastChartPages.TOP, ::read).getOrThrow())
        assertEquals(listOf(PodcastChartPages.HOME, top.uri), asked)
        assertEquals(home, PodcastChartPages.page(PodcastChartPages.HOME, ::read).getOrThrow())
        assertTrue(PodcastChartPages.page(PodcastChartPages.TOP) { Result.failure(IllegalStateException()) }.isFailure)
    }
}
