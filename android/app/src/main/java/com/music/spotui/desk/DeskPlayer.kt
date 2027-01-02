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

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.music.spotui.audio.OutputVolume
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.connect.connectId
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.play.LocalShuffle
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.stream.DeskSound
import com.music.spotui.stream.Tune
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvRemoteState
import com.music.spotui.tvsync.asOutput
import com.music.spotui.ui.notification.PlaybackService
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.json.JSONObject

/**
 * What this phone plays, for its linked computers, and what they ask of its player.
 *
 * Every state carries the moment at which its position was read, so a computer shows the song at the
 * right place however long the message took. While music plays the position is compared with the one a
 * computer expects by then, and told again only when they differ. When playback moves from one device
 * to the other, the first one plays on until the second one is heard.
 *
 * Everything here runs on the main thread, unless a function says otherwise.
 */
internal object DeskPlayer {
    private const val TAG = "DeskPlayer"

    /** Changes that come together, such as a new song and its list, are told once. */
    private const val SETTLE_MS = 30L

    /** A computer that expects the song within this distance of its place is not told again. */
    private const val APART_MS = 12.0

    /**
     * How often the position is compared after a change. The first time it is told in any case. This is
     * done closely at first, because the output plays what it holds to its end at the old speed.
     */
    private const val CLOSE_MS = 250L
    private const val CLOSE_CHECKS = 12

    /** How often the position is compared while nothing changes. */
    private const val CHECK_MS = 20_000L

    /** The longest time in which the device that plays now waits for the other one to be heard. */
    private const val HANDOVER_MS = 5_000L

    /** A song that starts here is moved to where the computer is by then, when it is further away than this. */
    private const val REPEATED_MS = 100L

    /** A restored session may take this long to start playing. */
    private const val START_MS = 30_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Whether this phone played at the last look, and when it last began to ([linkNow]). */
    private var played = false
    private var since = 0.0

    /** The last state that was told, without its position, and what a computer makes of it. */
    private var told = ""
    private var toldPlace = TvRemoteState()
    private var checks = 0
    private var pending = false
    private val tell = Runnable { pending = false; checks = 0; look(again = false) }
    private val check = Runnable { look(again = checks == 1) }

    /** When each computer was first told to play without a pause, for one that does not say it itself. */
    private val playsSince = ConcurrentHashMap<String, Double>()

    /** The computer that takes this phone's music over, while the phone still plays. */
    private var leavingTo: String? = null
    private val leave = Runnable { left() }

    /** The song that starts here in place of a computer's. */
    private var arriving: Arrival? = null
    private val arrived = Runnable { arrived(inTime = false) }

    private class Arrival(val url: String, val positionMs: Long, val at: Double, val rate: Float, val done: () -> Unit) {
        /** Whether it was moved after it could be heard. */
        var moved = false

        fun position(): Long = positionMs + if (at > 0.0) ((linkNow() - at).coerceAtLeast(0.0) * rate).roundToLong() else 0L
    }

    // ---- What this phone plays ------------------------------------------------------------------

    /** Something about the player changed. Any thread. */
    fun changed() {
        main.post {
            note()
            if (!DeskLink.active || pending) return@post
            pending = true
            main.postDelayed(tell, SETTLE_MS)
        }
    }

    private val elsewhere: Boolean get() = TvCast.active || SpeakerCast.active || RemoteFollow.live

    /** Keeps the moment at which this phone began to play, also while no computer is connected. */
    private fun note() {
        val plays = !elsewhere && SongPlayer.playsOrWaits()
        if (plays && !played) since = linkNow()
        played = plays
        if (arriving != null && SongPlayer.isPlaying() && !SongPlayer.isBufferingOrLoading()) arrived(inTime = true)
    }

    private fun look(again: Boolean) {
        main.removeCallbacks(check)
        if (!DeskLink.active) return
        val state = state()
        val place = TvRemoteState.fromJson(state)
        val rest = JSONObject(state.toString()).apply { remove("positionMs"); remove("at") }.toString()
        val apart = abs(toldPlace.exactAt(place.at) - place.positionMs)
        if (again || rest != told || apart > APART_MS) {
            told = rest
            toldPlace = place
            DeskLink.tellAll("state", JSONObject().put("state", state))
        }
        if (place.playing && !elsewhere) main.postDelayed(check, if (checks++ < CLOSE_CHECKS) CLOSE_MS else CHECK_MS)
    }

