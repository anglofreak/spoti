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

import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.JsonValue
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

/**
 * Runs the hidden play-count WebView script (`assets/playcount/page.js`) inside Mozilla Rhino
 * against a minimal browser surface to verify detached media rate control, queue rewriting,
 * Dealer WebSocket state handling, and [PageAdFilter] coordination.
 */
class PlayCountPageScriptTest {
    class HostBridge {
        val messages = ArrayList<JsonValue.Obj>()
        var nextFetchBody = "{}"
        var nextFetchStatus = 200

        fun onPost(raw: String) {
            (JsonCodec.parse(raw) as? JsonValue.Obj)?.let(messages::add)
        }

        fun btoa(raw: String): String =
            Base64.getEncoder().encodeToString(raw.toByteArray(StandardCharsets.ISO_8859_1))

        fun atob(encoded: String): String =
            String(Base64.getDecoder().decode(encoded), StandardCharsets.ISO_8859_1)
    }

    private lateinit var cx: Context
    private lateinit var scope: Scriptable
    private lateinit var host: HostBridge

    @Before
    fun setUp() {
        cx = Context.enter()
        cx.languageVersion = Context.VERSION_ES6
        scope = cx.initStandardObjects()
        host = HostBridge()
        ScriptableObject.putProperty(scope, "__host", Context.javaToJS(host, scope))
        eval(BOOTSTRAP_DOM)
    }

    @After
    fun tearDown() {
        Context.exit()
    }

    private fun eval(code: String, sourceName: String = "test.js"): Any? =
        cx.evaluateString(scope, code, sourceName, 1, null)

    private fun loadPageScript(shortAds: Boolean = true) {
        val scriptFile = listOf(
            "src/main/assets/playcount/page.js",
            "app/src/main/assets/playcount/page.js",
        ).map(::File).first { it.isFile }
        val script = scriptFile.readText()
            .replace("__DEVICE_NAME__", "Spoti Play Count")
            .replace("__SHORT_ADS__", if (shortAds) "1" else "0")
        eval(script, "page.js")
        eval("__bootPlayerServices();")
    }

    private fun filter(): PageAdFilter {
        val file = listOf(
            "src/main/assets/playcount/page-filter.txt",
            "app/src/main/assets/playcount/page-filter.txt",
        ).map(::File).first { it.isFile }
        return PageAdFilter(PageAdFilter.parse(file.readText()))
    }

    private fun queueMessages(): List<Boolean> =
        host.messages.filter { it.optString("t") == "queue" }.map { it.optBoolean("ad", false) }

