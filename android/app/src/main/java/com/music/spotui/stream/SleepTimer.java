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
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import java.util.List;

/**
 * The sleep timer as the queue's Timer button uses it: stop the music after a number of minutes
 * or at the end of the current song or of a later one in the queue, with the fade-out set under
 * Settings. A thin public view of the timer kept by {@link Tune}.
 */
public final class SleepTimer {
    public static final int OFF = Tune.SLEEP_OFF, MINUTES = Tune.SLEEP_TIMER, END_OF_SONG = Tune.SLEEP_SONG;

    private SleepTimer() { }

    /** {@link #OFF}, {@link #MINUTES} or {@link #END_OF_SONG}. */
    public static int mode() { return Tune.sleepMode; }

    /** Milliseconds until the music stops, or -1 when unknown (end of song before it is measured). */
    public static long remainingMs() { return Tune.sleepMode == Tune.SLEEP_OFF ? 0 : Tune.sleepLeft(); }

    /** Stops the music after [minutes]. */
    public static void start(Context c, int minutes) {
        Tune.sleep(c.getApplicationContext(), Tune.SLEEP_TIMER, Math.max(1, minutes));
        Controls.refreshButtons();
    }

    /** Stops the music when the current song ends. */
    public static void endOfSong(Context c) {
        Tune.sleep(c.getApplicationContext(), Tune.SLEEP_SONG, 0);
        Controls.refreshButtons();
    }

    /** Stops the music when [song], the current one or one that waits in the queue of [state], ends. */
    public static void afterSong(Context c, CurrentSongState state, SongsModel song) {
        int row = rowAhead(state, song);
        if (row < 0) return;
        if (row == state.currentRow()) {
            endOfSong(c);
            return;
        }
        Tune.sleepAfter(new SongAhead(state.getQueue().getValue(), row));
        Controls.refreshButtons();
    }

    /** Whether the music stops when [song], the current one or one that waits in the queue, ends. */
    public static boolean isAfterSong(CurrentSongState state, SongsModel song) {
        if (Tune.sleepMode != Tune.SLEEP_SONG) return false;
        int row = rowAhead(state, song);
        SongAhead ahead = Tune.sleepAhead();
        return row >= 0 && row == (ahead == null ? state.currentRow() : ahead.rowIn(state.getQueue().getValue()));
    }

    /** The row of [song] in the queue of [state], from the current one on, or -1 when it does not wait there. */
    public static int rowAhead(CurrentSongState state, SongsModel song) {
        List<SongsModel> queue = state.getQueue().getValue();
        int current = state.currentRow();
        if (current < 0) return -1;
        for (int i = current; i < queue.size(); i++) if (queue.get(i) == song) return i;
        for (int i = current; i < queue.size(); i++) if (queue.get(i).getId() == song.getId()) return i;
        return -1;
    }

    /** The song further down the queue of [state] at whose end the music stops, or null. */
    public static SongsModel songAhead(CurrentSongState state) {
        SongAhead ahead = Tune.sleepMode == Tune.SLEEP_SONG ? Tune.sleepAhead() : null;
        if (ahead == null) return null;
        List<SongsModel> queue = state.getQueue().getValue();
        int row = ahead.rowIn(queue);
        return row < 0 ? null : queue.get(row);
    }

    /** The title of the song further down the queue at whose end the music stops, or null when it is the current one. */
    public static String titleAhead() {
        SongAhead ahead = Tune.sleepAhead();
        return ahead == null ? null : ahead.song.getTitle();
    }

    /** Turns the timer off. */
    public static void off(Context c) {
        Tune.sleep(c.getApplicationContext(), Tune.SLEEP_OFF, 0);
        Controls.refreshButtons();
    }

    /** Adds [minutes] to a running timer. */
    public static void extend(int minutes) { Tune.sleepAdd(minutes); }

    /** The last duration chosen, in minutes (30 when none). */
    public static int lastMinutes(Context c) {
        int last = Tune.prefs(c).getInt("sleep_last", 30);
        return last > 0 ? last : 30;
    }

    /**
     * One row of the queue, followed while the queue changes. The queue replaces the entry of a song
     * by a copy when a cover or a length is found, so the row is found again by the id of the song.
     * When one of several rows with this song is removed, that counts as the chosen one leaving.
     */
    static final class SongAhead {
        private SongsModel song;
        private List<SongsModel> queue;
        private int row;
        private int copies;

        SongAhead(List<SongsModel> queue, int row) {
            this.queue = queue;
            this.row = row;
            song = queue.get(row);
            copies = copiesIn(queue);
        }

        /** The row of the song in [now], or -1 when it has left the queue. */
        int rowIn(List<SongsModel> now) {
            if (row < 0 || now == queue) return row;
            int copiesNow = copiesIn(now);
            int found = -1;
            for (int i = 0; i < now.size() && found < 0; i++) if (now.get(i) == song) found = i;
            if (found < 0 && copiesNow >= copies) found = nearest(now);
            queue = now;
            copies = copiesNow;
            row = found;
            if (found >= 0) song = now.get(found);
            return found;
        }

        /** Whether [other] is this entry or another entry of the same song. */
        boolean isSong(SongsModel other) { return other != null && other.getId() == song.getId(); }

        private int nearest(List<SongsModel> now) {
            int best = -1;
            for (int i = 0; i < now.size(); i++) {
                if (isSong(now.get(i)) && (best < 0 || Math.abs(i - row) < Math.abs(best - row))) best = i;
            }
            return best;
        }

        private int copiesIn(List<SongsModel> songs) {
            int count = 0;
            for (SongsModel each : songs) if (isSong(each)) count++;
            return count;
        }
    }

    /**
     * Tells a song that played to its end from one the listener skipped, for {@link #END_OF_SONG}.
     * A blend starts the next song some seconds before the end, so the last 15 seconds count as it.
     */
    static final class SongEnd {
        private static final long NEAR_MS = 15_000, RECENT_MS = 3_000;
        private boolean near;
        private long nearAt;

        /** Notes the time left in the song, -1 when its length is unknown; called about once a second. */
        void seen(long leftMs, boolean playing, long now) {
            if (leftMs < 0 ? playing : leftMs <= NEAR_MS) { near = true; nearAt = now; }
        }

        /** Whether the song was at its end just before [now]. */
        boolean reached(long now) { return near && now - nearAt <= RECENT_MS; }

        void reset() { near = false; }
    }

    /**
     * Whether the music stops now, with [left] milliseconds to go. The app's own player stops exactly
     * at the end of a song, where the next one would follow. A player elsewhere starts the next song
     * by itself, so it is paused shortly before that.
     */
    static boolean endsNow(int mode, long left, boolean playsHere) {
        if (mode == MINUTES) return left <= 0;
        return mode == END_OF_SONG && !playsHere && left <= 650;
    }

    /** A clock text such as 12:05 for [ms]. */
    public static String clock(long ms) { return Tune.clock(ms); }
}