    /** What plays, with the list around it when [full] is set. */
    fun state(full: Boolean = false): JSONObject {
        note()
        val out = JSONObject()
        val current = SongPlayer.currentState()
        val queue = current?.queue?.value.orEmpty()
        val row = current?.currentRow() ?: -1
        val song = queue.getOrNull(row)
        val away = elsewhere
        val at = linkNow()
        val position = SongPlayer.getPositionAt(at).coerceAtLeast(0L)
        // A computer counts an episode without the advertisements that were added to the file played here.
        out.put("positionMs", if (away) position else InsertedAds.toCatalogMs(position))
        out.put("at", at)
        out.put("rate", SongPlayer.getPlaybackSpeed().toString().toDouble())
        out.put("playing", SongPlayer.playsOrWaits())
        out.put("buffering", SongPlayer.isBufferingOrLoading())
        out.put("since", if (played) since else 0.0)
        out.put("elsewhere", away)
        out.put("title", current?.title?.value.orEmpty())
        out.put("artist", current?.singer?.value.orEmpty())
        out.put("album", song?.album.orEmpty())
        out.put("coverUri", current?.coverUri?.value.orEmpty())
        out.put("spotifyTrackId", song?.connectId.orEmpty())
        out.put("explicit", song?.explicit == true)
        val length = SongPlayer.getDuration().coerceAtLeast(0L)
        out.put("durationMs", song?.durationMs?.toLong()?.takeIf { it > 0L } ?: if (away) length else InsertedAds.toCatalogMs(length))
        out.put("source", SongPlayer.currentSource)
        out.put("quality", SongPlayer.currentQuality)
        out.put("shuffle", LocalShuffle.enabled())
        out.put("shuffleMode", LocalShuffle.wire())
        val repeat = current?.keptRepeat ?: TrackRepeat.OFF
        out.put("repeat", repeat.repeatsTrack)
        out.put("repeatMode", repeat.name)
        if (full) {
            val from = (row - 50).coerceAtLeast(0)
            out.put("queue", DeskRows.toJson(queue.subList(from, minOf(from + 300, queue.size))))
            out.put("queueIndex", if (row >= 0) row - from else -1)
        }
        return out
    }

    // ---- What a computer plays --------------------------------------------------------------------

    /** Takes [state], what the computer [desk] plays. */
    fun heard(context: Context, desk: LinkedDesk, state: TvRemoteState) {
        val plays = state.playing && state.here
        val before = playsSince[desk.pairId]
        // One that played already when it connected counts as the earlier of the two.
        if (!plays) playsSince[desk.pairId] = NOT_PLAYING else if (before == null) playsSince[desk.pairId] = 0.0
        else if (before == NOT_PLAYING) playsSince[desk.pairId] = linkNow()
        if (leavingTo == desk.pairId && plays && !state.buffering) left()
        TvCast.onComputerState(context, desk.asOutput(), state) {
            note()
            mayShow(
                busy = leavingTo == desk.pairId || arriving != null || RemoteFollow.phoneOnly || SpeakerCast.active ||
                    (TvCast.active && TvCast.isPlaying() == true),
                phoneSince = if (played) since else null,
                computerSince = state.since.takeIf { it > 0.0 } ?: playsSince[desk.pairId] ?: 0.0,
            )
        }
    }

    /**
     * Whether a computer that plays becomes the output of this phone. The device that began last wins, because
     * it is the one the listener is at. [phoneSince] is null while the phone does not play.
     */
    fun mayShow(busy: Boolean, phoneSince: Double?, computerSince: Double): Boolean =
        !busy && (phoneSince == null || computerSince > phoneSince)

    /** The connection to the computer [pairId] ended. Any thread. */
    fun gone(pairId: String) {
        playsSince.remove(pairId)
        DeskSound.forget(pairId)
        TvCast.onComputerAway(pairId)
        main.post {
            if (leavingTo == pairId) {
                // The music stays here, because nobody took it.
                leavingTo = null
                main.removeCallbacks(leave)
            }
            if (!DeskLink.active) {
                told = ""
                toldPlace = TvRemoteState()
                main.removeCallbacks(check)
            }
        }
    }

    // ---- What a computer asks of the player ---------------------------------------------------------

    /**
     * Gives what plays to the computer [pairId], which starts it at the place where this phone is by
     * then. The phone pauses once the computer is heard.
     */
    fun handOver(pairId: String): JSONObject {
        val state = state(full = true).put("sound", SongPlayer.appCtx?.let(DeskSound::now) ?: JSONObject())
        if (!SongPlayer.playsOrWaits() || TvCast.output?.pairId == pairId) return state
        leavingTo = pairId
        main.removeCallbacks(leave)
        main.postDelayed(leave, HANDOVER_MS)
        return state
    }

    private fun left() {
        if (leavingTo == null) return
        leavingTo = null
        main.removeCallbacks(leave)
        if (SongPlayer.playsOrWaits()) SongPlayer.pause()
    }

