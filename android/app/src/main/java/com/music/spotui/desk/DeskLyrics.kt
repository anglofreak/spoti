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

import org.json.JSONArray
import org.json.JSONObject

/**
 * Lyrics in the form that a computer reads: `Type` with `Content` (lines with the times of their syllables,
 * or of the line) or `Lines` (text alone), times in seconds. On the phone each line has its text and the
 * places of the words in it, see [com.music.spotui.lyrics.SpicyCatalog].
 */
internal object DeskLyrics {
    /**
     * The answer with the lyrics [data]. With [translated], the same lyrics that carry a translation, it also
     * has the list `translation`: a text for each line in their order, empty for a line without one.
     */
    fun answer(data: JSONObject?, translated: JSONObject? = null): JSONObject {
        val lines = lines(data)
        if (lines.isEmpty()) return JSONObject().put("lyrics", JSONObject()).put("source", "")
        val source = data!!.optString("source")
        val timed = data.optString("mode").takeIf { it == "Syllable" || it == "Line" }
        val lyrics = JSONObject().put("Type", timed ?: "Static").put("source", source)
        when (timed) {
            "Syllable" -> lyrics.put("Content", JSONArray(lines.map { (_, line) -> sung(line) }))
            "Line" -> lyrics.put("Content", JSONArray(lines.map { (_, line) -> times(vocal(line), line).put("Text", line.optString("text").trim()) }))
            else -> lyrics.put("Lines", JSONArray(lines.map { (_, line) -> JSONObject().put("Text", line.optString("text").trim()) }))
        }
        data.optJSONArray("credits")?.let { lyrics.put("SongWriters", it) }
        val answer = JSONObject().put("lyrics", lyrics).put("source", source)
        val other = translated?.optJSONArray("lines") ?: return answer
        val texts = lines.map { (at, _) -> other.optJSONObject(at)?.optString("translation").orEmpty().trim() }
        return if (texts.any(String::isNotEmpty)) answer.put("translation", JSONArray(texts)) else answer
    }

    /** The lines that have a text, with their places in [data]. */
    private fun lines(data: JSONObject?): List<Pair<Int, JSONObject>> {
        val all = data?.optJSONArray("lines") ?: return emptyList()
        return (0 until all.length()).mapNotNull { at -> all.optJSONObject(at)?.takeIf { it.optString("text").isNotBlank() }?.let { at to it } }
    }

    private fun vocal(line: JSONObject) = JSONObject().put("Type", "Vocal").put("OppositeAligned", line.optBoolean("opposite"))

    private fun sung(line: JSONObject): JSONObject {
        val background = line.optJSONArray("background")
        val vocal = vocal(line).put("Lead", group(line))
        if (background != null && background.length() > 0) {
            vocal.put("Background", JSONArray((0 until background.length()).mapNotNull(background::optJSONObject).map(::group)))
        }
        return vocal
    }

    /** One singer's part of a line with its syllables. A part without times for its words is one syllable. */
    private fun group(part: JSONObject): JSONObject {
        val text = part.optString("text")
        val roman = part.optString("roman")
        val words = part.optJSONArray("words") ?: JSONArray()
        val ranges = (0 until words.length()).mapNotNull(words::optJSONObject)
            .filter { it.optInt("from", -1) in 0 until it.optInt("to", -1) && it.optInt("to") <= text.length }
        val syllables = if (ranges.isEmpty()) listOf(times(JSONObject(), part).put("Text", text.trim())) else ranges.mapIndexed { at, word ->
            // Each has what follows it up to the next one, so nothing of the line is lost between them.
            val piece = text.substring(if (at == 0) 0 else word.optInt("from"), ranges.getOrNull(at + 1)?.optInt("from")?.coerceIn(word.optInt("to"), text.length) ?: text.length)
            val syllable = times(JSONObject(), word).put("Text", piece.trim())
                .put("IsPartOfWord", at < ranges.lastIndex && piece.isNotEmpty() && !piece.last().isWhitespace())
            val (from, to) = word.optInt("romanFrom", -1) to word.optInt("romanTo", -1)
            if (from in 0 until to && to <= roman.length && roman.substring(from, to).trim() != piece.trim()) {
                syllable.put("TransliteratedText", roman.substring(from, to).trim())
            }
            syllable
        }
        return times(JSONObject(), part).put("Syllables", JSONArray(syllables))
    }

    private fun times(into: JSONObject, from: JSONObject): JSONObject {
        val start = from.optLong("start").coerceAtLeast(0L)
        return into.put("StartTime", start / 1000.0).put("EndTime", from.optLong("end").coerceAtLeast(start) / 1000.0)
    }
}
