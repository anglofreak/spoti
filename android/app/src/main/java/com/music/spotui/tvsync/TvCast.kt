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

package com.music.spotui.tvsync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.ConnectState
import com.music.spotui.connect.connectId
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.desk.DeskLink
import com.music.spotui.desk.DeskRows
import com.music.spotui.desk.LinkedDesk
import com.music.spotui.desk.linkNow
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.stream.DeskSound
import com.music.spotui.stream.Lang
import com.music.spotui.update.shownText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays the phone's queue on a paired Spotishit TV and lets the phone's own player controls
 * control it, the way a Spotify Connect device is controlled.
 *
 * While a TV is the output, the phone's player stays paused: play, pause, seek and track
 * selection made anywhere in the phone app (Now Playing, the mini-player, lists, next and
 * previous) are sent to the TV instead of playing locally, and the phone shows the TV's track,
 * play state and position, read from the TV about once a second. The TV appears as the output in
 * the Connect device picker; choosing "This phone" there moves playback back to the phone at the
 * TV's position. The hooks in [SongPlayer] call the `forward` methods and the position readers
 * first; each returns false or null while no TV is the output, so local playback is unchanged.
 *
 * Playback started on the TV itself reaches the phone as a `state` event ([onTvEvent]): the phone
 * then takes the TV's queue, shows the TV as its output and controls it, as it does for a TV it
 * sent music to. A `handoff` event from the TV moves playback to the phone. While a TV is the
 * output, changes to the phone's sound settings (equalizer, effects such as Nightcore or 8D,
 * speed) are sent to the TV and applied to its audio.
 *
 * A linked computer ([DeskLink]) is an output of the same kind ([asOutput]). It is not asked every
 * second: it tells every change at once, with the moment at which it read its position, so the phone
 * shows the song at the very place the computer plays, at any speed. Effects reach it through
 * [DeskSound].
 */
@OptIn(ExperimentalCoroutinesApi::class)
object TvCast {

    private const val TAG = "TvCast"
    private const val POLL_MS = 1_000L
    private const val MAX_FAILED_POLLS = 6

    /** Prefix of the Connect output id used for a Spotishit TV. */
    const val OUTPUT_PREFIX = "tv:"

    /** Device type reported to the Connect picker; it selects the TV glyph. */
    const val OUTPUT_TYPE = "Spoti TV"

    /** The same for a linked computer. */
    const val COMPUTER_TYPE = "Computer"

    /** A computer whose connection broke has this long to come back before the phone lets go of it. */
    private const val AWAY_MS = 8_000L

    /** While a computer takes the music over, another device can still be the one that plays for this long. */
    private const val ARRIVAL_MS = 8_000L

    /** How far the computer may be from where the phone sent it, to count as having got there. */
    private const val NEAR_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Commands run one at a time and in order, so a quick pause-play cannot arrive reversed.
    private val commands = Dispatchers.IO.limitedParallelism(1)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var target: PairedTv? = null

    /** Pair id of the TV that is asked to play, or null once another output was chosen. */
    @Volatile
    private var starting: String? = null

    private val _activePairId = MutableStateFlow<String?>(null)

    /** Pair id of the TV that is the output, or null; for screens that show the current output. */
    val activePairId: StateFlow<String?> = _activePairId

    private val _activeName = MutableStateFlow<String?>(null)

    /** Name of the TV that is the output, or null. */
    val tvName: StateFlow<String?> = _activeName

    /**
     * Name of the remote output, a paired TV, a Cast speaker ([com.music.spotui.cast.SpeakerCast])
     * or a followed Spotify device ([com.music.spotui.connect.RemoteFollow]), or null; the player
     * shows "Playing on" this name.
     */
    val activeName: StateFlow<String?> = combine(
        _activeName, com.music.spotui.cast.SpeakerCast.activeName, com.music.spotui.connect.RemoteFollow.activeName,
    ) { tv, speaker, device -> tv ?: speaker ?: device }
        .stateIn(scope, SharingStarted.Eagerly, null)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var last: TvRemoteState? = null

    /** The moment of the position in [last], see [linkNow]. */
    @Volatile
    private var lastAt: Double = 0.0

