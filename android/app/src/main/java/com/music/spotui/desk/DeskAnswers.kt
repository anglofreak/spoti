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
import android.os.Handler
import android.os.Looper
import com.music.spotui.BuildConfig
import com.music.spotui.connect.ConnectManager
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DeskDj
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.LyricsTranslator
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.preview.DeskReel
import com.music.spotui.stream.DeskSound
import com.music.spotui.stream.DeskTunes
import com.music.spotui.tvsync.TvMode
import com.music.spotui.tvsync.TvRemoteState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * What a linked computer can ask of this phone, and what it tells. Messages arrive on the thread that
 * reads the connection. Those about the player are taken on the main thread in the order in which they
 * came; questions that take longer are answered beside each other.
 */
internal class DeskAnswers(private val context: Context, private val pairId: String) : DeskSession.Peer {
    private val main = Handler(Looper.getMainLooper())

    override fun asked(session: DeskSession, question: String, body: JSONObject, reply: (Result<JSONObject>) -> Unit) {
        when (question) {
            // The computer sets its clock by this, so nothing may stand between the question and the answer.
            "time" -> reply(Result.success(JSONObject().put("now", linkNow())))
            "cmd" -> onMain(reply) { DeskPlayer.command(context, pairId, body) { reply(Result.success(it)) } }
            "handoff" -> onMain(reply) { reply(Result.success(DeskPlayer.handOver(pairId))) }
            "welcome" -> onMain(reply) { reply(Result.success(welcome(body))) }
            "lyrics" -> onMain(reply) { lyrics(body, reply) }
            "index" -> later(reply) { DeskFiles.index(context) }
            "open" -> later(reply) { DeskFiles.open(context, pairId, body) }
            "drive" -> later(reply) { DeskDrive.answer(context, body) }
            "extensions" -> later(reply) { DeskExtensions.answer(context, body) }
            "store" -> later(reply) { DeskShop.answer(context, body) }
            "package" -> later(reply) { DeskExtensions.copy(context, body.optString("extension")) }
            "signin" -> onMain(reply) { DeskExtensions.signIn(context, body, reply) }
            // After a connection the computer tells what was changed there and then asks for everything, so
            // these are answered once the changes before them were taken.
            "tunes" -> onMain(reply) { later(reply) { DeskTunes.answer(context) } }
            "order" -> onMain(reply) { later(reply) { DeskOrder.answer(context) } }
            "setup" -> onMain(reply) { later(reply) { DeskSetup.answer(context) } }
            "smart" -> DeskLink.work { DeskSmart.answer(context, session, reply) }
            "dj" -> later(reply) { DeskDj.answer(context, pairId, body) }
            "reel" -> later(reply) { runBlocking { DeskReel.answer(context, body) } }
            "unlink" -> {
                reply(Result.success(JSONObject()))
                DeskStore.find(context, pairId)?.let { DeskLink.unlink(context, it, told = true) }
            }
            else -> reply(Result.failure(IllegalArgumentException("unknown question")))
        }
    }

    override fun told(session: DeskSession, event: String, body: JSONObject) {
        when (event) {
            "state" -> {
                val state = TvRemoteState.fromJson(body.optJSONObject("state") ?: return, computer = true)
                main.post { DeskStore.find(context, pairId)?.let { DeskPlayer.heard(context, it, state) } }
            }
            "sound" -> main.post { DeskSound.take(context, pairId, body.optJSONObject("sound")) }
            "songs" -> DeskLink.work { DeskSongs.refresh(session) }
            "tune", "never" -> main.post { if (DeskTunes.take(context, event, body)) DeskLink.passOn(session, event, body) }
            "order" -> main.post { if (DeskOrder.take(context, body)) DeskLink.passOn(session, event, body) }
            // Taken on this thread, so that a question that follows is answered with it.
            "smart" -> DeskSmart.take(context, session, body)
            "offset" -> main.post { if (DeskSetup.take(context, body)) DeskLink.passOn(session, event, body) }
        }
    }

    private fun onMain(reply: (Result<JSONObject>) -> Unit, work: () -> Unit) {
        main.post { runCatching(work).onFailure { reply(Result.failure(it)) } }
    }

    private fun later(reply: (Result<JSONObject>) -> Unit, work: () -> JSONObject) = DeskLink.work { reply(runCatching(work)) }

    /** Remembers how the computer is called and what Spotify Connect knows it as. */
    private fun welcome(body: JSONObject): JSONObject {
        DeskStore.find(context, pairId)?.let { desk ->
            val name = body.optString("name").trim().take(40).ifEmpty { desk.name }
            DeskStore.put(context, desk.copy(name = name, connectId = body.optString("connectId").take(64)))
        }
        return JSONObject()
            .put("name", TvMode.deviceName(context))
            .put("version", BuildConfig.VERSION_NAME)
            .put("connectId", ConnectManager.ownId())
            .put("look", DeskLook.now(context))
            .put("sound", DeskSound.first(context, pairId))
    }

    private fun lyrics(body: JSONObject, reply: (Result<JSONObject>) -> Unit) {
        val answered = AtomicBoolean()
        val (track, title, artist) = listOf("spotifyId", "title", "artist").map(body::optString)
        SpicyData.request(context, track, title, artist, body.optString("album"), body.optLong("durationMs")) { data, _, _ ->
            if (!answered.compareAndSet(false, true)) return@request
            // Written on another thread, because the words of a song with their times are long.
            later(reply) {
                val wanted = data != null && body.optBoolean("translate") && LyricsTranslator.enabled(context)
                DeskLyrics.answer(data, if (wanted) translated(LyricsTrackOffsets.song(track, title, artist), data) else null)
            }
        }
    }

    /** The lyrics [data] of the song [key] with its translation, which is waited for when it has to be made. Blocking. */
    private fun translated(key: String, data: JSONObject?): JSONObject? {
        val target = LyricsTranslator.target(context)
        val made = CountDownLatch(1)
        LyricsTranslator.ensure(context, key, data) { if (!LyricsTranslator.pending(key, target)) made.countDown() }
        if (LyricsTranslator.pending(key, target)) made.await(TRANSLATION_MS, TimeUnit.MILLISECONDS)
        return LyricsTranslator.shown(context, key, data)
    }

    private companion object {
        /** The computer shows the lyrics without a translation rather than wait for them longer than this. */
        const val TRANSLATION_MS = 8_000L
    }
}
