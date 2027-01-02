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

package com.music.spotui.stream;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import com.music.spotui.abloop.AbLoops;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.PhoneList;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.library.BlockedArtists;
import com.music.spotui.lyrics.studio.StudioPrefs;
import com.music.spotui.net.MeteredNetwork;
import com.music.spotui.play.LocalShuffle;
import com.music.spotui.ui.navigation.RoutesKt;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What the listener decided about single songs and artists (volume, start and end, source, never
 * play), the rules for skipping songs, and the sleep timer.
 */
public final class Tune {
    static final String MONOCHROME = "monochrome";
    static final String DIRECT = "direct";
    static final String NOTEBURNER = "noteburner";
    static final String WEB = "web";
    static final String[] SOURCES = {MONOCHROME, DIRECT, NOTEBURNER};
    static final String[] SOURCE_NAMES = {"Monochrome", "Direct", "NoteBurner"};

    static final int SLEEP_OFF = 0;
    static final int SLEEP_TIMER = 1;

    /** The music stops at the end of the song. */
    static final int SLEEP_SONG = 2;

    /** The choices for the rules of shuffle and of songs that are skipped again and again. */
    static final int[] GAPS = {0, 3, 5, 10, 20};

    static final int[] DAYS = {0, 1, 3, 7, 30};
    static final int[] SKIP_COUNTS = {2, 3, 5};

    /** What the saved settings of a song or an artist begin with. */
    static final String GAIN = "gain:";

    /** The volume of a song that is not heard at all, in dB. A computer that is linked takes it as it is. */
    static final float MUTED = -100f;

    static final String TRIM = "trim:";
    private static final String PIN = "pin:";
    private static final String DOWNLOAD_PIN = "pin_dl:";
    static final String BLOCKED_SONG = "no_t:";
    public static final String BLOCKED_ARTIST = "no_a:";

    /** The catalog id of an artist that is or was blocked; it follows the same name as {@link #BLOCKED_ARTIST}. */
    public static final String ARTIST_ID = "id_a:";
    private static final String SKIPS = "skip:";
    private static final String SKIPPED_NAME = "skipname:";

    /** Why {@link #reject} leaves a song out. */
    private static final String FOR_SONG = "song";

    private static final String FOR_ARTIST = "artist";
    private static final String FOR_SKIPS = "skipped";
    private static final String FOR_SAME_ARTIST = "repeat";
    private static final String FOR_RECENT = "recent";

    private static final long MINUTE_MS = 60000L;
    private static final long DAY_MS = 86400000L;

    /** The shortest part of a song that stays between a chosen start and end. */
    private static final long SHORTEST_MS = 3000;

    /** How many songs after the next one are looked at for one that may play. */
    private static final int LOOK_AHEAD = 40;

    /** After this many skips in a row a song plays whatever the rules say. */
    private static final int MOST_SKIPS = 8;

    /** The artists that played last are saved under this name in {@link #history}. */
    private static final String LEAD_ARTISTS = "#leads";

    private static final int LEADS_KEPT = 24;

    /** With more songs in the history, those that played longer ago than the days are dropped. */
    private static final int HISTORY_SONGS = 4000;

    private static final long HISTORY_DAYS = 45;

    static volatile int sleepMode;
    private static volatile long sleepEnd;

    /** The song at whose end the music stops. */
    private static String sleepKey;

    /** The song further down the queue at whose end the music stops, or null when that is the current one. */
    private static volatile SleepTimer.SongAhead sleepAhead;

    private static final SleepTimer.SongEnd songEnd = new SleepTimer.SongEnd();

    private static volatile PlaybackCommands service;

    /** The song that {@link #tick} saw last, and when it saw it first. */
    private static String lastKey;

    private static long startedAt;

    /** Whether its chosen start and end were taken care of. */
    private static boolean startDone;

    private static boolean endDone;

    /** True while this class itself moves on to the next song. */
    private static boolean internal;

    /** How many songs were skipped in a row by the rules. */
    private static int chain;

    private static final List<String> LEADS = new ArrayList<>();
    private static boolean leadsLoaded;
    private static int historyCount = -1;
    private static Handler main;

    private Tune() {}

