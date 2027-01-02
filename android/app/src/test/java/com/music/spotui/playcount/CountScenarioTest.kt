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

package com.music.spotui.playcount

import com.music.spotui.connect.ConnectRepeatMode
import com.music.spotui.connect.ConnectResult
import com.music.spotui.playcount.SimSpotify.Fate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Listening sessions that follow a script, one for each difference between the Spotify history and
 * what was heard that the random sessions of [CountSimulatorTest] found. Where the moment matters,
 * a script runs with many of them.
 */
class CountScenarioTest {
    /** One session on a phone where nothing goes wrong by itself. */
    private class Script(seed: Long) {
        val weather = SimWeather.clear()
        val phone = SimPhone(seed, weather, traced = true)
        val player = phone.player
        val spotify = phone.spotify

        /** [count] songs of two to five minutes whose recording in Spotishit is longer than Spotify's by [apart] ms. */
        fun songs(count: Int, apart: LongRange = -300L..300L): List<SimSong> =
            phone.tracks.filter { it.pageMs >= 110_000L && it.localMs - it.pageMs in apart }.take(count).also { assertEquals(count, it.size) }

        fun play(songs: List<SimSong>) = player.startList(songs, 0, "spotify:playlist:test")

        fun pass(seconds: Double) = phone.time.pass((seconds * 1_000).toLong())

        fun check(what: String, right: Boolean) = assertTrue(what + "\n" + phone.trace.joinToString("\n"), right)
    }

    /**
     * Runs [script] and asserts that Spotify then has [plays] plays of 30 seconds, without a
     * difference between its history and what was heard.
     */
    private fun history(plays: Int, seed: Long = 11L, script: Script.() -> Unit) = Script(seed).run {
        script()
        player.pause()
        phone.night()
        val found = phone.faults + SimHistory.compare(phone)
        check("$found", found.isEmpty())
        val counted = spotify.ledger.plays.count { it.songMs >= 30_000L }
        check("$counted plays instead of $plays", counted == plays)
    }

    private fun assertRepeats(apart: LongRange) = (1L..20L).forEach { seed ->
        history(plays = 5, seed) {
            play(songs(1, apart) + songs(4))
            pass(20.0)
            player.setRepeat(ConnectRepeatMode.TRACK)
            while (player.ledger.plays.size < 5) pass(1.0)
            pass(50.0)
        }
    }

    @Test
    fun aSongThatRepeatsStandsThereOncePerListen() = assertRepeats(-300L..300L)

    /** Spotishit begins the song again before the page is at the end of it. */
    @Test
    fun aShorterRecordingThatRepeatsStandsThereOncePerListen() = assertRepeats(-6_000L..-2_000L)

    /** The page begins the song again before Spotishit is at the end of it. */
    @Test
    fun aLongerRecordingThatRepeatsStandsThereOncePerListen() = assertRepeats(2_000L..7_000L)

    /** The phone does not know yet that its connection is gone, so each load of the page fails at once. */
    @Test
    fun aPageThatDoesNotLoadIsNotLoadedAgainAtOnce() = Script(11L).run {
        spotify.setOnline(false)
        play(songs(2))
        pass(25.0)
        check("${spotify.loads} loads in 25 seconds", spotify.loads in 1..3)
        spotify.setOnline(true)
        pass(20.0)
        check("the page loads once it can", spotify.page.ready)
    }

    @Test
    fun aSongThatFollowsItselfInTheQueueIsTwoListens() = history(plays = 3) {
        val (one, two) = songs(2)
        player.crossfadeMs = 9_000L
        play(listOf(one, one, two))
        while (player.song !== two) pass(1.0)
        pass(45.0)
    }

    @Test
    fun aSkipBackAndForwardAgainKeepsThePageOnTheSong() {
        for (there in 1..8) for (back in 1..8) history(plays = 2) {
            play(songs(5))
            pass(60.0)
            player.skip(true)
            pass(there * 0.35)
            player.skip(false)
            pass(back * 0.35)
            player.skip(true)
            pass(60.0)
        }
    }

    @Test
    fun aSkipThatIsTakenBackAtOnceKeepsThePageOnTheSong() {
        for (step in 1..20) history(plays = 2) {
            play(songs(5))
            pass(60.0)
            player.skip(true)
            pass(step * 0.1)
            player.skip(false)
            pass(60.0)
        }
    }

