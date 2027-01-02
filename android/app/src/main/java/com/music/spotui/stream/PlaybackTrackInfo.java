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
import android.icu.text.CompactDecimalFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
import com.metrolist.spotify.HtmlEntities;
import com.music.spotui.cache.RecentMap;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.threads.Workers;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What the Now Playing page shows below the lyrics about the song that plays: a card about its
 * first artist and a card with its credits. This class loads and keeps the texts; {@link
 * TrackInfoCards} draws them.
 */
public final class PlaybackTrackInfo {
    /** How long a song whose request failed is not asked for again. */
    static final long RETRY_COOLDOWN_MS = 6000L;

    private static final ExecutorService WORK = Workers.single("Spoti-track-info");

    /** The answers by track. Guarded by itself. */
    private static final Map<String, Info> CACHE = new RecentMap<>(16);

    private static Handler main;

    private PlaybackTrackInfo() {}

    /** Made when it is first needed, so that tests without a main thread can load this class. */
    private static synchronized Handler main() {
        if (main == null) {
            main = new Handler(Looper.getMainLooper());
        }
        return main;
    }

    /** A person or group that worked on the track. */
    static final class Credit {
        static final String ROLE_SEPARATOR = ", ";

        final String name;
        /** What they did, such as "Composer, Producer"; may be empty. */
        final String role;
        /** Their id in the catalog, or "" when they have no page. */
        final String artistId;

        Credit(String name, String role, String artistId) {
            this.name = name;
            this.role = role;
            this.artistId = artistId;
        }

        private Credit withRole(String added) {
            if (added.isEmpty() || listed(role).contains(listed(added))) {
                return this;
            }
            String both = role.isEmpty() ? added : role + ROLE_SEPARATOR + added;
            return new Credit(name, both, artistId);
        }

        /** [roles] for a comparison of whole roles: "Producer" is not a part of "Co-Producer". */
        private static String listed(String roles) {
            return ROLE_SEPARATOR + roles.toLowerCase(Locale.ROOT) + ROLE_SEPARATOR;
        }
    }

    /** The people of one part of the work on a track, such as "Production &amp; Engineering". */
    static final class CreditGroup {
        final String name;
        final List<Credit> people;

        CreditGroup(String name, List<Credit> people) {
            this.name = name;
            this.people = people;
        }
    }

    /** The texts and the picture of the cards of one track. */
    static final class Info {
        String artistId = "";
        String artistName = "";
        String image = "";
        /** The artist's monthly listeners, or -1 when unknown. */
        long listeners = -1;

        /** The artist's place among all artists, or 0 when they have none. */
        int worldRank;

        /** Whether Spotify has verified the artist. */
        boolean verified;

        String biography = "";
        final List<Credit> credits = new ArrayList<>();
        /** The same people by the part of the work they did, in which a name can stand more than once. */
        final List<CreditGroup> groups = new ArrayList<>();
        /** The companies that the credits come from. */
        final List<String> sources = new ArrayList<>();

        boolean empty() {
            return artistId.isEmpty() && credits.isEmpty();
        }
    }

    /**
     * "42.5M monthly listeners", with the number shortened as the app's language does it; empty
     * when unknown.
     */
    public static String listeners(long count) {
        if (count < 0) {
            return "";
        }
        CompactDecimalFormat number =
                CompactDecimalFormat.getInstance(
                        Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT);
        number.setMaximumFractionDigits(1);
        number.setRoundingMode(BigDecimal.ROUND_HALF_UP);
        return Lang.format(
                count == 1 ? "{} monthly listener" : "{} monthly listeners", number.format(count));
    }

