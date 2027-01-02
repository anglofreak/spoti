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
package com.music.spotui.playlisttools

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.additions.RemovedSongs
import com.music.spotui.additions.Replacements
import com.music.spotui.additions.additionKey
import com.music.spotui.data.api.toSongModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.ui.create.PlaylistCsv
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The files a playlist is saved in, the name of a merged playlist, and which song stands in for a vanished one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistToolsTest {
    private val catalog = "4cOdK2wGLETKBW3PvgPWqT"

    private fun song(title: String, singer: String, track: String = "", url: String = "spotify:track:$track", ms: Int = 200_000) =
        SongsModel(1, title, "Album", singer, "", url, track, durationMs = ms)

    @Test
    fun `a file has a name that every system takes`() {
        assertEquals("Road trip.csv", PlaylistTools.fileName("Road trip", ExportFormat.CSV))
        assertEquals("AC DC Best 80s.m3u8", PlaylistTools.fileName(" AC/DC: Best\n\"80s\"... ", ExportFormat.M3U))
        assertEquals("Playlist.csv", PlaylistTools.fileName("???", ExportFormat.CSV))
        assertEquals("أغاني 🎵.csv", PlaylistTools.fileName("أغاني 🎵", ExportFormat.CSV))
        assertTrue(PlaylistTools.fileName("x".repeat(300), ExportFormat.CSV).length < 100)
    }

    @Test
    fun `both files can be imported again`() {
        val songs = listOf(
            song("Never \"Gonna\", Give\nYou Up 🎵", "Rick, Astley", catalog, ms = 213_000),
            song("أغنية جميلة", "فنان", url = "content://media/external/audio/media/9", ms = 61_000),
            song("Server; song", "Artist", url = "server:plugin/42"),
            song("", "", url = ""),
        )
        for (format in ExportFormat.entries.filter { it.fits("p1") }) {
            val read = PlaylistCsv.parse(PlaylistTools.content(format, "My, \"list\" 🎧", songs))
            assertEquals("$format", "My, \"list\" 🎧", read.name)
            assertEquals("$format", listOf(213_000, 61_000, 200_000), read.tracks.map { it.durationMs })
            assertEquals("$format", listOf("Rick, Astley", "فنان", "Artist"), read.tracks.map { it.artist })
            assertEquals("$format", listOf(catalog, "", ""), read.tracks.map { it.spotifyId })
            assertEquals("$format", 0, read.skipped)
            assertEquals("$format", "Server; song", read.tracks.last().title)
        }
        assertEquals(songs[0].title, PlaylistCsv.parse(PlaylistTools.content(ExportFormat.CSV, "x", songs)).tracks[0].title)
        assertEquals("Never \"Gonna\", Give You Up 🎵", PlaylistCsv.parse(PlaylistTools.content(ExportFormat.M3U, "x", songs)).tracks[0].title)
    }

    @Test
    fun `playlists of no, one and ten thousand songs come back whole`() {
        for (count in listOf(0, 1, 10_000)) for (format in ExportFormat.entries.filter { it.fits("p1") }) {
            val songs = List(count) { song("Song $it", "Artist $it", ms = 100_000 + it * 1000) }
            assertEquals(songs.map { it.title }, PlaylistCsv.parse(PlaylistTools.content(format, "Many", songs)).tracks.map { it.title })
        }
    }

    @Test
    fun `an M3U file of another player goes by its file names`() {
        val read = PlaylistCsv.parse("\uFEFF#EXTM3U\r\n#EXTINF:-1,Adele - Hello\r\nmusic/x.mp3\r\n\r\nC:\\Music\\01 - Halo.flac\r\n#EXTINF:12.5,Alone\r\nhttps://x/y\r\n")
        assertEquals(listOf("Hello", "Halo", "Alone"), read.tracks.map { it.title.removePrefix("- ") })
        assertEquals(listOf("Adele", "", ""), read.tracks.map { it.artist })
        assertEquals(listOf(0, 0, 12_500), read.tracks.map { it.durationMs })
        assertEquals("M3U", read.format)
    }

    @Test
    fun `an M3U file with nothing but paths is read as one`() {
        val read = PlaylistCsv.parse("../Queen/02%20-%20Bohemian%20Rhapsody.mp3\r\nAdele, live/Hello.flac\r\n")
        assertEquals("M3U", read.format)
        assertEquals(listOf("Bohemian Rhapsody", "Hello"), read.tracks.map { it.title })
        assertEquals("Plain list", PlaylistCsv.parse("Hello,Adele\nHalo,Beyoncé").format)
    }

    @Test
    fun `a title that looks like a formula is text in a spreadsheet and comes back as it was`() {
        val titles = listOf("=1+1", "+44", "-Ness", "@ my worst", "'=odd", "'Heroes'", "Plain")
        val text = PlaylistTools.content(ExportFormat.CSV, "=SUM(A1)", titles.map { song(it, "-M-") })
        assertTrue("programs take the text for UTF-8", text.startsWith("\uFEFF"))
        assertFalse(Regex("[,\\n]\"?[=+@-]").containsMatchIn(text))
        val read = PlaylistCsv.parse(text)
        assertEquals("=SUM(A1)", read.name)
        assertEquals(titles, read.tracks.map { it.title })
        assertEquals(setOf("-M-"), read.tracks.mapTo(HashSet()) { it.artist })
    }

    @Test
    fun `a file names songs by addresses that others can open`() {
        val songs = listOf(
            song("Track", "A", catalog),
            song("Episode", "Show", url = "episode:4cOdK2wGLETKBW3PvgPWqT"),
            song("Own file", "A", url = "spotify:local:A::Own+file:200"),
            song("On the phone", "A", url = "content://media/external/audio/media/9"),
            song("On a server", "A", url = "server:plugin/home/music/9.flac"),
            song("Upload", "A", url = "https://music.youtube.com/watch?v=abc"),
        )
        assertEquals(
            listOf(
                "https://open.spotify.com/track/$catalog", "https://open.spotify.com/episode/4cOdK2wGLETKBW3PvgPWqT", "spotify:local:A::Own+file:200",
                "A - On the phone", "A - On a server", "https://music.youtube.com/watch?v=abc",
            ),
            PlaylistTools.content(ExportFormat.M3U, "x", songs).lines().filter { it.isNotEmpty() && !it.startsWith("#") },
        )
        val csv = PlaylistTools.content(ExportFormat.CSV, "x", songs)
        assertTrue(csv.contains("spotify:episode:4cOdK2wGLETKBW3PvgPWqT,Episode"))
        assertFalse(csv.contains("content://") || csv.contains("server:"))
    }

    /** Files as Android's own page hands them out; [refuses] stands for one that cannot be written. */
    class Files : ContentProvider() {
        var refuses = false
        val file get() = File(context!!.cacheDir, "list.csv")

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (refuses && 'w' in mode) throw FileNotFoundException()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            if (method == "android:deleteDocument") file.delete()
            return Bundle()
        }

        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/csv"
        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
        override fun update(uri: Uri, change: ContentValues?, where: String?, values: Array<String>?) = 0
    }

    @Test
    fun `a file is written as a whole and an older one is not lost`() {
        val files = Robolectric.setupContentProvider(Files::class.java, "lists")
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val target = DocumentsContract.buildDocumentUri("lists", "1")

        files.file.writeText("an older and longer list")
        assertTrue(PlaylistTools.save(resolver, target, "new"))
        assertEquals("new", files.file.readText())

        assertFalse("the songs could not be read", PlaylistTools.save(resolver, target, null))
        files.refuses = true
        assertFalse(PlaylistTools.save(resolver, target, "newer"))
        assertEquals("new", files.file.readText())

        files.file.writeText("")
        assertFalse(PlaylistTools.save(resolver, target, "newer"))
        assertFalse("an empty file is no playlist", files.file.exists())
    }

    @Test
    fun `a merged playlist is named after the first two`() {
        assertEquals("", mergedName(emptyList()))
        assertEquals("Rock", mergedName(listOf(" Rock ", " ")))
        assertEquals("Rock + Jazz", mergedName(listOf("Rock", "Jazz", "Pop")))
        assertTrue(mergedName(listOf("a".repeat(90), "b".repeat(90))).length <= 100)
    }

    @Test
    fun `a song without playback has vanished and a file of the listener has not`() {
        val gone = song("Hello", "Adele", catalog).copy(spotifyPlayable = false)
        assertTrue(PlaylistTools.hasVanished(gone))
        assertFalse(PlaylistTools.hasVanished(gone.copy(spotifyPlayable = true)))
        assertFalse("nothing is known", PlaylistTools.hasVanished(gone.copy(spotifyPlayable = null)))
        assertFalse("without a name there is nothing to look for", PlaylistTools.hasVanished(gone.copy(title = "")))
        assertFalse(PlaylistTools.hasVanished(gone.copy(spotifyTrackId = "", url = "spotify:local:Adele:25:Hello:295")))
    }

    @Test
    fun `only songs that Spotify refuses are unavailable`() {
        val context = RuntimeEnvironment.getApplication()
        fun listed(playable: Boolean?) =
            SpotifyTrack(id = catalog, name = "Hello", artists = listOf(SpotifySimpleArtist(name = "Adele")), isPlayable = playable).toSongModel(context)
        assertTrue("not in this country", PlaylistTools.hasVanished(listed(false)))
        assertFalse(PlaylistTools.hasVanished(listed(true)))
        assertFalse("the answer says nothing about it", PlaylistTools.hasVanished(listed(null)))

        // A song that was taken out of the catalog comes without a name. It is listed once its name is known.
        val nameless = SongsModel(7, "", "", "", "", "spotify:track:$catalog", catalog)
        assertFalse("its name is still being asked for", PlaylistTools.hasVanished(nameless))
        val named = RemovedSongs.named(listOf(nameless), mapOf(nameless.additionKey to song("Hello", "Adele", catalog))).single()
        assertTrue(PlaylistTools.hasVanished(named))

        // Songs added on this phone are not Spotify's: a file that was deleted and an extension that is off say nothing about it.
        assertFalse(PlaylistTools.hasVanished(song("Hello", "Adele", url = "content://media/external/audio/media/9")))
        assertFalse(PlaylistTools.hasVanished(song("Hello", "Adele", url = "server:plugin/42")))
    }

    @Test
    fun `only the same recording stands in for a vanished song`() {
        val gone = song("Hello", "Adele", "gone", ms = 295_000)
        fun answer(id: String, title: String, artists: String, ms: Int) = AddCandidate(id, title, artists, "", ms, false)
        val same = answer("new", "Hello", "Adele", 295_500)
        val live = answer("live", "Hello (Live)", "Adele", 330_000)
        val other = answer("other", "Hello", "Lionel Richie", 250_000)
        assertEquals("new", Replacements.best(gone, listOf(listOf(live, other), listOf(same)))?.id)
        assertNull(Replacements.best(gone, listOf(listOf(live, other))))
        assertNull("the song itself is no replacement", Replacements.best(gone, listOf(listOf(same.copy(id = "gone")))))
        assertNull(Replacements.best(gone, emptyList()))
    }
}