    // After a local command, polled state older than the command is ignored for a moment, so the
    // phone does not flicker back to the previous state while the TV applies it.
    @Volatile
    private var settleUntilMs: Long = 0L

    private var poller: Job? = null

    // The following belong to a computer as the output and are used on the main thread only.

    /** Tells whether a state shows the effect of the last command. */
    private var expected: ((TvRemoteState) -> Boolean)? = null

    /** The latest state while it waits for [expected] or for the music to arrive on the computer. */
    private var waiting: TvRemoteState? = null

    /** The last state that came with the computer's list. */
    private var listed: TvRemoteState? = null
    private var arrivesUntilMs = 0L
    private val settle = Runnable { waiting?.let { state -> target?.let { follow(it, state) } } }
    private val away = Runnable { if (gone()) letGo("the computer is gone") }

    // Set when the TV plays a track the phone's queue does not hold; the next poll asks for the
    // TV's queue as well.
    @Volatile
    private var needQueue = false
    private var soundJob: Job? = null

    // Sound settings last sent to the output TV, so unchanged settings are not sent again.
    @Volatile
    private var lastSentSound: String? = null
    private var soundPrefs: android.content.SharedPreferences? = null
    private val soundListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> soundChanged() }

    /** True while a paired TV is the playback output. */
    val active: Boolean get() = target != null

    /** The TV or computer that is the output, or null. */
    internal val output: PairedTv? get() = target

    /**
     * Moves the phone's current queue and position to [tv] and makes it the output. [done] is
     * called on the main thread with whether it worked and a message for the user, which is empty when
     * another output was chosen meanwhile.
     */
    fun start(context: Context, tv: PairedTv, done: (Boolean, String) -> Unit) {
        if (com.music.spotui.room.RoomGate.suppressesExternalOutputs()) {
            done(false, "")
            return
        }
        val app = context.applicationContext
        appContext = app
        val state = SongPlayer.currentState()
        val queue = state?.queue?.value.orEmpty()
        val index = state?.currentRow() ?: -1
        if (index < 0) {
            done(false, "Pick a track to start")
            return
        }
        val filePosition = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
        val at = linkNow()
        val position = if (tv.isComputer) InsertedAds.toCatalogMs(filePosition) else filePosition
        val rate = SongPlayer.getPlaybackSpeed()
        val wasPlaying = SongPlayer.isPlaying()
        starting = tv.pairId
        scope.launch(commands) {
            // This phone plays on until the computer is heard, and the computer starts where the phone is by then.
            val result = if (tv.isComputer) {
                TvRemoteClient.playQueue(tv, queue, index, position, if (wasPlaying) at else 0.0, DeskSound.now(app))
            } else {
                TvRemoteClient.playQueue(tv, queue, index, position)
            }
            main.post {
                if (starting != tv.pairId) {
                    if (result.isSuccess) scope.launch(commands) { TvRemoteClient.command(tv, "pause") }
                    done(false, "")
                    return@post
                }
                result.fold(
                    onSuccess = { remote ->
                        // The phone stops before the TV becomes the output; afterwards pause is forwarded.
                        // A Spotify device shown here is left first: it can be the TV itself.
                        com.music.spotui.connect.RemoteFollow.release()
                        if (wasPlaying || SongPlayer.playsOrWaits()) SongPlayer.pause()
                        become(tv)
                        settleUntilMs = SystemClock.elapsedRealtime() + 2_500L
                        val song = queue[index]
                        if (!tv.isComputer) {
                            remember(remote.copy(playing = true, positionMs = position))
                        } else if (remote.playing && remote.at > 0.0 && remote.plays(song)) {
                            remember(remote)
                        } else {
                            // The answer is from before the song started there; the state that follows shows it.
                            remember(
                                remote.showing(song).copy(positionMs = position, at = if (wasPlaying) at else 0.0, rate = rate),
                            )
                            expected = { it.playing && it.plays(song) }
                        }
                        SongPlayer.currentState()?.updatePlayingState(true)
                        ConnectState.setExternalRemote(OUTPUT_PREFIX + tv.pairId, tv.label, tv.outputType)
                        startPolling(tv)
                        watchSound(app, sendNow = true)
                        Log.i(TAG, "playing on ${tv.label}")
                        done(true, "Playing on ${tv.label}")
                    },
                    onFailure = { error ->
                        Log.w(TAG, "could not start on ${tv.label}: ${error.message}")
                        done(false, error.shownText(Lang.format("Couldn't reach {}", tv.label)))
                    },
                )
            }
        }
    }

    /** Called when another output is chosen: a TV that answers after that is paused and does not become the output. */
    fun forgetStart() {
        starting = null
    }

    /**
     * Moves playback back to the phone: pauses the TV and, when [resumeHere] is true, continues
     * the TV's track on the phone from the TV's position.
     */
    fun returnToPhone(resumeHere: Boolean) {
        val tv = release() ?: return
        ConnectState.clearExternalRemote()
        scope.launch(commands) {
            val final = TvRemoteClient.command(tv, "pause").getOrNull() ?: last
            if (!resumeHere) return@launch
            main.post { resumeLocally(final) }
        }
    }

    /** Makes [tv] the output, before anything of it is shown. Main thread. */
    private fun become(tv: PairedTv) {
        clearComputer()
        arrivesUntilMs = SystemClock.elapsedRealtime() + ARRIVAL_MS
        target = tv
        _activePairId.value = tv.pairId
        _activeName.value = tv.label
        SongPlayer.currentState()?.updatePreparingState(false)
        if (tv.isComputer) com.music.spotui.connect.ConnectManager.onHandedOver()
    }

    private fun clearComputer() {
        main.removeCallbacks(away)
        main.removeCallbacks(settle)
        expected = null
        waiting = null
        listed = null
    }

    /**
     * Takes what the linked computer [tv] says about its player. While it is the output, that is shown
     * here at once; otherwise it becomes the output when it plays and [mayAttach] says that it may.
     * Main thread.
     */
    internal fun onComputerState(context: Context, tv: PairedTv, state: TvRemoteState, mayAttach: () -> Boolean) {
        val app = context.applicationContext
        appContext = app
        if (target?.pairId == tv.pairId) {
            main.removeCallbacks(away)
            follow(tv, state)
        } else if (state.playing && state.here && mayAttach()) {
            attach(app, tv, state, state.queue, state.queueIndex)
        }
    }

    /** The connection to a computer broke. It stays the output for a while, because it usually comes back at once. Any thread. */
    internal fun onComputerAway(pairId: String) {
        main.post {
            if (target?.pairId != pairId) return@post
            main.removeCallbacks(away)
            main.postDelayed(away, AWAY_MS)
        }
    }

    /**
     * Ends the output on the computer [pairId] without telling it to pause, because the music comes from
     * there to this phone. Returns whether it was the output. Main thread.
     */
    internal fun leaveComputer(pairId: String): Boolean {
        if (target?.pairId != pairId) return false
        release()
        ConnectState.clearExternalRemote()
        return true
    }

    /** The link with the computer [pairId] ended for good. Its song stays here, paused. Any thread. */
    internal fun endComputer(pairId: String) {
        main.post { if (target?.pairId == pairId) letGo("the computer is not linked any more") }
    }

    /** Whether the output is a computer that is not connected. */
    private fun gone(): Boolean = target?.let { it.isComputer && DeskLink.session(it.pairId) == null } == true

    /** Shows [told], a state of the computer [tv]. One that does not know the last command yet waits for as long as that may take. */
    private fun follow(tv: PairedTv, told: TvRemoteState) {
        // The list is told only when it changed, so one that has not been taken yet is kept.
        val before = waiting?.takeIf { told.queue.isEmpty() && it.queue.isNotEmpty() }
        val state = if (before == null) told else told.copy(
            queue = before.queue,
            queueIndex = if (before.spotifyTrackId == told.spotifyTrackId) before.queueIndex else -1,
        )
        waiting = null
        main.removeCallbacks(settle)
        val now = SystemClock.elapsedRealtime()
        val commandMs = if (expected?.invoke(state) == false) settleUntilMs - now else 0L
        val arrivalMs = if (state.here) 0L else arrivesUntilMs - now
        if (commandMs > 0L || arrivalMs > 0L) {
            waiting = state
            main.postDelayed(settle, maxOf(commandMs, arrivalMs))
            return
        }
        if (expected != null) {
            expected = null
            settleUntilMs = 0L
        }
        if (!state.here) return letGo("the music plays on another device")
        arrivesUntilMs = 0L
        remember(state)
        if (state.queue.isNotEmpty()) listed = state
        mirror(state, state.queue, state.queueIndex)
        takeChanges(state)
        if (needQueue) askForQueue(tv)
    }

    /** Takes the computer's list when it goes on otherwise than the one shown here. */
    private fun takeChanges(state: TvRemoteState) {
        val current = SongPlayer.currentState() ?: return
        val row = current.currentRow()
        if (state.queueIndex !in state.queue.indices || row < 0) return
        if (!goesOnAlike(current.queue.value, row, state.queue, state.queueIndex)) adoptQueue(state.queue, state.queueIndex, state)
    }

    /**
     * Whether [shown] from [row] on starts with what [songs] hold from [at] on. The computer tells only
     * the songs that come next, so a longer list here is kept.
     */
    internal fun goesOnAlike(shown: List<SongsModel>, row: Int, songs: List<SongsModel>, at: Int): Boolean {
        val after = songs.size - at
        return shown.size - row >= after && (0 until after).all { shown[row + it].connectId == songs[at + it].connectId }
    }

    private fun askForQueue(tv: PairedTv) {
        needQueue = false
        scope.launch {
            val state = TvRemoteClient.state(tv, full = true).getOrNull()?.takeIf { it.queue.isNotEmpty() } ?: return@launch
            answer(tv, state)
        }
    }

    /** Ends the output on the computer. Its song stays here, paused where it was, and Play goes on with it. */
    private fun letGo(why: String) {
        val state = last
        val position = state?.let(::currentPosition) ?: 0L
        release() ?: return
        Log.i(TAG, "$why; the phone is the output again")
        ConnectState.clearExternalRemote()
        com.music.spotui.connect.RemoteFollow.holdHere(position, state?.durationMs ?: 0L)
    }

    /**
     * Handles an event the TV pushed to this phone (see TvPhoneLink). Called on a worker thread.
     * `state`: when the TV plays, it becomes the output (with its queue) if it is not already, and
     * the shown state is refreshed. `handoff`: playback continues on the phone from the TV's state.
     */
    fun onTvEvent(context: Context, tv: PairedTv, event: String, json: org.json.JSONObject) {
        val app = context.applicationContext
        appContext = app
        val state = TvRemoteState.fromJson(json)
        val songs = TvRemote.parseSongs(json.optJSONArray("queue"))
        val index = json.optInt("queueIndex", -1)
        main.post {
            when (event) {
                "handoff" -> {
                    if (target?.pairId == tv.pairId) {
                        release()
                        ConnectState.clearExternalRemote()
                    }
                    remember(state)
                    adoptQueue(songs, index, state)
                    resumeLocally(state)
                }
                "state" -> {
                    if (target?.pairId == tv.pairId) {
                        remember(state)
                        mirror(state, songs, index)
                    } else if (state.playing) {
                        attach(app, tv, state, songs, index)
                    }
                }
            }
        }
    }

    /** Makes [tv], which is already playing, the output without sending it anything. */
    private fun attach(app: Context, tv: PairedTv, state: TvRemoteState, songs: List<SongsModel>, index: Int) {
        // The phone stops before the TV becomes the output; afterwards pause would be forwarded.
        com.music.spotui.connect.RemoteFollow.release()
        if (SongPlayer.playsOrWaits()) SongPlayer.pause()
        target?.let { release() }
        become(tv)
        ConnectState.setExternalRemote(OUTPUT_PREFIX + tv.pairId, tv.label, tv.outputType)
        if (tv.isComputer) {
            needQueue = songs.isEmpty()
            follow(tv, state)
        } else {
            remember(state)
            adoptQueue(songs, index, state)
            SongPlayer.currentState()?.updatePlayingState(state.playing)
        }
        startPolling(tv)
        watchSound(app, sendNow = false)
        Log.i(TAG, "${tv.label} is playing; it is now the output")
    }

    /** Shows the TV's queue and track in the phone's player state. */
    private fun adoptQueue(songs: List<SongsModel>, index: Int, state: TvRemoteState) {
        val current = SongPlayer.currentState() ?: return
        if (songs.isEmpty()) return
        val at = index.takeIf { it in songs.indices }
            ?: rowOf(songs, state, -1).takeIf { it >= 0 }
            ?: return
        val song = songs[at]
        if (target?.isComputer == true) {
            if (current.queue.value.map { it.url } != songs.map { it.url }) DeskRows.take(current, songs, at, state.shuffleMode)
            select(current, at, state)
            return
        }
        // A queue changed on the TV is a list the listener chose there (see replaceQueueByUser).
        if (current.queue.value.map { it.url } != songs.map { it.url }) current.replaceQueueByUser(songs)
        current.updateSongState(song.coverUri, song.title, song.singer, state.playing, song.id, at, song.album)
    }

    /** Shows the row [at] of the queue as what the device plays. */
    private fun select(current: com.music.spotui.di.CurrentSongState, at: Int, state: TvRemoteState) {
        val song = current.queue.value[at]
        // A song of the computer is selected without its playing flag, which would enter it in this phone's listening history.
        val flag = state.playing && target?.isComputer != true
        if (target?.isComputer != true || current.songId.value != song.id || current.songIndex.value != at) {
            current.updateSongState(song.coverUri, song.title, song.singer, flag, song.id, at, song.album)
        }
        if (target?.isComputer == true) current.updatePlayingState(state.playing)
    }

    /** Sends the phone's sound settings to the TV now ([sendNow]) and whenever they change. */
    private fun watchSound(app: Context, sendNow: Boolean) {
        if (target?.isComputer == true) return
        val prefs = app.getSharedPreferences(TvRemote.SOUND_PREFS, Context.MODE_PRIVATE)
        soundPrefs?.unregisterOnSharedPreferenceChangeListener(soundListener)
        soundPrefs = prefs
        prefs.registerOnSharedPreferenceChangeListener(soundListener)
        lastSentSound = null
        if (sendNow) soundChanged()
    }

    private fun soundChanged() {
        val tv = target ?: return
        val app = appContext ?: return
        soundJob?.cancel()
        soundJob = scope.launch(commands) {
            delay(300L)
            val settings = TvRemote.soundPrefsToJson(app)
            val signature = TvRemote.soundSignature(settings)
            if (signature == lastSentSound) return@launch
            TvRemoteClient.sound(tv, settings)
                .onSuccess { lastSentSound = signature }
                .onFailure { Log.w(TAG, "sound settings not sent to ${tv.label}: ${it.message}") }
        }
    }

    /** Called when the Connect picker dropped the TV output for another reason. */
    fun onOutputCleared(pauseTv: Boolean) {
        val tv = release() ?: return
        if (pauseTv) scope.launch(commands) { TvRemoteClient.command(tv, "pause") }
    }

    /** Forwards play to the TV. Returns false when no TV is the output. */
    fun forwardPlay(): Boolean {
        // The song of a computer that is gone goes on here (see letGo).
        if (gone()) letGo("the computer is gone")
        return forward("play", expect = { it.playing }) { it.copy(playing = true) }.also { sent ->
            if (sent) SongPlayer.currentState()?.updatePlayingState(true)
        }
    }

    /** Forwards pause to the TV. Returns false when no TV is the output. */
    fun forwardPause(): Boolean = forward("pause", expect = { !it.playing }) { it.copy(playing = false) }.also { sent ->
        if (sent) SongPlayer.currentState()?.updatePlayingState(false)
    }

    /**
     * Sends the phone's shuffle mode ("off", "shuffle" or "smart_shuffle") to the TV that is the
     * output. Older TV builds read only `on`. Does nothing when no TV is the output.
     */
    @JvmStatic
    fun forwardShuffleMode(wire: String) {
        if (target == null || adopting) return
        // The TV reorders its queue; the next state request fetches it so the phone shows it.
        needQueue = true
        refreshQueue = true
        forward("shuffle", mapOf("on" to (wire != "off"), "mode" to wire), expect = { it.shuffle == (wire != "off") }) {
            it.copy(shuffle = wire != "off", shuffleMode = wire)
        }
    }

    /** Sends the phone's repeat mode to the TV that is the output. Does nothing otherwise. */
    fun forwardRepeatMode(mode: com.music.spotui.di.TrackRepeat) {
        if (target == null || adopting) return
        // "on" is the track-repeat flag that builds without Repeat list read; they take Repeat
        // list, which they do not know by name, as repeat off.
        forward("repeat", mapOf("on" to mode.repeatsTrack, "mode" to mode.name), expect = { it.repeat == mode.repeatsTrack }) {
            it.copy(repeat = mode.repeatsTrack, repeatMode = mode.name)
        }
    }

    /** Forwards a seek to the TV. Returns false when no TV is the output. */
    fun forwardSeek(positionMs: Long): Boolean {
        val target = positionMs.coerceAtLeast(0L)
        val there = { state: TvRemoteState -> kotlin.math.abs(state.positionAt(linkNow(), momentOf(state)) - target) < NEAR_MS }
        return forward("seek", mapOf("positionMs" to target), expect = there) { it.copy(positionMs = target) }
    }

    /**
     * Plays [query] on the TV instead of the phone, with the phone's current queue around it,
     * from [startMs] (0: the beginning). Returns false when no TV is the output.
     */
    fun forwardPlaySong(query: String, startMs: Long = 0L): Boolean {
        if (gone()) letGo("the computer is gone")
        val tv = target ?: return false
        val state = SongPlayer.currentState()
        var queue: List<SongsModel> = state?.queue?.value.orEmpty()
        var index = state?.rowOf(query) ?: -1
        if (index < 0) {
            val title = state?.title?.value.orEmpty()
            queue = listOf(
                SongsModel(
                    id = state?.songId?.value ?: 0,
                    title = title,
                    album = state?.songAlbum?.value.orEmpty(),
                    singer = state?.singer?.value.orEmpty(),
                    coverUri = state?.coverUri?.value.orEmpty(),
                    url = query,
                ),
            )
            index = 0
        }
        val song = queue[index]
        // The computer has its next song ready, and goes on to it without a pause.
        val isNext = tv.isComputer && startMs <= 0L && song.connectId.isNotBlank() && song.connectId == nextThere()
        last?.let {
            // Nothing is heard until the computer has the song, so its time does not run yet.
            remember(it.showing(song).copy(positionMs = startMs.coerceAtLeast(0L), at = 0.0, buffering = tv.isComputer))
        }
        settleUntilMs = SystemClock.elapsedRealtime() + if (tv.isComputer) 6_000L else 3_000L
        expected = if (tv.isComputer) ({ it.plays(song) }) else null
        waiting = null
        state?.updatePlayingState(true)
        val sentQueue = queue
        val sentIndex = index
        scope.launch(commands) {
            // The id lets a computer that has gone on by itself meanwhile stay where it is.
            val sent = if (isNext) TvRemoteClient.command(tv, "next", mapOf("spotifyTrackId" to song.connectId))
            else TvRemoteClient.playQueue(tv, sentQueue, sentIndex, startMs.coerceAtLeast(0L))
            sent.onSuccess { answer(tv, it) }.onFailure { failed(tv, "track change", it) }
        }
        return true
    }

    /** The song that the computer has ready to play next, or an empty text. */
    private fun nextThere(): String {
        val state = last ?: return ""
        if (state.nextTrackId.isNotBlank()) return state.nextTrackId
        val list = listed?.takeIf { it.spotifyTrackId == state.spotifyTrackId && it.queueIndex >= 0 } ?: return ""
        return list.queue.getOrNull(list.queueIndex + 1)?.connectId.orEmpty()
    }

    /** This state with [song] as the one that plays. */
    private fun TvRemoteState.showing(song: SongsModel) = copy(
        title = song.title,
        artist = song.singer,
        album = song.album,
        coverUri = song.coverUri,
        spotifyTrackId = if (target?.isComputer == true) song.connectId else song.spotifyTrackId,
        playing = true,
        buffering = false,
        durationMs = song.durationMs.toLong(),
        nextTrackId = "",
    )

    /** The TV's playback position while a TV is the output, or null. */
    fun positionMs(): Long? {
        if (target == null) return null
        val state = last ?: return 0L
        return currentPosition(state)
    }

    /** The TV's track duration while a TV is the output, or null. */
    fun durationMs(): Long? {
        if (target == null) return null
        return (last?.durationMs ?: 0L).coerceAtLeast(0L)
    }

    /** Whether the TV is playing while it is the output, or null. */
    fun isPlaying(): Boolean? {
        if (target == null) return null
        return last?.playing ?: false
    }

    /** How fast the device that is the output plays, or null while this phone is it. */
    fun speed(): Float? = if (target == null) null else last?.rate ?: 1f

    private fun currentPosition(state: TvRemoteState): Long = state.positionAt(linkNow(), lastAt)

    /** When [state] was at its position: at the moment the device names, or else now. */
    private fun momentOf(state: TvRemoteState): Double = state.at.takeIf { it > 0.0 } ?: linkNow()

    /** Sends [cmd] and shows its effect at once. [expect] tells whether a state of a computer shows that effect. */
    private fun forward(
        cmd: String,
        extra: Map<String, Any> = emptyMap(),
        expect: (TvRemoteState) -> Boolean,
        optimistic: (TvRemoteState) -> TvRemoteState,
    ): Boolean {
        val tv = target ?: return false
        last?.let { remember(optimistic(it.copy(positionMs = currentPosition(it), at = 0.0))) }
        settleUntilMs = SystemClock.elapsedRealtime() + 1_500L
        expected = if (tv.isComputer) expect else null
        waiting = null
        scope.launch(commands) {
            TvRemoteClient.command(tv, cmd, extra).onSuccess { answer(tv, it) }.onFailure { failed(tv, cmd, it) }
        }
        return true
    }

    /** Takes the state with which a computer answers. A TV is asked again soon anyway. */
    private fun answer(tv: PairedTv, state: TvRemoteState) {
        if (tv.isComputer) main.post { if (target?.pairId == tv.pairId) follow(tv, state) }
    }

    /** The computer did not take a command, so what was shown ahead of its answer did not happen. */
    private fun failed(tv: PairedTv, what: String, error: Throwable) {
        Log.w(TAG, "$what not sent to ${tv.label}: ${error.message}")
        if (tv.isComputer) main.post {
            if (target?.pairId != tv.pairId) return@post
            expected = null
            settleUntilMs = 0L
            waiting?.let { follow(tv, it) } ?: askForQueue(tv)
        }
    }

    private fun remember(state: TvRemoteState) {
        last = state
        lastAt = momentOf(state)
    }

    private fun release(): PairedTv? {
        val tv = target ?: return null
        target = null
        _activePairId.value = null
        _activeName.value = null
        soundPrefs?.unregisterOnSharedPreferenceChangeListener(soundListener)
        soundPrefs = null
        poller?.cancel()
        poller = null
        clearComputer()
        needQueue = false
        refreshQueue = false
        return tv
    }

    private fun startPolling(tv: PairedTv) {
        poller?.cancel()
        if (tv.isComputer) return
        poller = scope.launch {
            var failures = 0
            while (isActive && target?.pairId == tv.pairId) {
                delay(POLL_MS)
                val result = TvRemoteClient.state(tv, full = needQueue)
                val state = result.getOrNull()
                if (state == null) {
                    failures++
                    if (failures >= MAX_FAILED_POLLS) {
                        Log.w(TAG, "${tv.label} stopped answering; the phone is the output again")
                        main.post {
                            if (target?.pairId == tv.pairId) {
                                release()
                                ConnectState.clearExternalRemote()
                                SongPlayer.currentState()?.updatePlayingState(false)
                            }
                        }
                        return@launch
                    }
                    continue
                }
                failures = 0
                if (SystemClock.elapsedRealtime() < settleUntilMs) continue
                remember(state)
                main.post { mirror(state, state.queue, state.queueIndex) }
            }
        }
    }

    /**
     * Shows the TV's track and play state in the phone's player state. When the TV plays a track
     * that is not in the phone's queue and [songs] (the TV's queue) is known, that queue is taken.
     */
    private fun mirror(state: TvRemoteState, songs: List<SongsModel> = emptyList(), songsIndex: Int = -1) {
        if (target == null) return
        val current = SongPlayer.currentState() ?: return
        if (current.playingState.value != state.playing) current.updatePlayingState(state.playing)
        adoptModes(state)
        if (refreshQueue && songs.isNotEmpty()) {
            refreshQueue = false
            needQueue = false
            adoptQueue(songs, songsIndex, state)
            return
        }
        if (state.spotifyTrackId.isBlank() && state.title.isBlank()) return
        val queue = current.queue.value
        val shown = current.currentRow()
        val index = rowOf(queue, state, shown)
        if (index >= 0 && index == shown) return
        if (index < 0) {
            if (songs.isEmpty()) {
                needQueue = true
            } else {
                needQueue = false
                adoptQueue(songs, songsIndex, state)
            }
            return
        }
        // The TV moved on (end of track, or its own remote): the phone follows without playing.
        select(current, index, state)
    }

    /**
     * The row of [songs] that holds what the TV reports as playing, or -1. It is found by its
     * catalog id, or by its title and artist when it has none (a podcast episode or a song of an
     * extension). The row [at] and the rows after it come first, because a list can hold a song
     * more than once.
     */
    internal fun rowOf(songs: List<SongsModel>, state: TvRemoteState, at: Int): Int {
        for (row in at.coerceAtLeast(0) until songs.size) if (state.plays(songs[row])) return row
        return songs.indexOfFirst { state.plays(it) }
    }

    /** Whether [song] is what the device reports as playing. */
    private fun TvRemoteState.plays(song: SongsModel): Boolean =
        if (spotifyTrackId.isNotBlank()) song.spotifyTrackId == spotifyTrackId || song.connectId == spotifyTrackId
        else song.title == title && song.singer == artist

    /** Set while the TV's modes are taken over, so they are not sent back to the TV. */
    @Volatile
    private var adopting = false

    /** Set after a shuffle change, until the TV's reordered queue has been taken. */
    @Volatile
    private var refreshQueue = false

    /** Shows the TV's shuffle and repeat modes on the phone (changed with the TV's own remote). */
    private fun adoptModes(state: TvRemoteState) {
        val current = SongPlayer.currentState() ?: return
        // Right after the phone sent a change, the TV may still report the old modes.
        if (SystemClock.elapsedRealtime() < settleUntilMs) return
        adopting = true
        try {
            if (state.shuffleMode.isNotBlank() && state.shuffleMode != com.music.spotui.play.LocalShuffle.wire()) {
                com.music.spotui.play.LocalShuffle.adoptRemote(state.shuffleMode)
                needQueue = true
                refreshQueue = true
            }
            com.music.spotui.di.TrackRepeat.entries.firstOrNull { it.name == state.repeatMode }
                ?.let { current.adoptRemoteTrackRepeat(it) }
        } finally {
            adopting = false
        }
    }

    /** Continues the TV's last track on the phone from the TV's position. */
    private fun resumeLocally(state: TvRemoteState?) {
        val app = appContext ?: return
        val current = SongPlayer.currentState() ?: return
        com.music.spotui.connect.RemoteFollow.release()
        val queue = current.queue.value
        val index = state?.let { rowOf(queue, it, current.currentRow()) }?.takeIf { it >= 0 } ?: current.currentRow()
        val song = queue.getOrNull(index) ?: return
        val position = state?.let { currentPosition(it) } ?: 0L
        current.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        SongPlayer.handOverStart(song.url, if (position > 1_500L) position else 0L)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, app)
    }
}

/** The TV's name as the phone shows it (see [TvMode.friendlyName]), or the computer's own name. */
val PairedTv.label: String get() = if (isComputer) tvName else TvMode.friendlyName(tvName)

/** Whether this is a linked computer ([asOutput]). It has no address, because it is the side that connects. */
val PairedTv.isComputer: Boolean get() = tvHost.isEmpty() && tvPort == 0

private val PairedTv.outputType: String get() = if (isComputer) TvCast.COMPUTER_TYPE else TvCast.OUTPUT_TYPE

/** This computer in the form in which [TvCast] knows its outputs. */
internal fun LinkedDesk.asOutput(): PairedTv = PairedTv(pairId, deskId, name, tvHost = "", tvPort = 0, pairKeyBase64 = "", pairedAtMs = linkedAtMs)
