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
package com.music.spotui.play

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.local.LocalLibraryStore
import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.concurrent.CancellationException

/** A song whose saved lyrics hold what was searched for, with the [line] that does. */
internal class LyricsFound(val song: SongsModel, val line: String)

/**
 * Finds songs by a piece of their lyrics, in the files of lyrics that this phone has saved. The files are read
 * one after the other for each search, the ones used last first; there is no index and nothing stays in memory.
 */
internal object SavedLyrics {
    /** What one file says about its song. The id is empty for a song that the catalog does not know. */
    internal class Match(val trackId: String, val title: String, val artist: String, val album: String, val line: String)

    /** The most songs a search gives. */
    const val MOST = 10

    private const val FOLDER = "spicy-lyrics"
    private const val MIN_WORDS = 2
    private const val MIN_LETTERS = 8

    /** Scripts that write a word with few characters, most of them without spaces between words. */
    private const val MIN_DENSE_LETTERS = 4
    private const val CATALOG_KEPT_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * What to look for when [query] is searched, or null when it is too short to be a piece of lyrics. A name of one
     * word is in the lyrics of many songs.
     */
    fun phrase(query: String): String? {
        val phrase = plain(query)
        val letters = phrase.count { it != ' ' }
        val long = if (phrase.any(::dense)) letters >= MIN_DENSE_LETTERS else letters >= MIN_LETTERS && phrase.count { it == ' ' } >= MIN_WORDS - 1
        return phrase.takeIf { long }
    }

    /** The songs with [phrase] in their lyrics. [wanted] is asked before each file; the search ends once it says no. */
    fun find(context: Context, phrase: String, offline: Boolean, wanted: () -> Boolean): List<LyricsFound> {
        val songs = Songs(context.applicationContext, offline)
        val found = ArrayList<LyricsFound>()
        try {
            matches(File(context.filesDir, FOLDER), phrase, wanted).forEach { match ->
                val song = songs.of(match) ?: return@forEach
                // Lyrics are saved for each release of a recording that was played; one of them stands for all.
                if (found.any { ShuffleRules.sameSong(it.song, song) }) return@forEach
                found.add(LyricsFound(song, match.line))
                if (found.size == MOST) return found
            }
        } catch (_: CancellationException) {
            return emptyList()
        }
        return found
    }

    /** The files in [folder] that hold [phrase], read as they are asked for. */
    internal fun matches(folder: File, phrase: String, wanted: () -> Boolean = { true }): Sequence<Match> {
        // The dates are read once: sorting by them directly would ask the file system for each comparison.
        val files = folder.listFiles { file -> file.name.endsWith(".json") }.orEmpty()
            .map { it to it.lastModified() }.sortedByDescending { it.second }
        return files.asSequence().mapNotNull { (file, _) ->
            if (!wanted()) throw CancellationException()
            // A file that cannot be read says nothing.
            runCatching { file.inputStream().use { read(it, phrase) } }.getOrNull()
        }
    }

    /** The match in one file, or null. The words of a line and their times are passed over. */
    internal fun read(input: InputStream, phrase: String, now: Long = System.currentTimeMillis()): Match? {
        var line: String? = null
        var remote = false
        val texts = HashMap<String, String>()
        var savedAt = 0L
        JsonReader(input.bufferedReader()).use { json ->
            json.beginObject()
            while (json.hasNext()) {
                when (val name = json.nextName()) {
                    // Most files end here: the names follow behind the lines.
                    "lines" -> line = lineWith(json, phrase) ?: return null
                    "title", "artist", "album", "trackId" -> texts[name] = text(json)
                    "catalogRemote" -> if (json.peek() == JsonToken.BOOLEAN) remote = json.nextBoolean() else json.skipValue()
                    "savedAt" -> if (json.peek() == JsonToken.NUMBER) savedAt = json.nextLong() else json.skipValue()
                    else -> json.skipValue()
                }
            }
        }
        val title = texts["title"].orEmpty()
        // Lyrics of the catalog are kept for a month and are not shown after it.
        if (title.isBlank() || remote && now - savedAt !in 0 until CATALOG_KEPT_MS) return null
        return Match(texts["trackId"].orEmpty(), title, texts["artist"].orEmpty(), texts["album"].orEmpty(), line ?: return null)
    }

