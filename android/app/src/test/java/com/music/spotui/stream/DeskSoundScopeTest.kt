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
package com.music.spotui.stream

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An effect of a computer is remembered here for the same thing: all music, the list that plays, or one song. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskSoundScopeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val a = song(1, "4uLU6hMCjMI75M1A2tKUQC")
    private val b = song(2, "7GhIk7Il098yCjg4BQjzvb")
    private val episode = SongsModel(3, "Show", "Talk", "Host", "", "episode:1301WleyT98MSxVHPZCA6M")
    private val state = CurrentSongState()
    private val fast = mapOf(SoundEffect.SPEED to 1.25f, SoundEffect.LINKED to 1f)
    private val slow = mapOf(SoundEffect.SPEED to 0.85f, SoundEffect.LINKED to 1f)
    private val wide = mapOf(SoundEffect.REVERB to 0.4f)
    private val none = emptyMap<Int, Float>()

    private fun song(number: Int, id: String) = SongsModel(number, "Album", "Title $number", "Singer", "", "u$number", id)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SoundFx.init(context)
        SoundFx.prefs(context).edit().clear().putBoolean("scope_v2", true).commit()
        SoundFx.reload(context)
        SongPlayer.bindState(state)
        state.updateQueue(listOf(a, b, episode))
        play(a)
        DeskSound.first(context, "desk")
        // The time in which a computer that has just connected may not know the effect of this phone.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
    }

    @After
    fun tearDown() {
        DeskSound.forget("desk")
        SoundFx.prefs(context).edit().clear().commit()
        SoundFx.reload(context)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.appCtx = null
    }

    private fun play(song: SongsModel) {
        state.updateSongState("", song.title, song.singer, false, song.id, listOf(a, b, episode).indexOf(song), song.album)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun playFrom(kind: String?) = state.updateQueue(listOf(a, b), kind?.let { SpotifyPlaybackContext(it, "37i9dQZF1DXcBWIGoYBM5M") })

    private fun sound(values: Map<Int, Float>, of: String? = null, id: String? = null) = JSONObject()
        .put("fx", JSONArray().apply { repeat(SoundEffect.SIZE) { put((values[it] ?: 0f).toString().toDouble()) } })
        .apply { of?.let { put("of", it) }; id?.let { put("id", it) } }

    private fun take(values: Map<Int, Float>, of: String? = null, id: String? = null, chosen: Boolean = true) =
        DeskSound.take(context, "desk", sound(values, of, id), chosen)

    /** The speed of the current song, what it is remembered for, and the song it is for. */
    private fun heard(): String {
        val now = DeskSound.now(context)
        val speed = SpeedsAndEffects.speedFor(context, PlayingSong.now().track, PlayingSong.now().context)[0]
        assertEquals(speed, DeskSound.speedOf(now), 0.006f)
        return "$speed ${now.getString("of")} ${now.optString("id")}".trim()
    }

    @Test
    fun anEffectForASongLeavesTheOneForAllMusicAlone() {
        take(fast, "all")
        assertEquals("1.25 all", heard())
        take(slow, "song", a.spotifyTrackId)
        assertEquals("0.85 song ${a.spotifyTrackId}", heard())
        play(b)
        assertEquals("1.25 all", heard())
        play(a)
        assertEquals("0.85 song ${a.spotifyTrackId}", heard())
    }

    @Test
    fun anEffectForAnotherSongWaitsForIt() {
        take(fast)
        take(slow, "song", b.spotifyTrackId)
        assertEquals("1.25 all", heard())
        play(b)
        assertEquals("0.85 song ${b.spotifyTrackId}", heard())
    }

    @Test
    fun aSongWithoutAnEffectOfItsOwnCanBeKeptOutOfAWiderOne() {
        take(fast, "all")
        take(none, "song", a.spotifyTrackId)
        assertEquals("1.0 song ${a.spotifyTrackId}", heard())
        play(b)
        assertEquals("1.25 all", heard())
    }

    @Test
    fun anEffectForTheListBelongsToTheListHere() {
        playFrom("playlist")
        take(fast, "all")
        take(slow, "list")
        assertEquals("0.85 list", heard())
        assertEquals(1, SpeedsAndEffects.savedSpeeds(context))
        play(b)
        assertEquals("0.85 list", heard())
        playFrom(null)
        assertEquals("1.25 all", heard())
        // Without a list it is for all music.
        take(slow, "list")
        assertEquals("0.85 all", heard())
    }

    @Test
    fun aChoiceForAllMusicReplacesTheOneThatTheComputerKnew() {
        playFrom("playlist")
        take(fast, "list")
        take(slow, "song", a.spotifyTrackId)
        take(wide + fast, "all")
        assertEquals("1.25 all", heard())
        assertEquals(0, SpeedsAndEffects.savedSpeeds(context))
    }

    @Test
    fun aChoiceThatTheComputerDidNotKnowStaysAndComesFirst() {
        SpeedsAndEffects.setSpeed(context, 2, b.spotifyTrackId, null, 0.8f, 0.8f)
        play(b)
        take(fast, "all", chosen = false)
        assertEquals("0.8 song ${b.spotifyTrackId}", heard())
        play(a)
        assertEquals("1.25 all", heard())
    }

    @Test
    fun anEffectThatIsMovedNoLongerStandsWhereItWas() {
        playFrom("playlist")
        take(fast, "all")
        take(fast, "song", a.spotifyTrackId)
        assertEquals("1.25 song ${a.spotifyTrackId}", heard())
        assertFalse(SpeedsAndEffects.allSongs(context))
        take(fast, "list")
        assertEquals("1.25 list", heard())
        play(b)
        DeskSound.first(context, "desk")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        take(fast, "all")
        assertEquals("1.25 all", heard())
        assertEquals(0, SpeedsAndEffects.savedSpeeds(context))
    }

    @Test
    fun allMusicChosenHereAppliesEverywhereAgain() {
        take(fast, "all")
        take(slow, "song", a.spotifyTrackId)
        SpeedsAndEffects.setFx(context, true, SoundEffect.parse(SoundEffect.format(FloatArray(SoundEffect.SIZE).also { it[SoundEffect.SPEED] = 1.1f })))
        assertEquals("1.1 all", heard())
    }

    @Test
    fun anEffectForAllMusicThatRestsIsNotLostThere() {
        take(fast, "all")
        SoundFx.prefs(context).edit().putInt("np_scope", 2).commit()
        assertEquals("1.0 song ${a.spotifyTrackId}", heard())
    }

    @Test
    fun aSongWithoutACatalogIdNamesNone() {
        state.updateQueue(listOf(song(1, "")))
        SpeedsAndEffects.setSpeed(context, 2, PlayingSong.now().track, null, 0.8f, 0.8f)
        assertEquals("0.8 song", heard())
        take(slow, "song")
        assertEquals("0.85 song", heard())
    }

    @Test
    fun anEpisodeKeepsItsSpeedToItself() {
        play(episode)
        take(fast, "song", "1301WleyT98MSxVHPZCA6M")
        assertEquals(1.25f, SpeedsAndEffects.podcastSpeed(context)[0], 0f)
        assertEquals(0, SpeedsAndEffects.savedSpeeds(context))
        play(a)
        assertEquals("1.0 all", heard())
    }
}
