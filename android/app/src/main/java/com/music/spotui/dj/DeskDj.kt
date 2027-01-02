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

package com.music.spotui.dj

import android.content.Context
import android.util.Log
import com.music.spotui.desk.DeskMedia
import com.music.spotui.desk.DeskRows
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.TvLanHttp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The DJ on a linked computer. It is this phone's own DJ: the same engine chooses the songs, writes and
 * speaks the lines and learns from what was heard. Each session on a computer has sets of its own, so
 * the DJ on the phone goes on undisturbed.
 */
internal object DeskDj {
    /** The id of the DJ's row in the library. */
    val LIBRARY_ID: String get() = DjUi.LIBRARY_ID

    /** Whether the DJ speaks its lines. */
    fun talks(context: Context): Boolean = DjSettings(context).voice()

    private const val TAG = "DeskDj"
    private const val MAX_COURSES = 4
    private const val MOST_LETTERS = 300
    private const val KEPT_MS = 10 * 60_000L
    private const val LONGEST_MS = 24 * 3_600_000L

    private val courses = object : LinkedHashMap<String, DjEngine.Course>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DjEngine.Course>) = size > MAX_COURSES
    }

    /** Answers the question `dj`. Blocking: a set is chosen, written and spoken before it is answered. */
    fun answer(context: Context, pairId: String, body: JSONObject): JSONObject {
        val engine = DjEngine.get(context)
        val course by lazy { course(engine, pairId, body) }
        return when (body.optString("do")) {
            "set" -> set(engine, course, pairId, body)
            "result" -> JSONObject().also {
                val track = track(body) ?: return@also
                engine.heard(course, track, laneOf(body.optString("lane"), course.mood), body.optLong("playedMs").coerceIn(0L, LONGEST_MS))
            }
            "thumb" -> JSONObject().also {
                val track = track(body) ?: return@also
                engine.thumb(course, track, laneOf(body.optString("lane"), course.mood), body.optBoolean("up"))
            }
            "settings" -> settings(context, engine, body.optJSONObject("set"))
            "say" -> JSONObject().put("voice", say(context, engine, pairId, body.optString("text").take(MOST_LETTERS)))
            "taste" -> engine.lastTaste()?.let { taste(engine, it) } ?: JSONObject().also { engine.warm() }
            "rebuild" -> JSONObject().also { engine.refreshAll() }
            else -> throw IllegalArgumentException("unknown question")
        }
    }

    private fun track(body: JSONObject): DjTrack? = body.optJSONObject("song")?.let(DeskRows::song)?.let(DjSource::fromModel)

    private fun course(engine: DjEngine, pairId: String, body: JSONObject): DjEngine.Course {
        val name = pairId + "|" + body.optString("session")
        synchronized(courses) { courses[name] }?.let { return it }
        // The model that understands a wish takes a moment, so it is asked outside the lock.
        val mood = mood(engine, body.optString("mood"), body.optString("words").trim())
        val made = DjEngine.Course(body.optJSONObject("mix")?.let { tuned(mood, it) } ?: mood)
        return synchronized(courses) { courses.getOrPut(name) { made } }
    }

    private fun mood(engine: DjEngine, name: String, words: String): DjMood {
        if (words.isEmpty()) return DjMood.preset(name.ifBlank { "For you" })
        val base = DjMood.preset("For you")
        return try {
            val llm = DjLlm(engine.settings)
            if (llm.usable()) llm.interpret(words, base) else DjMood.fromPrompt(words, base)
        } catch (error: Throwable) {
            DjMood.fromPrompt(words, base)
        }
    }

    /** [mood] as the three sliders of the mix set it, each from 0 to 1, with the same weight as on the phone's own page. */
    fun tuned(mood: DjMood, mix: JSONObject): DjMood = mood.copy().apply {
        fun slider(name: String) = mix.optDouble(name, 0.5).toFloat().takeIf(Float::isFinite) ?: 0.5f
        override(DjFeatures.ENERGY, slider("energy"), 0.9f)
        override(DjFeatures.VALENCE, slider("mood"), 0.9f)
        familiarity = DjMood.clamp(1f - slider("finds"))
    }

    /** The lane that was told as [name], see [DjPlanner.laneName]. */
    fun laneOf(name: String, mood: DjMood): Int =
        (0 until DjPlanner.LANES).firstOrNull { DjPlanner.laneName(it, mood) == name } ?: DjPlanner.MOOD

    /**
     * The settings of the DJ, which the computer shares: it shows them, changes them with [changes], and keeps
     * them, so that its own DJ is the same one while the phone is away. The keys of the AI services are among
     * them; the link between both is encrypted.
     */
    private fun settings(context: Context, engine: DjEngine, changes: JSONObject?): JSONObject {
        if (changes != null) {
            DjBackup.change(context, changes)
            engine.voiceChanged()
            DjLlm.MISSING.clear()
        }
        return DjBackup.collect(context)
            .put("name", DjEngine.profileFirstName())
            .put("voices", if (DjOfflineVoice.isAvailable(context)) JSONArray(DjOfflineVoice.NAMES) else JSONArray())
    }

    /** The voice of the DJ for [text], as an address for the computer, or an empty text when nothing can speak. */
    private fun say(context: Context, engine: DjEngine, pairId: String, text: String): String {
        val folder = File(context.cacheDir, "desk-dj").apply { mkdirs() }
        folder.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - KEPT_MS }?.forEach { it.delete() }
        val file = File(folder, "${System.nanoTime()}.wav")
        return if (text.isNotBlank() && DjVoice.render(context, engine.settings, text, file)) offer(pairId, file) else ""
    }

    private fun offer(pairId: String, voice: File): String = DeskMedia.offer(pairId) { range, headOnly, output ->
        TvLanHttp.writeFileResponse(output, voice, "audio/wav", range, headOnly)
    }

    /** What the DJ learned, as "Your sound" shows it on this phone, and as the language model is told it. */
    fun taste(engine: DjEngine, taste: DjTaste): JSONObject {
        val sound = if (taste.centroidShort.conf > 0.2f) taste.centroidShort else taste.centroidLong
        val repeat = JSONArray()
        for (stat in taste.topTracks(true, 5)) {
            val track = engine.catalog[stat.key] ?: continue
            repeat.put(DeskRows.toJson(listOf(DjSource.toModel(track))).getJSONObject(0).put("times", stat.recentCompletes))
        }
        return JSONObject()
            .put("plays", taste.totalPlays)
            .put("hours", taste.totalMs / 3_600_000L)
            .put("liked", taste.liked.size)
            .put("crate", engine.pool.size)
            .put("artists", JSONArray(taste.topArtists(true, 12).map { it.display.ifEmpty { it.key } }))
            .put("repeat", repeat)
            .put("sound", if (sound.conf > 0.2f) JSONArray(listOf(DjFeatures.ENERGY, DjFeatures.VALENCE, DjFeatures.DANCE).map { Math.round(sound.v[it] * 100) }) else JSONArray())
            .put("styles", JSONArray(taste.topTags(6)))
            .put("part", DjTaste.PART_NAMES[taste.activePart()])
            .put("explores", if (taste.exploreRate > 0.35) 2 else if (taste.exploreRate > 0.15) 1 else 0)
            .put("skips", JSONArray(taste.skipProne(4).map { it.display.ifEmpty { it.key } }))
            .put("up", taste.loved.size)
            .put("down", taste.banned.size)
            .put("summary", taste.summary(null))
    }

    private fun set(engine: DjEngine, course: DjEngine.Course, pairId: String, body: JSONObject): JSONObject {
        val without = body.optString("without")
        val set = engine.nextSet(course, if (without.isEmpty()) -1 else laneOf(without, course.mood))
        val first = set.firstOrNull() ?: return JSONObject().put("mood", course.mood.name)
        val lane = DjPlanner.laneName(first.pick.lane, course.mood)
        if (without.isNotEmpty()) {
            first.reasonForTalk = "The listener tapped the DJ button to switch it up. Say you're changing direction to $lane and introduce the first song."
        }
        // The songs are worth more than the words: they are answered also when no line could be made.
        runCatching { engine.announce(course, set, body.optBoolean("hello"), body.optBoolean("voice")) }
            .onFailure { Log.w(TAG, "no line for this set", it) }
        val rows = DeskRows.toJson(set.map { DjSource.toModel(engine.latestTrack(it.pick.track)) })
        set.forEachIndexed { row, planned -> rows.getJSONObject(row).put("reason", Lang.t(planned.pick.reason)) }
        val voice = first.voice?.takeIf { it.length() > 0L }
        return JSONObject()
            .put("mood", course.mood.name)
            .put("lane", lane)
            .put("line", first.caption)
            .put("voice", if (voice == null) "" else offer(pairId, voice))
            .put("songs", rows)
    }
}