    @Test
    fun detachedAudioKeeps16xAcrossMultiAdPodAndRestoresSongRate() {
        loadPageScript(shortAds = true)
        eval(
            """
            window.__spPlayCount.run({ cmd: "rate", rate: 1.25 });
            var detached = new Audio();
            __setPlayerItem({ uri: "spotify:track:4uLU6hMCjMI75M1A2tKUQC", type: "track" }, false);
            detached.volume = 0.9;
            detached.muted = false;
            detached.play();
            """.trimIndent(),
        )
        assertEquals(0, (eval("document.querySelectorAll('audio,video').length") as Number).toInt())
        assertEquals(1.25, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(1.25, (eval("detached._nativeDefaultRate") as Number).toDouble(), 0.0001)
        assertTrue(eval("detached._nativeMuted") as Boolean)
        assertTrue((eval("detached._nativeVolume") as Number).toDouble() <= 0.001)
        assertEquals(false, eval("detached.muted"))
        assertEquals(0.9, (eval("detached.volume") as Number).toDouble(), 0.0001)

        // Ad 1 starts on the detached Audio element; the player writes playbackRate = 1.
        eval(
            """
            __setPlayerItem({ uri: "spotify:ad:00000001", type: "ad" }, false);
            detached.play();
            detached.playbackRate = 1;
            detached.defaultPlaybackRate = 1;
            """.trimIndent(),
        )
        assertEquals(1.0, (eval("detached.playbackRate") as Number).toDouble(), 0.0001)
        assertEquals(16.0, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(16.0, (eval("detached._nativeDefaultRate") as Number).toDouble(), 0.0001)

        // Ad 2 in the same break loads a new source (which resets rate to defaultRate) and sets playbackRate = 1.
        eval(
            """
            __setPlayerItem({ uri: "spotify:track:adplaceholder", metadata: { is_advertisement: "true", ad_id: "pod-2" } }, false);
            detached.src = "blob:https://open.spotify.com/ad-2";
            detached.load();
            detached.play();
            detached.playbackRate = 1;
            """.trimIndent(),
        )
        assertEquals(16.0, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(16.0, (eval("detached._nativeDefaultRate") as Number).toDouble(), 0.0001)
        assertTrue(eval("detached._nativeMuted") as Boolean)

        // Returning to a regular song restores the listener's music playback rate.
        eval(
            """
            __setPlayerItem({ uri: "spotify:track:1XUM96MfeyhUx68XzsGket", type: "track" }, false);
            detached.src = "blob:https://open.spotify.com/song-2";
            detached.load();
            detached.play();
            """.trimIndent(),
        )
        assertEquals(1.25, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(1.25, (eval("detached._nativeDefaultRate") as Number).toDouble(), 0.0001)
    }

    @Test
    fun fetchRewritesSingleAndMultiAdPodsAndKeepsAdFilterClosed() {
        loadPageScript(shortAds = true)
        val adFilter = filter()
        val adServerUrl = "https://pubads.g.doubleclick.net/gampad/ads?iu=/62532913/audio"

        // Multi-ad pod where Song 0 has no non-ad skip_next (skip_next also points to Ad 1, followed by Ad 2 -> Song 3).
        host.nextFetchBody = stateReplyJson(
            currentIndex = 0,
            tracks = listOf(
                trackObj("spotify:track:3tbNLG96G6GNbNVhWJWjqR", "TRACK"),
                trackObj("spotify:ad:pod1", "AD"),
                trackObj("spotify:track:pod2", "TRACK", isAdvertisement = true),
                trackObj("spotify:track:4uLU6hMCjMI75M1A2tKUQC", "TRACK"),
            ),
            states = listOf(
                stateObj("s0", track = 0, advance = 1, skipNext = 1),
                stateObj("s1", track = 1, advance = 2, skipNext = 2, provider = "ad"),
                stateObj("s2", track = 2, advance = 3, skipNext = 3),
                stateObj("s3", track = 3, advance = null, skipNext = null),
            ),
        )
        eval(
            """
            var __fetchedText = "";
            var __fetchedLengthHeader = "unset";
            window.fetch("https://gew1-spclient.spotify.com/track-playback/v1/devices/dev1/state", { method: "PUT" })
              .then(function (r) {
                __fetchedLengthHeader = r.headers.get("content-length");
                return r.text();
              })
              .then(function (t) { __fetchedText = t; });
            """.trimIndent(),
        )
        assertNull(eval("__fetchedLengthHeader"))
        val rewritten = JsonCodec.parse(eval("__fetchedText") as String) as JsonValue.Obj
        val song0Advance = rewritten.optObject("state_machine")
            ?.optArray("states")?.optObject(0)
            ?.optObject("transitions")?.optObject("advance")?.optInt("state_index", -1)
        assertEquals(3, song0Advance)
        assertEquals(listOf(false), queueMessages())
        adFilter.noteQueue(queueMessages().last(), 1_000L)
        assertTrue("ad-servers stay declined when ads were unlinked from transitions", adFilter.declines(adServerUrl, 1_500L, true))

        // When Spotify places the player directly on an active advertisement state, queue ad=true opens the filter window.
        host.nextFetchBody = stateReplyJson(
            currentIndex = 1,
            tracks = listOf(
                trackObj("spotify:track:3tbNLG96G6GNbNVhWJWjqR", "TRACK"),
                trackObj("spotify:ad:pod1", "AD"),
            ),
            states = listOf(
                stateObj("s0", track = 0, advance = 1, skipNext = null),
                stateObj("s1", track = 1, advance = null, skipNext = null, provider = "ad"),
            ),
        )
        eval("""window.fetch("https://gew1-spclient.spotify.com/track-playback/v1/devices/dev1/state", { method: "PUT" });""")
        assertEquals(listOf(false, true), queueMessages())
        adFilter.noteQueue(queueMessages().last(), 2_000L)
        assertFalse("ad-servers are allowed while a forced ad is active", adFilter.declines(adServerUrl, 2_500L, true))
    }

    @Test
    fun dealerReplaceStateRewritesTheQueue() {
        loadPageScript(shortAds = true)
        eval(
            """
            var detached = new Audio();
            var dealer = new WebSocket("wss://gew1-dealer.spotify.com/?access_token=t");
            var playerSaw = "";
            dealer.addEventListener("message", function (ev) { playerSaw = ev.data; });
            """.trimIndent(),
        )

        // Base64-encoded replace_state on Song 0 with an upcoming 2-ad pod: rewritten before Web Player reads event.data.
        val replaceWithUpcomingAds = dealerReplaceMessage(
            encoded = true,
            currentIndex = 0,
            tracks = listOf(
                trackObj("spotify:track:3tbNLG96G6GNbNVhWJWjqR", "TRACK"),
                trackObj("spotify:ad:pod1", "AD"),
                trackObj("spotify:ad:pod2", "AD"),
                trackObj("spotify:track:4uLU6hMCjMI75M1A2tKUQC", "TRACK"),
            ),
            states = listOf(
                stateObj("s0", track = 0, advance = 1, skipNext = null),
                stateObj("s1", track = 1, advance = 2, skipNext = null, provider = "ad"),
                stateObj("s2", track = 2, advance = 3, skipNext = null, provider = "ad"),
                stateObj("s3", track = 3, advance = null, skipNext = null),
            ),
        )
        ScriptableObject.putProperty(scope, "__dealerMsg", replaceWithUpcomingAds)
        eval("dealer.__deliver(__dealerMsg);")
        val seenEnvelope = JsonCodec.parse(eval("playerSaw") as String) as JsonValue.Obj
        val decodedPayload = JsonCodec.parse(host.atob(seenEnvelope.optArray("payloads")!!.optString(0))) as JsonValue.Obj
        val rewrittenAdvance = decodedPayload.optObject("state_machine")
            ?.optArray("states")?.optObject(0)
            ?.optObject("transitions")?.optObject("advance")?.optInt("state_index", -1)
        assertEquals(3, rewrittenAdvance)
        assertEquals(1.0, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(listOf(false), queueMessages())

    }

    /** Spotify places the page on an item: the player is given the song behind it and never sees the item. */
    @Test
    fun aStateOnAnItemStartsTheSongBehindIt() {
        loadPageScript(shortAds = true)
        openDealer()
        deliver(
            dealerReplaceMessage(
                encoded = true,
                currentIndex = 1,
                tracks = listOf(trackObj(SONG_A, "TRACK"), trackObj("spotify:ad:1", "AD"), trackObj("spotify:interruption:2", "TRACK"), trackObj(SONG_B, "TRACK")),
                states = listOf(
                    stateObj("s0", track = 0, advance = 1, skipNext = 1),
                    stateObj("s1", track = 1, advance = 2, skipNext = null, provider = "ad"),
                    stateObj("s2", track = 2, advance = 3, skipNext = null),
                    stateObj("s3", track = 3, advance = 1, skipNext = null),
                ),
                extra = listOf("seek_to" to 12_000, "prev_state_ref" to JsonCodec.obj("state_id" to "s0")),
            ),
        )
        val command = commandsSeen().single()
        assertEquals("s3", currentStateId(command))
        assertEquals(false, command.optObject("state_ref")!!.optBoolean("paused", true))
        assertFalse("the position belonged to the item", command.has("seek_to"))
        assertEquals("s0", command.optObject("prev_state_ref")!!.optString("state_id"))
        assertEquals("a skip leads to the song as well", 3, target(command, 0, "skip_next"))
        assertEquals("nothing is asked for", 0, (eval("__requests.length") as Number).toInt())
        assertEquals(1.0, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(listOf(false), queueMessages())
        // Spotishit reads the same state as the page.
        val told = host.messages.single { it.optString("t") == "command" }.optString("text")
        assertEquals(SONG_B, TrackPlaybackCommand.parse(told)?.uri)
        assertEquals(false, TrackPlaybackCommand.parse(told)?.ad)
    }

    /** The queue ends with the item: the script asks for the part behind it, and later messages wait. */
    @Test
    fun aQueueThatEndsWithAnItemIsAskedForTheSongBehindIt() {
        loadPageScript(shortAds = true)
        openDealer()
        host.nextFetchBody = """{"initial_seq_num":40}"""
        eval(
            """
            window.fetch("https://x.spotify.com/track-playback/v1/devices", { method: "POST", headers: { authorization: "a" },
              body: JSON.stringify({ device: { device_id: "dev1", name: "Web Player" } }) });
            """.trimIndent(),
        )
        host.nextFetchBody = "{}"
        eval(
            """
            window.fetch("https://x.spotify.com/track-playback/v1/devices/dev1/volume", { method: "PUT", headers: { authorization: "b" },
              body: JSON.stringify({ seq_num: 41, volume: 3 }) });
            """.trimIndent(),
        )
        host.nextFetchBody = stateReplyJson(
            currentIndex = 0,
            tracks = listOf(trackObj("spotify:ad:1", "AD"), trackObj(SONG_B, "TRACK")),
            states = listOf(
                stateObj("ad1", track = 0, advance = 1, skipNext = null, provider = "ad"),
                stateObj("b", track = 1, advance = null, skipNext = null),
            ),
        )
        val onItem = dealerReplaceMessage(
            encoded = false,
            currentIndex = 0,
            tracks = listOf(trackObj("spotify:ad:1", "AD")),
            states = listOf(stateObj("ad1", track = 0, advance = null, skipNext = null, provider = "ad")),
        )
        ScriptableObject.putProperty(scope, "__first", onItem)
        eval("dealer.__deliver(__first); dealer.__deliver('{\"uri\":\"hm://other\"}'); var __early = seen.length;")
        assertEquals("both wait for the answer", 0, (eval("__early") as Number).toInt())
        assertEquals(2, (eval("seen.length") as Number).toInt())
        assertEquals("{\"uri\":\"hm://other\"}", eval("seen[1]"))
        assertEquals("b", currentStateId(commandsSeen().first()))
        assertEquals("https://x.spotify.com/track-playback/v1/devices/dev1/state", eval("__requests[2].url"))
        assertEquals("b", eval("__requests[2].headers.authorization"))
        val report = JsonCodec.parse(eval("__requests[2].body") as String) as JsonValue.Obj
        assertEquals("ad1", report.optObject("state_ref")!!.optString("state_id"))
        assertEquals(41, report.optInt("seq_num", 0))
        assertEquals(listOf(false), queueMessages())
        // The next message goes through at once again.
        eval("dealer.__deliver('{\"uri\":\"hm://third\"}');")
        assertEquals(3, (eval("seen.length") as Number).toInt())
    }

    /** Without a song behind it the item plays, muted and fast, and its requests are let through. */
    @Test
    fun anItemWithoutASongBehindItPlaysFast() {
        loadPageScript(shortAds = true)
        openDealer()
        deliver(
            dealerReplaceMessage(
                encoded = true,
                currentIndex = 0,
                tracks = listOf(trackObj("spotify:ad:1", "AD")),
                states = listOf(stateObj("ad1", track = 0, advance = null, skipNext = null, provider = "ad")),
            ),
        )
        assertEquals("ad1", currentStateId(commandsSeen().single()))
        assertEquals(16.0, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
        assertEquals(16.0, (eval("detached._nativeDefaultRate") as Number).toDouble(), 0.0001)
        assertEquals(listOf(true), queueMessages())
    }

    /** A page that turned a state down gets commands in the reply; they are changed like pushed ones. */
    @Test
    fun theReplyToAStateTurnedDownCarriesNoItems() {
        loadPageScript(shortAds = true)
        val command = replaceCommand(
            currentIndex = 0,
            tracks = listOf(trackObj("spotify:ad:1", "AD"), trackObj(SONG_B, "TRACK")),
            states = listOf(
                stateObj("ad1", track = 0, advance = 1, skipNext = null, provider = "ad"),
                stateObj("b", track = 1, advance = 2, skipNext = null),
                stateObj("ad2", track = 0, advance = null, skipNext = null, provider = "ad"),
            ),
        )
        host.nextFetchBody = JsonCodec.stringify(JsonCodec.obj("commands" to JsonCodec.arr(JsonCodec.obj("type" to "ping"), command)))
        eval(
            """
            var __conflict = "";
            window.fetch("https://x.spotify.com/track-playback/v1/devices/dev1/state_conflict", { method: "POST", headers: {}, body: "{}" })
              .then(function (r) { return r.text(); }).then(function (t) { __conflict = t; });
            """.trimIndent(),
        )
        val commands = (JsonCodec.parse(eval("__conflict") as String) as JsonValue.Obj).optArray("commands")!!
        assertEquals("ping", commands.optObject(0)!!.optString("type"))
        assertEquals("b", currentStateId(commands.optObject(1)!!))
        assertEquals("a song that only leads to the item ends there", -1, target(commands.optObject(1)!!, 1, "advance"))
    }

    /** An item that Spotify names before the same song again and again is let through in the end. */
    @Test
    fun anItemSpotifyInsistsOnIsLetThrough() {
        loadPageScript(shortAds = true)
        openDealer()
        repeat(5) {
            deliver(
                dealerReplaceMessage(
                    encoded = true,
                    currentIndex = 0,
                    tracks = listOf(trackObj("spotify:ad:1", "AD"), trackObj(SONG_B, "TRACK")),
                    states = listOf(
                        stateObj("ad1", track = 0, advance = 1, skipNext = null, provider = "ad"),
                        stateObj("b", track = 1, advance = null, skipNext = null),
                    ),
                ),
            )
        }
        assertEquals(listOf("b", "b", "b", "b", "ad1"), commandsSeen().map(::currentStateId))
    }

    /** With the setting off the page gets what Spotify sent. */
    @Test
    fun theSettingOffLeavesTheQueueAsItIs() {
        loadPageScript(shortAds = false)
        openDealer()
        val message = dealerReplaceMessage(
            encoded = true,
            currentIndex = 0,
            tracks = listOf(trackObj("spotify:ad:1", "AD"), trackObj(SONG_B, "TRACK")),
            states = listOf(
                stateObj("ad1", track = 0, advance = 1, skipNext = null, provider = "ad"),
                stateObj("b", track = 1, advance = 0, skipNext = null),
            ),
        )
        deliver(message)
        assertEquals(message, eval("seen[0]"))
        assertEquals(1.0, (eval("detached._nativeRate") as Number).toDouble(), 0.0001)
    }

    private fun openDealer() {
        eval(
            """
            var detached = new Audio();
            var seen = [];
            var dealer = new WebSocket("wss://gew1-dealer.spotify.com/?access_token=t");
            dealer.addEventListener("message", function (ev) { seen.push(ev.data); });
            """.trimIndent(),
        )
    }

    private fun deliver(message: String) {
        ScriptableObject.putProperty(scope, "__message", message)
        eval("dealer.__deliver(__message);")
    }

    /** The replace_state commands the page's player was given. */
    private fun commandsSeen(): List<JsonValue.Obj> = (0 until (eval("seen.length") as Number).toInt()).mapNotNull { index ->
        val payloads = (JsonCodec.parse(eval("seen[$index]") as String) as JsonValue.Obj).optArray("payloads")
        when (val first = payloads?.getOrNull(0)) {
            is JsonValue.Obj -> first
            is JsonValue.Str -> JsonCodec.parse(host.atob(first.value)) as JsonValue.Obj
            else -> null
        }
    }

    private fun currentStateId(command: JsonValue.Obj): String = command.optObject("state_machine")!!.optArray("states")!!
        .optObject(command.optObject("state_ref")!!.optInt("state_index", -1))!!.optString("state_id")

    private fun target(command: JsonValue.Obj, state: Int, way: String): Int = command.optObject("state_machine")!!.optArray("states")!!
        .optObject(state)!!.optObject("transitions")!!.optObject(way)?.optInt("state_index", -1) ?: -1

    /** A title outside Latin-1 stays as it was when the message around it is written again. */
    @Test
    fun aRewrittenDealerMessageKeepsTitlesInOtherScripts() {
        loadPageScript(shortAds = true)
        eval(
            """
            var dealer = new WebSocket("wss://gew1-dealer.spotify.com/?access_token=t");
            var playerSaw = "";
            dealer.addEventListener("message", function (ev) { playerSaw = ev.data; });
            """.trimIndent(),
        )
        // One title as UTF-8 and one as a JSON escape, both of which Spotify's JSON may contain.
        val command = """{"type":"replace_state","state_ref":{"state_index":0},"state_machine":{""" +
            """"tracks":[{"content_type":"TRACK","metadata":{"uri":"spotify:track:a","title":"夜に駆ける"}},""" +
            """{"content_type":"AD","metadata":{"uri":"spotify:ad:1"}},""" +
            """{"content_type":"TRACK","metadata":{"uri":"spotify:track:b","title":"\u00c9t\u00e9"}}],""" +
            """"states":[{"track":0,"transitions":{"advance":{"state_index":1},"skip_next":{"state_index":2}}},""" +
            """{"track":1,"transitions":{"advance":{"state_index":2}}},{"track":2,"transitions":{}}]}}"""
        val payload = Base64.getEncoder().encodeToString(command.toByteArray(StandardCharsets.UTF_8))
        ScriptableObject.putProperty(
            scope, "__titles", """{"type":"message","uri":"hm://track-playback/v1/command","payloads":["$payload"]}""",
        )
        eval("dealer.__deliver(__titles);")
        val seen = (JsonCodec.parse(eval("playerSaw") as String) as JsonValue.Obj).optArray("payloads")!!.optString(0)
        val machine = (JsonCodec.parse(String(Base64.getDecoder().decode(seen), StandardCharsets.UTF_8)) as JsonValue.Obj)
            .optObject("state_machine")!!
        val titles = listOf(0, 2).map { machine.optArray("tracks")!!.optObject(it)!!.optObject("metadata")!!.optString("title") }
        assertEquals(listOf("夜に駆ける", "Été"), titles)
        assertEquals(
            2,
            machine.optArray("states")!!.optObject(0)!!.optObject("transitions")!!.optObject("advance")!!.optInt("state_index", -1),
        )
    }

    private fun trackObj(uri: String, contentType: String, isAdvertisement: Boolean = false): JsonValue.Obj {
        val meta = mutableListOf<Pair<String, Any?>>("uri" to uri)
        if (isAdvertisement) meta += "is_advertisement" to "true"
        return JsonCodec.obj(
            "content_type" to contentType,
            "metadata" to JsonCodec.obj(*meta.toTypedArray()),
        )
    }

    private fun stateObj(id: String, track: Int, advance: Int?, skipNext: Int?, provider: String = "context"): JsonValue.Obj {
        val ways = mutableListOf<Pair<String, Any?>>()
        if (advance != null) ways += "advance" to JsonCodec.obj("state_index" to advance)
        if (skipNext != null) ways += "skip_next" to JsonCodec.obj("state_index" to skipNext)
        return JsonCodec.obj(
            "state_id" to id,
            "track" to track,
            "track_provider" to provider,
            "transitions" to JsonCodec.obj(*ways.toTypedArray()),
        )
    }

    private fun stateReplyJson(currentIndex: Int, tracks: List<JsonValue.Obj>, states: List<JsonValue.Obj>): String =
        JsonCodec.stringify(
            JsonCodec.obj(
                "state_machine" to JsonCodec.obj(
                    "tracks" to JsonCodec.arr(*tracks.toTypedArray()),
                    "states" to JsonCodec.arr(*states.toTypedArray()),
                ),
                "updated_state_ref" to JsonCodec.obj("state_index" to currentIndex, "paused" to false),
            ),
        )

    private fun replaceCommand(
        currentIndex: Int,
        tracks: List<JsonValue.Obj>,
        states: List<JsonValue.Obj>,
        extra: List<Pair<String, Any?>> = emptyList(),
    ): JsonValue.Obj = JsonCodec.obj(
        "type" to "replace_state",
        "state_machine" to JsonCodec.obj(
            "state_machine_id" to "m",
            "tracks" to JsonCodec.arr(*tracks.toTypedArray()),
            "states" to JsonCodec.arr(*states.toTypedArray()),
        ),
        "state_ref" to JsonCodec.obj("state_index" to currentIndex, "paused" to false),
        *extra.toTypedArray(),
    )

    private fun dealerReplaceMessage(
        encoded: Boolean,
        currentIndex: Int,
        tracks: List<JsonValue.Obj>,
        states: List<JsonValue.Obj>,
        extra: List<Pair<String, Any?>> = emptyList(),
    ): String {
        val command = replaceCommand(currentIndex, tracks, states, extra)
        val payload: Any = if (encoded) host.btoa(JsonCodec.stringify(command)) else command
        return JsonCodec.stringify(
            JsonCodec.obj(
                "type" to "message",
                "uri" to "hm://track-playback/v1/command",
                "payloads" to JsonCodec.arr(payload),
            ),
        )
    }

    private companion object {
        const val SONG_A = "spotify:track:3tbNLG96G6GNbNVhWJWjqR"
        const val SONG_B = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"

        val BOOTSTRAP_DOM = """
            var window = this;
            window.window = window;
            window.btoa = function (s) { return String(__host.btoa(String(s))); };
            window.atob = function (s) { return String(__host.atob(String(s))); };
            window.performance = { now: function () { return Date.now(); } };
            var __timers = [];
            window.setTimeout = function (fn, ms) { __timers.push(fn); return __timers.length; };
            window.clearTimeout = function () {};
            window.setInterval = function (fn, ms) { return 1; };
            window.clearInterval = function () {};
            var setTimeout = window.setTimeout;
            var clearTimeout = window.clearTimeout;
            var setInterval = window.setInterval;
            var clearInterval = window.clearInterval;
            var performance = window.performance;
            var btoa = window.btoa;
            var atob = window.atob;

            window.SpotishitPlayCount = {
              postMessage: function (msg) { __host.onPost(String(msg)); }
            };

            function DOMException(message, name) {
              this.message = message;
              this.name = name;
            }

            function HTMLMediaElement() {
              this._nativeVolume = 1;
              this._nativeMuted = false;
              this._nativeRate = 1;
              this._nativeDefaultRate = 1;
              this._nativeSrc = "";
              this._nativeSrcObject = null;
              this._listeners = {};
            }
            HTMLMediaElement.prototype.addEventListener = function (type, fn) {
              if (!this._listeners[type]) this._listeners[type] = [];
              this._listeners[type].push(fn);
            };
            HTMLMediaElement.prototype.dispatch = function (type) {
              var list = (this._listeners[type] || []).slice();
              var ev = { type: type, target: this };
              for (var i = 0; i < list.length; i++) list[i].call(this, ev);
            };
            HTMLMediaElement.prototype.canPlayType = function () { return "probably"; };
            HTMLMediaElement.prototype.play = function () {
              this.dispatch("play");
              this.dispatch("playing");
              return Promise.resolve();
            };
            HTMLMediaElement.prototype.load = function () {
              var before = this._nativeRate;
              this._nativeRate = this._nativeDefaultRate;
              if (this._nativeRate !== before) this.dispatch("ratechange");
              this.dispatch("loadedmetadata");
              this.dispatch("canplay");
            };
            Object.defineProperty(HTMLMediaElement.prototype, "volume", {
              configurable: true,
              get: function () { return this._nativeVolume; },
              set: function (v) { this._nativeVolume = Number(v); this.dispatch("volumechange"); }
            });
            Object.defineProperty(HTMLMediaElement.prototype, "muted", {
              configurable: true,
              get: function () { return this._nativeMuted; },
              set: function (v) { this._nativeMuted = !!v; this.dispatch("volumechange"); }
            });
            Object.defineProperty(HTMLMediaElement.prototype, "playbackRate", {
              configurable: true,
              get: function () { return this._nativeRate; },
              set: function (v) {
                var next = Number(v);
                var changed = this._nativeRate !== next;
                this._nativeRate = next;
                if (changed) this.dispatch("ratechange");
              }
            });
            Object.defineProperty(HTMLMediaElement.prototype, "defaultPlaybackRate", {
              configurable: true,
              get: function () { return this._nativeDefaultRate; },
              set: function (v) { this._nativeDefaultRate = Number(v); }
            });
            Object.defineProperty(HTMLMediaElement.prototype, "src", {
              configurable: true,
              get: function () { return this._nativeSrc; },
              set: function (v) {
                this._nativeSrc = String(v || "");
                this._nativeRate = this._nativeDefaultRate;
              }
            });
            Object.defineProperty(HTMLMediaElement.prototype, "srcObject", {
              configurable: true,
              get: function () { return this._nativeSrcObject; },
              set: function (v) {
                this._nativeSrcObject = v;
                this._nativeRate = this._nativeDefaultRate;
              }
            });

            function Audio(src) {
              HTMLMediaElement.call(this);
              if (src !== undefined) this._nativeSrc = String(src);
            }
            Audio.prototype = Object.create(HTMLMediaElement.prototype);
            Audio.prototype.constructor = Audio;
            window.Audio = Audio;

            function MediaSource() {}
            MediaSource.isTypeSupported = function () { return true; };
            MediaSource.prototype.addSourceBuffer = function () { return {}; };
            window.MediaSource = MediaSource;

            function Navigator() {}
            var navigator = new Navigator();
            window.Navigator = Navigator;
            window.navigator = navigator;

            function MessagePort() { this._onmessage = null; }
            Object.defineProperty(MessagePort.prototype, "onmessage", {
              configurable: true,
              get: function () { return this._onmessage; },
              set: function (fn) { this._onmessage = fn; }
            });
            function MessageChannel() {
              this.port1 = new MessagePort();
              this.port2 = new MessagePort();
            }
            window.MessagePort = MessagePort;
            window.MessageChannel = MessageChannel;

            function Document() {
              this.readyState = "complete";
              this.head = { appendChild: function () {} };
              this.documentElement = { appendChild: function () {} };
              this.body = { querySelectorAll: function () { return []; } };
              this._configText = btoa(JSON.stringify({ isAnonymous: false }));
            }
            Document.prototype.addEventListener = function () {};
            Document.prototype.createElement = function (tag) {
              var lower = String(tag || "").toLowerCase();
              if (lower === "audio" || lower === "video") return new Audio();
              return { textContent: "", appendChild: function () {} };
            };
            Document.prototype.querySelectorAll = function () { return []; };
            Document.prototype.getElementById = function (id) {
              if (id === "appServerConfig") return { textContent: this._configText };
              return null;
            };
            var document = new Document();
            window.Document = Document;
            window.document = document;

            function Headers(init) {
              this._map = {};
              var self = this;
              if (init && typeof init.forEach === "function") {
                init.forEach(function (v, k) { self.append(k, v); });
              } else if (init && typeof init === "object") {
                Object.keys(init).forEach(function (k) { self.append(k, init[k]); });
              }
            }
            Headers.prototype.append = function (name, value) {
              this._map[String(name).toLowerCase()] = [String(name), String(value)];
            };
            Headers.prototype.get = function (name) {
              var entry = this._map[String(name).toLowerCase()];
              return entry ? entry[1] : null;
            };
            Headers.prototype.forEach = function (fn) {
              var map = this._map;
              Object.keys(map).forEach(function (k) { fn(map[k][1], map[k][0]); });
            };
            window.Headers = Headers;

            function Response(body, init) {
              this._body = String(body === undefined || body === null ? "" : body);
              this.status = (init && init.status) || 200;
              this.statusText = (init && init.statusText) || "OK";
              this.ok = this.status >= 200 && this.status < 300;
              this.headers = (init && init.headers instanceof Headers) ? init.headers : new Headers(init && init.headers);
            }
            Response.prototype.clone = function () {
              return new Response(this._body, { status: this.status, statusText: this.statusText, headers: this.headers });
            };
            Response.prototype.text = function () { return Promise.resolve(this._body); };
            Response.prototype.json = function () { return Promise.resolve(JSON.parse(this._body)); };
            window.Response = Response;

            var __requests = [];
            window.fetch = function (url, init) {
              __requests.push({ url: String(url), method: init && init.method, headers: init && init.headers, body: init && init.body });
              var body = String(__host.getNextFetchBody());
              var headers = new Headers({
                "content-type": "application/json",
                "content-length": String(body.length)
              });
              return Promise.resolve(new Response(body, { status: __host.getNextFetchStatus(), headers: headers }));
            };

            function WebSocket(url) {
              this.url = url;
              this._listeners = {};
            }
            WebSocket.CONNECTING = 0;
            WebSocket.OPEN = 1;
            WebSocket.CLOSING = 2;
            WebSocket.CLOSED = 3;
            WebSocket.prototype.addEventListener = function (type, fn) {
              if (!this._listeners[type]) this._listeners[type] = [];
              this._listeners[type].push(fn);
            };
            function MessageEvent(type, init) { this.type = type; this.data = init.data; }
            MessageEvent.prototype.stopImmediatePropagation = function () { this._stopped = true; };
            window.MessageEvent = MessageEvent;
            WebSocket.prototype.dispatchEvent = function (ev) {
              var list = (this._listeners[ev.type] || []).slice();
              for (var i = 0; i < list.length && !ev._stopped; i++) list[i].call(this, ev);
              return ev;
            };
            WebSocket.prototype.__deliver = function (text) {
              return this.dispatchEvent(new MessageEvent("message", { data: text }));
            };
            window.WebSocket = WebSocket;

            var __playerState = {
              item: null,
              isPaused: true,
              isBuffering: false,
              positionAsOfTimestamp: 0,
              timestamp: 1000,
              duration: 180000,
              shuffle: false,
              repeat: 0
            };
            var __playerListeners = [];
            var __playerApi = {
              getState: function () { return __playerState; },
              getEvents: function () {
                return {
                  addListener: function (name, fn) {
                    if (name === "update") __playerListeners.push(fn);
                  }
                };
              },
              pause: function () { __playerState.isPaused = true; return Promise.resolve(); },
              resume: function () { __playerState.isPaused = false; return Promise.resolve(); },
              seekTo: function (pos) { __playerState.positionAsOfTimestamp = pos; return Promise.resolve(); },
              setShuffle: function (on) { __playerState.shuffle = !!on; return Promise.resolve(); },
              setRepeat: function (m) { __playerState.repeat = m; return Promise.resolve(); }
            };
            var __devicesApi = {
              getDevices: function () {
                return Promise.resolve([{ id: "dev1", name: "Spoti Play Count", isLocal: true, isActive: true }]);
              }
            };
            function __bootPlayerServices() {
              var reg = new Map();
              reg.set(Symbol.for("PlayerAPI"), { instance: __playerApi });
              reg.set(Symbol.for("ConnectDevicesAPI"), { instance: __devicesApi });
              reg.set(Symbol.for("PlayerSDK"), { instance: {} });
              var ch = new window.MessageChannel();
              ch.port1.onmessage = function () {};
              ch.port1.onmessage({ data: null });
            }
            function __setPlayerItem(item, paused) {
              __playerState.item = item;
              __playerState.isPaused = !!paused;
              for (var i = 0; i < __playerListeners.length; i++) __playerListeners[i]();
            }
        """.trimIndent()
    }
}