    /** The first line of [json] with [phrase] in it, or the first of two lines that hold it together. */
    private fun lineWith(json: JsonReader, phrase: String): String? {
        var found: String? = null
        var before = ""
        var plainBefore = ""
        if (json.peek() != JsonToken.BEGIN_ARRAY) {
            json.skipValue()
            return null
        }
        json.beginArray()
        while (json.hasNext()) {
            if (found != null || json.peek() != JsonToken.BEGIN_OBJECT) {
                json.skipValue()
                continue
            }
            var text = ""
            json.beginObject()
            while (json.hasNext()) if (json.nextName() == "text") text = text(json) else json.skipValue()
            json.endObject()
            val plain = plain(text)
            if (plain.isEmpty()) continue
            if (holds(plain, phrase)) {
                found = text.trim()
            } else if (plainBefore.isNotEmpty() && holds("$plainBefore $plain", phrase)) {
                found = before
            }
            before = text.trim()
            plainBefore = plain
        }
        json.endArray()
        return found
    }

    private fun text(json: JsonReader): String =
        if (json.peek() == JsonToken.STRING) json.nextString() else "".also { json.skipValue() }

    /** Whether [phrase] stands in [text], from the start of a word on. Dense scripts do not always mark words. */
    private fun holds(text: String, phrase: String): Boolean {
        var at = text.indexOf(phrase)
        while (at > 0 && text[at - 1] != ' ' && !dense(phrase[0])) at = text.indexOf(phrase, at + 1)
        return at >= 0
    }

    /** [text] in lower case with nothing but its letters and digits, words parted by one space, and without accents. */
    internal fun plain(text: String): String {
        // The letters of Korean are put together again, which the search takes apart to find accents.
        val source = if (text.all { it.code < 128 }) text else Normalizer.normalize(SearchApi.norm(text), Normalizer.Form.NFC)
        val plain = StringBuilder(source.length)
        for (char in source) {
            when {
                char in 'A'..'Z' -> plain.append(char + 32)
                char == '\'' || char == '’' -> Unit
                // Vowel signs of Hindi, Thai and other scripts are marks, not letters.
                char.isLetterOrDigit() || char.isSurrogate() || char.category.code[0] == 'M' -> plain.append(char)
                plain.isNotEmpty() && plain.last() != ' ' -> plain.append(' ')
            }
        }
        if (plain.isNotEmpty() && plain.last() == ' ') plain.setLength(plain.length - 1)
        return plain.toString()
    }

    private fun dense(char: Char): Boolean = char.code >= 0x0E00 && when (Character.UnicodeScript.of(char.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL, Character.UnicodeScript.THAI,
        -> true
        else -> false
    }

    /** The songs of the matches as the player takes them. Each list is read when the first match needs it. */
    private class Songs(private val context: Context, private val offline: Boolean) {
        private val downloads by lazy { getDownloadedSongs(context) }
        private val downloadsById by lazy { downloads.associateBy { it.spotifyTrackId } }
        private val onPhone by lazy { LocalLibraryStore.songs(context) }

        /** Null for a song that cannot be played: a file that is gone, or without a connection one that is not downloaded. */
        fun of(match: Match): SongsModel? {
            val id = match.trackId
            if (id.isEmpty()) {
                return downloads.firstOrNull { it.spotifyTrackId.isBlank() && names(it.title, it.singer, match) }
                    ?: onPhone.firstOrNull { names(it.title, it.artist, match) }?.toSongsModel()
            }
            return downloadsById[id] ?: if (offline) null else ListeningSignals.song(id) ?: SearchSongs.of(hit(match))
        }

        private fun names(title: String, artist: String, match: Match) =
            title.equals(match.title, ignoreCase = true) && artist.equals(match.artist, ignoreCase = true)

        private fun hit(match: Match) = SearchApi.Hit().apply {
            type = SearchApi.TRACK
            id = match.trackId
            title = match.title
            artists = match.artist
            album = match.album
        }
    }
}