    @Test
    fun aCountedSongIsNotCountedAgainAfterThePageEnded() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        spotify.gone("renderer ended")
        pass(50.0)
    }

    @Test
    fun aCountedSongIsNotCountedAgainAfterALongPause() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        player.pause()
        pass(1_200.0)
        player.play()
        pass(50.0)
    }

    @Test
    fun aCountedSongIsNotCountedAgainAfterTheProcessEnded() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        phone.killProcess()
        pass(30.0)
        phone.startProcess()
        pass(5.0)
        player.play()
        pass(50.0)
    }

    /** The app is open again for a few minutes before the song goes on. */
    @Test
    fun aCountedSongIsNotCountedAgainWhenItGoesOnLongAfterTheProcessStarted() = history(plays = 1) {
        play(songs(3))
        pass(50.0)
        phone.killProcess()
        pass(30.0)
        phone.startProcess()
        pass(300.0)
        player.play()
        pass(50.0)
    }

    /** What was heard after the clock was set back is saved as well before the process ends. */
    @Test
    fun aListenIsKeptWhenTheClockWasSetBack() = history(plays = 1) {
        phone.setOnline(false)
        pass(16.0)
        play(songs(3))
        pass(9.0)
        phone.time.clockSetBy = -3_600_000L
        pass(60.0)
        phone.killProcess()
        pass(30.0)
    }

    /** Another account signs in while a song plays: the page of the account before closes, and a new one takes its place. */
    @Test
    fun aChangedAccountGetsAPageOfItsOwn() = history(plays = 1) {
        play(songs(3))
        pass(12.0)
        val before = phone.mirror.deviceIds
        phone.mirror.accountChanged()
        check("the page is still open", !spotify.page.loaded)
        pass(50.0)
        check("no new page", (phone.mirror.deviceIds - before).size == 1 && spotify.uri == player.song?.uri && !spotify.paused)
    }

    /** The song is skipped to and paused before its start has reached the page. */
    @Test
    fun aStartThatArrivesAfterAPauseDoesNotPlayOn() {
        for (step in 1..12) history(plays = 1) {
            play(songs(4))
            pass(50.0)
            repeat(2) { spotify.fates += Fate(reachesMs = 2_500L, repliesMs = 2_600L) }
            player.skip(true)
            pass(1.0)
            player.skip(true)
            pass(step * 0.3)
            player.pause()
            pass(60.0)
            check("the page plays", spotify.paused)
        }
    }

    /** A tap on a line of the lyrics moves a paused song there and plays it. */
    @Test
    fun aPositionMovedInAPauseIsNotTimeThatWasHeard() = (1L..8L).forEach { seed -> positionMovedInAPause(seed) }

    private fun positionMovedInAPause(seed: Long) = history(plays = 1, seed) {
        play(songs(3))
        pass(50.0)
        phone.setOnline(false)
        pass(16.0)
        player.skip(true)
        pass(10.0)
        player.pause()
        pass(90.0)
        player.seek(70_000L)
        player.play()
        pass(5.0)
        player.skip(true)
        pass(5.0)
    }

    /** The first request reached Spotify after the second one, which had started the song. */
    @Test
    fun aStartThatArrivesLateDoesNotMoveSpotishitBack() = history(plays = 2) {
        play(songs(3))
        pass(50.0)
        spotify.fates += Fate(reachesMs = 14_000L, repliesMs = 3_000L, NO_ANSWER)
        spotify.fates += Fate(reachesMs = 300L, repliesMs = 400L)
        player.skip(true)
        pass(60.0)
        check("Spoti went back", player.position() > 55_000L)
    }

    /** The page went on to the song by itself while the start of it was under way. */
    @Test
    fun aStartOfASongThatThePageIsOnDoesNotMoveSpotishitBack() {
        for (step in 1..12) history(plays = 2) {
            val songs = songs(1, -4_000L..-2_000L) + songs(2)
            play(songs)
            pass(100.0)
            spotify.fates += Fate(reachesMs = 3_000L + step * 300L, repliesMs = 3_100L + step * 300L)
            while (player.song === songs[0]) pass(0.5)
            pass(50.0)
            check("Spoti went back", player.position() > 45_000L)
        }
    }

    /** With repeat for one song the page begins it again by itself, before the start of the new play arrives. */
    @Test
    fun aStartOfASongThatRepeatsDoesNotMoveSpotishitBack() {
        for (step in 1..12) history(plays = 2) {
            play(songs(3))
            pass(20.0)
            player.setRepeat(ConnectRepeatMode.TRACK)
            pass(30.0)
            spotify.fates += Fate(reachesMs = step * 500L, repliesMs = 100L + step * 500L)
            while (player.ledger.plays.size < 2) pass(0.5)
            pass(50.0)
            check("Spoti went back", player.position() > 45_000L)
        }
    }

    @Test
    fun resumeInAnotherAppStartsASongWhoseStartWasRefused() {
        for (step in 1..10) history(plays = 2) {
            play(songs(3))
            pass(50.0)
            spotify.fates += Fate(reachesMs = null, repliesMs = 300L, ConnectResult.failure("HTTP 503", retryable = true))
            player.skip(true)
            pass(0.8 + step * 0.3)
            player.pause()
            pass(6.0)
            check("no button", spotify.press("resume"))
            pass(60.0)
            check("another song", player.song?.uri == spotify.uri)
        }
    }

    /** The phone's own device had the account's playback, and the page heard of it only after it took the song up. */
    @Test
    fun thePageGetsItsSongBackAfterAShortTimeOffline() = history(plays = 1) {
        play(songs(3))
        pass(12.0)
        phone.setOnline(false)
        pass(20.0)
        weather.staleActive = 1.0
        phone.setOnline(true)
        pass(4.0)
        weather.staleActive = 0.0
        pass(50.0)
        check("the page does not play", spotify.active == SimSpotify.Device.PAGE && !spotify.paused)
    }

    /**
     * Spotify gives the page of some phones no licence for any song. The page then goes from song to
     * song, about one a second, unless it is stopped; every listen waits until the page can play.
     */
    @Test
    fun aPhoneWithoutLicencesStartsEachSongOnceAndKeepsTheListens() = (1L..10L).forEach { seed ->
        history(plays = 4, seed) {
            spotify.refusals = Int.MAX_VALUE
            play(songs(5))
            pass(60.0)
            repeat(3) {
                player.skip(true)
                pass(60.0)
            }
            // The first two songs are started twice, the others once; each start leads to one song more.
            check("${spotify.ledger.plays.size} songs begun on the page", spotify.ledger.plays.size <= 12)
            player.skip(true)
            pass(5.0)
            check("${phone.queued.map { it.reason }}", phone.queued.size == 4 && phone.queued.all { it.reason == "Spotify didn't play it" })
            spotify.refusals = 0
        }
    }

    @Test
    fun aLicenceRefusedOnceDoesNotCostThePlay() = (1L..10L).forEach { seed ->
        history(plays = 1, seed) {
            spotify.refusals = 1
            play(songs(3))
            pass(60.0)
            check("the page does not play it", spotify.uri == player.song?.uri && !spotify.paused)
            check("kept for later", phone.queued.isEmpty())
        }
    }

    /**
     * Some accounts are refused every song that is asked for without a list (log of 2026-12-27), so
     * Spotify Catchup names a list with each song.
     */
    @Test
    fun catchupSendsItsPlaysOnAnAccountThatIsRefusedSongsWithoutAList() = (1L..10L).forEach { seed ->
        history(plays = 4, seed) {
            spotify.refusals = Int.MAX_VALUE
            play(songs(5))
            repeat(4) {
                pass(60.0)
                player.skip(true)
            }
            pass(5.0)
            check("${phone.queued.size} kept for later", phone.queued.size == 4)
            spotify.refusals = 0
            spotify.refusesAlone = true
        }
    }

    /** A song that Spotify does not have waits for a few tries only, since the songs around it play. */
    @Test
    fun aSongThatSpotifyDoesNotHaveIsGivenUpOnceOthersPlay() = Script(11L).run {
        val list = songs(8)
        spotify.missing += list[0].uri
        play(list)
        pass(60.0)
        player.skip(true)
        pass(40.0)
        val left = ArrayList<Int>()
        repeat(3) {
            player.pause()
            pass(12 * 60.0)
            left += phone.store.state.pending.size
            player.play()
            pass(5.0)
            player.skip(true)
            pass(40.0)
        }
        check("$left waited", left == listOf(1, 1, 1))
        check("${phone.store.state.pending.map { it.attempts }} still wait", phone.store.state.pending.isEmpty())
        check("${phone.store.state.recent.map { it.outcome }}", phone.store.state.recent.single().outcome == SpotifyCatchup.UNAVAILABLE)
    }

    /** Catchup asks less and less often, and gives no play up for a fault of the phone. */
    @Test
    fun nightsWithoutLicencesGiveNoPlayUp() = history(plays = 4) {
        spotify.refusals = Int.MAX_VALUE
        play(songs(5))
        repeat(4) {
            pass(60.0)
            player.skip(true)
        }
        pass(5.0)
        player.pause()
        pass(60.0)
        val before = spotify.ledger.plays.size
        phone.night()
        check("${phone.store.state.pending.map { it.attempts }}", phone.store.state.pending.map { it.attempts } == listOf(0, 0, 0, 0))
        val begun = spotify.ledger.plays.size - before
        check("$begun songs begun in 16 hours", begun in 2..40)
        spotify.refusals = 0
    }

    @Test
    fun quickTapsOnShuffleAndRepeatEndWhereTheListenerLeftThem() {
        for (step in 1..15) history(plays = 1) {
            weather.lateReports = 1.0
            play(songs(6))
            pass(10.0)
            repeat(3) {
                player.setRepeat((player.repeat + 2) % 3)
                pass(step * 0.1)
            }
            repeat(2) {
                player.setShuffle(!player.shuffle)
                pass(step * 0.1)
            }
            pass(50.0)
            check("other settings", player.repeat == ConnectRepeatMode.OFF && !player.shuffle && spotify.repeat == 0 && !spotify.shuffle)
        }
    }

    /**
     * When Spotify places a 36-second advertisement break before a started track and emits a
     * `replace_state` at the pre-ad position once the break ends, Spotishit is not rewound,
     * Connect stays with the mirror page, and the counted track is not queued in Spotify Catchup.
     */
    @Test
    fun aLongAdvertisementBeforeASongDoesNotRewindSpotishitOrQueueCatchup() = history(plays = 2) {
        val list = songs(3).filter { it.pageMs >= 140_000L }.ifEmpty { songs(3) }
        play(list)
        pass(50.0)
        spotify.adMs = 36_000L
        spotify.tellAfterAd = true
        spotify.keepSongAfterAd = true
        weather.ads = 1.0
        phone.usedHere()
        player.skip(true)
        player.seek(20_000L)
        pass(10.0)
        check("mirror released Connect during advertisement", phone.mirror.holds && spotify.onAd)
        weather.ads = 0.0
        pass(30.0)
        check("Spoti was rewound by post-ad state (${player.position()})", player.position() > 54_000L)
        pass(45.0)
        check("counted song was queued for Catchup replay: ${phone.queued}", phone.queued.isEmpty())
    }

    /**
     * Skipping tracks in Spotishit while an advertisement holds the page neither sends starts into
     * the active advertisement nor follows Spotify's post-ad transition back to the pre-skip track.
     */
    @Test
    fun skipsDuringALongAdvertisementStartTheChosenSongAfterwards() = history(plays = 2) {
        val list = songs(7)
        play(list)
        pass(50.0)
        spotify.adMs = 40_000L
        spotify.tellAfterAd = true
        spotify.keepSongAfterAd = true
        weather.ads = 1.0
        phone.usedHere()
        player.skip(true)
        pass(4.0)
        check("expected an advertisement on the page", spotify.onAd)
        weather.ads = 0.0
        repeat(4) {
            phone.usedHere()
            player.skip(true)
            pass(4.0)
        }
        check("Spoti left the chosen track", player.song === list[5])
        pass(70.0)
        check("Spoti followed post-ad transition to an earlier track", player.song === list[5])
        check("page did not count the chosen track", spotify.uri == list[5].uri && !spotify.paused)
        check("unexpected Catchup entries: ${phone.queued}", phone.queued.isEmpty())
    }

    /**
     * A track heard for 35 seconds exclusively while an advertisement held the page was never
     * counted on Spotify and must still be queued in Spotify Catchup, while the track that plays
     * after the advertisement ends is counted live and not queued.
     */
    @Test
    fun aSongHeardOnlyDuringAnAdvertisementIsStillQueuedForCatchup() = history(plays = 3) {
        val list = songs(4)
        play(list)
        pass(50.0)
        spotify.adMs = 45_000L
        spotify.tellAfterAd = true
        spotify.keepSongAfterAd = true
        weather.ads = 1.0
        phone.usedHere()
        player.skip(true)
        pass(35.0)
        check("advertisement ended too early", spotify.onAd)
        weather.ads = 0.0
        phone.usedHere()
        player.skip(true)
        pass(55.0)
        check(
            "uncounted song during advertisement must be queued and counted song after must not: ${phone.queued.map { it.trackId }}",
            phone.queued.map { it.trackId } == listOf(list[1].id),
        )
    }

    /**
     * Pausing Spotishit while an advertisement runs on the hidden page lets the muted advertisement
     * finish instead of leaving it stuck paused on Connect, and pauses the song as soon as it lands.
     */
    @Test
    fun pausingSpotishitDuringAnAdvertisementLetsItFinishAndPausesTheSong() = history(plays = 2) {
        val list = songs(3)
        play(list)
        pass(50.0)
        spotify.adMs = 20_000L
        spotify.tellAfterAd = true
        spotify.keepSongAfterAd = true
        weather.ads = 1.0
        phone.usedHere()
        player.skip(true)
        pass(3.0)
        check("expected an advertisement on the page", spotify.onAd && !spotify.paused)
        weather.ads = 0.0
        phone.usedHere()
        player.pause()
        pass(2.0)
        check("muted advertisement was paused on the page", spotify.onAd && !spotify.paused)
        pass(20.0)
        check("page kept playing the song while Spoti was paused", !spotify.onAd && spotify.paused)
        phone.usedHere()
        player.play()
        pass(50.0)
        check("counted song was queued for Catchup replay: ${phone.queued}", phone.queued.isEmpty())
    }

    private companion object {
        val NO_ANSWER = ConnectResult(false, "no answer", retryable = true, unanswered = true)
    }
}
