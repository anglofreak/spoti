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

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import com.music.spotui.stream.Lang;
import com.music.spotui.stream.LyricsEmbed;
import com.music.spotui.threads.Workers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import org.json.JSONObject;

/**
 * Lyrics files (TTML) that the listener imports for a song: picking, checking, keeping and removing
 * them, and the line that the lyrics settings show about it.
 */
public final class LyricsImport {
    private static final String TAG = "SpotishitTtml";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Workers.single("Spoti-ttml-import");
    private static final Object CACHE_LOCK = new Object();

    /** The lyrics read last and the file they came from. Guarded by {@link #CACHE_LOCK}. */
    private static String cachedKey = "";
    private static JSONObject cachedData;

    /** What the settings show about the import, and the song it is about. */
    private static volatile String message = "";
    private static volatile String messageTrack = "";
    private static volatile boolean busy;

    private LyricsImport() {}

    /** Whether the song called {@code name} is one of the catalog, whose id is its name. */
    private static boolean inCatalog(String name) {
        return name != null && name.matches("[A-Za-z0-9]{22}");
    }

    /**
     * What the lyrics file of a song is kept under: the catalog id in {@code track}, or the title and
     * artist of a song without one, such as a file of the listener or an upload. Empty when neither is known.
     */
    static String name(String track, String title, String artist) {
        return inCatalog(track) ? track : LyricsTrackOffsets.song("", title, artist);
    }

    private static String name(SpicyLyrics view) {
        return name(view.track(), view.title(), view.artist());
    }

    /** The lyrics file of the song called {@code name} (see {@link #name}), or null when nothing is known about the song. */
    public static File file(Context context, String name) {
        if (name == null || name.isEmpty()) return null;
        File folder = new File(context.getFilesDir(), "lyrics-import");
        return new File(folder, (inCatalog(name) ? name : "song-" + hash(name)) + ".ttml");
    }

