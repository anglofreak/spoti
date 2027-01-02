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

import com.metrolist.spotify.models.SpotifyPodcastTopic
import com.metrolist.spotify.models.SpotifyTopicShows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks how the podcast subjects and the shows of one subject are read from Browse answers. */
class PodcastTopicsTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    @Test
    fun topicsPutTheGeneralSubjectOfEachGroupFirstAndDropRepeats() {
        // Shortened from the web player's "All podcast categories" browsePage answer.
        val browse = json("""
            {"sections":{"items":[
              {"sectionItems":{"items":[
                {"uri":"spotify:page:0JQ5DAqbMKFRCdce9Dl6ax","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#1e3264"},"title":{"transformedLabel":"Arts & Entertainment"}}}}}},
                {"uri":"spotify:page:0JQ5DAqbMKFNr6gDrHHVKL","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#af2896"},"title":{"transformedLabel":"Comedy"}}}}}},
                {"uri":"spotify:page:0JQ5DAqbMKFOlzZdhS87Lt","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#477d95"},"title":{"transformedLabel":"Video Games"}}}}}}
              ]}},
              {"sectionItems":{"items":[
                {"uri":"spotify:page:0JQ5DAqbMKFQRiNGmKYj3B","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#e61e32"},"title":{"transformedLabel":"Business & Technology"}}}}}},
                {"uri":"spotify:page:0JQ5IMCbQBLkCuGhI0Epb1","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#af2896"},"title":{"transformedLabel":"Economics"}}}}}}
              ]}},
              {"sectionItems":{"items":[
                {"uri":"spotify:page:0JQ5DAqbMKFHAsyQVXtkEA","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#148a08"},"title":{"transformedLabel":"Games"}}}}}},
                {"uri":"spotify:page:0JQ5IMCbQBLtqWiaa5oQu8","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#0d73ec"},"title":{"transformedLabel":"Video games"}}}}}}
              ]}},
              {"sectionItems":{"items":[
                {"uri":"spotify:page:0JQ5DAqbMKFJxB6x6hfvv0","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#e8115b"},"title":{"transformedLabel":"True Crime"}}}}}},
                {"uri":"spotify:page:blank","content":{"data":{"data":{"cardRepresentation":{"backgroundColor":{"hex":"#000000"},"title":{"transformedLabel":"   "}}}}}},
                {"content":{"data":{"data":{"cardRepresentation":{"title":{"transformedLabel":"No Uri"}}}}}}
              ]}}
            ]}}
        """)
        val topics = PodcastTopics.topicsIn(browse)
        assertEquals(
            listOf(
                SpotifyPodcastTopic("spotify:page:0JQ5DAqbMKFRCdce9Dl6ax", "Arts & Entertainment", "#1e3264"),
                SpotifyPodcastTopic("spotify:page:0JQ5DAqbMKFQRiNGmKYj3B", "Business & Technology", "#e61e32"),
                SpotifyPodcastTopic("spotify:page:0JQ5DAqbMKFHAsyQVXtkEA", "Games", "#148a08"),
                SpotifyPodcastTopic("spotify:page:0JQ5DAqbMKFJxB6x6hfvv0", "True Crime", "#e8115b"),
                SpotifyPodcastTopic("spotify:page:0JQ5DAqbMKFNr6gDrHHVKL", "Comedy", "#af2896"),
                SpotifyPodcastTopic("spotify:page:0JQ5IMCbQBLkCuGhI0Epb1", "Economics", "#af2896"),
                SpotifyPodcastTopic("spotify:page:0JQ5IMCbQBLtqWiaa5oQu8", "Video games", "#0d73ec"),
            ),
            topics,
        )
        assertTrue(PodcastTopics.topicsIn(json("{}")).isEmpty())
    }

    @Test
    fun showsPicksTheLongestShowSectionAndSkipsEpisodesAndAudiobooks() {
        // Shortened from the web player's "Comedy" browsePage answer.
        val browse = json("""
            {"sections":{"items":[
              {"uri":"spotify:section:0JQ5IMCbQBLjcRuILG1gKb","sectionItems":{"totalCount":10,"items":[
                {"uri":"spotify:show:730O5800vNDz8FBzvo3y8p","content":{"data":{"__typename":"Podcast","uri":"spotify:show:730O5800vNDz8FBzvo3y8p","name":"Ride","publisher":{"name":"Dear Media"}}}}
              ]}},
              {"uri":"spotify:section:0JQ5IMCbQBLCCUiu7ogltP","sectionItems":{"totalCount":2000,"items":[
                {"uri":"spotify:episode:3a03vc9ODPY122QjZvGrTg","content":{"data":{"__typename":"Episode","uri":"spotify:episode:3a03vc9ODPY122QjZvGrTg","name":"An episode"}}}
              ]}},
              {"uri":"spotify:section:0JQ5IMCbQBLjFyFWSr01uF","sectionItems":{"totalCount":1000,"items":[
                {"uri":"spotify:show:4rOoJ6Egrf8K2IrywzwOMk","content":{"data":{"__typename":"Podcast","uri":"spotify:show:4rOoJ6Egrf8K2IrywzwOMk","name":"The Joe Rogan Experience","publisher":{"name":"Joe Rogan"},"mediaType":"MIXED","coverArt":{"sources":[{"width":300,"height":300,"url":"https://i.scdn.co/image/small"},{"width":640,"height":640,"url":"https://i.scdn.co/image/large"}]}}}},
                {"uri":"spotify:show:book1","content":{"data":{"__typename":"Audiobook","uri":"spotify:show:book1","name":"A Book","publisher":{"name":"Press"}}}},
                {"uri":"spotify:episode:skipped","content":{"data":{"__typename":"Episode","uri":"spotify:episode:skipped","name":"Skip me"}}},
                {"uri":"spotify:show:6PwE1CIZsgfrhX6Bw96PUN","content":{"data":{"__typename":"Podcast","uri":"spotify:show:6PwE1CIZsgfrhX6Bw96PUN","name":"This Past Weekend","publisher":{"name":"Theo Von"},"mediaType":"MIXED"}}}
              ]}}
            ]}}
        """)
        val found = PodcastTopics.showsIn(browse)
        assertEquals("spotify:section:0JQ5IMCbQBLjFyFWSr01uF", found.section)
        assertEquals(1000, found.total)
        assertEquals(4, found.read)
        assertEquals(listOf("4rOoJ6Egrf8K2IrywzwOMk", "6PwE1CIZsgfrhX6Bw96PUN"), found.shows.map { it.id })
        assertEquals("https://i.scdn.co/image/large", found.shows.first().imageUrl)
        assertEquals("Joe Rogan", found.shows.first().publisher)

        assertEquals(SpotifyTopicShows(), PodcastTopics.showsIn(json("""{"sections":{"items":[]}}""")))
    }
}