    /** Does what the computer [pairId] asks, and answers with the state after it. */
    fun command(context: Context, pairId: String, body: JSONObject, reply: (JSONObject) -> Unit) {
        val name = body.optString("cmd")
        val full = body.optBoolean("full")
        val answer = { reply(state(full)) }
        if (name == "state") return answer()
        if (name == "sound") {
            DeskSound.take(context, pairId, body.optJSONObject("sound"))
            return answer()
        }
        if (name == "volume") {
            volume(context, body)
            return answer()
        }
        if (name != "playQueue" && TvCast.output?.pairId == pairId) {
            // It was sent before the computer knew that its own music is shown here by now.
            return answer()
        }
        withPlayer(context, starts = name in STARTS) {
            when (name) {
                "toggle" -> SongPlayer.togglePlayback()
                "play" -> SongPlayer.playByListener()
                "pause" -> SongPlayer.pauseByListener()
                "next" -> Tune.step(true)
                "previous" -> Tune.step(false)
                "seek" -> seek(body.optLong("positionMs"))
                "seekBy" -> seek(SongPlayer.getPositionAt(linkNow()) + body.optLong("deltaMs"), file = true)
                "shuffle" -> LocalShuffle.set(body.optString("mode").ifBlank { if (body.optBoolean("on")) "shuffle" else "off" })
                "repeat" -> SongPlayer.currentState()?.setTrackRepeat(
                    TrackRepeat.entries.firstOrNull { it.name == body.optString("mode") } ?: if (body.optBoolean("on")) TrackRepeat.ON else TrackRepeat.OFF,
                )
                "playQueue" -> return@withPlayer play(context, pairId, body, answer)
                else -> Log.i(TAG, "unknown command")
            }
            answer()
        }
    }

    private fun seek(position: Long, file: Boolean = false) {
        val place = if (file || elsewhere) position else InsertedAds.toFileMs(position)
        SongPlayer.seekTo(place.coerceAtLeast(0L))
    }

    private fun volume(context: Context, body: JSONObject) {
        val level = body.optDouble("level", -1.0)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (level >= 0.0) {
            val share = level.coerceAtMost(1.0)
            if (OutputVolume.isActive) OutputVolume.setStep((share * OutputVolume.steps).roundToInt())
            else audio?.setStreamVolume(AudioManager.STREAM_MUSIC, (share * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(), 0)
        } else {
            val up = body.optInt("direction") >= 0
            if (!OutputVolume.adjust(up)) {
                audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
            }
        }
    }

    /** Plays the list of the computer [pairId] here from the place where it is by now. [done] once it is heard. */
    private fun play(context: Context, pairId: String, body: JSONObject, done: () -> Unit) {
        val (songs, index) = DeskRows.parse(body.optJSONArray("songs"), body.optInt("index"))
        val row = index.takeIf { it >= 0 } ?: return done()
        val state = SongPlayer.currentState() ?: return done()
        arrived(inTime = false)
        TvCast.leaveComputer(pairId)
        RemoteFollow.release()
        val sound = body.optJSONObject("sound")
        val song = songs[row]
        val plays = body.optBoolean("playing", true)
        state.noteUserChoice()
        DeskRows.take(state, songs, row, body.optString("shuffleMode"))
        TrackRepeat.entries.firstOrNull { it.name == body.optString("repeatMode") }?.let(state::setTrackRepeat)
        state.updateSongState(song.coverUri, song.title, song.singer, plays, song.id, row, song.album)
        // After the song, because an effect can belong to it.
        DeskSound.take(context, pairId, sound, chosen = false)
        val start = Arrival(song.url, body.optLong("positionMs"), body.optDouble("at", 0.0), DeskSound.speedOf(sound), done)
        if (!plays) {
            if (SongPlayer.playsOrWaits()) SongPlayer.pause()
            RemoteFollow.holdHere(start.positionMs, song.durationMs.toLong())
            return done()
        }
        arriving = start
        main.postDelayed(arrived, HANDOVER_MS)
        SongPlayer.handOverStart(song.url, start.position())
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, context)
    }

    /**
     * The song that was handed over is heard here, or it takes longer than the computer waits. It goes
     * on where the computer is at this moment, and the answer then pauses the computer.
     */
    private fun arrived(inTime: Boolean) {
        val start = arriving ?: return
        val state = SongPlayer.currentState()
        val same = state?.queue?.value?.getOrNull(state.currentRow())?.url == start.url
        if (same && !elsewhere && start.at > 0.0) {
            val place = InsertedAds.toFileMs(start.position())
            if (!start.moved && abs(place - SongPlayer.getPositionAt(linkNow())) > REPEATED_MS) {
                start.moved = true
                SongPlayer.seekTo(place)
                // The answer waits until the song is heard at its new place.
                if (inTime) return
            }
        }
        arriving = null
        main.removeCallbacks(arrived)
        if (!inTime) Log.i(TAG, "the song that was handed over is still loading")
        start.done()
    }

    /**
     * Runs [work] once the player is there. While the app is closed, its playback service is started
     * and restores the last session first; a command that [starts] music keeps it until it plays.
     */
    private fun withPlayer(context: Context, starts: Boolean, work: () -> Unit) {
        if (SongPlayer.currentState() != null) return work()
        val app = context.applicationContext
        val connecting = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        var released = false
        val release = Runnable {
            if (!released) {
                released = true
                MediaController.releaseFuture(connecting)
            }
        }
        connecting.addListener({
            val controller = runCatching { connecting.get() }.onFailure { Log.w(TAG, "the player could not be started", it) }.getOrNull()
            controller?.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) main.postDelayed(release, 1_000L)
                }
            })
            work()
            main.postDelayed(release, if (starts && controller != null) START_MS else 1_000L)
        }, ContextCompat.getMainExecutor(app))
    }

    private const val NOT_PLAYING = -1.0
    private val STARTS = setOf("toggle", "play", "next", "previous", "playQueue")
}
