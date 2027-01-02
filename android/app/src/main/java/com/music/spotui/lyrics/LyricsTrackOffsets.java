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

package com.music.spotui.lyrics;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Lyrics timing chosen by the listener for one song, in milliseconds. A positive value shows
 * the lyrics later. It is added to the global lyrics offset and to any automatic correction,
 * and is kept per track so that a song whose upload starts later than the catalog version
 * stays in time on every play.
 */
public final class LyricsTrackOffsets {
    private LyricsTrackOffsets() { }

    /** Largest offset the listener can set, in either direction. */
    public static final int LIMIT_MS = 30_000;

    private static final String PREFS = "spicy_lyrics_track_offsets";
    private static final String KEY = "o:";

    /** The settings that hold the offsets, for those that follow their changes. */
    public static SharedPreferences store(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The key for [track]: the catalog track id when it has one, so every form of it matches. */
    private static String key(String track) {
        String id = SpicyCatalog.trackId(track);
        return KEY + (id.isEmpty() ? track : id);
    }

    /**
     * What a song's timing is kept under: its catalog track, or its title and artist when it has
     * none, as with the listener's own files. Empty when nothing is known about the song.
     */
    public static String song(String track, String title, String artist) {
        if (track != null && !track.isEmpty()) return track;
        if (title == null || title.trim().isEmpty()) return "";
        return (title + "|" + (artist == null ? "" : artist)).toLowerCase(Locale.ROOT);
    }

    /** Whether [track] is a song's id in the catalog. */
    public static boolean isCatalogId(String track) {
        return track.length() == 22 && SpicyCatalog.trackId(track).equals(track);
    }

    /** The catalog id of the song that the stored [name] belongs to, or null when it has none. */
    public static String catalogId(String name) {
        if (name == null || !name.startsWith(KEY) || !isCatalogId(name.substring(KEY.length()))) return null;
        return name.substring(KEY.length());
    }

    /** The saved offsets of all songs of the catalog by their ids. */
    public static Map<String, Integer> all(Context context) {
        Map<String, Integer> offsets = new HashMap<>();
        for (Map.Entry<String, ?> entry : store(context).getAll().entrySet()) {
            String id = catalogId(entry.getKey());
            if (id != null && entry.getValue() instanceof Integer) offsets.put(id, (Integer) entry.getValue());
        }
        return offsets;
    }

    /** The saved offset for [track], a value of {@link #song}, or zero. */
    public static int get(Context context, String track) {
        if (context == null || track == null || track.isEmpty()) return 0;
        return store(context).getInt(key(track), 0);
    }

    /** Saves [offsetMs] for [track], a value of {@link #song}; zero removes the entry. Returns the stored value. */
    public static int set(Context context, String track, int offsetMs) {
        if (context == null || track == null || track.isEmpty()) return 0;
        int value = Math.max(-LIMIT_MS, Math.min(LIMIT_MS, offsetMs));
        SharedPreferences.Editor editor = store(context).edit();
        if (value == 0) {
            editor.remove(key(track));
        } else {
            editor.putInt(key(track), value);
        }
        editor.apply();
        return value;
    }
}