    private static String hash(String name) {
        try {
            StringBuilder text = new StringBuilder();
            for (byte value : MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8))) {
                text.append(String.format(Locale.ROOT, "%02x", value));
            }
            return text.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    public static String raw(Context context, String id) {
        File file = file(context, id);
        if (file == null || !file.isFile()) return null;
        try {
            return new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8);
        } catch (Throwable error) {
            return null;
        }
    }

    public static JSONObject parsed(Context context, String id) {
        File file = file(context, id);
        if (file == null || !file.isFile()) return null;
        String key = id + ":" + file.length() + ":" + file.lastModified();
        synchronized (CACHE_LOCK) {
            if (key.equals(cachedKey) && cachedData != null) return copy(cachedData);
        }
        try {
            JSONObject data = TtmlLyrics.parse(raw(context, id)).data;
            data.put("trackId", inCatalog(id) ? id : "").put("imported", true);
            cache(key, data);
            return copy(data);
        } catch (Throwable error) {
            Log.w(TAG, "imported TTML unreadable " + error.getClass().getSimpleName());
            return null;
        }
    }

    private static void cache(String key, JSONObject data) {
        synchronized (CACHE_LOCK) {
            cachedKey = key;
            cachedData = data;
        }
    }

    private static JSONObject copy(JSONObject data) {
        try {
            return new JSONObject(data.toString());
        } catch (Throwable error) {
            return data;
        }
    }

    private static SpicyLyrics view(Object bridge) {
        return ((SpicyLyrics.Bridge) bridge).owner();
    }

    private static Activity activity(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private static void status(String id, String text) {
        messageTrack = id == null ? "" : id;
        message = text;
    }

    private static void reload(Object bridge) {
        try {
            SpicyData.retry();
            ((SpicyLyrics.Bridge) bridge).action("retry", 0d);
        } catch (Throwable error) {
            Log.w(TAG, "lyrics reload failed " + error.getClass().getSimpleName());
        }
    }

    /** The state of the import for the song of the lyrics view, as the JSON text its page reads. */
    public static String status(Object bridge) {
        try {
            SpicyLyrics view = view(bridge);
            String id = name(view);
            String title = view.title();
            String name = Lang.name(title);
            Context context = view.getContext();
            boolean available = !id.isEmpty();
            boolean imported = available && file(context, id).isFile();
            String text = id.equals(messageTrack) && !message.isEmpty() ? message
                    : !available ? "Choose a track to see its lyrics"
                    : imported ? "Using your TTML for " + name
                            + (inCatalog(id) ? ". It's also saved inside downloads of this track." : "")
                    : "Import a .ttml file for " + name + ". It has to match this exact track.";
            return new JSONObject()
                    .put("track", id)
                    .put("title", title)
                    .put("available", available)
                    .put("imported", imported)
                    .put("busy", busy)
                    .put("message", text)
                    .toString();
        } catch (Throwable error) {
            return "{\"imported\":false,\"busy\":false,\"message\":\"Lyrics import is unavailable.\"}";
        }
    }

    /** Asks for a file and imports it for the song of the lyrics view. */
    public static void pick(Object bridge) {
        MAIN.post(() -> openPicker(bridge));
    }

    private static void openPicker(Object bridge) {
        String id = "";
        try {
            SpicyLyrics view = view(bridge);
            id = name(view);
            if (id.isEmpty()) return;
            long duration = PlayingTrack.displayedDuration(view.title(), view.artist());
            Song song = new Song(id, view.title(), duration);
            Activity activity = activity(view.getContext());
            if (!(activity instanceof ComponentActivity)) {
                status(id, "Open the lyrics screen from Spoti to import a file.");
                return;
            }
            openPicker((ComponentActivity) activity, bridge, song);
            status(id, "Choose a .ttml file…");
        } catch (Throwable error) {
            Log.w(TAG, "file picker unavailable " + error.getClass().getSimpleName());
            status(id, "Couldn't open the file picker.");
        }
    }

    private static void openPicker(ComponentActivity activity, Object bridge, Song song) {
        @SuppressWarnings("unchecked")
        ActivityResultLauncher<String[]>[] launcher = new ActivityResultLauncher[1];
        launcher[0] = activity.getActivityResultRegistry().register(
                "spotishit-ttml-" + System.nanoTime(),
                new ActivityResultContracts.OpenDocument(),
                file -> {
                    try {
                        if (launcher[0] != null) launcher[0].unregister();
                    } catch (Throwable ignored) {
                    }
                    received(activity.getApplicationContext(), bridge, song, file);
                });
        launcher[0].launch(new String[] {"*/*"});
    }

    /** The song that a file is imported for. */
    private static final class Song {
        final String id;
        final String title;
        final long duration;

        Song(String id, String title, long duration) {
            this.id = id;
            this.title = title;
            this.duration = duration;
        }
    }

    private static void received(Context context, Object bridge, Song song, Uri file) {
        if (file == null) {
            status(song.id, "Import canceled.");
            return;
        }
        busy = true;
        status(song.id, "Checking your TTML…");
        WORK.execute(() -> {
            try {
                keep(context, song, file);
                MAIN.post(() -> reload(bridge));
                if (inCatalog(song.id)) LyricsEmbed.refresh(context, song.id);
            } catch (IOException error) {
                String reason = error.getMessage();
                status(song.id, reason == null ? "Couldn't import that file." : reason);
            } catch (Throwable error) {
                Log.w(TAG, "import failed " + error.getClass().getSimpleName());
                status(song.id, "Couldn't import that file.");
            } finally {
                busy = false;
            }
        });
    }

    /** Checks the file against the song and keeps a copy. The message of an exception is shown to the listener. */
    private static void keep(Context context, Song song, Uri file) throws IOException {
        String xml = LyricsText.decode(read(context, file));
        TtmlLyrics.Parsed parsed = TtmlLyrics.verify(inCatalog(song.id) ? song.id : "", song.duration, xml);
        write(file(context, song.id), xml);
        cache("", null);
        String mode = parsed.data.optString("mode");
        String kind = mode.equals("Syllable") ? "word-synced"
                : mode.equals("Line") ? "line-synced"
                : "unsynced";
        boolean idMatched = parsed.spotifyIds.contains(song.id);
        status(song.id, "Using your TTML for " + Lang.name(song.title)
                + " (" + parsed.lines + " " + kind + " lines)"
                + (idMatched ? ", Spotify ID matched." : "."));
        Log.i(TAG, "imported TTML track=" + song.id
                + " mode=" + mode + " lines=" + parsed.lines + " idMatched=" + idMatched);
    }

    private static byte[] read(Context context, Uri file) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(file);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("Couldn't open that file.");
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > TtmlLyrics.MAX_CHARS) {
                    throw new IOException("That file is too large to be lyrics.");
                }
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static void write(File target, String text) throws IOException {
        File folder = target.getParentFile();
        if (folder != null && !folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Storage unavailable.");
        }
        AtomicFile file = new AtomicFile(target);
        FileOutputStream output = file.startWrite();
        try {
            output.write(text.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (IOException error) {
            file.failWrite(output);
            throw error;
        }
    }

    /** Deletes the imported file of the song, so that its lyrics are looked up as usual again. */
    public static void remove(Object bridge) {
        MAIN.post(() -> {
            try {
                SpicyLyrics view = view(bridge);
                String id = name(view);
                Context context = view.getContext().getApplicationContext();
                File file = file(context, id);
                if (file == null || !file.isFile()) {
                    status(id, "There's no imported TTML for this track.");
                    return;
                }
                new AtomicFile(file).delete();
                cache("", null);
                status(id, "Removed your TTML. Spoti is using its normal lyric sources again.");
                reload(bridge);
                if (inCatalog(id)) LyricsEmbed.refresh(context, id);
            } catch (Throwable error) {
                Log.w(TAG, "remove failed " + error.getClass().getSimpleName());
            }
        });
    }
}
