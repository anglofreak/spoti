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

package com.music.spotui.room

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import com.music.spotui.abloop.AbLoops
import com.music.spotui.audio.PlayerVolume
import com.music.spotui.audio.dac.DacOutput
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.play.LikeBus
import com.music.spotui.play.LocalShuffle
import com.music.spotui.play.ShuffleModeState
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.queue.SavedQueues
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.Tune
import com.music.spotui.tvsync.TvCast
import com.music.spotui.video.MusicVideoMode
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android [RoomPlaybackPort] implementation bridging the room engine to [SongPlayer],
 * [CurrentSongState], [SoundFx], [DacOutput], and [RoomOwnState].
 */
class RoomPlayer(
    context: Context,
    private val storage: RoomStorage,
) : RoomPlaybackPort {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _snapshot = MutableStateFlow(LocalPlaybackSnapshot())
    override val snapshot: StateFlow<LocalPlaybackSnapshot> = _snapshot.asStateFlow()

    /** Who added a song of the room, as name and id: whoever becomes the host goes on telling it ("Added by Bo"). */
    private val addedBy = HashMap<String, Pair<String?, String?>>()

    /** The room address of each queue row that came from the room: a song found here can be named differently. */
    private val roomIds = ConcurrentHashMap<Int, String>()

    /** What the room's songs without a catalog address were found as here, or null. */
    private val found = HashMap<String, SongsModel?>()

    /** Whether [track] can play here. Looking for it can take a moment. */
    suspend fun canPlay(track: TrackInfo): Boolean = songOf(track) != null

    private suspend fun songOf(track: TrackInfo): SongsModel? {
        val song = when {
            RoomRules.spotifyAddressOf(track.id) != null -> RoomMatch.toSongsModel(null, track)
            track.id in found -> found[track.id]
            else -> withContext(Dispatchers.IO) { RoomMatch.toSongsModel(appContext, track) }.also { found[track.id] = it }
        }
        if (song != null) {
            roomIds[song.id] = RoomRules.bareId(track.id)
            if (!track.suggestedBy.isNullOrEmpty()) addedBy[RoomRules.bareId(track.id)] = track.suggestedBy to track.addedBy
        }
        return song
    }

    /** The room address of the song that is asked for with [query], the selected row first. Main thread. */
    fun idOf(query: String): String? {
        val state = SongPlayer.currentState() ?: return null
        val queue = state.queue.value
        return (queue.getOrNull(state.currentRow())?.takeIf { it.url == query } ?: queue.firstOrNull { it.url == query })?.let(::idOf)
    }

    /** The room address of a row of the queue. */
    internal fun idOf(song: SongsModel): String = roomIds[song.id] ?: RoomRules.bareId(RoomMatch.idOf(song))

    private fun trackOf(song: SongsModel): TrackInfo = RoomMatch.toTrackInfo(song).copy(id = idOf(song))

    /** The room keeps the time of the catalog; the file of an episode can hold inserted parts. */
    private fun seekHere(positionMs: Long) {
        SongPlayer.seekTo(InsertedAds.toFileMs(positionMs.coerceAtLeast(0L)))
    }

    /** The Jam plays the list its host began it with, and that host comes back after a restart: there is no other queue to keep. */
    var roomPlaysOwnList = false

    private val refresh = Runnable { _snapshot.value = readSnapshotOnMain() }

    /**
     * Refreshes [snapshot] once whatever changes the player now is done. A new song is selected
     * before it is started, and between the two its row would come with the place of the old song.
     */
    fun refreshSnapshotAsync() {
        main.removeCallbacks(refresh)
        main.post(refresh)
    }

    override suspend fun refreshSnapshot() {
        onMain {
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override fun currentHeardPositionMs(): Long {
        val nowMs = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
        return InsertedAds.toCatalogMs(SongPlayer.getPositionAt(nowMs).coerceAtLeast(0L))
    }

    override fun loadedAheadMs(): Long = SongPlayer.activeExoPlayer()?.totalBufferedDuration ?: Long.MAX_VALUE

    override fun currentSpeed(): Float = SongPlayer.getPlaybackSpeed()

    override fun isFixedSpeedOutput(): Boolean = DacOutput.needsDecodedAudio()

    override fun isTransitioningBetweenTracks(): Boolean = SongPlayer.isCrossfadeActive() || SongPlayer.blending

    override fun hasPreparedNextTrack(trackId: String): Boolean {
        val state = SongPlayer.currentState() ?: return false
        val queue = state.queue.value
        val row = state.currentRow()
        val next = queue.getOrNull(row + 1) ?: return false
        return idOf(next) == RoomRules.bareId(trackId)
    }

    override suspend fun playRoomTrack(
        track: TrackInfo,
        upcoming: List<TrackInfo>,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Boolean {
        val currentModel = songOf(track) ?: return false
        val upcomingModels = upcoming.mapNotNull { songOf(it) }
        val allModels = ArrayList<SongsModel>(1 + upcomingModels.size).apply {
            add(currentModel)
            addAll(upcomingModels)
        }
        return onMain {
            val state = SongPlayer.currentState() ?: return@onMain false
            RoomGate.asInternal {
                state.noteUserChoice()
                PlaybackQueue.discardSession(state)
                state.restoreQueue(
                    songs = allModels,
                    context = null,
                    shuffle = false,
                    repeat = TrackRepeat.OFF,
                    fromSavedSession = true,
                )
                state.updateSongState(
                    currentModel.coverUri,
                    currentModel.title,
                    currentModel.singer,
                    playWhenReady,
                    currentModel.id,
                    0,
                    currentModel.album,
                )
                val url = currentModel.url
                val start = startPositionMs.coerceAtLeast(0L)
                // The player can hold this song already: the listener played it, or another list had only taken its place in the queue.
                val holds = SongPlayer.currentRequest == url && !SongPlayer.showsPreviousSong()
                if (holds && (!playWhenReady || SongPlayer.playsOrWaits())) {
                    if (!playWhenReady && SongPlayer.playsOrWaits()) SongPlayer.pause()
                    if (abs(currentHeardPositionMs() - start) > RoomRules.DRIFT_MAX_NUDGE_MS) seekHere(start)
                } else {
                    // Play would go on with the song the player still holds, so this one is selected in its place.
                    if (!playWhenReady && SongPlayer.currentRequest.isNotBlank()) SongPlayer.cueAfterListEnd(url)
                    SongPlayer.handOverStart(url, start)
                    if (playWhenReady) SongPlayer.playChosen(url, appContext)
                }
            }
            _snapshot.value = readSnapshotOnMain()
            true
        }
    }

    override suspend fun replaceUpcomingQueue(upcoming: List<TrackInfo>) {
        val upcomingModels = upcoming.mapNotNull { songOf(it) }
        onMain {
            val state = SongPlayer.currentState() ?: return@onMain
            val queue = state.queue.value
            val row = state.currentRow()
            val current = queue.getOrNull(row) ?: return@onMain
            val nextList = ArrayList<SongsModel>(1 + upcomingModels.size).apply {
                add(current)
                addAll(upcomingModels)
            }
            RoomGate.asInternal {
                state.restoreQueue(
                    songs = nextList,
                    context = null,
                    shuffle = false,
                    repeat = state.keptRepeat,
                    fromSavedSession = true,
                )
                state.updateSongState(
                    current.coverUri,
                    current.title,
                    current.singer,
                    SongPlayer.playsOrWaits(),
                    current.id,
                    0,
                    current.album,
                )
            }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override suspend fun setPlaying(playing: Boolean) {
        onMain {
            RoomGate.asInternal {
                if (playing) SongPlayer.play() else SongPlayer.pause()
            }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override suspend fun seekTo(positionMs: Long) {
        onMain {
            RoomGate.asInternal { seekHere(positionMs) }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override fun setDriftSpeed(speed: Float) {
        if (DacOutput.needsDecodedAudio()) return
        runOnMainAsync {
            val player = SongPlayer.activeExoPlayer() ?: return@runOnMainAsync
            SoundFx.tempo(player, speed)
        }
    }

    private var silent = false

    override fun setSilent(silent: Boolean) = runOnMainAsync {
        // While a song goes over to another file, that has the say about the volume.
        if (silent == this.silent && !silent || SongPlayer.blending) return@runOnMainAsync
        this.silent = silent
        if (silent) {
            PlayerVolume.holdAllBut(null)
            SongPlayer.activeExoPlayer()?.let { PlayerVolume.exo(it, 1f) }
        } else {
            PlayerVolume.releaseHold()
            rise(1)
        }
    }

    /** Lets the song come in within a tenth of a second instead of with a click. */
    private fun rise(step: Int) {
        if (silent || SongPlayer.blending) return
        val player = SongPlayer.activeExoPlayer() ?: return
        PlayerVolume.exo(player, step.toFloat() / RISE_STEPS)
        if (step < RISE_STEPS) main.postDelayed({ rise(step + 1) }, RISE_STEP_MS)
    }

    /** The host's file that the song last went over to, so a file that does not play is tried once. */
    private var takenFile: String? = null

    override fun takeSharedSound(): Boolean {
        val state = SongPlayer.currentState() ?: return false
        val song = state.queue.value.getOrNull(state.currentRow())?.takeIf { it.url == SongPlayer.currentRequest } ?: return false
        val file = RoomSound.fileOf(song) ?: return false
        val left = SongPlayer.getDuration() - SongPlayer.getCurrentPosition()
        if (SongPlayer.currentSource == RoomSound.SOURCE || file == takenFile || left < WORTH_SWITCHING_MS) return false
        takenFile = file
        scope.launch { SongPlayer.blendRestart(appContext, song.url, toVideo = false) { it } }
        return true
    }

    override suspend fun skipToNext() {
        onMain {
            RoomGate.asInternal { Tune.step(true) }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override suspend fun skipToPrevious() {
        onMain {
            RoomGate.asInternal { Tune.step(false) }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override suspend fun moveTrackInQueue(trackId: String, beforeId: String?) {
        onMain {
            val state = SongPlayer.currentState() ?: return@onMain
            val queue = state.queue.value
            val row = state.currentRow()
            val from = findQueueIndex(queue, row + 1, trackId)
            if (from <= row) return@onMain
            val target = if (beforeId.isNullOrEmpty()) {
                queue.lastIndex
            } else {
                findQueueIndex(queue, row + 1, beforeId).takeIf { it > row } ?: queue.lastIndex
            }
            RoomGate.asInternal {
                PlaybackQueue.move(state, from, target)
            }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override suspend fun removeTrackFromQueue(trackId: String) {
        onMain {
            val state = SongPlayer.currentState() ?: return@onMain
            val queue = state.queue.value
            val row = state.currentRow()
            val index = findQueueIndex(queue, row + 1, trackId)
            if (index <= row) return@onMain
            RoomGate.asInternal {
                PlaybackQueue.removeAt(state, queue[index], index)
            }
            _snapshot.value = readSnapshotOnMain()
        }
    }

    override suspend fun insertGuestTrack(track: TrackInfo): Boolean {
        val model = songOf(track) ?: return false
        return onMain {
            val state = SongPlayer.currentState() ?: return@onMain false
            RoomGate.asInternal {
                // Without a message: the host has added nothing.
                PlaybackQueue.enqueueAll(state, listOf(model))
            }
            _snapshot.value = readSnapshotOnMain()
            true
        }
    }

    override fun enterRoomMode(isHost: Boolean) {
        runOnMainAsync {
            // The role is told again after every lost connection.
            if (RoomGate.active && RoomGate.isGuest != isHost) return@runOnMainAsync
            val state = SongPlayer.currentState()
            // On the way from one room to another the listener can have begun a list of their own.
            if (!RoomGate.active && storage.savedOwnQueueActive && state != null && isOwnMusic(state)) {
                RoomOwnState.setAside(appContext, state, storage)
            }
            // Save own state synchronously BEFORE guest replaces the queue.
            if (!isHost && state != null && !storage.savedOwnQueueActive && !roomPlaysOwnList) {
                RoomOwnState.hold(appContext, state, storage)
            }
            // The sound of a room comes from this phone. The host's music goes on here where it is.
            if (SpeakerCast.active) SpeakerCast.returnToPhone(resumeHere = isHost)
            if (TvCast.active) TvCast.returnToPhone(resumeHere = isHost)
            if (RemoteFollow.live) {
                if (!isHost) RemoteFollow.release() else if (SongPlayer.isPlaying()) RemoteFollow.continueHere() else RemoteFollow.onOutputCleared()
            }
            SongPlayer.cancelCrossfade()
            AbLoops.clear()
            val leadsNow = isHost && RoomGate.isGuest
            RoomGate.active = true
            RoomGate.isGuest = !isHost
            // The own order is written down with the queue. Whoever is made the host goes on in the order that the others know.
            if (!isHost) LocalShuffle.forget() else if (leadsNow) LocalShuffle.set("off")
            showShuffle()
            // A video has a time of its own, which the others do not hear.
            MusicVideoMode.active?.let { if (isHost) MusicVideoMode.switchOff(appContext, it.query) else MusicVideoMode.end() }
            SoundFx.refreshRoomMode()
            SongPlayer.refreshAudioOffload()
            _snapshot.value = readSnapshotOnMain()
        }
    }

    /** Off to another room: the song goes on meanwhile, and the own queue stays written down as it was before the first one. */
    fun leaveForNextRoom() {
        if (!storage.savedOwnQueueActive) return leaveRoomMode(playsOther = false)
        runOnMainAsync {
            free()
            showShuffle()
            addedBy.clear()
        }
    }

    /** The player is the listener's own again. */
    private fun free() {
        roomPlaysOwnList = false
        setSilent(false)
        if (!RoomGate.active) return
        SongPlayer.activeExoPlayer()?.let { SoundFx.tempo(it, 1f) }
        RoomGate.active = false
        RoomGate.isGuest = false
        RoomGate.guestCanControl = false
        RoomGate.guestFollowing = false
        SoundFx.refreshRoomMode()
        SongPlayer.refreshAudioOffload()
    }

    override fun leaveRoomMode(playsOther: Boolean) {
        runOnMainAsync {
            // The next room can have refused this listener, who still has the queue of the former one.
            if (!RoomGate.active && !storage.savedOwnQueueActive) return@runOnMainAsync
            val wasGuest = RoomGate.active && RoomGate.isGuest
            free()
            val state = SongPlayer.currentState()
            if (state != null && storage.savedOwnQueueActive) {
                val shown = state.queue.value.getOrNull(state.currentRow())
                // A guest who was made the host can have started a list of their own, which then goes on.
                if (playsOther || !wasGuest && isOwnMusic(state)) {
                    RoomOwnState.setAside(appContext, state, storage)
                } else {
                    // While a guest is asked whether to leave, the row that is shown is not the song that is heard.
                    val heard = shown?.takeIf { SongPlayer.playsOrWaits() && SongPlayer.currentRequest == it.url }
                    if (heard == null && SongPlayer.playsOrWaits()) SongPlayer.pause()
                    RoomOwnState.giveBack(appContext, state, storage, heard)
                }
            }
            showShuffle()
            addedBy.clear()
            roomIds.clear()
            found.clear()
            RoomMatch.forget()
            _snapshot.value = readSnapshotOnMain()
        }
    }

    /** Whether the selected row did not come from a room. */
    private fun isOwnMusic(state: CurrentSongState): Boolean =
        state.queue.value.getOrNull(state.currentRow())?.let { !roomIds.containsKey(it.id) } == true

    /** The buttons for shuffle show the mode that counts now. */
    private fun showShuffle() {
        ShuffleModeState.publish(LocalShuffle.wire())
        LikeBus.refreshNotification()
    }

    private fun readSnapshotOnMain(): LocalPlaybackSnapshot {
        val state = SongPlayer.currentState() ?: return LocalPlaybackSnapshot()
        val queue = state.queue.value
        val row = state.currentRow()
        // Live radio and the DJ's own talk have no place that others could follow.
        val current = queue.getOrNull(row)?.takeIf { SavedQueues.canSave(it, djOwnsList = false) }
        val currentTrack = current?.let { trackOf(it) }
        val upcoming = if (row >= 0 && row + 1 < queue.size) {
            queue.subList(row + 1, minOf(queue.size, row + 1 + RoomRules.MAX_SENT_QUEUE_TRACKS))
                .filter { SavedQueues.canSave(it, djOwnsList = false) }
                .map { s ->
                    val raw = trackOf(s)
                    val by = addedBy[RoomRules.bareId(raw.id)]
                    if (by != null) raw.copy(suggestedBy = by.first, addedBy = by.second) else raw
                }
        } else {
            emptyList()
        }
        val readiness = when {
            current == null -> RoomPlaybackReadiness.IDLE
            SongPlayer.awaitsSong || SongPlayer.isBufferingOrLoading() -> RoomPlaybackReadiness.BUFFERING
            SongPlayer.holdingFailedTrack -> RoomPlaybackReadiness.FAILED
            else -> RoomPlaybackReadiness.READY
        }
        val episode = current?.url?.startsWith("episode:") == true
        val dur = SongPlayer.getDuration().takeIf { it > 0L && !episode } ?: current?.durationMs?.toLong() ?: 0L
        val repeat = state.keptRepeat
        return LocalPlaybackSnapshot(
            currentTrack = currentTrack,
            // A song that still loads is no pause; [readiness] says that it is not heard yet.
            isPlaying = SongPlayer.playsOrWaits(),
            positionMs = currentHeardPositionMs(),
            durationMs = dur,
            upcomingQueue = upcoming,
            readiness = readiness,
            fixedSpeed = DacOutput.needsDecodedAudio(),
            isRepeatOne = !episode && (repeat == TrackRepeat.ON || repeat == TrackRepeat.ONCE),
            isAdvertisement = silentForAMoment() || !RoomGate.isGuest && episode && insideInsertedPart(),
        )
    }

    /** A call or a voice message has the sound; the music goes on by itself afterwards. */
    private fun silentForAMoment(): Boolean = SongPlayer.activeExoPlayer()?.let {
        it.playWhenReady && it.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
    } == true

    /** The time of the catalog stands still in a part that was added to the file, so the way there and back ends elsewhere. */
    private fun insideInsertedPart(): Boolean {
        val here = SongPlayer.getCurrentPosition()
        return InsertedAds.toFileMs(InsertedAds.toCatalogMs(here)) != here
    }

    private fun findQueueIndex(queue: List<SongsModel>, startIndex: Int, wireTrackId: String): Int {
        val bareTarget = RoomRules.bareId(wireTrackId)
        for (i in startIndex until queue.size) {
            if (idOf(queue[i]) == bareTarget) return i
        }
        return -1
    }

    private fun runOnMainAsync(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private suspend fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val deferred = CompletableDeferred<T>()
        main.post {
            try {
                deferred.complete(block())
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
        return deferred.await()
    }

    private companion object {
        const val RISE_STEPS = 6
        const val RISE_STEP_MS = 16L

        /** With less of the song left, it ends from the file it began with. */
        const val WORTH_SWITCHING_MS = 20_000L
    }
}