    /** The text of [html] with its line breaks and without its tags. */
    static String plain(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        String text = html.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("<[^>]+>", "");
        text = HtmlEntities.decode(text);
        return text.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    /** Reads the answer of {@link PlaybackGql#npvArtist}. */
    static Info parse(JSONObject data) {
        Info info = new Info();
        JSONObject artist = data.optJSONObject("artistUnion");
        if (artist != null) {
            readArtist(info, artist);
        }
        JSONObject track = data.optJSONObject("trackUnion");
        JSONObject credits = track == null ? null : track.optJSONObject("creditsTrait");
        if (credits != null) {
            JSONArray contributors = PlaybackGql.items(credits, "contributors");
            info.credits.addAll(readCredits(contributors, null));
            info.groups.addAll(readGroups(contributors));
            info.sources.addAll(readNames(PlaybackGql.items(credits, "sources")));
        }
        return info;
    }

    private static void readArtist(Info info, JSONObject artist) {
        info.artistId = PlaybackArtistsData.idOf(artist, "artist");
        JSONObject profile = artist.optJSONObject("profile");
        if (profile != null) {
            info.artistName = PlaybackGql.text(profile, "name");
            info.biography =
                    plain(PlaybackGql.text(profile.optJSONObject("biography"), "text"));
        }
        JSONObject stats = artist.optJSONObject("stats");
        if (stats != null && !stats.isNull("monthlyListeners")) {
            info.listeners = stats.optLong("monthlyListeners", -1);
        }
        info.worldRank = stats == null ? 0 : Math.max(0, stats.optInt("worldRank"));
        JSONObject reputation = artist.optJSONObject("onPlatformReputationTrait");
        JSONObject badge = reputation == null ? null : reputation.optJSONObject("verification");
        info.verified = badge != null && badge.optBoolean("isVerified");
        info.image = readImage(artist);
    }

    /** The first picture of the gallery, as on the artist's page, or else the header or the portrait. */
    private static String readImage(JSONObject artist) {
        JSONObject visuals = artist.optJSONObject("visuals");
        JSONArray gallery = PlaybackGql.items(visuals, "gallery");
        String image = PlaybackGql.image(gallery.optJSONObject(0), 1000);
        JSONObject header = artist.optJSONObject("headerImage");
        if (image.isEmpty() && header != null) {
            image = PlaybackGql.image(header.optJSONObject("data"), 1000);
        }
        if (image.isEmpty() && visuals != null) {
            image = PlaybackGql.image(visuals.optJSONObject("avatarImage"), 640);
        }
        return image;
    }

    /** The contributors by the part of the work they are listed for. */
    private static List<CreditGroup> readGroups(JSONArray contributors) {
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < contributors.length(); i++) {
            names.add(groupOf(contributors.optJSONObject(i)));
        }
        List<CreditGroup> groups = new ArrayList<>();
        for (String name : names) {
            List<Credit> people = new ArrayList<>(readCredits(contributors, name));
            if (!people.isEmpty()) {
                groups.add(new CreditGroup(name, people));
            }
        }
        return groups;
    }

    private static String groupOf(JSONObject contributor) {
        JSONObject group = contributor == null ? null : contributor.optJSONObject("roleGroup");
        return PlaybackGql.text(group, "name").trim();
    }

    /**
     * One credit for each contributor, who may be listed once for each role; only those of the part
     * [group] of the work when it is not null.
     */
    private static Collection<Credit> readCredits(JSONArray contributors, String group) {
        Map<String, Credit> credits = new LinkedHashMap<>();
        for (int i = 0; i < contributors.length(); i++) {
            JSONObject contributor = contributors.optJSONObject(i);
            String name = PlaybackGql.text(contributor, "name").trim();
            if (name.isEmpty() || group != null && !group.equals(groupOf(contributor))) {
                continue;
            }
            String role = PlaybackGql.text(contributor, "role").trim();
            String id = PlaybackGql.id(contributor.optString("uri", ""), "artist");
            credits.merge(
                    id.isEmpty() ? name.toLowerCase(Locale.ROOT) : id,
                    new Credit(name, role, id),
                    (known, added) -> known.withRole(added.role));
        }
        return credits.values();
    }

    private static List<String> readNames(JSONArray items) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            String name = PlaybackGql.text(items.optJSONObject(i), "name").trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    /** The lyrics view and, below it, the cards of the song it shows. */
    static final class Holder extends LinearLayout {
        final View lyrics;
        final LinearLayout cards;

        /** The song whose cards are shown or being loaded, or "". */
        String trackId = "";

        String failedTrackId = "";
        long failedAtMs;

        /** Counts the songs, so that an answer for an earlier one is recognised. */
        long generation;

        Holder(Context context, View lyrics) {
            super(context);
            this.lyrics = lyrics;
            cards = new LinearLayout(context);
            cards.setOrientation(VERTICAL);
            setOrientation(VERTICAL);
            addView(lyrics, TrackInfoCards.fullWidth());
            addView(cards, TrackInfoCards.fullWidth());
        }

        private void setFailed(String trackId, long atMs) {
            failedTrackId = trackId;
            failedAtMs = atMs;
        }
    }

