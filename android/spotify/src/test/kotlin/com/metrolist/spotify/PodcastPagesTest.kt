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

package com.metrolist.spotify

import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyPodcastCharts
import com.metrolist.spotify.models.SpotifyReputation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads the pages on which podcasts are found: the charts, "Browse", and what all listeners see about a show. */
class PodcastPagesTest {
    private fun m(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    private fun answer(vararg entries: Pair<String, ByteArray>) = m {
        bytes(2, m {
            for ((uri, details) in entries) bytes(3, m {
                string(2, uri)
                bytes(3, m { string(1, "type.googleapis.com/x"); bytes(2, details) })
            })
        })
    }

    @Test
    fun aShowHasItsPlaceInTheChartsAndItsMark() {
        val first = m {
            bytes(7, m { bytes(1, m { string(1, "Top Podcasts") }); varint(2, 1) })
            bytes(8, m { varint(2, 942_855) })
            bytes(9, m { varint(2, 1) })
        }
        val read = PodcastCatalog.reputationsIn(answer("spotify:show:a" to first, "spotify:show:b" to m { bytes(8, m { varint(2, 3) }) }))
        assertEquals("Top Podcasts", read.getValue("spotify:show:a").chart)
        assertEquals(1, read.getValue("spotify:show:a").place)
        assertTrue(read.getValue("spotify:show:a").verified)
        assertEquals(SpotifyReputation(), read.getValue("spotify:show:b"))
    }

    @Test
    fun aShowNamesItsSubjects() {
        fun topic(name: String) = m { string(1, "spotify:genre:x"); string(2, name) }
        val read = PodcastCatalog.topicsIn(answer("spotify:show:a" to m { bytes(1, topic("Education")); bytes(1, topic("Kids & Family")) }, "spotify:show:b" to m {}))
        assertEquals(mapOf("spotify:show:a" to listOf("Education", "Kids & Family")), read)
    }

    @Test
    fun aChartSaysHowEachShowMoved() {
        fun row(name: String, place: Int, icon: String) = """{"text":{"title":"$name","subtitle":"Studio"},"images":{"main":{"uri":"https://i.example/$place"}},
            "custom":{"rowIndex":$place,"rankIcon":"$icon"},"events":{"click":{"name":"navigate","data":{"uri":"spotify:show:$place"}}}}"""
        val page = PodcastCharts.read("spotify:podcastcharts:chart:top:us", json("""{"header":{"text":{"title":"Top Podcasts","subtitle":"USA","description":"Top podcasts, updated daily."},
            "images":{"main":{"uri":"https://i.example/chart"}},"custom":{"color":"#2D46B9"}},
            "body":[${row("One", 1, "none")},${row("Two", 2, "up")},${row("Three", 3, "down")},${row("Four", 4, "new")},{"text":{"title":"No address"}}]}"""))
        assertEquals(listOf("Top Podcasts", "USA", "#2D46B9", "https://i.example/chart"), listOf(page.title, page.region, page.color, page.picture))
        assertEquals(listOf(1, 2, 3, 4), page.rows.map { it.place })
        assertEquals(listOf("NONE", "UP", "DOWN", "NEW"), page.rows.map { it.move.name })
        assertEquals(SpotifyPodcastCharts.Row("spotify:show:2", "Two", "Studio", "https://i.example/2", 2, SpotifyPodcastCharts.Move.UP), page.rows[1])
    }

    @Test
    fun aListOfChartsHasNoPlaces() {
        val page = PodcastCharts.read("spotify:podcastcharts", json("""{"title":"Podcast charts","body":[
            {"text":{"title":"Podcast charts by country"},"events":{"click":{"data":{"uri":"spotify:podcastcharts:regions"}}}}]}"""))
        assertEquals("Podcast charts", page.title)
        assertEquals(0, page.rows.single().place)
    }

    @Test
    fun aPageHasItsHeadAndTheSectionsThatHoldSomething() {
        val page = BrowseCatalog.pageIn(json("""{"header":{"title":{"transformedLabel":"History"},"color":{"hex":"#2D46B9"},
              "backgroundImage":{"sources":[{"url":"small","width":300},{"url":"large","width":1200}]}},
            "sections":{"items":[
              {"uri":"spotify:section:a","data":{"__typename":"BrowseGenericSectionData","title":{"transformedLabel":"For the History Buffs"}},
               "sectionItems":{"totalCount":9,"items":[
                 {"uri":"spotify:show:s","content":{"__typename":"PodcastOrAudiobookResponseWrapper","data":{"__typename":"Podcast","uri":"spotify:show:s","name":"Snacks","publisher":{"name":"Studio"}}}},
                 {"uri":"spotify:x:y","content":{"__typename":"SomethingNew","data":{}}}]}},
              {"uri":"spotify:section:b","data":{"title":{"transformedLabel":"Nothing"}},"sectionItems":{"totalCount":0,"items":[]}},
              {"uri":"spotify:section:c","data":{"__typename":"BrowseRelatedSectionData"},"sectionItems":{"totalCount":1,"items":[
                 {"uri":"spotify:page:all","content":{"__typename":"BrowseSectionContainerWrapper","data":{"data":{"cardRepresentation":{
                   "title":{"transformedLabel":"See all categories"},"backgroundColor":{"hex":"#1f1f1f"},"artwork":{"sources":[{"url":"tile"}]}}}}}}]}}]}}"""))
        assertEquals(listOf("History", "#2D46B9", "large"), listOf(page.title, page.color, page.picture))
        assertEquals(listOf("spotify:section:a", "spotify:section:c"), page.sections.map { it.uri })
        val (shows, all) = page.sections
        assertEquals("Snacks", (shows.items.single() as SpotifyHomeFeedItem.Show).name)
        // An entry of an unknown kind counts as read, so the next request goes on after it.
        assertEquals(9 to 2, shows.total to shows.read)
        assertFalse(shows.link)
        assertTrue(all.link)
        assertEquals(listOf("spotify:page:all", "See all categories", "#1f1f1f", "tile"), all.pages.single().let { listOf(it.uri, it.name, it.color, it.picture) })
    }
}
