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

package com.music.spotui.desk

import android.content.Context
import android.os.Looper
import com.music.spotui.data.preferences.getLibraryCustomOrder
import com.music.spotui.data.preferences.setLibraryCustomOrder
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.studio.StudioPrefs
import com.music.spotui.smart.CriteriaJson
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.SoundFx
import com.music.spotui.tvsync.PhoneCompanionServer
import com.music.spotui.tvsync.TvLanHttp
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.SequenceInputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Linking and connecting over a real connection: who is let in, and what then goes over the link. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskLinkTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val server = ServerSocket(0)

    @Volatile
    private var later: ((Result<JSONObject>) -> Unit)? = null

    @Before
    fun listen() {
        DeskStore.all(context).forEach { DeskStore.remove(context, it.pairId) }
        File(context.filesDir, "smart-playlists.json").deleteRecursively()
        File(context.filesDir, "smart-playlists.json.damaged").delete()
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val input = it.getInputStream().buffered()
                            val request = TvLanHttp.readRequest(input) ?: return@use
                            if (DeskLink.takes(request)) DeskLink.serve(context, it, request, input, it.getOutputStream())
                        }
                    }
                }
            }
        }
    }

    @After
    fun stop() {
        while (DeskPairing.open) DeskPairing.countPage(false)
        // An invitation that is still open ends with its time.
        mainThread().idleFor(181, TimeUnit.SECONDS)
        server.close()
        waitUntil { !DeskLink.active }
        PhoneCompanionServer.stop()
        // The effect of a test does not stay on for the tests after it.
        context.getSharedPreferences("spotishit_sound", Context.MODE_PRIVATE).edit().clear().commit()
        SoundFx.applyExternal(context)
        // What listens to the settings of this test stops on the main thread.
        mainThread().idle()
    }

    private fun waitUntil(what: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000L
        while (!what()) {
            if (System.nanoTime() > until) error("it did not happen")
            Thread.sleep(5)
        }
    }

    private fun mainThread() = shadowOf(Looper.getMainLooper())

    /** The answer to [question], which passes through the main thread. */
    private fun TestComputer.answerTo(question: String): JSONObject {
        val answer = AtomicReference<JSONObject>()
        thread(isDaemon = true) { answer.set(ask(question)) }
        waitUntil { mainThread().idle(); answer.get() != null }
        return answer.get().getJSONObject("r")
    }

    private fun computer(origin: String? = DeskLink.ORIGIN) = TestComputer(server.localPort, origin)

    /** Links a computer as the listener does it on the page. */
    private fun linked(id: String = "computer"): Pair<String, ByteArray> {
        DeskPairing.countPage(true)
        try {
            return computer().use { it.link(id) { code -> compare(code) } }!!
        } finally {
            DeskPairing.countPage(false)
        }
    }

    private fun compare(code: String, yes: Boolean = true) {
        waitUntil { DeskPairing.request.value != null }
        val request = DeskPairing.request.value!!
        assertEquals(code, request.code)
        assertEquals("Desk", request.name)
        request.answer(yes)
    }

    private fun refusal(work: () -> Unit): String? = assertThrows(IllegalStateException::class.java) { work() }.message

    @Test
    fun onlySpotifysDesktopAppMayAsk() {
        assertEquals(403, computer(origin = "https://example.org").use { it.status })
        assertEquals(403, computer(origin = null).use { it.status })
        assertEquals(101, computer().use { it.status })
    }

    @Test
    fun aComputerIsLinkedOnlyWhileThePageIsOpenAndTheListenerAgrees() {
        assertEquals("closed", refusal { computer().use { it.link { } } })
        DeskPairing.countPage(true)
        assertEquals("refused", refusal { computer().use { it.link { code -> compare(code, yes = false) } } })
        assertTrue(DeskStore.all(context).isEmpty())
        val (pairId, key) = computer().use { it.link { code -> compare(code) } }!!
        val desk = DeskStore.find(context, pairId)
        assertEquals("Desk", desk?.name)
        assertEquals(DeskCrypto.encode(key), desk?.key)
    }

    private fun codeOf(secret: ByteArray) = DeskCode.parse("spotishit://pc-link?v=1&s=${DeskCrypto.encode(secret)}&name=Desk")!!

    /** Reads the code with [secret], as the camera does. */
    private fun read(secret: ByteArray) {
        DeskPairing.invite(context, codeOf(secret))
        assertTrue(DeskPairing.expects)
    }

    private fun noQuestion(code: String): Unit = error("the number $code was asked for")

    @Test
    fun theComputerWhoseCodeWasReadIsLinkedAtOnceAndOnlyOnce() {
        val secret = DeskCrypto.random(16)
        assertEquals("closed", refusal { computer().use { it.link(secret = secret, compare = ::noQuestion) } })
        read(secret)
        assertEquals("Desk", DeskPairing.invitation.value?.code?.name)
        val (pairId, key) = computer().use { it.link(secret = secret, compare = ::noQuestion) }!!
        assertNull(DeskPairing.request.value)
        assertNull(DeskPairing.invitation.value)
        assertEquals("Desk", DeskStore.find(context, pairId)?.name)
        assertNull(computer().use { it.connect(pairId, key) })
        assertEquals("closed", refusal { computer().use { it.link("other", secret = secret, compare = ::noQuestion) } })
        assertEquals(1, DeskStore.all(context).size)
    }

    @Test
    fun aComputerWithAnotherCodeIsOnlyAskedAboutWhenItsListenerChoseThisPhone() {
        val other = DeskCrypto.random(16)
        read(DeskCrypto.random(16))
        assertEquals("closed", refusal { computer().use { it.link(secret = other, compare = ::noQuestion) } })
        assertEquals("closed", refusal { computer().use { it.link(secret = other, ask = true, compare = ::noQuestion) } })
        // A computer without a code is let in by the page alone.
        assertEquals("closed", refusal { computer().use { it.link(compare = ::noQuestion) } })
        DeskPairing.countPage(true)
        assertEquals("closed", refusal { computer().use { it.link(secret = other, compare = ::noQuestion) } })
        assertNull(DeskPairing.request.value)
        assertNotNull(computer().use { it.link(secret = other, ask = true) { code -> compare(code) } })
        assertNotNull(DeskPairing.invitation.value)
    }

    @Test
    fun aCodeStaysValidWhenTheConnectionBreaksAndEndsAfterThreeMinutes() {
        val secret = DeskCrypto.random(16)
        read(secret)
        computer().use {
            val commitment = DeskCrypto.random(32)
            it.say(JSONObject().put("t", "pair").put("commit", DeskCrypto.encode(commitment)).put("scan", DeskCrypto.encode(DeskCrypto.scanProof(secret, commitment))))
            assertNotNull(it.hear()?.optString("scan")?.ifEmpty { null })
        }
        assertNotNull(DeskPairing.invitation.value)
        mainThread().idleFor(181, TimeUnit.SECONDS)
        assertNull(DeskPairing.invitation.value)
        assertFalse(DeskPairing.expects)
        assertEquals("closed", refusal { computer().use { it.link(secret = secret, compare = ::noQuestion) } })
    }

    @Test
    fun thePhoneListensOnlyWhileItWaitsForTheComputer() {
        PhoneCompanionServer.stop()
        assertEquals("", DeskLink.hint(context))
        read(DeskCrypto.random(16))
        waitUntil { PhoneCompanionServer.isRunning() }
        val addresses = DeskAddresses.now()
        if (addresses.isNotEmpty()) assertTrue(DeskLink.hint(context), "${addresses.first()}:${PhoneCompanionServer.boundPort}" in DeskLink.hint(context))
        mainThread().idleFor(181, TimeUnit.SECONDS)
        waitUntil { !PhoneCompanionServer.isRunning() }
        assertEquals("", DeskLink.hint(context))
    }

    @Test
    fun theTimingOfASongsLyricsGoesBothWaysAndNeverBack() {
        val (pairId, key) = linked()
        val id = "4uLU6hMCjMI75M1A2tKUQC"
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            computer.answerTo("setup")
            computer.tell(JSONObject("""{"ev":"offset","id":"$id","ms":-250}"""))
            assertEquals(-250, computer.answerTo("setup").getJSONObject("setup").getJSONObject("offsets").getInt(id))
            mainThread().idleFor(1, TimeUnit.SECONDS)
            LyricsTrackOffsets.set(context, id, 400)
            // A song that only this phone knows is not told.
            LyricsTrackOffsets.set(context, "song|artist", 90)
            mainThread().idleFor(1, TimeUnit.SECONDS)
            StudioPrefs.putInt(StudioPrefs.prefs(context), "size", 120)
            mainThread().idleFor(1, TimeUnit.SECONDS)
            val told = ArrayList<JSONObject>()
            while (told.size < 2) computer.told()!!.let { if (it.optString("ev") in setOf("offset", "setup")) told += it }
            assertEquals(listOf("offset", "setup"), told.map { it.getString("ev") })
            assertEquals(400, told.first().getInt("ms"))
        }
        LyricsTrackOffsets.store(context).edit().clear().commit()
        StudioPrefs.putInt(StudioPrefs.prefs(context), "size", 100)
    }

    @Test
    fun aQuestionEndsWithThePageOrWithTheComputer() {
        DeskPairing.countPage(true)
        val refused = refusal {
            computer().use {
                it.link {
                    waitUntil { DeskPairing.request.value != null }
                    DeskPairing.countPage(false)
                }
            }
        }
        assertEquals("refused", refused)
        DeskPairing.countPage(true)
        val gone = computer()
        thread(isDaemon = true) { runCatching { gone.link { } } }
        waitUntil { DeskPairing.request.value != null }
        gone.close()
        waitUntil { DeskPairing.request.value == null }
        assertTrue(DeskStore.all(context).isEmpty())
    }

    @Test
    fun anotherKeyThanTheAnnouncedOneIsRefused() {
        DeskPairing.countPage(true)
        computer().use {
            it.say(JSONObject().put("t", "pair").put("name", "Desk").put("commit", DeskCrypto.encode(DeskCrypto.random(32))))
            assertNotNull(it.hear()?.optString("pub"))
            val other = DeskCrypto.Offer()
            it.say(JSONObject().put("t", "reveal").put("pub", DeskCrypto.encode(other.publicKey)).put("nonce", DeskCrypto.encode(other.nonce)))
            assertEquals("mismatch", it.hear()?.optString("e"))
        }
        assertNull(DeskPairing.request.value)
    }

    @Test
    fun aComputerThatIsLinkedAgainReplacesItsEarlierLink() {
        val first = linked("one").first
        val second = linked("one").first
        val other = linked("two").first
        assertNull(DeskStore.find(context, first))
        assertEquals(setOf(second, other), DeskStore.all(context).map { it.pairId }.toSet())
    }

    @Test
    fun onlyTheRightKeyConnects() {
        val (pairId, key) = linked()
        assertEquals("unknown", computer().use { it.connect("nobody", key) })
        assertEquals("another phone", computer().use { it.connect(pairId, ByteArray(32)) })
        computer().use {
            val ours = DeskCrypto.random(32)
            it.say(JSONObject().put("t", "hello").put("pairId", pairId).put("nonce", DeskCrypto.encode(ours)))
            assertNotNull(it.hear()?.optString("mac"))
            it.say(JSONObject().put("t", "auth").put("mac", DeskCrypto.encode(DeskCrypto.random(32))))
            assertEquals("mismatch", it.hear()?.optString("e"))
        }
        assertFalse(DeskLink.active)
    }

    @Test
    fun questionsAreAnsweredInBothDirections() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            val before = linkNow()
            val now = computer.ask("time").getJSONObject("r").getDouble("now")
            assertTrue(now in before..linkNow())
            assertEquals("unknown question", computer.ask("nothing").getString("e"))
            waitUntil { DeskLink.session(pairId) != null }
            assertEquals(setOf(pairId), DeskLink.connected.value)
            val session = DeskLink.session(pairId)!!

            val done = CountDownLatch(1)
            var piece = ByteArray(0)
            var refused: Throwable? = null
            thread(isDaemon = true) {
                runCatching {
                    runBlocking {
                        piece = session.piece("read", JSONObject().put("key", "song"), 5_000L)
                        refused = runCatching { session.ask("state") }.exceptionOrNull()
                    }
                }
                done.countDown()
            }
            var asked = computer.told()!!
            while (asked.optString("q") != "read") asked = computer.told()!!
            assertEquals("song", asked.getString("key"))
            computer.piece(asked.getInt("id"), byteArrayOf(1, 2, 3))
            // The link asks for the songs by itself, before or after the question above.
            asked = computer.told()!!
            while (asked.optString("q") == "songs") asked = computer.told()!!
            assertEquals("state", asked.getString("q"))
            computer.tell(JSONObject().put("id", asked.getInt("id")).put("e", "no player"))
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(1, 2, 3), piece)
            assertEquals("no player", refused?.message)
        }
        waitUntil { !DeskLink.active && DeskLink.connected.value.isEmpty() }
    }

    @Test
    fun whatIsToldArrivesInItsOrderAlsoWhenItIsLong() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            waitUntil { DeskLink.session(pairId) != null }
            repeat(60) { DeskLink.tellAll("news", JSONObject().put("number", it).put("text", "long ".repeat(if (it % 3 == 0) 2_000 else 1))) }
            val numbers = ArrayList<Int>()
            while (numbers.size < 60) computer.told()!!.let { if (it.optString("ev") == "news") numbers += it.getInt("number") }
            assertEquals((0 until 60).toList(), numbers)
        }
    }

    /** The system refuses to use the network on the main thread, where the questions about the player are answered. */
    @Test
    fun nothingIsSentOnTheThreadOfThePlayer() {
        val threads = CopyOnWriteArrayList<String>()
        val key = ByteArray(32)
        val question = DeskCipher(DeskCrypto.hkdf(key, ByteArray(64), "spotishit-link-c2p-v1")).seal("\u0000{\"q\":\"cmd\",\"id\":1}".toByteArray())
        val frame = byteArrayOf(0x82.toByte(), (0x80 or question.size).toByte(), 0, 0, 0, 0) + question
        val output = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray) {
                threads += Thread.currentThread().name
            }
        }
        val more = PipedOutputStream()
        val session = DeskSession("pair", DeskWire(SequenceInputStream(ByteArrayInputStream(frame), PipedInputStream(more)), output), key, ByteArray(32), ByteArray(32))
        val reading = thread(isDaemon = true, name = "reading") {
            session.run(object : DeskSession.Peer {
                override fun asked(session: DeskSession, question: String, body: JSONObject, reply: (Result<JSONObject>) -> Unit) {
                    reply(Result.success(JSONObject()))
                    later = reply
                }

                override fun told(session: DeskSession, event: String, body: JSONObject) = Unit
            })
        }
        waitUntil { later != null }
        later!!(Result.success(JSONObject()))
        session.post("state")
        waitUntil { threads.size == 3 }
        assertEquals(listOf("reading", "SpotishitDeskTell", "SpotishitDeskTell"), threads.toList())
        more.close()
        reading.join(2_000)
    }

    @Test
    fun aMessageThatWasChangedEndsTheConnection() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            waitUntil { DeskLink.active }
            computer.send(ByteArray(40))
            waitUntil { !DeskLink.active }
        }
    }

    @Test
    fun aSecondConnectionOfTheSameComputerTakesTheFirstOnesPlace() {
        val (pairId, key) = linked()
        val first = computer()
        assertNull(first.connect(pairId, key))
        waitUntil { DeskLink.session(pairId) != null }
        val before = DeskLink.session(pairId)
        computer().use { second ->
            assertNull(second.connect(pairId, key))
            waitUntil { DeskLink.session(pairId) !== before && DeskLink.session(pairId) != null }
            waitUntil { before?.open == false }
            // The end of the first one does not take the second one away.
            assertTrue(second.ask("time").has("r"))
            assertTrue(DeskLink.active)
        }
        first.close()
    }

    @Test
    fun aComputerCanEndTheLink() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            assertTrue(computer.ask("unlink").has("r"))
            waitUntil { DeskStore.find(context, pairId) == null }
            waitUntil { !DeskLink.active }
        }
        assertEquals("unknown", computer().use { it.connect(pairId, key) })
    }

    @Test
    fun thePhoneCanEndTheLinkAndSaysSo() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            waitUntil { DeskLink.session(pairId) != null }
            DeskLink.unlink(context, DeskStore.find(context, pairId)!!)
            var told = computer.told()
            while (told != null && told.optString("ev") != "unlinked") told = computer.told()
            assertEquals("unlinked", told?.optString("ev"))
            waitUntil { !DeskLink.active }
        }
    }

    @Test
    fun theComputersSongsAreAskedForWhenItConnects() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            var asked = computer.told()!!
            while (asked.optString("q") != "songs") asked = computer.told()!!
            val row = JSONObject("""{"id":1,"title":"Song","album":"Album","singer":"Singer","coverUri":"","url":"https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC","spotifyTrackId":"4uLU6hMCjMI75M1A2tKUQC","durationMs":1000,"bytes":5000,"mimeType":"audio/flac","qualityLabel":"FLAC","key":"k1"}""")
            computer.tell(JSONObject().put("id", asked.getInt("id")).put("r", JSONObject().put("songs", JSONArray().put(row))))
            val song = DeskRows.song(row)
            waitUntil { DeskSongs.find(song) != null }
            assertEquals("k1", DeskSongs.find(song)?.key)
            // It failed before the computer was there, and now it can be played.
            PlaybackTransitionGuard.refresh(context)
            PlaybackTransitionGuard.noteFailed(song!!.id)
            assertTrue(PlaybackTransitionGuard.playable(song, true))
        }
        waitUntil { !DeskLink.active }
        val song = DeskRows.song(JSONObject().put("spotifyTrackId", "4uLU6hMCjMI75M1A2tKUQC").put("title", "Song"))!!
        assertNull(DeskSongs.find(song))
        PlaybackTransitionGuard.noteFailed(song.id)
        assertFalse(PlaybackTransitionGuard.playable(song, true))
        PlaybackTransitionGuard.clearFailed(song.id)
        PlaybackTransitionGuard.installSavedCopyCheck { false }
    }

    @Test
    fun aSongsSettingsGoBothWaysAndNeverBack() {
        val (pairId, key) = linked()
        val id = "4uLU6hMCjMI75M1A2tKUQC"
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            assertEquals(0, computer.answerTo("tunes").getJSONObject("songs").length())
            computer.tell(JSONObject("""{"ev":"tune","id":"$id","tune":{"db":-3}}"""))
            computer.tell(JSONObject("""{"ev":"never","kind":"songs","id":"$id","name":"Song"}"""))
            // Asked right behind the changes, the phone answers with them.
            val answer = computer.answerTo("tunes")
            assertEquals(-3.0, answer.getJSONObject("songs").getJSONObject(id).getDouble("db"), 0.0)
            assertEquals("Song", answer.getJSONObject("never").getJSONObject("songs").getString(id))
            // The next thing that is told is the phone's own change, and not what the computer said.
            context.getSharedPreferences("spotishit_tune", Context.MODE_PRIVATE).edit().putFloat("gain:$id", 2f).apply()
            mainThread().idle()
            var told = computer.told()!!
            while (told.optString("ev") !in setOf("tune", "never")) told = computer.told()!!
            assertEquals("tune", told.getString("ev"))
            assertEquals(2.0, told.getJSONObject("tune").getDouble("db"), 0.0)
        }
    }

    @Test
    fun anEffectIsToldWithWhatItIsForAndNotSentBack() {
        val (pairId, key) = linked()
        SoundFx.init(context)
        val fast = JSONArray().apply { repeat(17) { put(if (it == 11) 1.25 else 0.0) } }
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            assertEquals("all", computer.answerTo("welcome").getJSONObject("sound").getString("of"))
            computer.tell(JSONObject().put("ev", "sound").put("sound", JSONObject().put("fx", fast).put("of", "all")))
            val prefs = context.getSharedPreferences("spotishit_sound", Context.MODE_PRIVATE)
            waitUntil { mainThread().idleFor(100, TimeUnit.MILLISECONDS); prefs.getBoolean("fx_on", false) }
            mainThread().idleFor(1, TimeUnit.SECONDS)
            // The next thing that is told about the sound is the phone's own change.
            prefs.edit().putInt("np_scope", 2).commit()
            mainThread().idleFor(1, TimeUnit.SECONDS)
            var told = computer.told()!!
            while (told.optString("ev") != "sound") told = computer.told()!!
            assertEquals(0.0, told.getJSONObject("sound").getJSONArray("fx").getDouble(11), 0.0)
        }
    }

    @Test
    fun theOrderOfTheLibraryIsShared() {
        val (pairId, key) = linked()
        val list = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            computer.tell(JSONObject().put("ev", "order").put("order", JSONArray(listOf("spotishit:dj", list))).put("at", System.currentTimeMillis()))
            waitUntil { mainThread().idle(); getLibraryCustomOrder(context).size == 2 }
            setLibraryCustomOrder(context, getLibraryCustomOrder(context).reversed())
            mainThread().idleFor(1, TimeUnit.SECONDS)
            var told = computer.told()!!
            while (told.optString("ev") != "order") told = computer.told()!!
            assertEquals("""["$list","spotishit:dj"]""", told.getJSONArray("order").toString().replace("\\/", "/"))
            assertTrue(told.getLong("at") > 0)
        }
    }

    private val rules = """{"all":[{"is":{"loved":true}}]}"""

    /** The next change of a smart playlist that is told: its id and its name, or null for a deleted one. */
    private fun TestComputer.toldSmart(): Pair<String, String?> {
        while (true) {
            val message = told() ?: error("the connection ended")
            if (message.optString("ev") == "smart") return message.getString("id") to message.optJSONObject("list")?.getString("name")
        }
    }

    private fun smart(id: String, name: String, more: JSONObject.() -> Unit = {}) = JSONObject().put("ev", "smart").put("id", id)
        .put("list", JSONObject().put("id", id).put("name", name).put("rules", rules).put("created", 5L).apply(more))

    private fun smartNames() = SmartPlaylists.all(context).associate { it.id to it.name }

    @Test
    fun smartPlaylistsAreAnsweredAndTheirChangesTold() {
        val (pairId, key) = linked()
        val (otherId, otherKey) = linked("other")
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            assertEquals("without any", """{"lists":[]}""", computer.answerTo("smart").toString())
            assertFalse(File(context.filesDir, "smart-playlists.json").exists())
            val made = SmartPlaylists.create(context, "Mine", CriteriaJson.read(rules))!!
            assertEquals(made.id to "Mine", computer.toldSmart())
            // A picture shows the songs of an account.
            SmartPlaylists.update(context, made.id) { it.copy(cover = "https://i.scdn.co/image/x", coverOwner = "me") }
            SmartPlaylists.update(context, made.id) { it.copy(name = "Renamed", folder = "f1", shuffles = 2) }
            val told = computer.told()!!
            assertEquals(setOf("ev", "id", "list"), told.keys().asSequence().toSet())
            val list = told.getJSONObject("list")
            assertEquals(setOf("id", "name", "rules", "created", "folder", "shuffles"), list.keys().asSequence().toSet())
            assertEquals("Renamed", list.getString("name"))
            assertEquals(list.toString(), computer.answerTo("smart").getJSONArray("lists").getJSONObject(0).toString())
            computer().use { other ->
                assertNull(other.connect(otherId, otherKey))
                other.answerTo("smart")
                // What one computer tells goes to the other one and not back.
                computer.tell(smart("smart-b2", "Theirs") { put("cover", "https://example.org/x").put("coverOwner", "me") })
                assertEquals("smart-b2" to "Theirs", other.toldSmart())
                assertEquals("", SmartPlaylists.find(context, "smart-b2")!!.cover)
                computer.tell(smart(made.id, "Theirs too"))
                assertEquals(made.id to "Theirs too", other.toldSmart())
                assertEquals("the picture of the same rules stays", "https://i.scdn.co/image/x", JSONObject(File(context.filesDir, "smart-playlists.json").readText()).getJSONArray("lists").let { all -> (0 until all.length()).map(all::getJSONObject).first { it.getString("id") == made.id } }.getString("cover"))
                computer.tell(JSONObject().put("ev", "smart").put("id", made.id).put("list", JSONObject.NULL))
                assertEquals(made.id to null, other.toldSmart())
                assertEquals(mapOf("smart-b2" to "Theirs"), smartNames())
            }
            // The next thing that this computer hears is the phone's own change.
            SmartPlaylists.delete(context, "smart-b2")
            assertEquals("smart-b2" to null, computer.toldSmart())
        }
    }

    @Test
    fun aComputerThatDoesNotKnowSmartPlaylistsHearsNothingOfThem() {
        val (pairId, key) = linked()
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            waitUntil { DeskLink.session(pairId) != null }
            val made = SmartPlaylists.create(context, "Mine", CriteriaJson.read(rules))!!
            DeskLink.tellAll("news")
            var told = computer.told()!!
            while (told.optString("ev") != "news") {
                assertNotEquals("smart", told.optString("ev"))
                told = computer.told()!!
            }
            // It has not said what it has, so nothing is taken from it either.
            computer.tell(JSONObject().put("ev", "smart").put("id", made.id).put("list", JSONObject.NULL))
            assertEquals("Mine", computer.answerTo("smart").getJSONArray("lists").getJSONObject(0).getString("name"))
        }
    }

    @Test
    fun whatIsNoSmartPlaylistChangesNothingAndUnreadableOnesAreNotAnsweredAsNone() {
        val (pairId, key) = linked()
        val file = File(context.filesDir, "smart-playlists.json")
        val made = SmartPlaylists.create(context, "Mine", CriteriaJson.read(rules))!!
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            computer.answerTo("smart")
            for (id in listOf("", "../x", "smart-../x", "smart-" + "a".repeat(41), "37i9dQZF1DXcBWIGoYBM5M")) computer.tell(smart(id, "Bad"))
            computer.tell(smart(made.id, " "))
            computer.tell(JSONObject().put("ev", "smart").put("id", made.id).put("list", 5))
            computer.tell(JSONObject().put("ev", "smart").put("id", made.id))
            computer.answerTo("smart")
            assertEquals(mapOf(made.id to "Mine"), smartNames())
            // The file cannot be read: an answer without lists would delete them on the computer.
            file.delete()
            file.mkdirs()
            File(file, "x").writeText("x")
            val answer = AtomicReference<JSONObject>()
            thread(isDaemon = true) { answer.set(computer.ask("smart")) }
            waitUntil { answer.get() != null }
            assertTrue(answer.get().has("e"))
        }
        file.deleteRecursively()
    }

    @Test
    fun aComputerIsToldThatTheSmartPlaylistsWereLostAndGivesThemBack() {
        val (pairId, key) = linked()
        val file = File(context.filesDir, "smart-playlists.json")
        val made = SmartPlaylists.create(context, "Mine", CriteriaJson.read(rules))!!
        val list = SmartPlaylists.shared(made)
        file.writeText("{")
        file.setLastModified(1_767_000_000_000)
        computer().use { computer ->
            assertNull(computer.connect(pairId, key))
            val lost = computer.answerTo("smart")
            assertEquals(0, lost.getJSONArray("lists").length())
            assertEquals(1_767_000_000_000, lost.getLong("damaged"))
            computer.tell(JSONObject().put("ev", "smart").put("id", made.id).put("list", list))
            // The same damage is named as long as its file lies there; the computer counts it once.
            val back = computer.answerTo("smart")
            assertEquals("Mine", back.getJSONArray("lists").getJSONObject(0).getString("name"))
            assertEquals(1_767_000_000_000, back.getLong("damaged"))
            assertTrue(File(file.path + ".damaged").delete())
            assertFalse(computer.answerTo("smart").has("damaged"))
        }
        assertFalse("a backup says nothing about it", SmartPlaylists.collect(context)!!.has("damaged"))
    }
}
