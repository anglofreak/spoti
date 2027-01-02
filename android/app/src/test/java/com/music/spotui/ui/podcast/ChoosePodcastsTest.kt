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
import android.os.Looper
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyPodcastTopic
import com.metrolist.spotify.models.SpotifyTopicShows
import com.music.spotui.podcast.ShowInfo
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks how "Choose podcasts" loads subjects, avoids repeated shows, retries failures and keeps picks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChoosePodcastsTest {
    private fun topic(id: String) = SpotifyPodcastTopic("spotify:page:$id", "Topic $id", "#1e3264")

    private fun feedShow(id: String) = SpotifyHomeFeedItem.Show(
        uri = "spotify:show:$id",
        id = id,
        name = "Show $id",
        publisher = "Pub $id",
        imageUrl = "https://example.invalid/$id.jpg",
        audiobook = false,
    )

    private fun showInfo(id: String) = ShowInfo(id, "Show $id", "Pub $id", "", "", followed = false)

    private class FakeSource(
        var topicsResult: () -> Result<List<SpotifyPodcastTopic>> = { Result.success(emptyList()) },
        var firstResult: (SpotifyPodcastTopic) -> Result<SpotifyTopicShows> = { Result.success(SpotifyTopicShows()) },
        var moreResult: (String, Int) -> Result<SpotifyTopicShows> = { _, _ -> Result.success(SpotifyTopicShows()) },
    ) : TopicSource {
        override suspend fun topics() = topicsResult()
        override suspend fun first(topic: SpotifyPodcastTopic) = firstResult(topic)
        override suspend fun more(section: String, offset: Int) = moreResult(section, offset)
    }

    private fun readTopics(vm: ChoosePodcasts) {
        vm.read()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun loadsFirstShowsAndMoreOverSeveralAnswers() = runBlocking {
        val t1 = topic("comedy")
        val moreOffsets = mutableListOf<Int>()
        val source = FakeSource(
            topicsResult = { Result.success(listOf(t1)) },
            firstResult = {
                Result.success(SpotifyTopicShows(listOf(feedShow("s1"), feedShow("s2"), feedShow("s3")), "sec-1", total = 7, read = 3))
            },
            moreResult = { section, offset ->
                assertEquals("sec-1", section)
                moreOffsets += offset
                when (offset) {
                    3 -> Result.success(SpotifyTopicShows(listOf(feedShow("s4"), feedShow("s5")), section, total = 7, read = 2))
                    5 -> Result.success(SpotifyTopicShows(listOf(feedShow("s6"), feedShow("s7")), section, total = 7, read = 2))
                    else -> Result.success(SpotifyTopicShows(emptyList(), section, total = 7, read = 0))
                }
            },
        )
        val vm = ChoosePodcasts(source)
        readTopics(vm)
        val row = vm.rows!!.single()

        vm.fill(row, 2)
        assertEquals(listOf("s1", "s2"), row.shown.map { it.id })
        assertEquals(listOf("s3"), row.waiting.map { it.id })
        assertTrue(row.read)
        assertFalse(row.complete)
        assertEquals(emptyList<Int>(), moreOffsets)

        // Asking for 8 reads two further pages (offsets 3 and 5) and stops at total.
        vm.fill(row, 8)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5", "s6", "s7"), row.shown.map { it.id })
        assertTrue(row.waiting.isEmpty())
        assertTrue(row.complete)
        assertEquals(listOf(3, 5), moreOffsets)
    }

    @Test
    fun aShowUnderAnotherSubjectIsLeftOut() = runBlocking {
        val t1 = topic("arts")
        val t2 = topic("comedy")
        val source = FakeSource(
            topicsResult = { Result.success(listOf(t1, t2)) },
            firstResult = { topic ->
                when (topic) {
                    // s1 is shown, s2 stays waiting in row 0.
                    t1 -> Result.success(SpotifyTopicShows(listOf(feedShow("s1"), feedShow("s2")), "sec-1", total = 2, read = 2))
                    // Both s1 (shown) and s2 (waiting) belong to row 0 already; s3 is kept, then more brings s4.
                    else -> Result.success(SpotifyTopicShows(listOf(feedShow("s1"), feedShow("s2"), feedShow("s3")), "sec-2", total = 4, read = 3))
                }
            },
            moreResult = { section, offset ->
                assertEquals("sec-2", section)
                assertEquals(3, offset)
                Result.success(SpotifyTopicShows(listOf(feedShow("s4")), section, total = 4, read = 1))
            },
        )
        val vm = ChoosePodcasts(source)
        readTopics(vm)
        val rows = vm.rows!!

        vm.fill(rows[0], 1)
        assertEquals(listOf("s1"), rows[0].shown.map { it.id })
        assertEquals(listOf("s2"), rows[0].waiting.map { it.id })

        vm.fill(rows[1], 2)
        assertEquals(listOf("s3", "s4"), rows[1].shown.map { it.id })
    }

    @Test
    fun failedAnswersLeaveStateAloneAndAreAskedAgain() = runBlocking {
        val t1 = topic("news")
        var failTopics = true
        var failFirst = true
        var failMore = true
        var moreCalls = 0
        val source = FakeSource(
            topicsResult = { if (failTopics) Result.failure(IOException("offline")) else Result.success(listOf(t1)) },
            firstResult = {
                if (failFirst) Result.failure(IOException("timeout"))
                else Result.success(SpotifyTopicShows(listOf(feedShow("s1"), feedShow("s2")), "sec-n", total = 4, read = 2))
            },
            moreResult = { section, offset ->
                moreCalls++
                if (failMore) Result.failure(IOException("timeout"))
                else Result.success(SpotifyTopicShows(listOf(feedShow("s3"), feedShow("s4")), section, total = 4, read = 2))
            },
        )
        val vm = ChoosePodcasts(source)
        readTopics(vm)
        assertNull(vm.rows)
        assertTrue(vm.failed)

        failTopics = false
        readTopics(vm)
        assertFalse(vm.failed)
        val row = vm.rows!!.single()

        vm.fill(row, 2)
        assertTrue(row.shown.isEmpty())
        assertFalse(row.read)
        assertFalse(row.complete)

        failFirst = false
        vm.fill(row, 2)
        assertEquals(listOf("s1", "s2"), row.shown.map { it.id })

        vm.fill(row, 4)
        assertEquals(listOf("s1", "s2"), row.shown.map { it.id })
        assertFalse(row.complete)
        assertEquals(1, moreCalls)

        failMore = false
        vm.fill(row, 4)
        assertEquals(listOf("s1", "s2", "s3", "s4"), row.shown.map { it.id })
        assertEquals(2, moreCalls)
    }

    @Test
    fun aSubjectWithoutShowsCompletesEmpty() = runBlocking {
        val t1 = topic("empty")
        val source = FakeSource(
            topicsResult = { Result.success(listOf(t1)) },
            firstResult = { Result.success(SpotifyTopicShows(emptyList(), "sec-e", total = 0, read = 0)) },
        )
        val vm = ChoosePodcasts(source)
        readTopics(vm)
        val row = vm.rows!!.single()

        vm.fill(row, 2)
        assertTrue(row.shown.isEmpty())
        assertTrue(row.complete)
    }

    @Test
    fun picksSearchAddsAndChangesFollowTheListenersChoices() {
        val vm = ChoosePodcasts(FakeSource())
        val followed = setOf("kept")
        val fresh = showInfo("fresh")
        val kept = showInfo("kept")
        val searched = showInfo("searched")

        assertFalse(vm.isOn(fresh, followed))
        assertTrue(vm.isOn(kept, followed))

        // Turning a show on and off again leaves no change to send.
        vm.turn(fresh, followed)
        assertTrue(vm.isOn(fresh, followed))
        assertEquals(listOf(fresh to true), vm.changes())
        vm.turn(fresh, followed)
        assertFalse(vm.isOn(fresh, followed))
        assertTrue(vm.changes().isEmpty())

        // Unfollowing a show already followed records false; turning it back removes the change.
        vm.turn(kept, followed)
        assertFalse(vm.isOn(kept, followed))
        assertEquals(listOf(kept to false), vm.changes())

        // Adding from search puts the show first and checks it on; adding again moves it to the top without turning it off.
        vm.add(searched, followed)
        vm.add(fresh, followed)
        vm.add(searched, followed)
        assertEquals(listOf("searched", "fresh"), vm.found.map { it.id })
        assertTrue(vm.isOn(searched, followed))
        assertTrue(vm.isOn(fresh, followed))
        assertEquals(listOf(kept to false, searched to true, fresh to true), vm.changes())
    }

    @Test
    fun gridColumnsFullRowsAndTopicColours() {
        assertEquals(3, columnsIn(200.dp))
        assertEquals(3, columnsIn(378.dp))
        assertEquals(4, columnsIn(504.dp))
        assertEquals(8, columnsIn(1500.dp))

        assertEquals(2, fullRows(0, 3))
        assertEquals(2, fullRows(2, 3))
        assertEquals(8, fullRows(2, 3, rows = 2))
        assertEquals(5, fullRows(3, 3))
        assertEquals(3, fullRows(2, 4))

        assertEquals(Color(0xFF1E3264), colorOf("#1e3264"))
        assertEquals(Color(0xFFAF2896), colorOf("af2896"))
        assertEquals(Color(0xFF535353), colorOf(""))
        assertEquals(Color(0xFF535353), colorOf("#123"))
        assertEquals(Color(0xFF535353), colorOf("#zzzzzz"))
    }
}