    /**
     * Builds the view of [lyrics] and places it above the cards about the artist and the credits.
     */
    public static Function1<Context, View> factory(Function1<Context, View> lyrics) {
        return context -> new Holder(context, lyrics.invoke(context));
    }

    /**
     * Hands the lyrics view inside the holder to [lyrics] and shows the cards of the song titled
     * [title].
     */
    public static Function1<View, Unit> update(Function1<View, Unit> lyrics, String title) {
        return view -> {
            if (!(view instanceof Holder holder)) {
                return lyrics.invoke(view);
            }
            lyrics.invoke(holder.lyrics);
            // A card that cannot be drawn leaves the lyrics above it untouched.
            try {
                refresh(holder, title);
            } catch (RuntimeException ignored) {
            }
            return Unit.INSTANCE;
        };
    }

    /**
     * The track id of the song that is playing, or "" for an episode, an unknown song or another
     * title.
     */
    static String currentTrack(String title) {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        SongsModel song = state == null ? null : song(state);
        if (song == null) {
            return "";
        }
        if (!title.isEmpty() && !song.getTitle().isEmpty() && !song.getTitle().equals(title)) {
            return "";
        }
        if (song.getUrl().startsWith("episode:")) {
            return "";
        }
        return PlaybackArtistsData.extractTrackId(song.getSpotifyTrackId(), song.getUrl());
    }

    /** The playing song's row in the queue: the selected row, or else the first one with its id. */
    private static SongsModel song(CurrentSongState state) {
        List<SongsModel> queue = state.getQueue().getValue();
        int id = state.getSongId().getValue();
        int index = state.getSongIndex().getValue();
        if (index >= 0 && index < queue.size() && queue.get(index).getId() == id) {
            return queue.get(index);
        }
        for (SongsModel song : queue) {
            if (song.getId() == id) {
                return song;
            }
        }
        return null;
    }

    /** Whether the request for [trackId] failed less than {@link #RETRY_COOLDOWN_MS} ago. */
    static boolean shouldSkipRetry(
            String trackId, String failedTrackId, long failedAtMs, long nowMs) {
        return !trackId.isEmpty()
                && trackId.equals(failedTrackId)
                && nowMs - failedAtMs < RETRY_COOLDOWN_MS;
    }

    private static void refresh(Holder holder, String title) {
        String trackId = currentTrack(title);
        if (trackId.equals(holder.trackId)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (shouldSkipRetry(trackId, holder.failedTrackId, holder.failedAtMs, now)) {
            return;
        }
        if (!trackId.equals(holder.failedTrackId)) {
            holder.setFailed("", 0);
        }
        holder.trackId = trackId;
        long generation = ++holder.generation;
        holder.cards.removeAllViews();
        if (trackId.isEmpty()) {
            return;
        }
        Info cached = kept(trackId);
        if (cached != null) {
            TrackInfoCards.show(holder, cached);
            return;
        }
        WORK.execute(() -> {
            Info info = load(trackId);
            main().post(() -> {
                if (holder.generation == generation) {
                    showLoaded(holder, trackId, info);
                }
            });
        });
    }

    /** The kept answer for [trackId], or null. */
    private static Info kept(String trackId) {
        synchronized (CACHE) {
            return CACHE.get(trackId);
        }
    }

    /** The kept or a new answer for [trackId], or null when there is none. Not for the main thread. */
    static Info find(String trackId) {
        Info cached = kept(trackId);
        return cached == null ? load(trackId) : cached;
    }

    /** Asks for the cards of [trackId] and keeps the answer. Returns null when there is none. */
    private static Info load(String trackId) {
        try {
            List<PlaybackArtistsData.Entry> artists = PlaybackArtistsData.load(trackId);
            if (artists.isEmpty()) {
                return null;
            }
            Info info = parse(PlaybackGql.npvArtist(artists.get(0).id, trackId));
            if (info.empty()) {
                return null;
            }
            synchronized (CACHE) {
                CACHE.put(trackId, info);
            }
            return info;
        } catch (Throwable error) {
            String reason = PlaybackArtistsData.describe(error);
            Log.w("SpotishitArtists", "track info failed track=" + trackId + " " + reason);
            return null;
        }
    }

    private static void showLoaded(Holder holder, String trackId, Info info) {
        if (info == null) {
            holder.setFailed(trackId, SystemClock.elapsedRealtime());
            // The next update of the page asks again, once the wait is over.
            holder.trackId = "";
            return;
        }
        holder.setFailed("", 0);
        TrackInfoCards.show(holder, info);
    }
}
