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
package com.music.spotui.recognize

import com.music.spotui.recognize.LookupAnswer.Why
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the microphone is on, when the service is asked, and what is made of its answers. */
class SongListenerTest {
    private val asked = Collections.synchronizedList(ArrayList<Long>())
    private val match = LookupAnswer.Match(NamedSong("Song", "Artist"))

    private fun listen(sound: SoundSource, onHeard: () -> Unit = {}, onLevel: (Float) -> Unit = {}, answer: (Int) -> LookupAnswer): LookupAnswer? = runBlocking {
        SongListener(sound) { uri, ms ->
            assertTrue(uri.startsWith("data:audio/vnd.shazam.sig;base64,"))
            asked += ms
            answer(asked.size)
        }.listen(onLevel, onHeard)
    }

    @Test
    fun `the first match ends the listening`() {
        val sound = TestSound(TestSound.tones(), pace = 1)
        assertEquals(match, listen(sound) { match })
        assertEquals(listOf(5_000L), asked)
        assertEquals(1, sound.closed.get())
        assertFalse(sound.on)
        assertTrue("it went on for ${sound.seconds} seconds", sound.seconds < 9)
    }

    @Test
    fun `without a match it asks again and ends after twelve seconds of sound`() {
        val sound = TestSound(TestSound.tones(), pace = 1)
        var closedWhenHeard = false
        var levels = 0
        assertEquals(LookupAnswer.NoMatch, listen(sound, { closedWhenHeard = !sound.on }, { levels++ }) { LookupAnswer.NoMatch })
        assertEquals(listOf(5_000L, 9_000L, 12_000L), asked)
        assertEquals(12f, sound.seconds, 0.01f)
        assertTrue("the microphone is off while the last answer is awaited", closedWhenHeard)
        assertEquals(12 * 20, levels)
    }

    @Test
    fun `a later match counts as well`() {
        assertEquals(match, listen(TestSound(TestSound.tones(), pace = 1)) { if (it == 3) match else LookupAnswer.NoMatch })
        assertEquals(3, asked.size)
    }

    @Test
    fun `a service that is slow is not asked twice at once, and the microphone does not wait for it`() {
        val sound = TestSound(TestSound.tones())
        val answer = listen(sound) {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            // The first answer comes when everything was heard.
            while (it == 1 && sound.on && System.nanoTime() < until) Thread.sleep(5)
            if (it == 2) match else LookupAnswer.NoMatch
        }
        assertEquals(match, answer)
        assertEquals(listOf(5_000L, 12_000L), asked)
    }

    @Test
    fun `an error of the service ends it`() {
        assertEquals(LookupAnswer.Failed(Why.UNREACHABLE), listen(TestSound(TestSound.tones(), pace = 1)) { LookupAnswer.Failed(Why.UNREACHABLE) })
        assertEquals(1, asked.size)
    }

    @Test
    fun `silence is not sent`() {
        assertEquals(LookupAnswer.NoMatch, listen(TestSound(TestSound.silence())) { match })
        assertEquals(emptyList<Long>(), asked)
    }

    @Test
    fun `silence because another app has the microphone ends it after a second`() {
        val sound = TestSound(TestSound.silence(), withheld = true)
        assertNull(listen(sound) { match })
        assertEquals(1f, sound.seconds, 0.01f)
        assertFalse(sound.on)
    }

    @Test
    fun `no microphone, and one that is taken away`() {
        val none = TestSound(TestSound.tones(), opens = false)
        assertNull(listen(none) { match })
        val taken = TestSound(TestSound.tones(3))
        assertNull(listen(taken) { match })
        assertFalse(taken.on)
        assertEquals(emptyList<Long>(), asked)
    }

    @Test
    fun `whoever leaves turns the microphone off at once, also while the service is asked`() = runBlocking {
        for (moment in listOf("listening", "asking")) {
            val sound = TestSound(TestSound.tones(60), pace = 5)
            val asking = CountDownLatch(1)
            val answers = CountDownLatch(1)
            val job = launch(Dispatchers.Default) {
                SongListener(sound) { _, _ ->
                    asking.countDown()
                    answers.await(20, TimeUnit.SECONDS)
                    match
                }.listen({}, {})
            }
            if (moment == "asking") assertTrue(asking.await(20, TimeUnit.SECONDS)) else while (sound.read == 0) Thread.sleep(2)
            val before = System.nanoTime()
            job.cancelAndJoin()
            val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before)
            answers.countDown()
            assertFalse(moment, sound.on)
            assertTrue("$moment: it took $took ms", took < 1_000)
        }
    }
}