    private static synchronized Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_tune", 0);
    }

    /** When each song played last. */
    static SharedPreferences history(Context c) {
        return c.getSharedPreferences("spotishit_tune_history", 0);
    }

    /** Saves [value] under [name], or removes what is saved there when it is null. */
    private static void save(Context c, String name, String value) {
        SharedPreferences.Editor edit = prefs(c).edit();
        if (value == null) {
            edit.remove(name);
        } else {
            edit.putString(name, value);
        }
        edit.apply();
    }

    // ---- The player ----

    static long position() {
        return SongPlayer.INSTANCE.getCurrentPosition();
    }

    static long duration() {
        return SongPlayer.INSTANCE.getDuration();
    }

    static boolean playing() {
        return SongPlayer.INSTANCE.isPlaying();
    }

    static void seek(long ms) {
        SongPlayer.INSTANCE.seekTo(Math.max(0, ms));
    }

    static void pause() {
        SongPlayer.INSTANCE.pause();
    }

    static void toggle() {
        SongPlayer.INSTANCE.togglePlayback();
    }

    public static void service(PlaybackCommands value) {
        service = value;
    }

    /**
     * Forgets [value] when it is still the attached service, so a destroyed service is not kept.
     */
    public static void detachService(PlaybackCommands value) {
        if (service == value) service = null;
    }

    static PlaybackCommands service() {
        return service;
    }

    /** Next or Previous through the playback service. Returns false when none runs. */
    public static boolean step(boolean forward) {
        if (forward ? com.music.spotui.room.RoomGate.interceptNext()
                : com.music.spotui.room.RoomGate.interceptPrevious()) {
            return true;
        }
        PlaybackCommands target = service;
        if (target == null) return false;
        target.skip(forward);
        return true;
    }

    /**
     * Plays the song before the current one (see {@link PlaybackCommands#previousSong}). Returns
     * false when no service runs.
     */
    public static boolean previousSong() {
        if (com.music.spotui.room.RoomGate.interceptPrevious()) return true;
        PlaybackCommands target = service;
        if (target == null) return false;
        target.previousSong();
        return true;
    }

    // ---- What is saved for a song ----

    /** The key under which the settings of [song] are saved, or null when it has none. */
    static String key(Object song) {
        SongTag tag = SongTag.of(song);
        return tag == null ? null : tag.track;
    }

    static String label(SongsModel song) {
        String title = song.getTitle();
        String artist = song.getSinger();
        return artist.isEmpty() ? title : title + " · " + artist;
    }

    /** The volume chosen for a song, in dB. */
    static float gain(Context c, String track) {
        return track == null ? 0f : clampGain(prefs(c).getFloat(GAIN + track, 0f));
    }

    /** A volume between -12 and 12 dB, or {@link #MUTED}. */
    static float clampGain(float v) {
        return v <= MUTED ? MUTED : Math.max(-12f, Math.min(12f, v));
    }

    static void setGain(Context c, String track, float db) {
        if (track == null) return;
        SharedPreferences.Editor edit = prefs(c).edit();
        if (Math.abs(db) < 0.05f) {
            edit.remove(GAIN + track);
        } else {
            edit.putFloat(GAIN + track, clampGain(db));
        }
        edit.apply();
        SoundFx.touch();
    }

    /** Start and end in milliseconds from their saved text; 0 stands for the song's own. */
    static long[] parseTrim(String text) {
        if (text == null) return new long[2];
        long start;
        long end;
        try {
            String[] parts = text.split(",");
            start = Math.max(0, Long.parseLong(parts[0]));
            end = Math.max(0, Long.parseLong(parts[1]));
        } catch (Exception e) {
            return new long[2];
        }
        if (end <= start + SHORTEST_MS) end = 0;
        return new long[] {start, end};
    }

    /** Where a song starts and ends, see {@link #parseTrim}. */
    static long[] trim(Context c, String track) {
        return track == null ? new long[2] : parseTrim(prefs(c).getString(TRIM + track, null));
    }

    static void setTrim(Context c, String track, long start, long end) {
        if (track == null) return;
        boolean whole = start <= 0 && end <= 0;
        save(c, TRIM + track, whole ? null : Math.max(0, start) + "," + Math.max(0, end));
        if (track.equals(lastKey)) {
            startDone = true;
            endDone = false;
        }
        SoundFx.poke();
    }

    /** The source chosen for a song, or "" when the usual order applies. */
    static String pin(Context c, String track) {
        return track == null ? "" : prefs(c).getString(PIN + track, "");
    }

    /**
     * Returns whether the Spotify-captured playback cache may be used for [song]. A song pinned to
     * a source under This song does not use the cache; every other song may.
     */
    public static boolean cacheAllowed(Context c, SongsModel song) {
        String pinned = pin(c, key(song));
        return pinned == null || pinned.isEmpty();
    }

    static void setPin(Context c, String track, String kind) {
        if (track == null) return;
        save(c, PIN + track, kind == null || kind.isEmpty() ? null : kind);
    }

    /** The source that later downloads of [track] ask first; empty for the usual order. */
    static String downloadPin(Context c, String track) {
        return track == null ? "" : prefs(c).getString(DOWNLOAD_PIN + track, "");
    }

    static void setDownloadPin(Context c, String track, String provider) {
        if (track == null) return;
        save(c, DOWNLOAD_PIN + track, provider == null || provider.isEmpty() ? null : provider);
    }

    /** The number of settings whose name begins with [prefix]. */
    static int count(Context c, String prefix) {
        int count = 0;
        for (String name : prefs(c).getAll().keySet()) {
            if (name.startsWith(prefix)) count++;
        }
        return count;
    }

    // ---- Songs and artists that never play ----

    public static String artistKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    static boolean blockedTrack(Context c, String track) {
        return track != null && prefs(c).contains(BLOCKED_SONG + track);
    }

    /** Whether one of the artists that [singer] names never plays. */
    static boolean blockedArtist(Context c, String singer) {
        return BlockedArtists.names(c, singer);
    }

    static void blockTrack(Context c, String track, String label, boolean on) {
        if (track == null) return;
        String name = label == null ? "" : label;
        save(c, BLOCKED_SONG + track, on ? name : null);
    }

    static void blockArtist(Context c, String name, boolean on) {
        BlockedArtists.set(c, "", name, on);
    }

    /** Whether [song] or one of its artists never plays. */
    public static boolean neverPlays(Context c, SongsModel song) {
        if (com.music.spotui.room.RoomGate.suppressesQueueFilters()) return false;
        return blockedTrack(c, key(song)) || BlockedArtists.keepsOut(c, song, null);
    }

    /** {@link #neverPlays} for songs that the listener asked for on the page of the artist {@code id}, who plays there. */
    public static boolean neverPlaysOn(Context c, SongsModel song, String id, String name) {
        if (com.music.spotui.room.RoomGate.suppressesQueueFilters()) return false;
        PhoneList page = new PhoneList(name, RoutesKt.artistRoute(name, id));
        return blockedTrack(c, key(song)) || BlockedArtists.keepsOut(c, song, page);
    }

    /** What never plays, by name: the setting, the name, and "artist" or "song". */
    static List<String[]> blocked(Context c) {
        List<String[]> rows = new ArrayList<>();
        for (Map.Entry<String, ?> entry : prefs(c).getAll().entrySet()) {
            String setting = entry.getKey();
            boolean artist = setting.startsWith(BLOCKED_ARTIST);
            if (!artist && !setting.startsWith(BLOCKED_SONG)) continue;
            String name = String.valueOf(entry.getValue());
            rows.add(new String[] {setting, name, artist ? "artist" : "song"});
        }
        Collections.sort(rows, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return rows;
    }

    // ---- Songs that the listener skips again and again ----

    /** How often a song was skipped in its first half. */
    static int skips(Context c, String track) {
        return track == null ? 0 : prefs(c).getInt(SKIPS + track, 0);
    }

    static boolean autoSkip(Context c) {
        return prefs(c).getBoolean("auto_skip", false);
    }

    static int skipLimit(Context c) {
        return Math.max(2, prefs(c).getInt("auto_skip_n", 3));
    }

    /** The songs that were skipped often enough to be left out, by name: setting and name. */
    static List<String[]> skipped(Context c) {
        List<String[]> rows = new ArrayList<>();
        int limit = skipLimit(c);
        SharedPreferences prefs = prefs(c);
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String setting = entry.getKey();
            if (!setting.startsWith(SKIPS)) continue;
            if (!(entry.getValue() instanceof Integer times) || times < limit) continue;
            String track = setting.substring(SKIPS.length());
            rows.add(new String[] {setting, prefs.getString(SKIPPED_NAME + track, track)});
        }
        Collections.sort(rows, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return rows;
    }

    /** Starts the count for [track] again, or for every song when it is null. */
    static void forgetSkips(Context c, String track) {
        SharedPreferences prefs = prefs(c);
        SharedPreferences.Editor edit = prefs.edit();
        if (track != null) {
            edit.remove(SKIPS + track).remove(SKIPPED_NAME + track);
        } else {
            for (String name : prefs.getAll().keySet()) {
                if (name.startsWith(SKIPS) || name.startsWith(SKIPPED_NAME)) edit.remove(name);
            }
        }
        edit.apply();
    }

    /** Counts a skip of [song] by the listener, when it happened in the first half. */
    private static void noteSkip(Context c, SongsModel song) {
        String track = key(song);
        if (track == null) return;
        long position = position();
        long duration = duration();
        if (position < 0 || duration <= 0 || position > duration / 2) return;
        int times = skips(c, track) + 1;
        prefs(c).edit()
                .putInt(SKIPS + track, times)
                .putString(SKIPPED_NAME + track, label(song))
                .apply();
        if (autoSkip(c) && times == skipLimit(c))
            Lang.toast(c, "This song will be skipped now", Toast.LENGTH_LONG).show();
    }

    // ---- The rules ----

    /** Why [song] is left out by the listener's rules, or null when it may play. */
    static String reject(Context c, SongsModel song, boolean shuffled) {
        return reject(c, song, shuffled, null);
    }

    /** {@link #reject} for a song of a queue that was started from [list], or from another place when it is null. */
    static String reject(Context c, SongsModel song, boolean shuffled, PhoneList list) {
        if (com.music.spotui.room.RoomGate.suppressesQueueFilters()) return null;
        String track = key(song);
        if (blockedTrack(c, track)) return FOR_SONG;
        if (BlockedArtists.keepsOut(c, song, list)) return FOR_ARTIST;
        if (autoSkip(c) && skips(c, track) >= skipLimit(c)) return FOR_SKIPS;
        if (!shuffled) return null;
        if (artistJustPlayed(c, song)) return FOR_SAME_ARTIST;
        return justPlayed(c, track) ? FOR_RECENT : null;
    }

    /** Whether one of the last songs, as many as the rule says, was by the artist of [song]. */
    private static boolean artistJustPlayed(Context c, SongsModel song) {
        int gap = prefs(c).getInt("artist_gap", 0);
        if (gap <= 0) return false;
        List<String> leads = leads(c);
        String lead = artistKey(SongTag.lead(song.getSinger()));
        return leads.subList(Math.max(0, leads.size() - gap), leads.size()).contains(lead);
    }

    private static boolean justPlayed(Context c, String track) {
        int days = prefs(c).getInt("recent_days", 0);
        if (days <= 0 || track == null) return false;
        long played = history(c).getLong(track, 0);
        long age = System.currentTimeMillis() - played;
        // A date in the future was noted while the phone's clock was wrong.
        return played > 0 && age >= 0 && age < days * DAY_MS;
    }

    /** Whether [reason] holds also when every other song in reach is left out. */
    private static boolean isStrict(String reason) {
        return FOR_SONG.equals(reason) || FOR_ARTIST.equals(reason) || FOR_SKIPS.equals(reason);
    }

    /** The artists that played last, the newest at the end. */
    private static List<String> leads(Context c) {
        if (!leadsLoaded) {
            leadsLoaded = true;
            try {
                JSONArray saved = new JSONArray(history(c).getString(LEAD_ARTISTS, "[]"));
                for (int i = 0; i < saved.length(); i++) {
                    LEADS.add(saved.getString(i));
                }
            } catch (Exception ignored) {
            }
        }
        return LEADS;
    }

    /** Notes that [song] plays now, for the rules of shuffle. */
    private static void remember(Context c, SongsModel song, String track) {
        List<String> leads = leads(c);
        leads.add(artistKey(SongTag.lead(song.getSinger())));
        while (leads.size() > LEADS_KEPT) leads.remove(0);
        SharedPreferences history = history(c);
        if (historyCount < 0) historyCount = history.getAll().size();
        if (!history.contains(track)) historyCount++;
        SharedPreferences.Editor edit = history.edit();
        edit.putString(LEAD_ARTISTS, new JSONArray(leads).toString());
        edit.putLong(track, System.currentTimeMillis());
        if (historyCount > HISTORY_SONGS) dropOld(history.getAll(), edit);
        edit.apply();
    }

    private static void dropOld(Map<String, ?> history, SharedPreferences.Editor edit) {
        long oldest = System.currentTimeMillis() - HISTORY_DAYS * DAY_MS;
        int removed = 0;
        for (Map.Entry<String, ?> entry : history.entrySet()) {
            if (entry.getValue() instanceof Long played && played < oldest) {
                edit.remove(entry.getKey());
                removed++;
            }
        }
        historyCount = Math.max(0, history.size() - removed);
    }

    static boolean shuffled(CurrentSongState state) {
        return state.getShuffle().getValue() || LocalShuffle.enabled();
    }

    /**
     * Skips the songs the listener's rules leave out (a song or artist not to play, songs that are
     * always skipped, the artist and recent-song gaps while shuffle is on) and starts the next one
     * that may play. Returns false when the rules do not concern this step, so the caller moves on
     * as usual. [expected] is the song that ended, or null when the listener asked for the step.
     */
    public static boolean advance(
            Context c, CurrentSongState state, boolean forward, Integer expected) {
        SongsModel current = PlayingSong.inQueue(state, 0);
        if (current == null || !forward) return false;
        if (expected != null) {
            forgetFewSkips(c, key(current));
            if (current.getId() != expected) return false;
        } else if (!internal) {
            noteSkip(c, current);
        }
        boolean onlySaved = PlaybackTransitionGuard.refresh(c);
        List<SongsModel> queue = state.getQueue().getValue();
        int next = rowOf(queue, current) + 1;
        if (next <= 0 || next >= queue.size()) return false;
        boolean shuffled = shuffled(state);
        PhoneList list = state.getPhoneList();
        if (reject(c, queue.get(next), shuffled, list) == null) return false;
        int row = allowedAfter(c, queue, next, shuffled, onlySaved, list);
        if (row < 0) return false;
        SongsModel song = queue.get(row);
        state.updateSongState(
                song.getCoverUri(),
                song.getTitle(),
                song.getSinger(),
                true,
                song.getId(),
                row,
                song.getAlbum());
        SongPlayer.INSTANCE.playSong(song.getUrl(), c);
        return true;
    }

    /** A song that played to its end was not disliked: a few skips before are forgotten. */
    private static void forgetFewSkips(Context c, String track) {
        if (track == null || !prefs(c).contains(SKIPS + track)) return;
        if (skips(c, track) < skipLimit(c)) forgetSkips(c, track);
    }

    private static int rowOf(List<SongsModel> queue, SongsModel song) {
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i) == song) return i;
        }
        return -1;
    }

    /**
     * The first row after [next] that the rules allow. Without one it is the first that only the
     * rules of shuffle leave out, and -1 when there is none of these either.
     */
    private static int allowedAfter(
            Context c, List<SongsModel> queue, int next, boolean shuffled, boolean onlySaved, PhoneList list) {
        int spare = -1;
        for (int i = next + 1; i < Math.min(queue.size(), next - 1 + LOOK_AHEAD); i++) {
            String reason = reject(c, queue.get(i), shuffled, list);
            if (!PlaybackTransitionGuard.playable(queue.get(i), onlySaved)) continue;
            if (reason == null) return i;
            if (spare < 0 && !isStrict(reason)) spare = i;
        }
        return spare;
    }

    // ---- Following the song that plays ----

    /** Looks at the song and its position: sleep timer, rules, chosen start and end. */
    static void tick(Context c, CurrentSongState state) {
        if (sleepAhead != null) followAhead(state);
        sleepTick(c, state);
        if (state == null) return;
        SongsModel song = PlayingSong.inQueue(state, 0);
        String track = song == null ? null : key(song);
        long now = SystemClock.elapsedRealtime();
        if (!Objects.equals(track, lastKey)) {
            if (!begin(c, song, track, now, state.getPhoneList())) return;
        } else if (sleepMode == SLEEP_SONG && !AbLoops.holdsSong()) {
            songEnd.seen(songLeft(c, state), playing(), now);
        }
        if (track != null) keepWithin(state, trim(c, track), now);
    }

    /** Takes note of another song; returns false when it is not to play. */
    private static boolean begin(Context c, SongsModel song, String track, long now, PhoneList list) {
        if (lastKey != null && now - startedAt > 8000) chain = 0;
        boolean ended = endDone || songEnd.reached(now);
        lastKey = track;
        startedAt = now;
        startDone = false;
        endDone = false;
        if (sleepMode == SLEEP_SONG && sleepAhead == null && sleepKey != null && !sleepKey.equals(track)) {
            if (ended || track == null) {
                finishSleep();
                return false;
            }
            // The listener skipped: the music stops at the end of the song chosen now.
            sleepKey = track;
            songEnd.reset();
            SoundFx.master = 1;
        }
        if (track == null) return false;
        // A song that the listener tapped plays, whatever was decided about it before.
        boolean picked = SongPlayer.isPicked(song.getUrl());
        if (!picked && chain < MOST_SKIPS && reject(c, song, false, list) != null) {
            chain++;
            moveOn();
            return false;
        }
        remember(c, song, track);
        return true;
    }

    /** Goes to the next song without counting this as a skip by the listener. */
    private static void moveOn() {
        internal = true;
        try {
            step(true);
        } finally {
            internal = false;
        }
    }

    /** Jumps to the chosen start of a song that has just begun and leaves it at its chosen end. */
    private static void keepWithin(CurrentSongState state, long[] trim, long now) {
        long start = trim[0];
        long end = trim[1];
        if (start <= 0 && end <= 0) return;
        long position = position();
        long duration = duration();
        if (position < 0 || duration <= 0) return;
        if (start > 0 && !startDone) {
            startDone = true;
            boolean before = position < start - 400;
            if (before && now - startedAt < 20000 && start < duration - 2000) seek(start);
        }
        if (end > 0 && !endDone && !AbLoops.holdsSong() && position >= end && position < duration - 700 && playing()) {
            endDone = true;
            if (stopsAfter(state)) {
                PlaybackCommands s = service;
                if (s != null) s.stopAfterCurrentSong();
                else finishSleep();
            } else {
                moveOn();
            }
        }
    }

    /**
     * Returns the next periodic tick delay in milliseconds, or -1 when no active sleep timer or
     * per-track trim needs polling.
     */
    static long nextTickDelayMs(Context c, CurrentSongState state, boolean anyPlaying) {
        if (sleepMode != SLEEP_OFF) {
            long left = sleepLeft();
            long fadeMs = c == null ? 0L : fadeSeconds(c) * 1000L;
            return (left >= 0L && left <= fadeMs + 1500L) ? 500L : 1000L;
        }
        if (!anyPlaying || c == null || state == null) return -1L;
        SongsModel song = PlayingSong.inQueue(state, 0);
        String track = song == null ? null : key(song);
        if (track == null) return -1L;
        long[] trim = trim(c, track);
        return (trim[0] > 0 || trim[1] > 0) ? 500L : -1L;
    }

    // ---- Sources ----

    /** Whether the connection is not a mobile one. */
    static boolean wifi(Context c) {
        return !MeteredNetwork.isMobile(c);
    }

    static String sourceKey(boolean wifi, String kind) {
        return "src_" + (wifi ? "wifi_" : "cell_") + kind;
    }

    static boolean sourceEnabled(Context c, boolean wifi, String kind) {
        return prefs(c).getBoolean(sourceKey(wifi, kind), true);
    }

    /**
     * Whether [song] may play from the source [kind]: the one chosen for the song, or else every
     * source that is switched on for the connection in use.
     */
    static boolean allow(Context c, Object song, String kind) {
        try {
            String pin = pin(c, key(song));
            return pin.isEmpty() ? sourceEnabled(c, wifi(c), kind) : pin.equals(kind);
        } catch (Throwable e) {
            return true;
        }
    }

    /** Starts [song] from the first sources in the order of playback; false when none took it. */
    public static boolean preferred(Context c, String query, SongsModel song, long token) {
        if (c == null) return false;
        boolean direct = allow(c, song, DIRECT);
        boolean engine = allow(c, song, NOTEBURNER);
        if (direct && PlaybackStart.tryResumeParkedDirectSession(c, query, song, token))
            return true;
        if (direct && engine) return PlaybackStart.preferred(c, query, song, token);
        if (!direct || PlaybackStart.isInBackoff(c, query)) return false;
        PlaybackStart.beforeDirectBegin(c, query, song);
        return PlaybackStart.beginAtRestorePoint(c, query, song, token);
    }

    public static boolean noteburner(Context c, String query, SongsModel song, long token) {
        return c != null
                && allow(c, song, NOTEBURNER)
                && ProviderBridge.current().begin(NOTEBURNER, c, query, song, token);
    }

    public static boolean direct(Context c, String query, SongsModel song, long token) {
        if (c == null || !allow(c, song, DIRECT)) return false;
        if (PlaybackStart.tryResumeParkedDirectSession(c, query, song, token)) return true;
        if (PlaybackStart.isInBackoff(c, query)) return false;
        PlaybackStart.beforeDirectBegin(c, query, song);
        return PlaybackStart.beginAtRestorePoint(c, query, song, token);
    }

    /** Adds the look of the lyrics page that the listener chose to [settings]. */
    public static void lyrics(JSONObject settings) {
        try {
            Context c = SoundFx.context();
            if (c == null || settings == null) return;
            SharedPreferences prefs = c.getSharedPreferences("settings_prefs", 0);
            StudioPrefs.migrateSize(prefs);
            settings.put("size", prefs.getInt("spicy_lyrics_size", 100))
                    .put("align", prefs.getInt("spicy_lyrics_align", 0))
                    .put("spacing", prefs.getInt("spicy_lyrics_spacing", 1))
                    .put("dim", prefs.getInt("spicy_lyrics_dim", 1))
                    .put("bold", prefs.getBoolean("spicy_lyrics_bold", true))
                    .put("blur", prefs.getBoolean("spicy_lyrics_blur", true))
                    .put("glow", prefs.getBoolean("spicy_lyrics_glow", true))
                    .put("lift", prefs.getBoolean("spicy_lyrics_lift", true))
                    .put("dots", prefs.getBoolean("spicy_lyrics_dots", true))
                    .put("backing", prefs.getBoolean("spicy_lyrics_backing", true))
                    .put("autoTiming", prefs.getBoolean("spicy_lyrics_auto_timing", true))
                    .put("style", prefs.getString("spicy_lyrics_style", "studio"));
            StudioPrefs.fill(prefs, settings);
        } catch (Throwable ignored) {
        }
    }

    // ---- The sleep timer ----

    /** How long the music fades out before it stops. */
    static int fadeSeconds(Context c) {
        return Math.max(0, prefs(c).getInt("sleep_fade", 20));
    }

    /** Sets the timer to [mode]; [minutes] counts for {@link #SLEEP_TIMER} only. */
    static void sleep(Context c, int mode, int minutes) {
        sleepMode = mode;
        sleepAhead = null;
        SoundFx.master = 1;
        if (mode == SLEEP_TIMER) sleepEnd = SystemClock.elapsedRealtime() + minutes * MINUTE_MS;
        if (mode == SLEEP_SONG) {
            sleepKey = lastKey;
            songEnd.reset();
        }
        if (mode != SLEEP_OFF)
            prefs(c).edit().putInt("sleep_last", mode == SLEEP_SONG ? -1 : minutes).apply();
        SongPlayer.refreshAudioOffload();
        SoundFx.poke();
    }

    /** Stops the music at the end of the song [ahead], which waits further down the queue. */
    static void sleepAfter(SleepTimer.SongAhead ahead) {
        sleepMode = SLEEP_SONG;
        sleepKey = null;
        songEnd.reset();
        sleepAhead = ahead;
        SoundFx.master = 1;
        SongPlayer.refreshAudioOffload();
        SoundFx.poke();
    }

    /** The song further down the queue at whose end the music stops, or null. */
    static SleepTimer.SongAhead sleepAhead() {
        return sleepAhead;
    }

    /** Whether the music stops at the end of the song currently playing in [state]. */
    static boolean stopsAfter(CurrentSongState state) {
        if (sleepMode != SLEEP_SONG) return false;
        SleepTimer.SongAhead ahead = sleepAhead;
        return ahead == null || (state != null && ahead.rowIn(state.getQueue().getValue()) == state.currentRow());
    }

    /**
     * Consumes a pending end-of-song stop when the chosen song finishes playing. Returns true when
     * playback should stop ready to continue with the next song.
     */
    public static boolean consumeSongStop(CurrentSongState state) {
        if (!stopsAfter(state)) return false;
        clearSongStop();
        return true;
    }

    /**
     * Consumes a pending stop-after-song when an automatic advance skipped over the chosen row
     * because it could not play.
     */
    public static boolean consumeSkippedAhead(CurrentSongState state, int fromRow, int toRow) {
        if (sleepMode != SLEEP_SONG || sleepAhead == null || state == null || fromRow < 0) return false;
        int row = sleepAhead.rowIn(state.getQueue().getValue());
        if (row < 0) return false;
        boolean skipped;
        if (toRow < 0) {
            skipped = row > fromRow;
        } else if (toRow > fromRow) {
            skipped = row > fromRow && row < toRow;
        } else {
            skipped = row > fromRow || row < toRow;
        }
        if (!skipped) return false;
        clearSongStop();
        return true;
    }

    private static void clearSongStop() {
        sleepMode = SLEEP_OFF;
        sleepKey = null;
        sleepAhead = null;
        songEnd.reset();
        SoundFx.master = 1;
        SongPlayer.refreshAudioOffload();
        Controls.refreshButtons();
    }

    /**
     * Follows the chosen song through the queue. Once it plays, the timer is the one for the end of
     * the current song. The choice ends when the song has left the queue or the listener went past it.
     */
    private static void followAhead(CurrentSongState state) {
        SleepTimer.SongAhead ahead = sleepAhead;
        if (ahead == null || state == null) return;
        int row = ahead.rowIn(state.getQueue().getValue());
        int current = state.currentRow();
        if (row >= 0 && (current < 0 || row > current || row < current && state.getRepeatList())) return;
        sleepAhead = null;
        if (row >= 0 && row == current) {
            sleepKey = key(state.getQueue().getValue().get(row));
            songEnd.reset();
        } else {
            sleepMode = SLEEP_OFF;
            SongPlayer.refreshAudioOffload();
        }
        Controls.refreshButtons();
    }

    static void sleepAdd(int minutes) {
        if (sleepMode != SLEEP_TIMER) return;
        sleepEnd += minutes * MINUTE_MS;
        SoundFx.master = 1;
    }

    /** The milliseconds until the music stops, or -1 while they are not known. */
    static long sleepLeft() {
        if (sleepMode == SLEEP_TIMER) return Math.max(0, sleepEnd - SystemClock.elapsedRealtime());
        if (sleepMode == SLEEP_SONG) return sleepAhead == null ? songLeft(SoundFx.context(), SongPlayer.INSTANCE.currentState()) : -1;
        return 0;
    }

    /** The milliseconds until the current song ends, or -1 while they are not known, repeated, or looped. */
    private static long songLeft(Context c, CurrentSongState state) {
        if (AbLoops.holdsSong()) return -1;
        if (state != null && state.getReplaysLeft().getValue() > 0) return -1;
        long position = position();
        long duration = duration();
        if (position < 0 || duration <= 0) return -1;
        if (c != null && state != null) {
            SongsModel song = PlayingSong.inQueue(state, 0);
            if (song != null) {
                long end = trim(c, key(song))[1];
                if (end > 0 && end < duration) duration = end;
            }
        }
        return Math.max(0, duration - position);
    }

    /** The volume with [left] milliseconds to go, when the last [fade] of them fade out. */
    static double fadeLevel(long left, long fade) {
        if (fade <= 0 || left >= fade) return 1;
        double share = Math.max(0, left) / (double) fade;
        return share * share;
    }

    private static void sleepTick(Context c, CurrentSongState state) {
        int mode = sleepMode;
        if (mode == SLEEP_OFF) return;
        long left = mode == SLEEP_TIMER
                ? Math.max(0, sleepEnd - SystemClock.elapsedRealtime())
                : (sleepAhead == null ? songLeft(c, state) : -1);
        if (left < 0) return;
        if (mode == SLEEP_SONG && sleepKey == null) sleepKey = lastKey;
        SoundFx.master = fadeLevel(left, fadeSeconds(c) * 1000L);
        if (SleepTimer.endsNow(mode, left, SongPlayer.INSTANCE.playsHere())) finishSleep();
    }

    private static void finishSleep() {
        sleepMode = SLEEP_OFF;
        sleepKey = null;
        pause();
        Runnable fullVolume = () -> {
            if (sleepMode == SLEEP_OFF) SoundFx.master = 1;
        };
        main().postDelayed(fullVolume, 1500);
    }

    /** A time as it is shown, such as 3:07 or 1:02:45. */
    public static String clock(long ms) {
        long seconds = Math.max(0, ms) / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        if (hours == 0) return String.format(Locale.ROOT, "%d:%02d", minutes, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes % 60, seconds % 60);
    }
}
