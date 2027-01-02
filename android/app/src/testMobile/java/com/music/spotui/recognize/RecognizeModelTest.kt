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

import android.app.Application
import android.content.Context
import android.os.Looper
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.recognize.LookupAnswer.Why
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the page goes through, and what becomes of the app's own music meanwhile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecognizeModelTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val named = NamedSong("toxic", "britney spears", "", "USJI10301017", "https://c/named")
    private val track = SongsModel(7, "Toxic", "In The Zone", "Britney Spears", "https://c/track", "spotify:track:x", "x")
    private val models = ArrayList<RecognizeModel>()

    private inner class Music(var playing: Boolean) : OwnMusic {
        val said = ArrayList<String>()
        var call = false

        override fun pause(): Boolean = playing.also { if (it) said += "pause"; playing = false }

        override fun goOn() {
            said += "on"
            playing = true
        }

        override fun plays() = playing
        override fun inCall() = call
    }

    @Before
    @After
    fun clean() {
        models.forEach { it.stop() }
        idle()
        HeardSongs.clear(context)
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private var online = false

    private fun model(music: OwnMusic, sound: SoundSource, find: suspend (NamedSong) -> SongsModel? = { track }, answer: () -> LookupAnswer) =
        RecognizeModel(context, music, { sound }, { _, _ -> answer() }, find, online = { online }).also { models += it }

    private fun until(what: String, there: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!there()) {
            assertTrue("$what did not come", System.nanoTime() < end)
            idle(10)
            Thread.sleep(2)
        }
    }

    @Test
    fun `a song is found, and the music goes on`() {
        val music = Music(playing = true)
        val sound = TestSound(TestSound.tones(), pace = 1)
        val model = model(music, sound) { LookupAnswer.Match(named) }
        assertEquals(RecognizeState.Idle, model.state)
        assertEquals("nothing listens before it is asked to", 0, sound.opened.get())
        model.start()
        assertEquals(RecognizeState.Listening(heard = false), model.state)
        assertEquals(listOf("pause"), music.said)
        assertEquals("the music has to be gone first", 0, sound.opened.get())
        until("the song") { (model.state as? RecognizeState.Found)?.looking == false }
        assertEquals(RecognizeState.Found(named, track, looking = false), model.state)
        assertEquals(listOf("pause", "on"), music.said)
        assertFalse(sound.on)
        assertEquals(0f, model.level)
        until("the list") { model.heard.singleOrNull()?.trackId == "x" }
        assertEquals(track.title, HeardSongs.all(context).single().song.title)
    }

    @Test
    fun `music that does not play here is left alone`() {
        val music = Music(playing = false)
        val model = model(music, TestSound(TestSound.silence())) { LookupAnswer.NoMatch }
        model.start()
        until("the end") { model.state == RecognizeState.Empty("No match found") }
        assertEquals(emptyList<String>(), music.said)
        assertEquals(emptyList<HeardSong>(), model.heard)
    }

    @Test
    fun `leaving the page ends it at once`() {
        val music = Music(playing = true)
        val sound = TestSound(TestSound.tones(60), pace = 5)
        val model = model(music, sound) { LookupAnswer.NoMatch }
        model.start()
        until("the microphone") { sound.on }
        model.stop()
        assertEquals(RecognizeState.Idle, model.state)
        until("the end") { !sound.on && music.said.size == 2 }
        assertEquals(listOf("pause", "on"), music.said)
        idle(1_000)
        assertEquals(1, sound.opened.get())
        assertEquals(RecognizeState.Idle, model.state)
    }

    @Test
    fun `leaving before the microphone is on never turns it on`() {
        val sound = TestSound(TestSound.tones())
        val model = model(Music(playing = true), sound) { LookupAnswer.NoMatch }
        model.start()
        model.stop()
        idle(2_000)
        assertEquals(0, sound.opened.get())
    }

    @Test
    fun `a call ends it, and it does not begin during one`() {
        val music = Music(playing = false)
        val sound = TestSound(TestSound.tones(60), pace = 5)
        val model = model(music, sound) { LookupAnswer.NoMatch }
        model.start()
        until("the microphone") { sound.on }
        music.call = true
        until("the end") { model.state == RecognizeState.Idle && !sound.on }
        model.start()
        idle(1_000)
        assertEquals(RecognizeState.Empty("The microphone is not available"), model.state)
        assertEquals(1, sound.opened.get())
    }

    @Test
    fun `music that the listener starts ends it and plays on`() {
        val music = Music(playing = true)
        val sound = TestSound(TestSound.tones(60), pace = 5)
        val model = model(music, sound) { LookupAnswer.NoMatch }
        model.start()
        until("the microphone") { sound.on }
        music.playing = true
        until("the end") { model.state == RecognizeState.Idle && !sound.on }
        assertTrue(music.playing)
    }

    @Test
    fun `stopped and begun again at once, it listens, and the music rests until the end`() {
        val music = Music(playing = true)
        val sound = TestSound(TestSound.tones(60), pace = 20)
        val model = model(music, sound) { LookupAnswer.NoMatch }
        model.start()
        until("the microphone") { sound.on }
        model.stop()
        model.start()
        until("the microphone again") { sound.opened.get() == 2 && sound.on }
        idle(1_000)
        assertEquals(RecognizeState.Listening(heard = false), model.state)
        assertFalse(music.playing)
        assertEquals(listOf("pause", "on", "pause"), music.said)
        model.stop()
        until("the end") { !sound.on && music.playing }
    }

    @Test
    fun `the music goes on when the microphone is off, not only with a late answer`() {
        val music = Music(playing = true)
        val sound = TestSound(TestSound.tones(), pace = 1)
        val answers = CountDownLatch(1)
        val model = model(music, sound) { answers.await(20, TimeUnit.SECONDS); LookupAnswer.NoMatch }
        model.start()
        until("everything heard") { model.state == RecognizeState.Listening(heard = true) }
        assertFalse(sound.on)
        assertEquals(listOf("pause", "on"), music.said)
        idle(1_000)
        assertEquals("music that plays does not end it any more", RecognizeState.Listening(heard = true), model.state)
        answers.countDown()
        until("the answer") { model.state is RecognizeState.Empty }
        assertEquals(listOf("pause", "on"), music.said)
    }

    @Test
    fun `a row that is removed while its song is looked for stays away`() {
        for (all in listOf(false, true)) {
            val look = CompletableDeferred<SongsModel?>()
            val model = model(Music(false), TestSound(TestSound.tones(), pace = 1), { look.await() }) { LookupAnswer.Match(named) }
            model.start()
            until("the row") { model.heard.size == 1 }
            if (all) model.forgetAll() else model.forget(model.heard.single())
            until("the empty list") { model.heard.isEmpty() && HeardSongs.all(context).isEmpty() }
            look.complete(track)
            until("the song") { (model.state as? RecognizeState.Found)?.looking == false }
            idle(500)
            Thread.sleep(100)
            idle(500)
            assertEquals(emptyList<HeardSong>(), model.heard)
            assertEquals(emptyList<HeardSong>(), HeardSongs.all(context))
        }
    }

    @Test
    fun `each way to find nothing has its words`() {
        fun textFor(answer: LookupAnswer, sound: SoundSource = TestSound(TestSound.tones(), pace = 1)): String {
            val model = model(Music(false), sound) { answer }
            model.start()
            until("the end") { model.state is RecognizeState.Empty }
            return (model.state as RecognizeState.Empty).text
        }
        assertEquals("You're offline", textFor(LookupAnswer.Failed(Why.UNREACHABLE)))
        online = true
        assertEquals("The recognition service is not answering", textFor(LookupAnswer.Failed(Why.UNREACHABLE)))
        assertEquals("The recognition service is not answering", textFor(LookupAnswer.Failed(Why.SERVICE)))
        assertEquals("Too many tries. Wait a minute and try again.", textFor(LookupAnswer.Failed(Why.TOO_MANY)))
        assertEquals("The microphone is not available", textFor(LookupAnswer.NoMatch, TestSound(TestSound.tones(), opens = false)))
    }

    @Test
    fun `a song that the catalog does not have is named all the same, and is looked for again later`() {
        var there = false
        val model = model(Music(false), TestSound(TestSound.tones(), pace = 1), { if (there) track else throw IOException("offline") }) { LookupAnswer.Match(named) }
        model.start()
        until("the song") { (model.state as? RecognizeState.Found)?.looking == false }
        assertEquals(RecognizeState.Found(named, null, looking = false), model.state)
        until("the list") { model.heard.size == 1 }
        var got: List<SongsModel?>? = null
        model.withTrack(model.heard.single()) { got = listOf(it) }
        until("the answer") { got != null }
        assertEquals(listOf(null), got)
        there = true
        got = null
        model.withTrack(model.heard.single()) { got = listOf(it) }
        until("the answer") { got != null }
        assertEquals(listOf(track), got)
        until("the list") { model.heard.single().trackId == "x" }
        model.forgetAll()
        until("the empty list") { HeardSongs.all(context).isEmpty() }
        assertEquals(emptyList<HeardSong>(), model.heard)
    }
}
