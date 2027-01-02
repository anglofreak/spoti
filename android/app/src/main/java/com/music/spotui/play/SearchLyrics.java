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

package com.music.spotui.play;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.music.spotui.threads.Workers;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Looks for the search of an opened page in the lyrics saved on this phone, once its results are
 * shown. Anything that takes these results away ends it. Main thread only.
 */
final class SearchLyrics {
    private static final String TAG = "SearchOverlay";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Workers.background("NbPlay-searchlyrics");

    private final Context context;
    private final Runnable arrived;

    /** What {@link #found} is for, or what is looked for now. Read by the worker, which stops once it changes. */
    private volatile String key = "";

    private List<LyricsFound> found = List.of();

    /**
     * @param arrived called when songs were found
     */
    SearchLyrics(Context context, Runnable arrived) {
        this.context = context.getApplicationContext();
        this.arrived = arrived;
    }

    /** The songs found for [query] so far. The first call for it starts to look. */
    List<LyricsFound> of(String query, boolean offline) {
        String wanted = (offline ? "offline:" : "online:") + SearchApi.norm(query);
        if (!wanted.equals(key)) {
            end();
            key = wanted;
            String phrase = SavedLyrics.INSTANCE.phrase(query);
            if (phrase != null) {
                WORKER.execute(() -> look(wanted, phrase, offline));
            }
        }
        return found;
    }

    /** Stops looking and forgets what was found. */
    void end() {
        key = "";
        found = List.of();
    }

    private void look(String wanted, String phrase, boolean offline) {
        try {
            List<LyricsFound> songs =
                    SavedLyrics.INSTANCE.find(context, phrase, offline, () -> wanted.equals(key));
            if (!songs.isEmpty()) {
                MAIN.post(
                        () -> {
                            if (wanted.equals(key)) {
                                found = songs;
                                arrived.run();
                            }
                        });
            }
        } catch (Throwable error) {
            Log.w(TAG, "searching saved lyrics failed: " + error);
        }
    }
}
