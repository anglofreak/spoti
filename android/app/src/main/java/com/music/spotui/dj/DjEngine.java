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

package com.music.spotui.dj;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.music.spotui.data.api.ProfileCache;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.data.preferences.HistoryEntry;
import com.music.spotui.data.preferences.ListeningHistoryPrefKt;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.library.AiArtists;
import com.music.spotui.library.Offered;
import com.music.spotui.play.LocalShuffle;
import com.music.spotui.play.Reason;
import com.music.spotui.stream.Lang;
import com.music.spotui.stream.PlaybackQueue;
import com.music.spotui.threads.Workers;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class DjEngine {
    static final String TAG = DjSource.TAG;
    private static final long HOUR = DjTaste.HOUR;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static DjEngine instance;

    interface Listener {
        void changed();
    }

    static final class Planned {
        final DjPlanner.Pick pick;
        final int segment;
        final boolean segmentStart;
        String line = "";
        String reasonForTalk = "";
        String caption = "";
        volatile int voiceState;
        int voiceVersion = -1;
        File voice;

        Planned(DjPlanner.Pick pick, int segment, boolean segmentStart) {
            this.pick = pick;
            this.segment = segment;
            this.segmentStart = segmentStart;
        }
    }

    final Context context;
    final DjSettings settings;
    final DjStore store;
    final Map<String, DjTrack> catalog = new ConcurrentHashMap<String, DjTrack>();
    final Map<String, DjFeatures> features = new ConcurrentHashMap<String, DjFeatures>();
    final Map<String, DjPlanner.Candidate> pool = new ConcurrentHashMap<String, DjPlanner.Candidate>();
    final Set<String> liked = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    final DjGraph graph = new DjGraph();
    final DjBandit bandit = new DjBandit(DjPlanner.LANES * (DjTaste.PARTS + 1));
    final List<DjThumb> thumbs = new java.util.concurrent.CopyOnWriteArrayList<DjThumb>();
    volatile boolean talking;
    private volatile String talkSkippedSid = "";
    final Random random = new Random();
    private final ExecutorService work = Workers.single("SpotishitDJ", Thread.NORM_PRIORITY - 1);
    private final ExecutorService net = Workers.single("SpotishitDJ-net", Thread.NORM_PRIORITY - 1);
    private final ExecutorService ai = Workers.single("SpotishitDJ-ai", Thread.NORM_PRIORITY - 1);
    private final ExecutorService voiceExec = Workers.single("SpotishitDJ-voice", Thread.NORM_PRIORITY - 1);
    private volatile int voiceVersion;
    private int skipStreak;
    private long listenStart;
    private Planned awaitingVoice;
    private boolean pivoting;
    private final Set<Integer> dealt = Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());
    private final List<Listener> listeners = new ArrayList<Listener>();
    private final AtomicInteger generation = new AtomicInteger();

    volatile boolean loaded;
    volatile boolean active;
    volatile boolean starting;
    volatile String status = "Ready";
    volatile String caption = "";
    volatile String error = "";
    DjMood mood = DjMood.preset("For you");
    DjPlanner.Session session = new DjPlanner.Session();
    final List<Planned> plan = Collections.synchronizedList(new ArrayList<Planned>());
    private volatile DjTaste taste;
    private long tasteAt;
    private volatile Planned current;
    private long currentStart;
    private int segments;
    private String previousShuffle;
    private long lastTagRun;
    private long lastRefresh;
    private volatile boolean refilling;
    /** The song of the plan whose listening was recorded when a song added by hand followed it. */
    private Planned finished;
    private String lastCurateKey = "";

    static synchronized DjEngine get(Context context) {
        if (instance == null) {
            instance = new DjEngine(context.getApplicationContext());
        }
        return instance;
    }

    static DjEngine peek() {
        return instance;
    }

    private DjEngine(Context context) {
        this.context = context;
        this.settings = new DjSettings(context);
        this.store = new DjStore(context);
        DjMood saved = DjMood.parse(settings.moodLine());
        if (saved != null) {
            mood = saved;
        }
    }

    void listen(Listener l, boolean add) {
        synchronized (listeners) {
            if (add) {
                if (!listeners.contains(l)) {
                    listeners.add(l);
                }
            } else {
                listeners.remove(l);
            }
        }
    }

    void changed() {
        MAIN.post(() -> {
            DjMini.setLive(active);
            DjWidgetBridge.engineChanged();
            List<Listener> copy;
            synchronized (listeners) {
                copy = new ArrayList<Listener>(listeners);
            }
            for (Listener l : copy) {
                try {
                    l.changed();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void status(String text) {
        status = text;
        changed();
    }

    private void load() {
        if (loaded) {
            return;
        }
        catalog.putAll(store.catalog());
        features.putAll(store.features());
        liked.addAll(store.sidSet("liked.txt"));
        graph.load(DjStore.read(store.file("graph.tsv")));
        Properties p = store.props("state.properties");
        bandit.load(p.getProperty("bandit"), DjTaste.PARTS + 1);
        for (String line : DjStore.read(store.file("thumbs.tsv"))) {
            DjThumb th = DjThumb.parse(line);
            if (th != null) {
                thumbs.add(th);
            }
        }
        for (String line : DjStore.read(store.file("pool.tsv"))) {
            String[] parts = line.split("\t", -1);
            if (parts.length < 5) {
                continue;
            }
            DjTrack t = catalog.get(parts[0]);
            if (t == null) {
                continue;
            }
            DjPlanner.Candidate c = new DjPlanner.Candidate(t);
            try {
                c.sources = Integer.parseInt(parts[1]);
                c.sourceRank = Double.parseDouble(parts[2]);
            } catch (NumberFormatException ignored) {
            }
            c.seedLead = parts[3];
            c.aiReason = parts[4];
            pool.put(t.sid, c);
        }
        loaded = true;
        store.removeOldLists();
    }

    private void saveAll() {
        store.saveCatalog(catalog);
        store.saveFeatures(features);
        store.saveSidSet("liked.txt", liked);
        DjStore.write(store.file("graph.tsv"), graph.lines());
        List<String> lines = new ArrayList<String>();
        for (DjPlanner.Candidate c : pool.values()) {
            lines.add(c.track.sid + "\t" + c.sources + "\t" + Math.round(c.sourceRank * 1000) / 1000.0
                    + "\t" + c.seedLead.replace('\t', ' ') + "\t" + c.aiReason.replace('\t', ' '));
        }
        DjStore.write(store.file("pool.tsv"), lines);
        saveState();
    }

    private void saveState() {
        Properties p = store.props("state.properties");
        p.setProperty("bandit", bandit.line());
        p.setProperty("likedAt", String.valueOf(likedAt));
        p.setProperty("refreshAt", String.valueOf(lastRefresh));
        store.saveProps("state.properties", p);
    }

    private long likedAt = -1;

    private long likedAt() {
        if (likedAt < 0) {
            try {
                likedAt = Long.parseLong(store.props("state.properties").getProperty("likedAt", "0"));
                lastRefresh = Long.parseLong(store.props("state.properties").getProperty("refreshAt", "0"));
            } catch (NumberFormatException error) {
                likedAt = 0;
            }
        }
        return likedAt;
    }

    /**
     * Loads the stored listening model on the engine's worker thread and returns a current taste
     * snapshot for playlist building. Returns null when the model cannot be loaded in time.
     */
    DjTaste tasteForPlaylist(long timeoutMs) {
        try {
            return work.submit(() -> {
                load();
                return taste(false);
            }).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable error) {
            return null;
        }
    }

    /** Stored audio features for [sid], or null when the DJ has not described the track yet. */
    DjFeatures featuresOf(String sid) {
        return features.get(sid);
    }

    DjTaste taste(boolean fresh) {
        long now = System.currentTimeMillis();
        DjTaste t = taste;
        if (t == null || fresh || now - tasteAt > 120000) {
            Map<String, DjTrack> view = new HashMap<String, DjTrack>(catalog);
            t = new DjTaste(
                    now,
                    TimeZone.getDefault(),
                    store.plays(),
                    new HashSet<String>(liked),
                    view,
                    new HashMap<String, DjFeatures>(features),
                    graph,
                    new ArrayList<DjThumb>(thumbs));
            for (Map.Entry<String, DjTrack> e : view.entrySet()) {
                catalog.putIfAbsent(e.getKey(), e.getValue());
            }
            taste = t;
            tasteAt = now;
        }
        return t;
    }

    private DjPlanner.Candidate candidate(DjTrack t, int source, double rank, String seed) {
        if (t == null || !t.usable()) {
            return null;
        }
        if (!settings.explicitOk() && t.explicit) {
            return null;
        }
        DjTrack merged = t.merge(catalog.get(t.sid));
        catalog.put(t.sid, merged);
        DjPlanner.Candidate c = pool.get(t.sid);
        if (c == null) {
            c = new DjPlanner.Candidate(merged);
            pool.put(t.sid, c);
        } else if (c.track.cover.isEmpty() && !merged.cover.isEmpty()) {
            // Upgrade an earlier history-only candidate once artwork metadata arrives.
            DjPlanner.Candidate upgraded = new DjPlanner.Candidate(merged);
            upgraded.sources = c.sources;
            upgraded.sourceRank = c.sourceRank;
            upgraded.seedLead = c.seedLead;
            upgraded.aiReason = c.aiReason;
            c = upgraded;
            pool.put(t.sid, c);
        }
        c.sources |= source;
        c.sourceRank = Math.max(c.sourceRank, rank);
        if (seed != null && seed.length() > 0 && c.seedLead.length() == 0) {
            c.seedLead = seed;
        }
        return c;
    }

    /** Updates a catalog and pool track when artwork is resolved asynchronously. */
    public static void updateCoverForSid(String sid, String coverUrl) {
        if (!DjTrack.valid(sid) || coverUrl == null || coverUrl.trim().isEmpty()) {
            return;
        }
        DjEngine eng = instance;
        if (eng == null) {
            return;
        }
        String cleanCover = DjTrack.clean(coverUrl);
        if (cleanCover.isEmpty()) {
            return;
        }
        DjTrack existing = eng.catalog.get(sid);
        if (existing != null && existing.cover.isEmpty()) {
            DjTrack upgraded = new DjTrack(
                    existing.sid,
                    existing.title,
                    existing.artist,
                    existing.album,
                    cleanCover,
                    existing.durMs,
                    existing.explicit);
            eng.catalog.put(sid, upgraded);
            DjPlanner.Candidate pooled = eng.pool.get(sid);
            if (pooled != null && pooled.track.cover.isEmpty()) {
                DjPlanner.Candidate next = new DjPlanner.Candidate(upgraded);
                next.sources = pooled.sources;
                next.sourceRank = pooled.sourceRank;
                next.seedLead = pooled.seedLead;
                next.aiReason = pooled.aiReason;
                eng.pool.put(sid, next);
            }
        }
    }

    /** Returns the latest catalog entry for [track], preferring any newly merged cover URL. */
    DjTrack latestTrack(DjTrack track) {
        if (track == null) {
            return null;
        }
        DjTrack known = catalog.get(track.sid);
        return known != null ? known.merge(track) : track;
    }

    private void seedLocal() {
        // Seed artwork from downloaded tracks and listening history so history-only DJ picks carry covers.
        Map<String, String> localCoversByTitle = new HashMap<String, String>();
        Map<Integer, String> localCoversById = new HashMap<Integer, String>();
        try {
            for (SongsModel song : DownloadCacheKt.getDownloadedSongs(context)) {
                DjTrack dt = DjSource.fromModel(song);
                if (dt != null && !dt.cover.isEmpty()) {
                    catalog.put(dt.sid, dt.merge(catalog.get(dt.sid)));
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            for (HistoryEntry played : ListeningHistoryPrefKt.getListeningHistory(context)) {
                String img = played.getImage();
                if (img.isEmpty()) {
                    continue;
                }
                if (played.getSongId() != 0) {
                    localCoversById.putIfAbsent(played.getSongId(), img);
                }
                String key = (played.getTitle() + "|" + DjTrack.leadOf(played.getSinger())).toLowerCase(Locale.ROOT);
                localCoversByTitle.putIfAbsent(key, img);
            }
        } catch (Throwable ignored) {
        }
        for (DjPlay p : store.plays()) {
            if (DjTrack.valid(p.sid)) {
                DjTrack known = catalog.get(p.sid);
                DjTrack base = known != null ? known : p.track();
                if (base.cover.isEmpty()) {
                    String found = localCoversById.get(DjSource.stableId(p.sid));
                    if (found == null || found.isEmpty()) {
                        String key = (base.title + "|" + base.lead()).toLowerCase(Locale.ROOT);
                        found = localCoversByTitle.get(key);
                    }
                    if (found != null && !found.isEmpty()) {
                        base = new DjTrack(base.sid, base.title, base.artist, base.album, found, base.durMs, base.explicit);
                    }
                }
                candidate(base, DjPlanner.SRC_HISTORY, 0.4, "");
            }
        }
        for (String sid : liked) {
            DjTrack t = catalog.get(sid);
            if (t != null) {
                candidate(t, DjPlanner.SRC_LIKED, 0.5, "");
            }
        }
    }

    private boolean fresh(String name, long maxAge) {
        File f = store.file(name);
        return f.isFile() && Math.abs(System.currentTimeMillis() - f.lastModified()) < maxAge;
    }

    private List<DjTrack> cached(String name) {
        List<DjTrack> out = new ArrayList<DjTrack>();
        for (String line : DjStore.read(store.file(name))) {
            DjTrack t = DjTrack.parse(line);
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }

    private void cache(String name, List<DjTrack> tracks) {
        List<String> lines = new ArrayList<String>();
        for (DjTrack t : tracks) {
            lines.add(t.line());
        }
        DjStore.write(store.file(name), lines);
    }

    private static String safe(String key) {
        StringBuilder out = new StringBuilder();
        for (char c : key.toCharArray()) {
            out.append(Character.isLetterOrDigit(c) ? c : '_');
        }
        String s = out.toString();
        return s.length() > 60 ? s.substring(0, 60) : s;
    }

    private void refreshLiked(boolean force) {
        if (!force && Math.abs(System.currentTimeMillis() - likedAt()) < 12 * HOUR && !liked.isEmpty()) {
            return;
        }
        List<DjTrack> list = DjSource.liked(context);
        if (list.isEmpty()) {
            return;
        }
        liked.clear();
        int i = 0;
        for (DjTrack t : list) {
            liked.add(t.sid);
            candidate(t, DjPlanner.SRC_LIKED, 1.0 - Math.min(0.8, i++ / 1500.0), "");
        }
        likedAt = System.currentTimeMillis();
    }

    private void radio(String seedSid, String seedLead, boolean allowNetwork) {
        String name = "radio_" + seedSid + ".tsv";
        List<DjTrack> list;
        if (fresh(name, 48 * HOUR)) {
            list = cached(name);
        } else if (allowNetwork) {
            list = DjSource.radio(context, seedSid);
            if (!list.isEmpty()) {
                cache(name, list);
            }
        } else {
            return;
        }
        int n = Math.max(1, list.size());
        for (int i = 0; i < list.size(); i++) {
            DjTrack t = list.get(i);
            double rank = 1.0 - (double) i / n;
            candidate(t, DjPlanner.SRC_RADIO, rank, seedLead);
            graph.add(seedLead, t.lead(), 0.9 * (0.4 + 0.6 * rank));
        }
    }

    private void artistTop(DjTaste.Stat artist, boolean allowNetwork) {
        String display = artist.display.length() > 0 ? artist.display : artist.key;
        String name = "artist_" + safe(artist.key) + ".tsv";
        List<DjTrack> list;
        if (fresh(name, 72 * HOUR)) {
            list = cached(name);
        } else if (allowNetwork) {
            list = DjSource.artistTop(context, display);
            if (!list.isEmpty()) {
                cache(name, list);
            }
        } else {
            return;
        }
        int n = Math.max(1, list.size());
        for (int i = 0; i < list.size(); i++) {
            DjTrack t = list.get(i);
            candidate(t, DjPlanner.SRC_ARTIST, 1.0 - (double) i / n, artist.key);
            for (String other : t.artists()) {
                graph.add(artist.key, other, 0.4);
            }
        }
    }

    private void playlists(boolean allowNetwork) {
        if (!allowNetwork && !fresh("playlists.tsv", 24 * HOUR)) {
            return;
        }
        List<String> ids;
        if (fresh("playlists.tsv", 24 * HOUR)) {
            ids = DjStore.read(store.file("playlists.tsv"));
        } else {
            ids = new ArrayList<String>();
            for (DjSource.Playlist p : DjSource.playlists(context)) {
                ids.add(p.id);
                if (ids.size() >= 8) {
                    break;
                }
            }
            if (ids.isEmpty()) {
                return;
            }
            DjStore.write(store.file("playlists.tsv"), ids);
        }
        for (String id : ids) {
            String name = "playlist_" + safe(id) + ".tsv";
            List<DjTrack> list;
            if (fresh(name, 24 * HOUR)) {
                list = cached(name);
            } else if (allowNetwork) {
                list = DjSource.playlist(context, id, 150);
                if (!list.isEmpty()) {
                    cache(name, list);
                }
            } else {
                continue;
            }
            String previous = null;
            for (DjTrack t : list) {
                candidate(t, DjPlanner.SRC_PLAYLIST, 0.5, "");
                if (previous != null) {
                    graph.add(previous, t.lead(), 0.25);
                }
                previous = t.lead();
            }
        }
    }

    private void refreshSources(boolean allowNetwork, boolean quick) {
        DjTaste t = taste(true);
        List<String> seeds = new ArrayList<String>();
        Map<String, String> seedLead = new HashMap<String, String>();
        DjTrack now = nowPlaying();
        if (now != null) {
            seeds.add(now.sid);
            seedLead.put(now.sid, now.lead());
        }
        for (DjTaste.Stat s : t.topTracks(true, 6)) {
            DjTrack track = catalog.get(s.key);
            if (track != null && !seeds.contains(s.key)) {
                seeds.add(s.key);
                seedLead.put(s.key, track.lead());
            }
        }
        for (DjTaste.Stat s : t.topTracks(false, 10)) {
            DjTrack track = catalog.get(s.key);
            if (track != null && !seeds.contains(s.key) && random.nextDouble() < 0.6) {
                seeds.add(s.key);
                seedLead.put(s.key, track.lead());
            }
        }
        List<String> likedList = new ArrayList<String>(liked);
        Collections.shuffle(likedList, random);
        for (String sid : likedList.subList(0, Math.min(3, likedList.size()))) {
            DjTrack track = catalog.get(sid);
            if (track != null && !seeds.contains(sid)) {
                seeds.add(sid);
                seedLead.put(sid, track.lead());
            }
        }
        int fetched = 0;
        for (String seed : seeds) {
            boolean network = allowNetwork && fetched < (quick ? 2 : 7) && !fresh("radio_" + seed + ".tsv", 48 * HOUR);
            radio(seed, seedLead.get(seed), network);
            if (network) {
                fetched++;
            }
        }
        List<DjTaste.Stat> artists = new ArrayList<DjTaste.Stat>(t.topArtists(true, 4));
        for (DjTaste.Stat a : t.topArtists(false, 6)) {
            if (!artists.contains(a)) {
                artists.add(a);
            }
        }
        int artistFetched = 0;
        for (DjTaste.Stat a : artists) {
            boolean network = allowNetwork && !quick && artistFetched < 6;
            artistTop(a, network);
            if (network) {
                artistFetched++;
            }
        }
        if (!quick) {
            playlists(allowNetwork);
        }
        trimPool();
        taste = null;
    }

    private void trimPool() {
        if (pool.size() <= 4000) {
            return;
        }
        DjTaste t = taste(false);
        List<DjPlanner.Candidate> list = new ArrayList<DjPlanner.Candidate>(pool.values());
        Collections.sort(list, (a, b) -> Double.compare(keepScore(t, b), keepScore(t, a)));
        for (int i = 3500; i < list.size(); i++) {
            pool.remove(list.get(i).track.sid);
        }
    }

    private static double keepScore(DjTaste t, DjPlanner.Candidate c) {
        return ((c.sources & (DjPlanner.SRC_LIKED | DjPlanner.SRC_HISTORY)) != 0 ? 2 : 0) + ((c.sources & DjPlanner.SRC_AI) != 0 ? 1.5 : 0)
                + c.sourceRank + t.discoveryScore(c.track.lead()) + Math.max(0, t.artistAffinity(c.track.lead()));
    }

    private void tagFeatures(int maxBatches) {
        DjLlm llm = new DjLlm(settings);
        if (!llm.usable()) {
            return;
        }
        DjTaste t = taste(false);
        List<DjTrack> want = new ArrayList<DjTrack>();
        Set<String> added = new HashSet<String>();
        List<Planned> upcoming;
        synchronized (plan) {
            upcoming = new ArrayList<Planned>(plan);
        }
        for (Planned p : upcoming) {
            addTag(want, added, p.pick.track);
        }
        for (DjTaste.Stat s : t.topTracks(true, 60)) {
            addTag(want, added, catalog.get(s.key));
        }
        for (DjTaste.Stat s : t.topTracks(false, 120)) {
            addTag(want, added, catalog.get(s.key));
        }
        List<DjPlanner.Candidate> ranked = new ArrayList<DjPlanner.Candidate>(pool.values());
        Collections.sort(ranked, (a, b) -> Double.compare(keepScore(t, b), keepScore(t, a)));
        for (DjPlanner.Candidate c : ranked) {
            if (want.size() >= maxBatches * 12) {
                break;
            }
            addTag(want, added, c.track);
        }
        for (int b = 0; b < maxBatches && b * 12 < want.size(); b++) {
            if (!llm.usable()) {
                break;
            }
            List<DjTrack> batch = want.subList(b * 12, Math.min(want.size(), (b + 1) * 12));
            try {
                features.putAll(llm.tag(batch));
            } catch (Throwable error) {
                Log.w(TAG, "tagging failed " + error);
                break;
            }
            try {
                Thread.sleep(6000);
            } catch (InterruptedException interrupted) {
                break;
            }
        }
        store.saveFeatures(features);
        taste = null;
    }

    private void addTag(List<DjTrack> want, Set<String> added, DjTrack t) {
        if (t != null && t.usable() && !features.containsKey(t.sid) && added.add(t.sid)) {
            want.add(t);
        }
    }

    private void curate(DjMood forMood) {
        curate(forMood, session.notes);
    }

    private void curate(DjMood forMood, List<String> notes) {
        DjLlm llm = new DjLlm(settings);
        if (!settings.aiCurate() || !llm.usable()) {
            return;
        }
        String key = forMood.line() + "|" + (System.currentTimeMillis() / (6 * HOUR));
        if (key.equals(lastCurateKey)) {
            return;
        }
        lastCurateKey = key;
        DjTaste t = taste(false);
        List<String> avoid = new ArrayList<String>();
        synchronized (plan) {
            for (Planned p : plan) {
                avoid.add(p.pick.track.label());
            }
        }
        for (DjTaste.Stat s : t.topTracks(true, 12)) {
            DjTrack track = catalog.get(s.key);
            if (track != null) {
                avoid.add(track.label());
            }
        }
        try {
            List<DjLlm.Suggestion> list = llm.curate(t.summary(notes), forMood, avoid.subList(0, Math.min(25, avoid.size())), 16);
            int found = 0;
            for (DjLlm.Suggestion s : list) {
                DjTrack hit = resolve(s.artist, s.title);
                if (hit != null) {
                    DjPlanner.Candidate c = candidate(hit, DjPlanner.SRC_AI, 0.8, "");
                    if (c != null) {
                        c.aiReason = s.why.length() > 0 ? "DJ pick · " + s.why : "DJ pick for you";
                        found++;
                    }
                }
            }
            Log.i(TAG, "AI curated " + found + "/" + list.size());
        } catch (Throwable error) {
            Log.w(TAG, "curate failed " + error);
        }
    }

    private static String norm(String value) {
        StringBuilder out = new StringBuilder();
        for (char c : value.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private DjTrack resolve(String artist, String title) {
        List<DjTrack> hits = DjSource.search(context, title + " " + artist);
        String a = norm(artist);
        String ti = norm(title);
        for (DjTrack h : hits) {
            String ha = norm(h.artist);
            String ht = norm(h.title);
            boolean artistOk = a.length() > 0 && (ha.contains(a) || a.contains(norm(h.leadDisplay())));
            boolean titleOk = ti.length() > 0 && (ht.startsWith(ti) || ti.startsWith(ht) || ht.contains(ti));
            if (artistOk && titleOk) {
                return h;
            }
        }
        return null;
    }

    /** The song that plays, or null when it has no catalog id or nothing was chosen yet. */
    DjTrack nowPlaying() {
        CurrentSongState state = state();
        if (state == null) {
            return null;
        }
        List<SongsModel> queue = state.getQueue().getValue();
        int at = indexOf(queue, state.getSongId().getValue());
        return at < 0 ? null : DjSource.fromModel(queue.get(at));
    }

    /** The place of the first song with this queue id, or -1. */
    private static int indexOf(List<SongsModel> queue, int id) {
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getId() == id) {
                return i;
            }
        }
        return -1;
    }

    /** What is playing, or null before the player is ready. */
    static CurrentSongState state() {
        return SongPlayer.INSTANCE.currentState();
    }

    /** Plays the song at [index] of the queue. */
    private void playAt(CurrentSongState state, int index) {
        SongsModel song = state.getQueue().getValue().get(index);
        state.updateSongState(song.getCoverUri(), song.getTitle(), song.getSinger(), true, song.getId(), index, song.getAlbum());
        SongPlayer.INSTANCE.playSong(song.getUrl(), context);
    }

    /** How often a set is planned again because songs of it are not chosen for the listener. */
    private static final int PLANS = 5;

    private DjPlanner planner() {
        return new DjPlanner(taste(false), new HashMap<String, DjFeatures>(features), bandit, random);
    }

    private List<Planned> planSegments(int count, int gen) {
        return planSegments(count, gen, -1);
    }

    private List<Planned> planSegments(int count, int gen, int avoidLane) {
        List<Planned> out = new ArrayList<Planned>();
        DjPlanner planner = planner();
        for (int i = 0; i < count; i++) {
            if (gen != generation.get()) {
                break;
            }
            DjPlanner.Segment seg = planOne(planner, mood, session, i == 0 ? avoidLane : -1);
            if (seg.picks.isEmpty()) {
                break;
            }
            int number = ++segments;
            for (int k = 0; k < seg.picks.size(); k++) {
                out.add(new Planned(seg.picks.get(k), number, k == 0));
                dealt.add(DjSource.stableId(seg.picks.get(k).track.sid));
            }
        }
        return out;
    }

    /** The next set for [session] out of everything the DJ knows. */
    private DjPlanner.Segment planOne(DjPlanner planner, DjMood mood, DjPlanner.Session session, int avoidLane) {
        List<DjPlanner.Candidate> candidates = new ArrayList<DjPlanner.Candidate>();
        boolean explicitOk = settings.explicitOk();
        for (DjPlanner.Candidate c : pool.values()) {
            if (explicitOk || !c.track.explicit) {
                candidates.add(c);
            }
        }
        DjPlanner.Segment seg = planOffered(planner, candidates, mood, session, avoidLane);
        if (!seg.picks.isEmpty()) {
            planner.commit(seg, session);
        }
        return seg;
    }

    /**
     * The next set without songs of artists that are not chosen for the listener ([Offered]). The DJ
     * keeps its songs with names only, so the artists of the songs it picked, and of others in the same
     * request, are looked up when they are not known yet, and it picks again without those that stay out. When no song is left at all,
     * the set is made of all of them.
     */
    private DjPlanner.Segment planOffered(
            DjPlanner planner, List<DjPlanner.Candidate> candidates, DjMood mood, DjPlanner.Session session, int avoidLane) {
        if (!AiArtists.isOn(context)) {
            return planner.plan(candidates, mood, session, avoidLane);
        }
        List<String> ids = new ArrayList<String>();
        for (DjPlanner.Candidate c : candidates) {
            ids.add(c.track.sid);
        }
        List<DjPlanner.Candidate> all = new ArrayList<DjPlanner.Candidate>(candidates);
        Set<String> out = Offered.leftOut(context, ids);
        for (int attempt = 0; ; attempt++) {
            final Set<String> gone = out;
            candidates.removeIf(c -> gone.contains(c.track.sid));
            DjPlanner.Segment seg = planner.plan(candidates, mood, session, avoidLane);
            if (candidates.isEmpty() && !all.isEmpty()) {
                return planner.plan(all, mood, session, avoidLane);
            }
            List<String> picked = new ArrayList<String>();
            for (DjPlanner.Pick pick : seg.picks) {
                picked.add(pick.track.sid);
            }
            Offered.learnBlocking(context, picked, ids);
            out = Offered.leftOut(context, ids);
            if (Collections.disjoint(out, picked)) {
                return seg;
            }
            if (attempt == PLANS) {
                final Set<String> last = out;
                seg.picks.removeIf(pick -> last.contains(pick.track.sid));
                return seg;
            }
        }
    }

    /** Collects the songs a session begins with. */
    private void gather() {
        load();
        boolean empty = pool.size() < 30;
        seedLocal();
        refreshSources(pool.size() < 80, true);
        if (empty && liked.isEmpty()) {
            if (starting) {
                status("Reading your Liked Songs…");
            }
            refreshLiked(true);
        }
        if (pool.size() < 8) {
            refreshSources(true, false);
        }
    }

    /**
     * The sets of the DJ on another device of the listener. They have a mood and a session of their own,
     * so the DJ on this phone goes on undisturbed, and share what the DJ knows about the listener.
     */
    static final class Course {
        final DjMood mood;
        final DjPlanner.Session session = new DjPlanner.Session();
        int sets;

        Course(DjMood mood) {
            this.mood = mood;
        }
    }

    /** The songs of the next set of [course]; an empty list when nothing fits. Not on the main thread. */
    List<Planned> nextSet(final Course course, final int avoidLane) throws Exception {
        return work.submit(() -> {
            if (course.sets == 0) {
                gather();
                net.execute(() -> enrich(course.mood, course.session.notes));
            }
            course.session.consecutiveSkips = 0;
            List<Planned> out = new ArrayList<Planned>();
            DjPlanner.Segment seg = planOne(planner(), course.mood, course.session, avoidLane);
            if (!seg.picks.isEmpty()) {
                course.sets++;
            }
            for (DjPlanner.Pick pick : seg.picks) {
                out.add(new Planned(pick, course.sets, out.isEmpty()));
            }
            return out;
        }).get(40, TimeUnit.SECONDS);
    }

    /** Writes what the DJ says before [set] and, with [aloud], speaks it into a file. Not on the main thread. */
    void announce(final Course course, final List<Planned> set, final boolean hello, final boolean aloud) throws Exception {
        final Planned first = set.get(0);
        voiceExec.submit(() -> {
            first.line = lineFor(set, hello, course.mood, course.session.notes);
            first.caption = DjLlm.stripDirections(first.line);
            if (aloud) {
                renderVoice(first);
            }
        }).get(40, TimeUnit.SECONDS);
    }

    /** Learns from a song of [course] that was heard for [playedMs]. */
    void heard(final Course course, final DjTrack track, final int lane, final long playedMs) {
        final long start = System.currentTimeMillis() - playedMs;
        work.execute(() -> {
            load();
            learn(course.session, course.mood, track, lane, new DjPlay(start, track.sid, track.durMs, playedMs,
                    track.title, track.artist, track.album, DjPlay.SOURCE_DJ, DjPlanner.LANE_KEYS[lane]), true);
            changed();
        });
    }

    /** Learns that the listener wants more or less of [track], which plays in [course]. */
    void thumb(final Course course, final DjTrack track, final int lane, final boolean up) {
        final DjThumb th = new DjThumb(System.currentTimeMillis(), track.sid, track.artist, up);
        work.execute(() -> {
            load();
            thumbs.add(th);
            learnThumb(course.session, course.mood, track, lane, th);
            changed();
        });
    }

    void start(final DjMood requested) {
        final int gen = generation.incrementAndGet();
        starting = true;
        active = false;
        error = "";
        if (requested != null) {
            mood = requested;
            settings.put("mood", mood.line());
        }
        status("Warming up the decks…");
        work.execute(() -> {
            try {
                if (gen != generation.get()) {
                    return;
                }
                gather();
                session = new DjPlanner.Session();
                segments = 0;
                dealt.clear();
                List<Planned> first = planSegments(2, gen);
                if (first.isEmpty()) {
                    starting = false;
                    status("Not enough music yet — play a few songs or like some tracks first");
                    return;
                }
                synchronized (plan) {
                    plan.clear();
                    plan.addAll(first);
                }
                prepareVoice(first, true, gen);
                MAIN.post(() -> begin(gen));
                net.execute(() -> enrich(gen));
            } catch (Throwable error) {
                Log.w(TAG, "start failed", error);
                starting = false;
                this.error = String.valueOf(error.getMessage());
                status("DJ couldn't start: " + error.getClass().getSimpleName());
            }
        });
    }

    private void begin(int gen) {
        if (gen != generation.get()) {
            return;
        }
        try {
            CurrentSongState state = state();
            if (state == null) {
                throw new IllegalStateException("player not ready");
            }
            String shuffle = LocalShuffle.wire();
            if (!"off".equals(shuffle)) {
                previousShuffle = shuffle;
                LocalShuffle.set("off");
            }
            List<SongsModel> models = new ArrayList<SongsModel>();
            List<Planned> snapshot;
            synchronized (plan) {
                snapshot = new ArrayList<Planned>(plan);
            }
            for (Planned p : snapshot) {
                models.add(DjSource.toModel(latestTrack(p.pick.track)));
            }
            if (models.isEmpty()) {
                throw new IllegalStateException("nothing planned");
            }
            state.replaceQueueByUser(models, null);
            note(state, snapshot);
            adopt(state);
            active = true;
            starting = false;
            current = null;
            playAt(state, 0);
            status("Live · " + DjPlanner.laneName(snapshot.get(0).pick.lane, mood));
        } catch (Throwable error) {
            Log.w(TAG, "begin failed", error);
            starting = false;
            active = false;
            this.error = String.valueOf(error);
            status("DJ couldn't take over the player");
        }
    }

    /** Lets the queue know why the DJ chose its songs. */
    private static void note(CurrentSongState state, List<Planned> songs) {
        Map<Integer, List<Reason>> why = new HashMap<Integer, List<Reason>>();
        for (Planned p : songs) {
            why.put(DjSource.stableId(p.pick.track.sid), p.pick.why);
        }
        state.noteReasons(why);
    }

    /** Tells the hook and the shuffle that the list playing is the DJ's own. */
    private static void adopt(CurrentSongState state) {
        DjHook.adopt();
        LocalShuffle.adopt(PlaybackQueue.list(state));
    }

    void stop() {
        generation.incrementAndGet();
        active = false;
        starting = false;
        synchronized (plan) {
            plan.clear();
        }
        current = null;
        awaitingVoice = null;
        DjVoice.stopNow(true);
        talkState(false);
        if (previousShuffle != null) {
            final String restore = previousShuffle;
            previousShuffle = null;
            MAIN.post(() -> LocalShuffle.set(restore));
        }
        caption = "";
        status("DJ off");
        work.execute(this::saveAll);
    }

    void remix(final DjMood next, final String announce) {
        mood = next;
        settings.put("mood", next.line());
        if (!active) {
            start(next);
            return;
        }
        final int gen = generation.get();
        status("Remixing · " + next.name);
        final String before = caption;
        caption = Lang.format("Remixing into {}…", Lang.t(next.name));
        changed();
        work.execute(() -> {
            session.consecutiveSkips = 0;
            dropUpcoming();
            List<Planned> fresh = planSegments(2, gen);
            if (fresh.isEmpty()) {
                caption = before;
                status("Nothing fits " + next.name + " yet");
                return;
            }
            fresh.get(0).reasonForTalk = "The listener just remixed the vibe to " + next.name
                    + (next.prompt.length() > 0 ? " by asking for \"" + next.prompt + "\"" : "") + ". Acknowledge the switch, then introduce the first song.";
            if (announce != null && announce.length() > 0 && !new DjLlm(settings).usable()) {
                fresh.get(0).line = announce + " " + template(group(fresh, fresh.get(0).segment), false);
            }
            prepareVoice(fresh, false, gen, true);
            MAIN.post(() -> jump(fresh, gen));
            net.execute(() -> {
                curate(next);
                tagFeatures(1);
            });
        });
    }

    void switchItUp() {
        if (!active) {
            start(mood);
            return;
        }
        final int gen = generation.get();
        final Planned now = current;
        final String before = caption;
        caption = Lang.t("Switching it up…");
        status("Switching it up…");
        changed();
        work.execute(() -> {
            session.consecutiveSkips = 0;
            int avoid = now == null ? -1 : now.pick.lane;
            dropUpcoming();
            List<Planned> fresh = planSegments(2, gen, avoid);
            if (fresh.isEmpty()) {
                caption = before;
                status("I'm out of fresh ideas for " + mood.name);
                return;
            }
            fresh.get(0).reasonForTalk = "The listener tapped the DJ button to switch it up"
                    + (now == null ? "" : " while " + now.pick.track.label() + " was playing")
                    + ". Say you're changing direction to " + DjPlanner.laneName(fresh.get(0).pick.lane, mood) + " and introduce the first song.";
            prepareVoice(fresh, false, gen, true);
            MAIN.post(() -> jump(fresh, gen));
        });
    }

    void thumb(final boolean up) {
        final Planned p = current;
        final DjTrack track = p != null ? p.pick.track : nowPlaying();
        if (track == null) {
            return;
        }
        final DjThumb th = new DjThumb(System.currentTimeMillis(), track.sid, track.artist, up);
        thumbs.add(th);
        caption = up ? Lang.format("Got it, more like {}.", track.leadDisplay()) : Lang.t("Noted. Less of that.");
        changed();
        final int gen = generation.get();
        work.execute(() -> {
            learnThumb(session, mood, track, p == null ? DjPlanner.MOOD : p.pick.lane, th);
            if (!active) {
                return;
            }
            if (!up) {
                Planned next = nextPlanned();
                int remaining = remainingAfterCurrent();
                if (remaining < 3) {
                    List<Planned> more = planSegments(1, gen);
                    prepareVoice(more, false, gen);
                    MAIN.post(() -> {
                        splice(more, false, gen);
                        Planned target = nextPlanned();
                        if (target != null) {
                            playPlanned(target);
                        }
                    });
                } else if (next != null) {
                    MAIN.post(() -> playPlanned(next));
                }
            } else {
                dropUpcomingAfter(2);
                List<Planned> more = planSegments(1, gen);
                if (!more.isEmpty()) {
                    prepareVoice(more, false, gen);
                    MAIN.post(() -> splice(more, false, gen));
                }
            }
        });
    }

    private void learnThumb(DjPlanner.Session session, DjMood mood, DjTrack track, int lane, DjThumb th) {
        if (com.music.spotui.play.PrivateSession.active() || com.music.spotui.hide.TasteProfile.songExcluded(track.sid)) {
            return;
        }
        DjStore.append(store.file("thumbs.tsv"), th.line());
        if (th.up && !liked.contains(track.sid)) {
            candidate(track, DjPlanner.SRC_HISTORY, 0.6, "");
        }
        DjPlanner.thumb(session, bandit, lane, taste(false).part, track, th.up, features.get(track.sid), mood);
        taste = null;
        saveState();
    }

    int currentThumb() {
        Planned p = current;
        String sid = p != null ? p.pick.track.sid : "";
        if (sid.length() == 0) {
            return 0;
        }
        DjThumb last = null;
        for (DjThumb th : thumbs) {
            if (th.sid.equals(sid) && (last == null || th.ts >= last.ts)) {
                last = th;
            }
        }
        return last == null ? 0 : last.up ? 1 : -1;
    }

    void skipTalk() {
        Planned p = current;
        if (p != null) {
            talkSkippedSid = p.pick.track.sid;
        }
        awaitingVoice = null;
        DjVoice.stopNow(true);
        talkState(false);
    }

    String liveLabel() {
        Planned p = current;
        return p == null ? mood.name : DjPlanner.laneName(p.pick.lane, mood);
    }

    private Planned nextPlanned() {
        synchronized (plan) {
            int at = current == null ? -1 : plan.indexOf(current);
            return at + 1 < plan.size() ? plan.get(at + 1) : null;
        }
    }

    private int remainingAfterCurrent() {
        synchronized (plan) {
            int at = current == null ? -1 : plan.indexOf(current);
            return plan.size() - 1 - at;
        }
    }

    private void dropUpcomingAfter(int keep) {
        synchronized (plan) {
            int at = current == null ? -1 : plan.indexOf(current);
            while (plan.size() > at + 1 + keep) {
                Planned p = plan.remove(plan.size() - 1);
                session.played.remove(p.pick.track.sid);
                session.titles.remove(DjPlanner.titleKey(p.pick.track));
            }
        }
    }

    private void jump(List<Planned> fresh, int gen) {
        if (gen != generation.get() || !active || fresh.isEmpty()) {
            return;
        }
        splice(fresh, true, gen);
        playPlanned(fresh.get(0));
    }

    private void playPlanned(Planned target) {
        try {
            CurrentSongState state = state();
            int at = state == null ? -1 : indexOf(state.getQueue().getValue(), DjSource.stableId(target.pick.track.sid));
            if (at >= 0) {
                playAt(state, at);
            }
        } catch (Throwable error) {
            Log.w(TAG, "jump failed", error);
        }
    }

    private static List<Planned> group(List<Planned> items, int segment) {
        List<Planned> out = new ArrayList<Planned>();
        for (Planned q : items) {
            if (q.segment == segment) {
                out.add(q);
            }
        }
        return out;
    }

    private void dropUpcoming() {
        synchronized (plan) {
            int at = current == null ? -1 : plan.indexOf(current);
            while (plan.size() > at + 1) {
                Planned p = plan.remove(plan.size() - 1);
                session.played.remove(p.pick.track.sid);
                session.titles.remove(DjPlanner.titleKey(p.pick.track));
            }
        }
    }

    private void splice(List<Planned> fresh, boolean replace, int gen) {
        if (gen != generation.get() || !active) {
            return;
        }
        try {
            CurrentSongState state = state();
            if (state == null) {
                return;
            }
            // The DJ's own list; songs added by hand stay right after the current song.
            List<SongsModel> queue = PlaybackQueue.list(state);
            int index = PlaybackQueue.row(state);
            if (index < 0) {
                return;
            }
            Set<Integer> planned = new HashSet<Integer>(dealt);
            List<SongsModel> next = new ArrayList<SongsModel>(queue.subList(0, index + 1));
            for (SongsModel item : queue.subList(index + 1, queue.size())) {
                if (!replace || !planned.contains(item.getId())) {
                    next.add(item);
                }
            }
            synchronized (plan) {
                plan.addAll(fresh);
            }
            for (Planned p : fresh) {
                next.add(DjSource.toModel(latestTrack(p.pick.track)));
            }
            note(state, fresh);
            PlaybackQueue.setList(state, next, null, index, null);
            adopt(state);
            if (replace && !fresh.isEmpty()) {
                status("Live · " + DjPlanner.laneName(fresh.get(0).pick.lane, mood));
            }
            changed();
        } catch (Throwable error) {
            Log.w(TAG, "splice failed", error);
        }
    }

    private int planIndex(Planned p) {
        synchronized (plan) {
            return p == null ? -1 : plan.indexOf(p);
        }
    }

    void onSong(CurrentSongState state, int id) {
        if (!active) {
            return;
        }
        Planned found = null;
        synchronized (plan) {
            for (Planned p : plan) {
                if (DjSource.stableId(p.pick.track.sid) == id) {
                    found = p;
                    break;
                }
            }
        }
        if (found != null && found == current) {
            return;
        }
        final Planned previous = current;
        final long previousStart = listenStart > 0 ? listenStart : currentStart;
        final long now = System.currentTimeMillis();
        boolean wasTalking = talking || awaitingVoice != null;
        if (wasTalking) {
            if (previous != null) {
                talkSkippedSid = previous.pick.track.sid;
            }
            awaitingVoice = null;
            DjVoice.stopNow(false);
            talkState(false);
        }
        if (found == null) {
            if (previous != null && DjSource.stableId(previous.pick.track.sid) == id) {
                return;
            }
            boolean stillOurs = false;
            for (SongsModel item : state.getQueue().getValue()) {
                if (dealt.contains(item.getId())) {
                    stillOurs = true;
                    break;
                }
            }
            if (!stillOurs) {
                active = false;
                current = null;
                status("Paused · you picked something else");
            }
            if (previous != null && previous != finished) {
                finished = previous;
                work.execute(() -> finish(previous, previousStart, now, -1));
            }
            return;
        }
        int foundAt = planIndex(found);
        int previousAt = planIndex(previous);
        boolean backwards = previous != null && foundAt >= 0 && previousAt >= 0 && foundAt < previousAt;
        boolean wrapped = backwards && (previousAt >= planSize() - 1 || previousAt - foundAt > 3);
        if (previous != null && !wasTalking && !backwards) {
            long listened = now - previousStart;
            int dur = previous.pick.track.durMs;
            boolean skipped = listened < 30000 && (dur <= 0 || listened < dur * 0.5);
            skipStreak = skipped ? skipStreak + 1 : 0;
        } else if (backwards && !wrapped) {
            skipStreak = 0;
        }
        current = found;
        currentStart = now;
        listenStart = now;
        synchronized (plan) {
            int at = plan.indexOf(found);
            while (at > 40) {
                plan.remove(0);
                at--;
            }
        }
        final Planned started = found;
        final int gen = generation.get();
        if (previous != null && previous != finished) {
            work.execute(() -> finish(previous, previousStart, now, id));
        }
        finished = null;
        if ((skipStreak >= 2 || wrapped) && !pivoting) {
            final boolean out = wrapped;
            final String skipped = previous == null ? "" : previous.pick.track.leadDisplay();
            skipStreak = 0;
            pivoting = true;
            awaitingVoice = started;
            caption = Lang.t(out ? "Out of songs — finding more…" : "Reading the room…");
            talkState(true);
            if (!settings.breakMode()) {
                DjVoice.duck();
            }
            status(out ? "Finding more music…" : "Switching it up…");
            work.execute(() -> pivot(started, skipped, out, gen));
            return;
        }
        beginTalk(started);
        status("Live · " + DjPlanner.laneName(started.pick.lane, mood));
        work.execute(() -> {
            int remaining;
            synchronized (plan) {
                remaining = plan.size() - 1 - plan.indexOf(started);
            }
            if (remaining < 4 && !refilling) {
                refilling = true;
                try {
                    List<Planned> more = planSegments(2, gen);
                    if (!more.isEmpty()) {
                        prepareVoice(more, false, gen);
                        MAIN.post(() -> splice(more, false, gen));
                    }
                } finally {
                    refilling = false;
                }
            }
            if (System.currentTimeMillis() - lastRefresh > 30 * 60 * 1000L) {
                lastRefresh = System.currentTimeMillis();
                net.execute(() -> enrich(gen));
            }
        });
    }

    private int planSize() {
        synchronized (plan) {
            return plan.size();
        }
    }

    private void pivot(Planned started, String skipped, boolean out, int gen) {
        try {
            session.consecutiveSkips = 0;
            dropUpcomingFrom(started);
            List<Planned> fresh = planSegments(2, gen, out ? -1 : started.pick.lane);
            if (fresh.isEmpty()) {
                MAIN.post(() -> {
                    pivoting = false;
                    awaitingVoice = null;
                    talkState(false);
                    DjVoice.unduck(900);
                });
                return;
            }
            String lane = DjPlanner.laneName(fresh.get(0).pick.lane, mood);
            fresh.get(0).reasonForTalk = out
                    ? "The queue ran out. Say you've lined up a fresh set (" + lane + ") and introduce the first song."
                    : "The listener skipped several songs in a row (last: " + skipped + "). Acknowledge it with light humor, say you're switching to " + lane + ", then introduce the first song.";
            if (!new DjLlm(settings).usable()) {
                fresh.get(0).line = (out ? "That's the end of that set, here's a fresh one. " : pivotLine() + " ")
                        + template(group(fresh, fresh.get(0).segment), false);
            }
            prepareVoice(fresh, false, gen, true);
            MAIN.post(() -> {
                pivoting = false;
                if (gen != generation.get() || !active) {
                    return;
                }
                if (current == started) {
                    awaitingVoice = null;
                    talkState(false);
                    jump(fresh, gen);
                } else {
                    splice(fresh, true, gen);
                }
            });
        } catch (Throwable error) {
            Log.w(TAG, "pivot failed", error);
            MAIN.post(() -> {
                pivoting = false;
                awaitingVoice = null;
                talkState(false);
                DjVoice.unduck(900);
            });
        }
    }

    private boolean talks() {
        return settings.voice() && settings.talk() != DjSettings.TALK_OFF;
    }

    private void beginTalk(final Planned p) {
        if (!p.segmentStart) {
            DjVoice.unduck(900);
            return;
        }
        if (p.voiceState >= 2) {
            refreshPreparedVoice(p);
        }
        if (p.voiceState == 2 && p.voice != null && p.voice.isFile() && talks()) {
            startTalk(p);
            return;
        }
        if (p.voiceState == 1) {
            awaitingVoice = p;
            caption = "…";
            talkState(true);
            if (talks() && !settings.breakMode()) {
                DjVoice.duck();
            }
            MAIN.postDelayed(() -> {
                if (awaitingVoice == p) {
                    awaitingVoice = null;
                    talkState(false);
                    DjVoice.unduck(900);
                    if (p.line.length() > 0) {
                        caption = DjLlm.stripDirections(p.line);
                        changed();
                    }
                }
            }, 9000);
            return;
        }
        // Nobody speaks over this song: music that was lowered while a new set was looked for comes back.
        DjVoice.unduck(900);
        if (p.line.length() > 0) {
            caption = DjLlm.stripDirections(p.line);
            changed();
        }
    }

    private void startTalk(Planned p) {
        caption = p.caption.length() > 0 ? p.caption : DjLlm.stripDirections(p.line);
        if (settings.breakMode()) {
            DjVoice.playBreak(p.voice, this::talkState);
        } else {
            DjVoice.playOverSong(p.voice, () -> {
                if (current == p) {
                    listenStart = System.currentTimeMillis();
                }
                talkState(false);
            });
            talkState(true);
        }
    }

    private void voiceReady(Planned p) {
        if (awaitingVoice != p || current != p || p.voiceState == 1) {
            return;
        }
        if (refreshPreparedVoice(p)) {
            return;
        }
        awaitingVoice = null;
        if (p.voice != null && p.voice.isFile() && talks()) {
            startTalk(p);
        } else {
            talkState(false);
            DjVoice.unduck(900);
            caption = DjLlm.stripDirections(p.line);
            changed();
        }
    }

    void voiceChanged() {
        voiceVersion++;
    }

    private boolean refreshPreparedVoice(Planned p) {
        if (p.voiceVersion < 0 || p.voiceVersion == voiceVersion || !talks()) {
            return false;
        }
        p.voiceState = 1;
        voiceExec.execute(() -> {
            try {
                renderVoice(p);
                p.voiceState = p.voice != null ? 2 : 3;
            } catch (Exception error) {
                Log.w(TAG, "Could not refresh prepared DJ narration", error);
                p.voiceState = 3;
            }
            MAIN.post(() -> voiceReady(p));
        });
        return true;
    }

    private String pivotLine() {
        String[] lines = {"Okay, not feeling that. Let me switch it up.", "Noted. Changing direction.", "Alright, skipping ahead to something different.", "Fair enough, let's try another lane."};
        return lines[random.nextInt(lines.length)];
    }

    private void talkState(boolean on) {
        boolean changedState = talking != on;
        talking = on;
        if (changedState) {
            DjUi.tintTo(on);
        }
        changed();
    }

    private void dropUpcomingFrom(Planned started) {
        synchronized (plan) {
            int at = plan.indexOf(started);
            while (at >= 0 && plan.size() > at + 1) {
                Planned p = plan.remove(plan.size() - 1);
                session.played.remove(p.pick.track.sid);
                session.titles.remove(DjPlanner.titleKey(p.pick.track));
            }
        }
    }

    private boolean finish(Planned p, long start, long end, int nextId) {
        DjTrack t = p.pick.track;
        if (t.sid.equals(talkSkippedSid)) {
            talkSkippedSid = "";
            long wall = end - start;
            if (wall < 20000) {
                return false;
            }
        }
        DjPlay last = store.lastHistory();
        long played;
        if (last != null && last.sid.equals(t.sid) && last.ts >= start - 15000) {
            played = last.playedMs;
        } else {
            long wall = end - start;
            played = wall < 4000 ? wall : Math.min(wall, t.durMs > 0 ? t.durMs : wall);
            if (wall >= 4000 && wall < 30000) {
                played = wall;
            }
        }
        DjPlay outcome = new DjPlay(start, t.sid, t.durMs, played, t.title, t.artist, t.album, DjPlay.SOURCE_DJ, DjPlanner.LANE_KEYS[p.pick.lane]);
        learn(session, mood, t, p.pick.lane, outcome, played < 3000 || !(last != null && last.sid.equals(t.sid)));
        changed();
        return session.consecutiveSkips >= 2;
    }

    /** Takes into account how a song was received. [record] keeps it, for a play the history does not have. */
    private void learn(DjPlanner.Session session, DjMood mood, DjTrack t, int lane, DjPlay outcome, boolean record) {
        if (com.music.spotui.play.PrivateSession.active() || com.music.spotui.hide.TasteProfile.songExcluded(t.sid)) {
            return;
        }
        if (record) {
            store.recordDjPlay(outcome);
        }
        DjPlanner.learn(session, bandit, lane, taste(false).part, outcome, features.get(t.sid), mood);
        if (outcome.skip()) {
            session.note("skipped " + t.leadDisplay());
        } else if (outcome.completed() && random.nextDouble() < 0.3) {
            session.note("enjoyed " + t.label());
        }
        taste = null;
        saveState();
    }

    private void enrich(int gen) {
        if (gen == generation.get()) {
            enrich(mood, session.notes);
        }
    }

    private void enrich(DjMood mood, List<String> notes) {
        try {
            refreshLiked(false);
            refreshSources(true, false);
            lastRefresh = System.currentTimeMillis();
            if (System.currentTimeMillis() - lastTagRun > 90000) {
                lastTagRun = System.currentTimeMillis();
                tagFeatures(4);
            }
            curate(mood, notes);
            saveAll();
            changed();
        } catch (Throwable error) {
            Log.w(TAG, "enrich failed " + error);
        }
    }

    private void prepareVoice(List<Planned> items, boolean welcome, int gen) {
        prepareVoice(items, welcome, gen, false);
    }

    private void prepareVoice(List<Planned> items, boolean welcome, int gen, boolean forceFirst) {
        if (items.isEmpty() || gen != generation.get()) {
            return;
        }
        final int talk = settings.talk();
        final List<Planned> speakers = new ArrayList<Planned>();
        int index = 0;
        int previousLane = -1;
        Planned last = current;
        if (last != null) {
            previousLane = last.pick.lane;
        }
        for (Planned p : items) {
            index++;
            if (!p.segmentStart) {
                continue;
            }
            boolean forced = forceFirst && index == 1;
            boolean laneChange = p.pick.lane != previousLane;
            previousLane = p.pick.lane;
            boolean say = forced || (welcome && index == 1) || p.line.length() > 0 || talk == DjSettings.TALK_EVERY
                    || (talk == DjSettings.TALK_SOMETIMES && (laneChange || p.segment % 2 == 1));
            if (say && talk != DjSettings.TALK_OFF || forced) {
                p.voiceState = 1;
                speakers.add(p);
            }
        }
        if (speakers.isEmpty()) {
            return;
        }
        final boolean greet = welcome;
        final Planned firstItem = items.get(0);
        voiceExec.execute(() -> {
            for (Planned p : speakers) {
                if (gen != generation.get()) {
                    p.voiceState = 3;
                    continue;
                }
                try {
                    List<Planned> group = group(items, p.segment);
                    if (p.line.length() == 0) {
                        p.line = lineFor(group, greet && p == firstItem, mood, session.notes);
                    }
                    p.caption = DjLlm.stripDirections(p.line);
                    if (talks()) {
                        renderVoice(p);
                    }
                    p.voiceState = p.voice != null ? 2 : 3;
                } catch (Throwable error) {
                    Log.w(TAG, "voice prep failed " + error);
                    p.voiceState = 3;
                }
                Log.i(TAG, "voice " + (p.voiceState == 2 ? "ready" : "text-only") + " for " + p.pick.track.label()
                        + " lane=" + DjPlanner.LANE_KEYS[p.pick.lane]);
                MAIN.post(() -> voiceReady(p));
            }
            changed();
        });
    }

    /** What the DJ says before [group]: written for the moment by the language model, else one of its own lines. */
    private String lineFor(List<Planned> group, boolean hello, DjMood mood, List<String> notes) {
        DjLlm llm = new DjLlm(settings);
        if (llm.usable()) {
            try {
                String line = llm.narrate(taste(false).summary(notes), moment(group, hello, group.get(0).reasonForTalk, mood), false);
                if (line.length() > 0) {
                    return line;
                }
            } catch (Throwable error) {
                Log.w(TAG, "narrate failed " + error);
            }
        }
        return template(group, hello, mood);
    }

    private void renderVoice(Planned p) {
        p.voiceVersion = voiceVersion;
        p.voice = null;
        File out = new File(store.file("voice"), "line_" + Math.abs(p.pick.track.sid.hashCode())
                + "_" + (System.currentTimeMillis() % 100000) + ".wav");
        cleanVoice();
        if (DjVoice.render(context, settings, p.line, out)) {
            p.voice = out;
        }
    }

    private void cleanVoice() {
        File[] files = store.file("voice").listFiles();
        if (files == null || files.length < 12) {
            return;
        }
        Set<String> keep = new HashSet<String>();
        synchronized (plan) {
            for (Planned p : plan) {
                if (p.voice != null) {
                    keep.add(p.voice.getName());
                }
            }
        }
        for (File f : files) {
            if (!keep.contains(f.getName()) && System.currentTimeMillis() - f.lastModified() > 10 * 60 * 1000L) {
                f.delete();
            }
        }
    }

    /** The name the DJ uses: the listener's chosen name, else their profile's first name. */
    static String listenerName() {
        DjEngine engine = instance;
        String chosen = engine == null ? "" : engine.settings.nickname();
        return chosen.isEmpty() ? profileFirstName() : chosen;
    }

    /** The first name of the signed-in Spotify profile, or an empty string. */
    static String profileFirstName() {
        String profile = ProfileCache.INSTANCE.getName();
        String name = profile == null ? "" : profile.trim();
        int space = name.indexOf(' ');
        return space > 0 ? name.substring(0, space) : name;
    }

    private String moment(List<Planned> group, boolean welcome, String why, DjMood mood) {
        StringBuilder out = new StringBuilder();
        DjTaste t = taste(false);
        String name = listenerName();
        if (name.length() > 0) {
            out.append("Listener's name: ").append(name).append(" (use it at most occasionally).\n");
        }
        out.append("Time: ").append(DjTaste.PART_NAMES[t.part]).append(".\n");
        out.append("Vibe: ").append(mood.name).append(" (").append(mood.describe()).append(").\n");
        out.append(welcome
                ? "This is the start of the session: greet the listener briefly.\n"
                : why != null && why.length() > 0 ? why + "\n" : "This is a transition into a new set.\n");
        int lane = group.get(0).pick.lane;
        out.append("Next set: ").append(DjPlanner.laneName(lane, mood)).append(".\nSongs:\n");
        for (Planned p : group) {
            out.append("- ").append(p.pick.track.title)
                    .append(" by ").append(p.pick.track.leadDisplay())
                    .append(" — ").append(p.pick.reason).append('\n');
        }
        out.append("Introduce the first song.");
        return out.toString();
    }

    private String template(List<Planned> group, boolean welcome) {
        return template(group, welcome, mood);
    }

    private String template(List<Planned> group, boolean welcome, DjMood mood) {
        DjPlanner.Pick first = group.get(0).pick;
        DjTrack track = first.track;
        String song = track.title;
        String artist = track.leadDisplay();
        String greeting = "";
        if (welcome) {
            int part = taste(false).part;
            String[] hello = {"Late night with your DJ.", "Up early? I've got you.", "Good morning, it's your DJ.", "Hey, it's your DJ.", "Good evening, it's your DJ.", "Hey night owl, it's your DJ."};
            greeting = hello[part] + " ";
        }
        String body;
        switch (first.lane) {
            case DjPlanner.ROTATION:
                body = "You can't get enough of " + artist + " lately, so here's " + song + ".";
                break;
            case DjPlanner.RECENT:
                body = "Straight from your recents, here's " + song + " by " + artist + ".";
                break;
            case DjPlanner.THROWBACK:
                body = "Taking it back with " + song + " by " + artist + ".";
                break;
            case DjPlanner.FORGOTTEN:
                body = "Remember this one? " + song + ", hiding in your Liked Songs.";
                break;
            case DjPlanner.DEEP:
                body = "You love " + artist + ", but you haven't heard " + song + " yet.";
                break;
            case DjPlanner.DISCOVER:
                body = "Something new for you. This is " + artist + " with " + song + ".";
                break;
            case DjPlanner.AI:
                body = "I've got a good feeling about this one. " + song + " by " + artist + ".";
                break;
            default:
                body = "Keeping it " + mood.name.toLowerCase(Locale.ROOT) + ". Here's " + song + " by " + artist + ".";
                break;
        }
        return greeting + body;
    }

    List<Planned> upcoming(int max) {
        List<Planned> out = new ArrayList<Planned>();
        synchronized (plan) {
            int at = current == null ? 0 : plan.indexOf(current);
            for (int i = Math.max(0, at); i < plan.size() && out.size() < max; i++) {
                out.add(plan.get(i));
            }
        }
        return out;
    }

    Planned current() {
        return current;
    }

    void warm() {
        work.execute(() -> {
            load();
            taste(true);
            changed();
        });
    }

    void refreshAll() {
        status("Refreshing your taste profile…");
        net.execute(() -> {
            load();
            refreshLiked(true);
            refreshSources(true, false);
            lastTagRun = System.currentTimeMillis();
            tagFeatures(6);
            saveAll();
            taste(true);
            status(active ? "Live · " + mood.name : "Taste profile updated");
        });
    }

    void runAi(Runnable job) {
        ai.execute(job);
    }

    LinkedHashMap<String, String> stats() {
        LinkedHashMap<String, String> out = new LinkedHashMap<String, String>();
        DjTaste t = taste;
        if (t == null) {
            return out;
        }
        out.put("Plays analyzed", String.valueOf(t.totalPlays));
        out.put("Liked songs", String.valueOf(liked.size()));
        out.put("Songs in the DJ's crate", String.valueOf(pool.size()));
        out.put("Songs with AI sound profiles", String.valueOf(features.size()));
        out.put("Artist links", String.valueOf(graph.size()));
        return out;
    }

    DjTaste lastTaste() {
        return taste;
    }
}
