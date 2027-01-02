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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import com.music.spotui.MyApplication
import com.music.spotui.abloop.AbLoops
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.device.Autoplay
import com.music.spotui.device.BluetoothOutput
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.library.AiArtists
import com.music.spotui.play.LocalShuffle
import com.music.spotui.podcast.watch.EpisodeWatching
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.Tune
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.TvCast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Covers every row of the playback and feature interaction tables of the design
 * (point 2), plus the natural-end gapless race and hourly together.json config refresh.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoomFeatureTableTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        RoomGate.reset()
        RoomAddress.testServerOverride = null
        RoomAddress.resetConfigRefreshForTest()
        SongPlayer.currentState()?.let(SongPlayer::unbindState)
        SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
        // Another test class in the same process can have left a song that failed.
        SongPlayer::class.java.getDeclaredField("holdingFailedTrack").apply { isAccessible = true }.setBoolean(null, false)
    }

    @After
    fun tearDown() {
        RoomGate.reset()
        RoomAddress.testServerOverride = null
        RoomAddress.resetConfigRefreshForTest()
    }

    private fun sampleSong(
        id: Int,
        spotifyId: String,
        title: String = "Track $id",
        artist: String = "Artist $id",
        durationMs: Int = 180_000,
    ): SongsModel = SongsModel(
        id = id,
        url = "https://open.spotify.com/track/$spotifyId",
        title = title,
        singer = artist,
        album = "Album $id",
        coverUri = "https://i.scdn.co/image/abc$id",
        durationMs = durationMs,
        spotifyTrackId = spotifyId,
    )

    // ---- From one room into another ----

    @Test
    fun anotherRoom_leavesTheFormerOne_andItsOwnLinkOpensTheSheet() = runBlocking {
        val server = RoomLifecycleAndSyncTest.InMemoryRoomServer { 1_000_000L }
        val session = RoomSession.get(context)
        val hooks = object : RoomHooks {
            override fun onPlaybackBroadcast(action: String) = Unit
            override fun onRoleOrStateEntered() = Unit
            override fun onSuggestionReceived(suggestion: RoomSuggestion) = Unit
            override fun onGuestActionReceived(action: GuestActionPayload) = Unit
            override fun onSuggestionRejected(track: TrackInfo?) = Unit
            override fun readGuestPlaybackPosition(): Pair<String, Long>? = null
            override fun onRoomEnded(code: String) = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val former = Room("ws://127.0.0.1:18250/ws", scope, hooks, session.storage, { server.newTransport() })
        try {
            assertEquals("", former.create("Anna"))
            RoomSession::class.java.getDeclaredField("room").apply { isAccessible = true }.set(session, former)
            assertNotNull(session.storage.savedSeat)

            assertTrue(RoomUi.handleInviteUri("spotishit://join#${server.roomCode}"))
            assertTrue(RoomUi.open)
            assertNull(RoomUi.pendingInviteCode)

            RoomSession::class.java.getDeclaredMethod("prepareRoom", String::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                .invoke(session, "ws://127.0.0.1:18250/ws", true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(RoomStage.IDLE, former.stage.value)
            assertTrue(server.connections.isEmpty())
            assertNull(session.storage.savedSeat)
        } finally {
            RoomUi.close()
            session.leaveJam()
            scope.cancel()
            RoomSession::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        }
    }

    /** Whoever becomes the host for good leads with their own player, but only from where the room is. */
    @Test
    fun newHost_leadsWithTheOwnPlayer_onceItIsWhereTheRoomIs() = runBlocking {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        val server = RoomLifecycleAndSyncTest.InMemoryRoomServer { SystemClock.elapsedRealtime() }
        val session = RoomSession.get(context)
        fun <T> part(name: String): T? {
            @Suppress("UNCHECKED_CAST")
            return RoomSession::class.java.getDeclaredField(name).apply { isAccessible = true }.get(session) as T?
        }
        val syncRole = RoomSession::class.java.getDeclaredMethod("syncRole").apply { isAccessible = true }
        val hooks = object : RoomHooks {
            override fun onPlaybackBroadcast(action: String) = Unit
            override fun onRoleOrStateEntered() = Unit
            override fun onSuggestionReceived(suggestion: RoomSuggestion) = Unit
            override fun onGuestActionReceived(action: GuestActionPayload) = Unit
            override fun onSuggestionRejected(track: TrackInfo?) = Unit
            override fun readGuestPlaybackPosition(): Pair<String, Long>? = null
            override fun onRoomEnded(code: String) = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val now = { SystemClock.elapsedRealtime() }
        val anna = Room("ws://127.0.0.1:18250/ws", scope, hooks, AndroidRoomStorage(context), { server.newTransport() }, nowMs = now)
        val bo = Room("ws://127.0.0.1:18250/ws", scope, hooks, session.storage, { server.newTransport() }, nowMs = now)
        val main = shadowOf(Looper.getMainLooper())
        val song = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        try {
            assertEquals("", anna.create("Anna", openDoor = true))
            server.currentTrack = song
            server.position = 30_000L
            assertEquals("", bo.join(server.roomCode, "Bo"))
            RoomSession::class.java.getDeclaredField("room").apply { isAccessible = true }.set(session, bo)
            syncRole.invoke(session)
            main.idleFor(java.time.Duration.ofSeconds(3))
            session.pauseForMe()

            // The host is away for a while: Bo's app leads by the clock, and Bo goes on as before.
            val me = server.connections.first { it.username == "Bo" }
            server.hostId = me.userId
            me.deliver(MessageTypes.HOST_CHANGED, HostChangedPayload(newHostId = me.userId, newHostName = "Bo", temporary = true))
            syncRole.invoke(session)
            assertNotNull(part<RoomGhostPlayback>("ghost"))
            val byTheClock = part<RoomHost>("host")
            session.suggestSong(sampleSong(21, "2121212121212121212121", title = "First added"))
            session.suggestSong(sampleSong(22, "2222222222222222222222", title = "Second added"))
            main.idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(
                listOf("First added" to "Bo", "Second added" to "Bo"),
                part<RoomGhostPlayback>("ghost")!!.snapshot.value.upcomingQueue.map { it.title to it.suggestedBy },
            )

            // The host's seat runs out, which the server does not say. Bo is still paused, so nothing changes for the others.
            me.deliver(MessageTypes.USER_LEFT, UserLeftPayload(anna.myUserId, "Anna"))
            assertFalse(bo.isTemporaryHost)
            main.idleFor(java.time.Duration.ofSeconds(3))
            assertNotNull(part<RoomGhostPlayback>("ghost"))
            assertTrue(RoomGate.isGuest)

            session.rejoin()
            main.idleFor(java.time.Duration.ofSeconds(4))
            assertNull(part<RoomGhostPlayback>("ghost"))
            assertNull(part<RoomGuest>("guest"))
            assertNotNull(part<RoomHost>("host"))
            assertTrue(part<RoomHost>("host") !== byTheClock)
            assertFalse(RoomGate.isGuest)
            assertEquals(listOf("Bo", "Bo"), bo.state.value!!.queue.map { it.suggestedBy })
            assertEquals(listOf(me.userId, me.userId), bo.state.value!!.queue.map { it.addedBy })
        } finally {
            session.leaveJam()
            main.idle()
            scope.cancel()
            SongPlayer.unbindState(state)
            RoomSession::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        }
    }

    /** Their list is the Jam's: what it was before the restart must not come back over it at the end. */
    @Test
    fun hostWhoComesBackAfterARestart_keepsTheListOfTheJam() = runBlocking {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        val storage = AndroidRoomStorage(context)
        val player = RoomPlayer(context, storage)
        val main = shadowOf(Looper.getMainLooper())
        try {
            val own = (10..12).map { sampleSong(it, "$it".padEnd(22, 'a'), title = "Own $it") }
            state.restoreQueue(own, null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
            state.updateSongState(own[0].coverUri, own[0].title, own[0].singer, false, own[0].id, 0, own[0].album)
            player.roomPlaysOwnList = true
            player.enterRoomMode(isHost = false)
            assertFalse(RoomOwnState.isHeld(context))
            fun track(id: String, title: String) = TrackInfo("spotify:track:${id.padEnd(22, 'a')}", title, "A", duration = 180_000L)
            assertTrue(player.playRoomTrack(track("11", "Own 11"), listOf(track("12", "Own 12")), 5_000L, playWhenReady = false))
            player.enterRoomMode(isHost = true)
            player.leaveRoomMode()
            main.idle()
            assertEquals(listOf("Own 11", "Own 12"), state.queue.value.map { it.title })
            assertFalse(player.roomPlaysOwnList)
        } finally {
            RoomGate.reset()
            SongPlayer.unbindState(state)
        }
    }

    /** A song that still loads is no pause, or the others would be stopped at every slow start. */
    @Test
    fun aSongThatStillLoads_isNoPauseForTheRoom() = runBlocking {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        val awaiting = SongPlayer::class.java.getDeclaredField("awaitingStart").apply { isAccessible = true }
        try {
            val song = sampleSong(10, "aaaaaaaaaaaaaaaaaaaaaa")
            state.restoreQueue(listOf(song), null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
            val player = RoomPlayer(context, AndroidRoomStorage(context))
            awaiting.setBoolean(null, true)
            player.refreshSnapshot()
            assertTrue(player.snapshot.value.isPlaying)
            assertEquals(RoomPlaybackReadiness.BUFFERING, player.snapshot.value.readiness)
        } finally {
            awaiting.setBoolean(null, false)
            SongPlayer.unbindState(state)
        }
    }

    @Test
    fun fromOneRoomIntoTheNext_theOwnQueueStaysAsItWasBeforeTheFirst() = runBlocking {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        val storage = AndroidRoomStorage(context)
        val player = RoomPlayer(context, storage)
        val main = shadowOf(Looper.getMainLooper())
        fun put(songs: List<SongsModel>, row: Int) {
            state.restoreQueue(songs, null, shuffle = false, repeat = TrackRepeat.ON, fromSavedSession = true)
            state.updateSongState(songs[row].coverUri, songs[row].title, songs[row].singer, false, songs[row].id, row, songs[row].album)
        }
        val own = (10..12).map { sampleSong(it, "$it".padEnd(22, 'a'), title = "Own $it") }
        val rooms = TrackInfo("spotify:track:1111111111111111111111", "Room Song", "A", duration = 180_000L)
        try {
            put(own, 1)
            player.enterRoomMode(isHost = false)
            assertTrue(player.playRoomTrack(rooms, emptyList(), 5_000L, playWhenReady = false))
            player.leaveForNextRoom()
            main.idle()
            assertFalse(RoomGate.active)
            assertEquals("Room Song", state.title.value)
            player.enterRoomMode(isHost = false)
            assertTrue(player.playRoomTrack(rooms.copy(id = "spotify:track:2222222222222222222222", title = "Next"), emptyList(), 0L, playWhenReady = false))
            player.leaveRoomMode(playsOther = false)
            main.idle()
            assertEquals(own.map { it.title }, state.queue.value.map { it.title })
            assertEquals("Own 11", state.title.value)
            assertEquals(TrackRepeat.ON, state.keptRepeat)

            // The next room refuses this listener: the own queue comes back all the same.
            player.enterRoomMode(isHost = false)
            assertTrue(player.playRoomTrack(rooms, emptyList(), 5_000L, playWhenReady = false))
            player.leaveForNextRoom()
            player.leaveRoomMode(playsOther = false)
            main.idle()
            assertEquals("Own 11", state.title.value)
            assertFalse(RoomOwnState.isHeld(context))

            // Between the rooms the listener begins another list, which is the one that comes back then.
            player.enterRoomMode(isHost = false)
            assertTrue(player.playRoomTrack(rooms, emptyList(), 5_000L, playWhenReady = false))
            player.leaveForNextRoom()
            put(listOf(sampleSong(20, "b".repeat(22), title = "Other")), 0)
            player.enterRoomMode(isHost = false)
            player.leaveRoomMode(playsOther = false)
            main.idle()
            assertEquals("Other", state.title.value)
        } finally {
            player.leaveRoomMode(playsOther = false)
            main.idle()
            SongPlayer.unbindState(state)
        }
    }

    @Test
    fun theRoomsSongTappedInAnotherList_bringsTheRoomsQueueBack() = runBlocking {
        val t1 = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val t2 = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 200_000L)
        val port = FakeGuestPort(currentTrack = t1, isPlaying = true, posMs = 1_000L, durationMs = t1.duration)
        val env = guestEnv(
            port,
            RoomState("ABCDEFGH", "h1", currentTrack = t1, isPlaying = true, position = 1_000L, lastUpdate = 10_000L, queue = listOf(t2)),
        )
        try {
            env.guest.start()
            env.guest.step()
            assertEquals(listOf(t2.id), port.lastUpcoming.map { it.id })
            // The page of an album puts its own rows there before the tap reaches the room.
            port.lastUpcoming = emptyList()
            env.guest.rejoin()
            env.guest.step()
            assertEquals(listOf(t2.id), port.lastUpcoming.map { it.id })
        } finally {
            env.close()
        }
    }

    // ---- Row 1: Slow sources & prefetch ----

    @Test
    fun row01_slowSources_upcomingQueueExposedForPrefetch() = runBlocking {
        val t1 = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val t2 = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 200_000L)
        val t3 = TrackInfo("spotify:track:3333333333333333333333", "Three", "C", duration = 210_000L)
        val port = FakeGuestPort(currentTrack = t1, isPlaying = true, posMs = 1_000L, durationMs = t1.duration)
        val env = guestEnv(
            port,
            RoomState(
                roomCode = "ABCDEFGH",
                hostId = "h1",
                users = listOf(UserInfo("h1", "Host", isHost = true), UserInfo("g1", "Guest")),
                currentTrack = t1,
                isPlaying = true,
                position = 1_000L,
                lastUpdate = 10_000L,
                queue = listOf(t2, t3),
            ),
        )
        try {
            env.guest.start()
            env.guest.step()
            assertEquals(listOf(t2.id, t3.id), port.lastUpcoming.map { it.id })
        } finally {
            env.close()
        }
    }

    // ---- Row 2: Gapless & natural-end race ----

    @Test
    fun row02_gapless_noPauseDuring500msChangeTrackWindow() = runBlocking {
        val t1 = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val t2 = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 180_000L)
        val port = FakeGuestPort(currentTrack = t1, isPlaying = true, posMs = 179_000L, durationMs = t1.duration, preparedNextId = t2.id)
        val env = guestEnv(
            port,
            RoomState(
                roomCode = "ABCDEFGH",
                hostId = "h1",
                users = listOf(UserInfo("h1", "Host", isHost = true), UserInfo("g1", "Guest")),
                currentTrack = t1,
                isPlaying = true,
                position = 179_000L,
                lastUpdate = 10_000L,
                queue = listOf(t2),
            ),
        )
        try {
            env.guest.start()
            env.guest.step()
            // Server sends change_track(t2) as paused at 0; guest must NOT pause during the 500 ms gapless window.
            env.deliverPlayback(
                PlaybackActionPayload(
                    PlaybackActions.CHANGE_TRACK,
                    trackId = t2.id,
                    position = 0L,
                    trackInfo = t2,
                    serverTime = 10_200L,
                    hostSequence = 2L,
                ),
            )
            env.advanceNow(200L)
            env.guest.step()
            assertEquals(0, port.pauseCalls)
        } finally {
            env.close()
        }
    }

    @Test
    fun row02b_naturalEndRace_waitsForPlayersOwnTransitionAndNeverDoubleSkips() = runBlocking {
        val t1 = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val t2 = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 180_000L)
        val t3 = TrackInfo("spotify:track:3333333333333333333333", "Three", "C", duration = 180_000L)

        // Guest's song is ALREADY at/past its length (180_050 ms of 180_000 ms) when host reports t2.
        val port = FakeGuestPort(
            currentTrack = t1,
            isPlaying = true,
            posMs = 180_050L,
            durationMs = 180_000L,
            preparedNextId = t2.id,
        )
        val env = guestEnv(
            port,
            RoomState(
                roomCode = "ABCDEFGH",
                hostId = "h1",
                users = listOf(UserInfo("h1", "Host", isHost = true), UserInfo("g1", "Guest")),
                currentTrack = t1,
                isPlaying = true,
                position = 179_900L,
                lastUpdate = 10_000L,
                queue = listOf(t2, t3),
            ),
        )
        try {
            env.guest.start()
            env.guest.step()

            // Host moves to t2 and starts playing at 0.
            env.deliverPlayback(
                PlaybackActionPayload(PlaybackActions.CHANGE_TRACK, trackId = t2.id, position = 0L, trackInfo = t2, serverTime = 10_100L, hostSequence = 2L),
            )
            env.deliverPlayback(
                PlaybackActionPayload(PlaybackActions.PLAY, trackId = t2.id, position = 20L, serverTime = 10_120L, hostSequence = 3L),
            )
            env.advanceNow(50L)
            env.guest.step()

            // Must NOT immediately call skipToNext(), because player is at/past natural end of t1!
            assertEquals("Should wait for player's own natural-end transition instead of skipping", 0, port.skipNextCalls)

            // 100 ms later, ExoPlayer finishes t1 on its own and lands on t2.
            port.advancePlayerNaturallyTo(t2, posMs = 80L, nextPreparedId = t3.id)
            env.advanceNow(100L)
            env.guest.step()
            assertEquals("Player transitioned naturally, so skipToNext must never be called", 0, port.skipNextCalls)
            assertEquals(t2.id, port.snapshot.value.currentTrack?.id)

            // Fallback: if the player stalls at the end of t2 and does NOT advance on its own,
            // RoomGuest calls skipToNext() once after the grace wait expires.
            port.setPos(180_020L)
            env.deliverPlayback(
                PlaybackActionPayload(PlaybackActions.CHANGE_TRACK, trackId = t3.id, position = 0L, trackInfo = t3, serverTime = 10_600L, hostSequence = 4L),
            )
            env.deliverPlayback(
                PlaybackActionPayload(PlaybackActions.PLAY, trackId = t3.id, position = 10L, serverTime = 10_610L, hostSequence = 5L),
            )
            env.advanceNow(50L)
            env.guest.step()
            assertEquals(0, port.skipNextCalls)

            env.advanceNow(500L)
            env.guest.step()
            assertEquals("After grace wait expires without natural transition, skipToNext fires once", 1, port.skipNextCalls)
        } finally {
            env.close()
        }
    }

    // ---- Row 3: Crossfade & Automix rest ----

    @Test
    fun row03_crossfadeAndAutomix_restInRoomAndReturnAfter() {
        val state = CurrentSongState()
        val s1 = sampleSong(1, "1111111111111111111111")
        val s2 = sampleSong(2, "2222222222222222222222")
        state.restoreQueue(listOf(s1, s2), null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
        state.updateSongState(s1.coverUri, s1.title, s1.singer, true, s1.id, 0, s1.album)

        assertEquals(5_000, SoundFx.fade(context, 5_000, state))
        RoomGate.active = true
        assertEquals(0, SoundFx.fade(context, 5_000, state))
        RoomGate.active = false
        assertEquals(5_000, SoundFx.fade(context, 5_000, state))
    }

    // ---- Row 4: Skip silence, speed, nightcore rest; EQ stays local ----

    @Test
    fun row04_speedNightcoreSkipSilence_restInRoomWithoutMutatingPrefs() {
        val prefs = context.getSharedPreferences("spotishit_sound", 0)
        prefs.edit().putFloat("speed", 1.25f).putFloat("pitch", 1.15f).putBoolean("skip", true).commit()

        assertFalse(RoomGate.suppressesSpeedAndSkipSilence())
        RoomGate.active = true
        assertTrue(RoomGate.suppressesSpeedAndSkipSilence())
        // User preferences on disk are never overwritten so crash or exit restores them cleanly.
        assertEquals(1.25f, prefs.getFloat("speed", 1f), 0.001f)
        assertEquals(1.15f, prefs.getFloat("pitch", 1f), 0.001f)
        assertTrue(prefs.getBoolean("skip", false))
        RoomGate.active = false
        assertFalse(RoomGate.suppressesSpeedAndSkipSilence())
    }

    // ---- Row 5: A-B loop rests ----

    @Test
    fun row05_abLoop_restsInRoomAndReturnsAfter() {
        AbLoops.clear()
        RoomGate.active = true
        assertTrue(RoomGate.suppressesAbLoop())
        assertFalse(AbLoops.possible())
        assertFalse(AbLoops.holdsSong())
        assertFalse(AbLoops.markA())
        RoomGate.active = false
        assertFalse(RoomGate.suppressesAbLoop())
    }

    // ---- Row 6: Repeat & shuffle ----

    @Test
    fun row06_repeatAndShuffle_blockedForGuestAllowedForHost() {
        val state = CurrentSongState()
        state.setTrackRepeat(TrackRepeat.OFF)
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)

        // Guest: dimmed/blocked unless internalPlayerCall.
        RoomGate.active = true
        RoomGate.isGuest = true
        state.setTrackRepeat(TrackRepeat.ON)
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
        state.repeatTimes(3)
        assertEquals(0, state.replaysLeft.value)
        assertFalse(LocalShuffle.set("shuffle"))

        // The guest's own shuffle leaves the order of the room alone and is on again afterwards.
        RoomGate.isGuest = false
        LocalShuffle.set("shuffle")
        RoomGate.isGuest = true
        SongPlayer.bindState(state)
        try {
            val songs = List(30) { sampleSong(it + 1, "0123456789ABCDEFGHIJ%02d".format(it)) }
            state.restoreQueue(songs, null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
            for (row in 0..1) {
                val song = songs[row]
                state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, row, song.album)
                assertEquals(songs.map { it.id }, state.queue.value.map { it.id })
            }
            assertFalse(LocalShuffle.enabled())
            RoomGate.isGuest = false
            assertEquals("shuffle", LocalShuffle.wire())
        } finally {
            RoomGate.isGuest = false
            LocalShuffle.set("off")
            SongPlayer.unbindState(state)
            RoomGate.isGuest = true
        }

        // Internal room call can still set repeat/shuffle during restore.
        RoomGate.asInternal { state.setTrackRepeat(TrackRepeat.LIST) }
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)

        // Host: allowed as usual.
        RoomGate.isGuest = false
        state.setTrackRepeat(TrackRepeat.ON)
        assertEquals(TrackRepeat.ON, state.trackRepeat.value)
    }

    // ---- Row 7: Hardware offload rests ----

    @Test
    fun row07_audioOffload_restsInRoomAndReturnsAfter() {
        assertFalse(RoomGate.suppressesOffload())
        RoomGate.active = true
        assertTrue(RoomGate.suppressesOffload())
        RoomGate.active = false
        assertFalse(RoomGate.suppressesOffload())
    }

    // ---- Row 8: Bit-perfect / USB DAC ----

    @Test
    fun row08_bitPerfectUsbDac_neverBendsSpeedAndCapsJumps() {
        // Under 250 ms: no adjustment.
        assertEquals(
            DriftCorrection.None,
            driftCorrection(10_200L, 10_000L, isPlaying = true, clockSynchronized = true, fixedSpeed = true),
        )
        // Past 250 ms: Seek, never Soft speed bend.
        val over = driftCorrection(10_300L, 10_000L, isPlaying = true, clockSynchronized = true, fixedSpeed = true)
        assertTrue(over is DriftCorrection.Seek)
        assertEquals(2, RoomRules.MAX_FIXED_SPEED_JUMPS_PER_ACTION)
    }

    // ---- Row 9: Casting, Spotify Connect, TV dimmed & refused ----

    @Test
    fun row09_castingConnectTv_refusedInRoom() {
        RoomGate.active = true
        assertTrue(RoomGate.suppressesExternalOutputs())

        var castOk: Boolean? = null
        SpeakerCast.start(context, CastDevice("id1", "Speaker", "Model", "127.0.0.1", 8009, false)) { ok, _ ->
            castOk = ok
        }
        assertEquals(false, castOk)

        var tvOk: Boolean? = null
        TvCast.start(context, PairedTv("pair1", "tv1", "Living Room TV", "127.0.0.1", 9000, "secret", 0L)) { ok, _ ->
            tvOk = ok
        }
        assertEquals(false, tvOk)
    }

    // ---- Row 10: Controls below UI/Auto/watch/notification/headset/widget ----

    @Test
    fun row10_guestControlsBelowAllSurfaces_routedThroughRoomGate() {
        val actions = mutableListOf<String>()
        val suggested = mutableListOf<SongsModel>()
        RoomGate.active = true
        RoomGate.isGuest = true
        RoomGate.onGuestPlay = { actions.add("play"); true }
        RoomGate.onGuestPause = { actions.add("pause"); true }
        RoomGate.onGuestSeek = { pos -> actions.add("seek:$pos"); true }
        RoomGate.onGuestNext = { actions.add("next"); true }
        RoomGate.onGuestPrevious = { actions.add("prev"); true }
        RoomGate.onGuestAddToQueue = { song -> suggested.add(song); true }

        assertTrue(RoomGate.interceptPlay())
        assertTrue(RoomGate.interceptPause())
        assertTrue(RoomGate.interceptSeek(42_000L))
        assertTrue(Tune.step(true))
        assertTrue(Tune.step(false))
        assertTrue(Tune.previousSong())

        val song = sampleSong(9, "9999999999999999999999")
        assertTrue(PlaybackQueue.enqueue(null, song))
        PlaybackQueue.playNext(CurrentSongState(), listOf(song), false)
        assertEquals("Play next is for everybody too", listOf(song, song), suggested)
        suggested.removeAt(1)
        assertEquals(listOf("play", "pause", "seek:42000", "next", "prev", "prev"), actions)
        assertEquals(listOf(song), suggested)

        // What the room itself does to the player is not sent to the room again.
        RoomGate.asInternal {
            assertFalse(RoomGate.interceptPlay())
            assertFalse(RoomGate.interceptPause())
            assertFalse(RoomGate.interceptSeek(1000L))
        }
    }

    // ---- Row 11: Sleep timer & interruptions (call/headset/alarm) ----

    @Test
    fun row11_interruptions_localPauseForGuestIgnoredForHost() {
        var interruptedCount = 0
        RoomGate.onGuestInterrupted = { interruptedCount++ }

        RoomGate.active = true
        RoomGate.isGuest = true
        RoomGate.guestCanControl = true
        RoomGate.notifyInterrupted()
        assertEquals(1, interruptedCount)

        // Host interruption is NOT routed to guest local-pause handler; host pauses the room via player.
        RoomGate.isGuest = false
        RoomGate.notifyInterrupted()
        assertEquals(1, interruptedCount)
    }

    // ---- Row 12: Autoplay on connect ----

    @Test
    fun row12_autoplayOnConnect_startsNothingInRoom() = runBlocking {
        RoomGate.active = true
        assertTrue(RoomGate.suppressesAutoplayOnConnect())
        // Must return immediately without throwing or touching playback.
        Autoplay.connected(context, BluetoothOutput(1, "AA:BB:CC:DD:EE:FF", isClassic = true, name = "Headphones"), "AA:BB:CC:DD:EE:FF")
        Autoplay.opened(context)
        RoomGate.active = false
        assertFalse(RoomGate.suppressesAutoplayOnConnect())
    }

    // ---- Row 13: Taste learning suppressed for guests only ----

    @Test
    fun row13_tasteLearning_suppressedForGuestAllowedForHost() {
        RoomGate.active = true
        RoomGate.isGuest = true
        assertTrue(RoomGate.suppressesTasteLearning())
        ListeningSignals.notePlayStarted("5555555555555555555555", 10_000L)
        ListeningSignals.notePlayEnded("5555555555555555555555", 60_000L, 180_000L)

        // Host's own picks still learn taste.
        RoomGate.isGuest = false
        assertFalse(RoomGate.suppressesTasteLearning())
    }

    // ---- Row 14: Podcast video disabled in room (audio only) ----

    @Test
    fun row14_podcastEpisodes_audioOnlyInRoom() = runBlocking {
        RoomGate.active = true
        assertTrue(RoomGate.suppressesPodcastVideo())
        assertNull(EpisodeWatching.forStart(context, "ep123", saved = false))
        RoomGate.active = false
        assertFalse(RoomGate.suppressesPodcastVideo())
    }

    // ---- Row 15: Queue filters (AI artists, hidden songs, skip rules, DJ) ----

    @Test
    fun row15_queueFilters_aiArtistsHiddenSongsSkipRulesDj_restInRoom() {
        val song = sampleSong(7, "7777777777777777777777")
        context.getSharedPreferences("spotishit_tune", 0).edit()
            .putString("no_t:7777777777777777777777", song.title)
            .commit()

        assertTrue(Tune.neverPlays(context, song))
        RoomGate.active = true
        assertTrue(RoomGate.suppressesQueueFilters())
        assertFalse(Tune.neverPlays(context, song))
        assertFalse(Tune.neverPlaysOn(context, song, "artistId", "Artist 7"))
        assertNull(AiArtists.known(context))
        RoomGate.active = false
        assertTrue(Tune.neverPlays(context, song))
    }

    // ---- Row 16: Crash recovery restores exact own queue/song/position/shuffle/repeat ----

    @Test
    fun row16_crashRecovery_restoresOwnStateAfterSimulatedProcessEnd() {
        val storage = AndroidRoomStorage(context)
        val state = CurrentSongState()
        val s1 = sampleSong(10, "aaaaaaaaaaaaaaaaaaaaaa", title = "Own One")
        val s2 = sampleSong(11, "bbbbbbbbbbbbbbbbbbbbbb", title = "Own Two")
        val s3 = sampleSong(12, "cccccccccccccccccccccc", title = "Own Three")
        state.restoreQueue(listOf(s1, s2, s3), null, shuffle = true, repeat = TrackRepeat.LIST, fromSavedSession = true)
        state.updateSongState(s2.coverUri, s2.title, s2.singer, false, s2.id, 1, s2.album)

        // Capture own state before guest enters room.
        RoomOwnState.hold(context, state, storage)
        assertTrue(RoomOwnState.isHeld(context))
        assertTrue(storage.savedOwnQueueActive)

        // Simulate guest replacing queue with room's queue, then hard process kill.
        val roomSong = sampleSong(99, "zzzzzzzzzzzzzzzzzzzzzz", title = "Room Song")
        state.restoreQueue(listOf(roomSong), null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
        state.updateSongState(roomSong.coverUri, roomSong.title, roomSong.singer, true, roomSong.id, 0, roomSong.album)
        RoomGate.reset()

        // Fresh process startup: restore into a clean CurrentSongState.
        val freshState = CurrentSongState()
        val freshStorage = AndroidRoomStorage(context)
        assertTrue(RoomOwnState.isHeld(context))
        // The activity restores the session before the player's service has started, so the player knows no list yet.
        SessionStartup.restore(context, freshState)

        assertFalse(RoomOwnState.isHeld(context))
        assertFalse(freshStorage.savedOwnQueueActive)
        assertEquals(listOf("Own One", "Own Two", "Own Three"), freshState.queue.value.map { it.title })
        assertEquals(1, freshState.songIndex.value)
        assertEquals(s2.id, freshState.songId.value)
        assertEquals("Own Two", freshState.title.value)
        assertTrue(freshState.shuffle.value)
        assertEquals(TrackRepeat.LIST, freshState.trackRepeat.value)
    }

    // ---- Row 17: Zero cost when unused ----

    @Test
    fun row17_zeroCostWhenUnused() {
        assertNull(RoomSession.peek())
        assertFalse(RoomGate.active)
        assertFalse(RoomGate.isGuest)
        assertFalse(RoomGate.suppressesTransitions())
        assertFalse(RoomGate.suppressesSpeedAndSkipSilence())
        assertFalse(RoomGate.suppressesOffload())
        assertFalse(RoomGate.suppressesAbLoop())
        assertFalse(RoomGate.suppressesAutoplayOnConnect())
        assertFalse(RoomGate.suppressesQueueFilters())
        assertFalse(RoomGate.suppressesTasteLearning())
        assertFalse(RoomGate.suppressesPodcastVideo())
        assertFalse(RoomGate.suppressesExternalOutputs())
    }

    // ---- Row 18: together.json hourly fetch, off-host/404/damaged fallback, on:false ----

    @Test
    fun row18_togetherJson_hourlyRateLimitAndSafeFallbacks() {
        var requests = 0
        var nextCode = 200
        var nextBody = """{"server":"wss://together.obeliskbots.us/ws","on":true}"""
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(nextCode)
                    .message("OK")
                    .body(nextBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        // First open fetches together.json.
        val c1 = RoomAddress.refreshConfigIfDue(nowMs = 10_000L, client = mockClient)
        assertNotNull(c1)
        assertEquals("wss://together.obeliskbots.us/ws", c1!!.server)
        assertTrue(c1.on)
        assertEquals(1, requests)

        // Second open within 1 hour does NOT hit the network.
        RoomAddress.refreshConfigIfDue(nowMs = 10_000L + 1_800_000L, client = mockClient)
        assertEquals(1, requests)

        // After 1 hour, re-fetches; on:false switches feature off.
        nextBody = """{"server":"wss://together.obeliskbots.us/ws","on":false}"""
        val c2 = RoomAddress.refreshConfigIfDue(nowMs = 10_000L + RoomAddress.CONFIG_REFRESH_INTERVAL_MS, client = mockClient)
        assertNotNull(c2)
        assertFalse(c2!!.on)
        assertEquals("", RoomAddress.serverUrl())
        assertEquals(2, requests)

        // Damaged / 404 / off-host files change nothing.
        RoomAddress.resetConfigRefreshForTest()
        nextCode = 404
        assertNull(RoomAddress.refreshConfigIfDue(nowMs = 100L, client = mockClient))
        assertEquals(RoomAddress.DEFAULT_SERVER, RoomAddress.serverUrl())

        RoomAddress.resetConfigRefreshForTest()
        nextCode = 200
        nextBody = """{"server":"wss://evil.example/ws","on":true}"""
        assertNull(RoomAddress.refreshConfigIfDue(nowMs = 200L, client = mockClient))
        assertEquals(RoomAddress.DEFAULT_SERVER, RoomAddress.serverUrl())
    }

    // ---- Row 19: Guest advertisement pauses following without leaving, then rejoins ----

    @Test
    fun row19_guestAdvertisement_letsAdFinishThenRejoins() = runBlocking {
        val t1 = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val port = FakeGuestPort(currentTrack = t1, isPlaying = true, posMs = 5_000L, durationMs = 180_000L, isAd = true)
        val env = guestEnv(
            port,
            RoomState(
                roomCode = "ABCDEFGH",
                hostId = "h1",
                users = listOf(UserInfo("h1", "Host", isHost = true), UserInfo("g1", "Guest")),
                currentTrack = t1,
                isPlaying = true,
                position = 20_000L,
                lastUpdate = 10_000L,
            ),
        )
        try {
            env.guest.start()
            env.advanceNow(2_000L)
            env.guest.step()
            // During an ad, guest does NOT seek or pause the ad.
            assertEquals(0, port.seekCalls)
            assertEquals(0, port.pauseCalls)

            // Ad finishes: guest seeks to live room position on next step.
            port.setAd(false)
            env.advanceNow(1_500L)
            env.guest.step()
            assertTrue(port.seekCalls > 0)
        } finally {
            env.close()
        }
    }

    // ---- What the guest's player does by itself ----

    private val one = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
    private val two = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 180_000L)

    private fun roomAt(positionMs: Long) = RoomState(
        roomCode = "ABCDEFGH",
        hostId = "h1",
        users = listOf(UserInfo("h1", "Host", isHost = true), UserInfo("g1", "Guest")),
        currentTrack = one,
        isPlaying = true,
        position = positionMs,
        lastUpdate = 10_000L,
        queue = listOf(two),
    )

    @Test
    fun guestAheadAtTheEnd_waitsForTheRoomInsteadOfGoingBack() = runBlocking {
        val port = FakeGuestPort(currentTrack = one, isPlaying = true, posMs = 179_000L, durationMs = 180_000L)
        val env = guestEnv(port, roomAt(178_800L))
        try {
            env.guest.start()
            env.guest.step()
            env.advanceNow(1_000L)
            port.advancePlayerNaturallyTo(two, posMs = 40L, nextPreparedId = null)
            env.guest.step()
            assertTrue(port.started.isEmpty())
            assertEquals(two.id, port.snapshot.value.currentTrack?.id)
        } finally {
            env.close()
        }
    }

    @Test
    fun slowSource_loadsAheadBeforeTheOneJump() = runBlocking {
        val port = FakeGuestPort(currentTrack = null, isPlaying = false, posMs = 0L, durationMs = 0L)
        val env = guestEnv(port, roomAt(60_000L))
        try {
            env.guest.start()
            // The source needed 2.6 s to begin, and half a second of the song is loaded.
            val begun = port.currentHeardPositionMs()
            port.loadedMs = 500L
            env.advanceNow(3_000L)
            port.setPos(begun + 400L)
            env.guest.step()
            env.advanceNow(1_000L)
            port.setPos(begun + 1_400L)
            env.guest.step()
            assertEquals(0, port.seekCalls)

            port.loadedMs = 9_000L
            env.advanceNow(1_000L)
            port.setPos(begun + 2_400L)
            env.guest.step()
            assertEquals(1, port.seekCalls)
        } finally {
            env.close()
        }
    }

    @Test
    fun songThatCannotPlay_isMissingUntilTheListenerTriesAgain() = runBlocking {
        val port = FakeGuestPort(currentTrack = null, isPlaying = false, posMs = 0L, durationMs = 0L)
        val env = guestEnv(port, roomAt(5_000L))
        try {
            // Starting asks for the song; a second step would find it playing.
            env.guest.start()
            assertEquals(listOf(one.id to true), port.started)
            // The player gave up without a sound and went on to the next row.
            port.advancePlayerNaturallyTo(two, posMs = 0L, nextPreparedId = null)
            repeat(3) {
                env.advanceNow(1_000L)
                env.guest.step()
            }
            assertEquals(GuestAside.MISSING, env.guest.aside.value)
            assertEquals(1, port.started.size)
            assertFalse(port.snapshot.value.isPlaying)

            env.guest.rejoin()
            assertEquals(2, port.started.size)
            assertEquals(GuestAside.FOLLOWING, env.guest.aside.value)
        } finally {
            env.close()
        }
    }

    @Test
    fun questionWhetherToLeave_leavesThePlayerAloneAndPutsTheRoomBack() = runBlocking {
        val port = FakeGuestPort(currentTrack = one, isPlaying = true, posMs = 5_000L, durationMs = 180_000L)
        val env = guestEnv(port, roomAt(5_000L))
        try {
            env.guest.start()
            env.guest.step()
            val other = TrackInfo("spotify:track:9999999999999999999999", "Other", "Z", duration = 180_000L)
            env.guest.hold()
            port.advancePlayerNaturallyTo(other, posMs = 0L, nextPreparedId = null)
            env.advanceNow(1_000L)
            env.guest.step()
            assertTrue(port.started.isEmpty())

            env.guest.release()
            assertEquals(listOf(one.id to true), port.started)

            // Whoever had paused stays paused, with the room's song in the queue again.
            env.guest.pauseLocally()
            env.guest.hold()
            port.advancePlayerNaturallyTo(other, posMs = 0L, nextPreparedId = null)
            env.guest.release()
            assertEquals(one.id to false, port.started.last())
            assertEquals(GuestAside.AWAY, env.guest.aside.value)
        } finally {
            env.close()
        }
    }

    @Test
    fun otherMusicForAGuest_isAskedAboutBeforeItStarts() {
        val asked = mutableListOf<Pair<String, Boolean>>()
        RoomGate.active = true
        RoomGate.isGuest = true
        RoomGate.onGuestChoice = { query, chosen -> asked.add(query to chosen) }
        RoomGate.onGuestHold = { asked.add("hold" to true) }
        RoomGate.onGuestGoOn = { asked.add("go on" to true) }
        val before = SongPlayer.currentRequest

        SongPlayer.playChosen("spotify:track:9999999999999999999999", context)
        SongPlayer.playSong("spotify:track:8888888888888888888888", context)
        SongPlayer.pause()
        SongPlayer.play()

        assertEquals(before, SongPlayer.currentRequest)
        assertEquals(
            listOf(
                "spotify:track:9999999999999999999999" to true,
                "spotify:track:8888888888888888888888" to false,
                "hold" to true,
                "go on" to true,
            ),
            asked,
        )
    }

    @Test
    fun liveRadioOfTheHost_isNoSongForTheOthers() = runBlocking {
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        val song = sampleSong(1, "1111111111111111111111")
        val radio = song.copy(id = 2, url = com.music.spotui.radio.RadioDirectory.PREFIX + "example/station", spotifyTrackId = "")
        val player = RoomPlayer(context, AndroidRoomStorage(context))

        state.restoreQueue(listOf(song, radio), null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
        state.updateSongState(song.coverUri, song.title, song.singer, false, song.id, 0, song.album)
        player.refreshSnapshot()
        assertEquals("spotify:track:1111111111111111111111", player.snapshot.value.currentTrack?.id)
        assertTrue(player.snapshot.value.upcomingQueue.isEmpty())

        state.updateSongState(radio.coverUri, radio.title, radio.singer, false, radio.id, 1, radio.album)
        player.refreshSnapshot()
        assertNull(player.snapshot.value.currentTrack)
    }

    @Test
    fun songHeardWhileLeaving_staysBeforeTheOwnQueue() {
        val storage = AndroidRoomStorage(context)
        val state = CurrentSongState()
        val own = (10..12).map { sampleSong(it, "$it".padEnd(22, 'a'), title = "Own $it") }
        state.restoreQueue(own, null, shuffle = false, repeat = TrackRepeat.ON, fromSavedSession = true)
        state.updateSongState(own[1].coverUri, own[1].title, own[1].singer, false, own[1].id, 1, own[1].album)
        assertTrue(RoomOwnState.hold(context, state, storage))

        val heard = sampleSong(99, "zzzzzzzzzzzzzzzzzzzzzz", title = "Room Song")
        state.restoreQueue(listOf(heard), null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
        state.updateSongState(heard.coverUri, heard.title, heard.singer, true, heard.id, 0, heard.album)
        assertTrue(RoomOwnState.giveBack(context, state, storage, heard))

        assertEquals(listOf("Own 10", "Room Song", "Own 11", "Own 12"), state.queue.value.map { it.title })
        assertEquals(1, state.currentRow())
        assertEquals("Room Song", state.title.value)

        // The own song was repeated, the room's is not.
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
        state.updateSongState(own[1].coverUri, own[1].title, own[1].singer, true, own[1].id, 2, own[1].album)
        assertEquals(TrackRepeat.ON, state.trackRepeat.value)
    }

    /** The host of these tests: it has said nothing yet about the songs in [open]. */
    private class FakeHostSound(val open: MutableSet<String>) : RoomSharedSound {
        override fun undecided(trackId: String): Boolean = trackId in open
        override fun goOnWithout(trackId: String) {
            open.remove(trackId)
        }
        override fun giveUp(trackId: String) = Unit
    }

    @Test
    fun songWaitsForTheHostsWord_butNotForLong() = runBlocking<Unit> {
        val track = TrackInfo(id = "spotify:track:1111111111111111111111", title = "Song", artist = "Artist", duration = 200_000L)
        val playing = RoomState(roomCode = "ABCDEFGH", hostId = "h1", currentTrack = track, isPlaying = true, position = 20_000L, lastUpdate = 10_000L)

        // The host answers: the song starts right after it.
        val answered = FakeHostSound(mutableSetOf(track.id))
        val first = FakeGuestPort(null, isPlaying = false, posMs = 0L, durationMs = 0L)
        guestEnv(first, playing, answered).apply {
            guest.start()
            assertTrue(first.started.isEmpty())
            answered.open.clear()
            guest.wake()
            assertEquals(listOf(track.id to true), first.started)
            close()
        }

        // The host stays silent: the own sources play after three seconds.
        val silent = FakeHostSound(mutableSetOf(track.id))
        val second = FakeGuestPort(null, isPlaying = false, posMs = 0L, durationMs = 0L)
        guestEnv(second, playing, silent).apply {
            guest.start()
            advanceNow(2_900L)
            guest.step()
            assertTrue(second.started.isEmpty())
            advanceNow(200L)
            guest.step()
            assertEquals(listOf(track.id to true), second.started)
            close()
        }
    }

    @Test
    fun songStartsSilently_andIsHeardOnceItIsInTime() = runBlocking {
        val track = TrackInfo(id = "spotify:track:1111111111111111111111", title = "Song", artist = "Artist", duration = 200_000L)
        val playing = RoomState(roomCode = "ABCDEFGH", hostId = "h1", currentTrack = track, isPlaying = true, position = 20_000L, lastUpdate = 10_000L)
        val port = FakeGuestPort(null, isPlaying = false, posMs = 0L, durationMs = 0L)
        val env = guestEnv(port, playing)
        env.guest.start()
        assertEquals(listOf(true), port.silences)

        // It runs, half a second late: a jump nobody hears.
        env.guest.step()
        env.advanceNow(1_000L)
        port.setPos(20_500L)
        env.guest.step()
        assertEquals(1, port.seekCalls)
        assertTrue(port.silences.all { it })

        // In time, it is heard, and stays so.
        env.advanceNow(1_000L)
        port.setPos(22_010L)
        env.guest.step()
        assertFalse(port.silences.last())
        env.advanceNow(1_000L)
        port.setPos(23_010L)
        env.guest.step()
        assertFalse(port.silences.last())
        env.close()

        // A song that never gets there is heard after a moment all the same.
        val late = FakeGuestPort(null, isPlaying = false, posMs = 0L, durationMs = 0L)
        val lateEnv = guestEnv(late, playing)
        lateEnv.guest.start()
        lateEnv.guest.step()
        repeat(6) {
            lateEnv.advanceNow(500L)
            late.setPos(0L)
            lateEnv.guest.step()
        }
        assertFalse(late.silences.last())
        lateEnv.close()
    }

    // ---- Test helpers ----

    private class FakeGuestEnv(
        val scope: CoroutineScope,
        val guest: RoomGuest,
        val advanceNow: (Long) -> Unit,
        val deliverPlayback: (PlaybackActionPayload) -> Unit,
    ) {
        fun close() {
            guest.stop()
            scope.cancel()
        }
    }

    private suspend fun guestEnv(
        port: FakeGuestPort,
        initialState: RoomState,
        sound: RoomSharedSound? = null,
    ): FakeGuestEnv {
        var now = 10_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val codec = RoomCodec()
        var transportListener: RoomTransport.Listener? = null
        val transport = object : RoomTransport {
            override fun connect(url: String, listener: RoomTransport.Listener) {
                transportListener = listener
                listener.onOpen()
            }
            override fun send(bytes: ByteArray): Boolean {
                val decoded = codec.decodeEnvelope(bytes)
                val listener = transportListener ?: return true
                when (decoded.type) {
                    MessageTypes.CLIENT_CAPABILITIES -> {
                        listener.onMessage(
                            codec.encode(
                                MessageTypes.SERVER_CAPABILITIES,
                                ServerCapabilities(supportsProtobuf = true, features = ProtocolFeatures.supported, canHost = true),
                                requestId = decoded.requestId,
                            ),
                        )
                    }
                    MessageTypes.PING -> {
                        val ping = codec.decodePayload(decoded.type, decoded.payload) as? PingPayload
                        listener.onMessage(
                            codec.encode(
                                MessageTypes.PONG,
                                PongPayload(
                                    clientTime = ping?.clientTime ?: now,
                                    serverReceiveTime = now,
                                    serverSendTime = now,
                                    sequence = ping?.sequence ?: 0L,
                                ),
                            ),
                        )
                    }
                    MessageTypes.JOIN_ROOM -> {
                        listener.onMessage(
                            codec.encode(
                                MessageTypes.JOIN_APPROVED,
                                JoinApprovedPayload(
                                    roomCode = "ABCDEFGH",
                                    userId = "g1",
                                    sessionToken = "tok1",
                                    state = initialState,
                                ),
                                requestId = decoded.requestId,
                            ),
                        )
                    }
                }
                return true
            }
            override fun close(code: Int, reason: String) {}
        }
        lateinit var guest: RoomGuest
        val room = Room(
            address = "ws://127.0.0.1:18250/ws",
            scope = scope,
            hooks = object : RoomHooks {
                override fun onPlaybackBroadcast(action: String) {
                    guest.onPlaybackBroadcast(action)
                }
                override fun onRoleOrStateEntered() {}
                override fun onSuggestionReceived(suggestion: RoomSuggestion) {}
                override fun onGuestActionReceived(action: GuestActionPayload) {}
                override fun onSuggestionRejected(track: TrackInfo?) {}
                override fun readGuestPlaybackPosition(): Pair<String, Long>? = null
                override fun onRoomEnded(code: String) {}
            },
            storage = InMemoryRoomStorage(),
            nowMs = { now },
            transportFactory = { transport },
        )
        guest = RoomGuest(
            room = room,
            playback = port,
            resolver = RoomTrackResolver { it },
            scope = scope,
            nowMs = { now },
            sound = sound,
        )
        val err = room.join("ABCDEFGH", "Guest")
        assertEquals("", err)
        assertNotNull(room.state.value)
        assertTrue(room.clock?.isReady == true)
        return FakeGuestEnv(
            scope = scope,
            guest = guest,
            advanceNow = { delta -> now += delta },
            deliverPlayback = { action ->
                transportListener?.onMessage(codec.encode(MessageTypes.SYNC_PLAYBACK, action))
            },
        )
    }

    private class FakeGuestPort(
        currentTrack: TrackInfo?,
        isPlaying: Boolean,
        private var posMs: Long,
        durationMs: Long,
        private var preparedNextId: String? = null,
        isAd: Boolean = false,
    ) : RoomPlaybackPort {
        private val _snapshot = MutableStateFlow(
            LocalPlaybackSnapshot(
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                positionMs = posMs,
                durationMs = durationMs,
                readiness = RoomPlaybackReadiness.READY,
                isAdvertisement = isAd,
            ),
        )
        override val snapshot: StateFlow<LocalPlaybackSnapshot> = _snapshot
        var lastUpcoming: List<TrackInfo> = emptyList()
        var pauseCalls = 0
        var seekCalls = 0
        var skipNextCalls = 0
        var loadedMs = Long.MAX_VALUE
        val started = mutableListOf<Pair<String, Boolean>>()
        val silences = mutableListOf<Boolean>()

        fun setPos(ms: Long) {
            posMs = ms
            _snapshot.value = _snapshot.value.copy(positionMs = ms)
        }

        fun setAd(ad: Boolean) {
            _snapshot.value = _snapshot.value.copy(isAdvertisement = ad)
        }

        fun advancePlayerNaturallyTo(track: TrackInfo, posMs: Long, nextPreparedId: String?) {
            this.posMs = posMs
            this.preparedNextId = nextPreparedId
            _snapshot.value = _snapshot.value.copy(
                currentTrack = track,
                positionMs = posMs,
                durationMs = track.duration,
                isPlaying = true,
            )
        }

        override fun currentHeardPositionMs(): Long = posMs
        override fun loadedAheadMs(): Long = loadedMs
        override fun currentSpeed(): Float = 1f
        override fun isFixedSpeedOutput(): Boolean = false
        override fun isTransitioningBetweenTracks(): Boolean = false
        override fun hasPreparedNextTrack(trackId: String): Boolean =
            preparedNextId != null && RoomRules.bareId(preparedNextId!!) == RoomRules.bareId(trackId)

        override suspend fun playRoomTrack(track: TrackInfo, upcoming: List<TrackInfo>, startPositionMs: Long, playWhenReady: Boolean): Boolean {
            posMs = startPositionMs
            started.add(track.id to playWhenReady)
            lastUpcoming = upcoming
            _snapshot.value = _snapshot.value.copy(currentTrack = track, isPlaying = playWhenReady, positionMs = startPositionMs, durationMs = track.duration)
            return true
        }

        override suspend fun replaceUpcomingQueue(upcoming: List<TrackInfo>) {
            lastUpcoming = upcoming
            preparedNextId = upcoming.firstOrNull()?.id
        }

        override suspend fun setPlaying(playing: Boolean) {
            if (!playing) pauseCalls++
            _snapshot.value = _snapshot.value.copy(isPlaying = playing)
        }

        override suspend fun seekTo(positionMs: Long) {
            seekCalls++
            posMs = positionMs
            _snapshot.value = _snapshot.value.copy(positionMs = positionMs)
        }

        override fun setDriftSpeed(speed: Float) {}

        override fun setSilent(silent: Boolean) {
            silences.add(silent)
        }

        override suspend fun skipToNext() {
            skipNextCalls++
        }

        override suspend fun skipToPrevious() {}
        override suspend fun moveTrackInQueue(trackId: String, beforeId: String?) {}
        override suspend fun removeTrackFromQueue(trackId: String) {}
        override suspend fun insertGuestTrack(track: TrackInfo): Boolean = true
        override fun enterRoomMode(isHost: Boolean) {}
        override fun leaveRoomMode(playsOther: Boolean) {}
    }

    private class InMemoryRoomStorage : RoomStorage {
        override var openDoorDefault: Boolean = true
        override var savedSeat: SavedRoomSeat? = null
        override var savedOwnQueueActive: Boolean = false
    }
}
