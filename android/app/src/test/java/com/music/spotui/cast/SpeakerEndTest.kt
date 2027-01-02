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

package com.music.spotui.cast

import android.app.Application
import android.content.ContextWrapper
import android.os.Looper
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.Podcasts
import com.music.spotui.tvsync.TvLanDiscovery
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What follows on a Cast speaker when it reports the end of a song. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpeakerEndTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audioBefore = Podcasts.audioSource
    private val connectorBefore = SpeakerCast.connector
    private val endedBefore = SongPlayer.nativePlaybackEnded
    private val state = CurrentSongState()
    private val speaker = Speaker()
    private val songs = List(4) { SongsModel(it + 1, "Title $it", "Album", "Someone", "", "episode:end$it", durationMs = 200_000) }
    private var answer: Pair<Boolean, String>? = null

    @Before
    fun theFirstSongPlaysOnTheSpeaker() {
        assumeNotNull(TvLanDiscovery.advertisedHost())
        Podcasts.audioSource = { Result.success(SpotifyEpisodeAudio(url = "https://podcast.example/$it.mp3", format = "MP3_128")) }
        SpeakerCast.connector = ::Socket
        SongPlayer.nativePlaybackEnded = null
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.bindState(state)
        state.updateQueue(songs)
        state.updateSongState("", songs[0].title, songs[0].singer, true, songs[0].id, 0, "")
        SpeakerCast.start(context, CastDevice("k", "Kitchen", "Test", "127.0.0.1", speaker.port, video = false)) { ok, message -> answer = ok to message }
        waitFor("started") { answer != null }
        assertEquals(true to "Playing on Kitchen", answer)
    }

    @After
    fun restore() {
        SpeakerCast.returnToPhone(resumeHere = false)
        SongPlayer.unbindState(state)
        speaker.close()
        Podcasts.audioSource = audioBefore
        SpeakerCast.connector = connectorBefore
        SongPlayer.nativePlaybackEnded = endedBefore
    }

    @Test
    fun theLateEndOfTheSongBeforeDoesNotSkipTheNextOne() {
        play(1)
        waitFor("second song") { speaker.loads.size == 2 }
        // As a speaker answers a question about its state: the old session, without its song.
        speaker.say("""{"mediaSessionId":1,"playerState":"IDLE","idleReason":"FINISHED"}""")
        speaker.say("""{"mediaSessionId":1,"playerState":"IDLE","idleReason":"FINISHED",
            "extendedStatus":{"playerState":"LOADING","mediaSessionId":2}}""")
        settle()
        assertEquals(songs[1].id, state.songId.value)
        assertEquals(2, speaker.loads.size)
    }

    @Test
    fun aSongThatPlayedToItsEndIsFollowedByTheNext() {
        speaker.say("""{"mediaSessionId":1,"playerState":"PLAYING","currentTime":199}""", again = 2)
        speaker.say("""{"mediaSessionId":1,"playerState":"IDLE","idleReason":"FINISHED"}""")
        waitFor("next song") { speaker.loads.size == 2 }
        assertEquals(songs[1].id, state.songId.value)
        assertTrue(speaker.loads[1].getJSONObject("media").getString("contentId").contains("end1"))
    }

    @Test
    fun aSongThatEndsLongBeforeItsLengthIsLoadedAgainOnce() {
        speaker.say("""{"mediaSessionId":1,"playerState":"PLAYING","currentTime":35}""", again = 2)
        speaker.say("""{"mediaSessionId":1,"playerState":"IDLE","idleReason":"FINISHED"}""")
        waitFor("same song again") { speaker.loads.size == 2 }
        assertEquals(songs[0].id, state.songId.value)
        assertTrue(speaker.loads[1].getJSONObject("media").getString("contentId").contains("end0"))
        assertEquals(35.0, speaker.loads[1].getDouble("currentTime"), 3.0)

        speaker.say("""{"mediaSessionId":2,"playerState":"IDLE","idleReason":"FINISHED"}""")
        waitFor("next song") { speaker.loads.size == 3 }
        assertEquals(songs[1].id, state.songId.value)
    }

    @Test
    fun aSongNoSourceCanGiveTheSpeakerIsSkipped() {
        speaker.say("""{"mediaSessionId":1,"playerState":"IDLE","idleReason":"ERROR"}""")
        waitFor("next song") { speaker.loads.size == 2 }
        assertEquals(songs[1].id, state.songId.value)
    }

    private fun play(index: Int) {
        val song = songs[index]
        state.updateSongState("", song.title, song.singer, true, song.id, index, "")
        SpeakerCast.forwardPlaySong(song.url)
    }

    private fun settle() = repeat(30) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    private fun waitFor(what: String, reached: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!reached() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("$what: ${speaker.loads}", reached())
        settle()
    }

    /** A speaker on this computer that gives every song a media session of its own. */
    private class Speaker {
        private val server = ServerSocket(0)
        val port: Int = server.localPort
        val loads = CopyOnWriteArrayList<JSONObject>()
        @Volatile private var phone: Socket? = null

        init {
            thread(isDaemon = true, name = "speaker-end") {
                runCatching { while (true) server.accept().use(::answer) }
            }
        }

        fun close() = server.close()

        /** Reports [status], more than once with [again], because the phone ignores what comes while a command settles. */
        fun say(status: String, again: Int = 1) = repeat(again) {
            if (it > 0) {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(2, TimeUnit.SECONDS)
            }
            send(JSONObject().put("type", "MEDIA_STATUS").put("requestId", 0).put("status", JSONArray().put(JSONObject(status))))
            Thread.sleep(100)
        }

        private fun send(json: JSONObject) = synchronized(this) {
            CastWire.write(phone!!.getOutputStream(), CastFrame("t-1", CastMessages.SENDER_ID, CastMessages.NS_MEDIA, json.toString()))
        }

        private fun answer(socket: Socket) {
            phone = socket
            val input = DataInputStream(socket.getInputStream())
            runCatching {
                while (true) {
                    val frame = CastWire.read(input)
                    val message = JSONObject(frame.payload)
                    val reply = when (message.getString("type")) {
                        "GET_STATUS" -> if (frame.namespace == CastMessages.NS_RECEIVER) receiverStatus() else continue
                        "LAUNCH" -> receiverStatus()
                        "LOAD" -> {
                            loads += message
                            JSONObject("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":${loads.size},"playerState":"PLAYING","currentTime":${message.getDouble("currentTime")}}]}""")
                        }
                        else -> continue
                    }
                    reply.put("requestId", message.getInt("requestId"))
                    synchronized(this) {
                        CastWire.write(socket.getOutputStream(), CastFrame(frame.destination, frame.source, frame.namespace, reply.toString()))
                    }
                }
            }
        }

        private fun receiverStatus(): JSONObject {
            val app = JSONObject().put("appId", CastMessages.DEFAULT_MEDIA_RECEIVER).put("sessionId", "s-1").put("transportId", "t-1")
            val status = JSONObject().put("volume", JSONObject().put("level", 0.5).put("muted", false)).put("applications", JSONArray().put(app))
            return JSONObject().put("type", "RECEIVER_STATUS").put("status", status)
        }
    }
}
