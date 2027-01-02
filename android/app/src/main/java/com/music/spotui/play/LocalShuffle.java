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
import android.content.SharedPreferences;
import android.util.Log;
import com.music.spotui.AppContext;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyPlaybackContext;
import com.music.spotui.stream.PlaybackQueue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Framework component for local shuffle. */
public final class LocalShuffle {
    private static final String TAG = "LocalShuffle";
    private static final int OFF = 0;
    private static final int SHUFFLE = 1;
    private static final int SMART = 2;
    private static final int ALBUM = 3;
    private static final Object LOCK = new Object();
    private static final Random RANDOM = new Random();
    private static volatile int mode = -1;
    /**
     * The order before shuffling, and the shuffled list this tracker owns. Both are the list
     * without the songs added by hand (see [PlaybackQueue.list]). [original] is replaced, never
     * changed, because the session writer reads it on its own thread.
     */
    private static List<SongsModel> original;

    /** Whether the queue was shuffled without the further copies of the songs in [original]. */
    private static boolean copiesLeftOut;
    private static List<SongsModel> ours;
    private static SpotifyPlaybackContext savedContext;
    /**
     * Set by [keep] when a screen sent the shuffled list again: the list it published, and the song
     * that was current then with its row in that list. The next song notification reads and clears
     * them, so a row picked from that screen right after starts a new shuffle (see [onSong]).
     */
    private static List<SongsModel> keptList;
    private static int keptSongId = -1;
    private static int keptRow = -1;

    private LocalShuffle() {
    }

    private static int current() {
        // A guest of a Jam hears the songs in the host's order. The listener's own mode stays as it is meanwhile.
        if (com.music.spotui.room.RoomGate.dimsRepeatAndShuffle()) {
            return OFF;
        }
        int value = mode;
        if (value >= 0) {
            return value;
        }
        synchronized (LOCK) {
            if (mode < 0) {
                int saved = OFF;
                Context context = AppContext.get();
                if (context != null) {
                    saved = context.getSharedPreferences("nbplay", 0).getInt("shuffle", OFF);
                }
                mode = saved;
            }
            return mode;
        }
    }

    private static void save(int value) {
        Context context = AppContext.get();
        if (context != null) {
            SharedPreferences.Editor editor = context.getSharedPreferences("nbplay", 0).edit();
            editor.putInt("shuffle", value);
            editor.apply();
        }
    }

    public static String wire() {
        int value = current();
        return value == ALBUM ? "album_shuffle" : value == SMART ? "smart_shuffle" : value == SHUFFLE ? "shuffle" : "off";
    }

    public static boolean enabled() {
        return current() != OFF;
    }

    static boolean smart() {
        return current() == SMART;
    }

    static boolean album() {
        return current() == ALBUM;
    }

    static CurrentSongState state() {
        return SongPlayer.INSTANCE.currentState();
    }

    static List<SongsModel> queue(CurrentSongState state) {
        return state.getQueue().getValue();
    }

    static int songId(CurrentSongState state) {
        return state.getSongId().getValue();
    }

    static int indexOf(List<SongsModel> list, int songId) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getId() == songId) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The Spotify context to keep with a queue this tracker sets: none while shuffle is on (the
     * shuffled order is not the context's), and the context saved when shuffle was switched on
     * once it is off again.
     */
    private static SpotifyPlaybackContext queueContext(CurrentSongState state) {
        SpotifyPlaybackContext context = PlaybackQueue.context(state);
        synchronized (LOCK) {
            if (context != null) {
                savedContext = context;
            }
            if (current() == OFF) {
                if (context == null) {
                    context = savedContext;
                }
                savedContext = null;
            } else {
                context = null;
            }
        }
        return context;
    }

    /**
     * Sets [list], the selected [row] of it (when it is 0 or more) and the shuffle flag together,
     * so the session is saved once with all three and a restart never sees a reordered queue with
     * the old flag. Songs added by hand stay after the song playing. A shuffled list is owned by
     * this tracker from then on; the list is read back, because the state keeps the list object
     * it has when the new one is equal, and copies a list to fill in covers.
     */
    static void publish(CurrentSongState state, List<SongsModel> list, int row, boolean flag) {
        PlaybackQueue.setList(state, list, queueContext(state), row, flag);
        if (flag) {
            adopt(PlaybackQueue.list(state));
        }
    }

    static void setFlag(CurrentSongState state, boolean value) {
        state.getShuffle().setValue(value);
        // The queue change that came with the flag was saved before the flag was set; saving
        // again stores both together, so a restart does not see a shuffled queue with shuffle off.
        state.persistSessionState();
    }

    /**
     * The position of the song [songId] in [list]: the selected index when it is valid and holds
     * that song (a queue can hold the same song more than once), otherwise its first position.
     */
    static int indexFor(CurrentSongState state, List<SongsModel> list, int songId) {
        return selectedHolds(state, list, songId) ? state.getSongIndex().getValue() : indexOf(list, songId);
    }

    static boolean owns(CurrentSongState state) {
        return ours != null && PlaybackQueue.list(state) == ours;
    }

    public static void adopt(List<SongsModel> list) {
        synchronized (LOCK) {
            ours = list;
        }
    }

    /** Forgets the list that was shuffled. The mode stays. */
    public static void forget() {
        synchronized (LOCK) {
            ours = null;
            original = null;
            keptList = null;
            keptSongId = -1;
        }
    }

    /**
     * Takes a queue restored from the saved session as the shuffled order this tracker owns, so
     * the first song notification after a cold start keeps the saved order instead of shuffling
     * it again. [before] is the order before shuffling, or null when it was not saved; turning
     * shuffle off then keeps the current order.
     */
    public static void adoptRestored(List<SongsModel> queue, List<SongsModel> before) {
        if (queue == null || queue.isEmpty() || current() == OFF) {
            return;
        }
        synchronized (LOCK) {
            ours = queue;
            original = before;
            copiesLeftOut = ShuffleRules.current().getOnce();
        }
        if (before != null && smart()) {
            SmartPicker.restored(queue, before);
        }
    }

    /**
     * Takes [queue], in which other songs follow the one that plays, as the order this tracker owns
     * while shuffle is on. The order and the list before it no longer count.
     */
    public static void replacedOrder(List<SongsModel> queue) {
        synchronized (LOCK) {
            ours = current() == OFF ? null : queue;
            original = null;
            savedContext = null;
            copiesLeftOut = false;
            keptList = null;
            keptSongId = -1;
        }
    }

    /** The order before shuffling, for the saved session, or null while there is none. */
    public static List<SongsModel> orderBefore() {
        synchronized (LOCK) {
            return original;
        }
    }

    private static boolean copiesLeftOut() {
        synchronized (LOCK) {
            return copiesLeftOut;
        }
    }

    /** Records that [songs] were added to the end of the list [before], which is now [after]. */
    public static void extended(List<SongsModel> before, List<SongsModel> after, List<SongsModel> songs) {
        synchronized (LOCK) {
            if (ours == null || ours != before) {
                return;
            }
            ours = after;
            if (original != null) {
                List<SongsModel> longer = new ArrayList<SongsModel>(original);
                longer.addAll(songs);
                original = longer;
            }
        }
    }

    /**
     * Keeps ownership of the shuffled order when the queue list is replaced by a copy with the
     * same songs in the same order (a cover or a length filled in), so the next song does not
     * shuffle the queue again.
     */
    public static void replacedList(List<SongsModel> before, List<SongsModel> after) {
        if (before == null || after == null || before == after) {
            return;
        }
        synchronized (LOCK) {
            if (ours != null && ours == before) {
                ours = after;
            }
        }
    }

    /** Records that the song [track] came back into the list [before], which is now [after]. [whole] has its place in the order before shuffling. */
    public static void broughtBack(List<SongsModel> before, List<SongsModel> after, List<SongsModel> whole, String track) {
        synchronized (LOCK) {
            if (ours == null || ours != before) {
                return;
            }
            ours = after;
            if (original != null) {
                original = PlaybackQueue.completed(original, whole, track);
            }
        }
    }

    /**
     * Moves the song at row [from] of the shuffled queue up to the row after [selected], so the
     * songs between them are still to come. Used when another device, which shuffles the same list
     * in an order of its own, went on to that song. Returns the song's row afterwards; the queue is
     * left as it is while shuffle is off, or when the song is already next or was played before.
     */
    public static int moveUp(CurrentSongState state, int selected, int from) {
        List<SongsModel> queue = queue(state);
        if (current() == OFF || PlaybackQueue.active(state) || !owns(state) || selected < 0 || from <= selected + 1 || from >= queue.size()) {
            return from;
        }
        List<SongsModel> moved = new ArrayList<SongsModel>(queue);
        moved.add(selected + 1, moved.remove(from));
        publish(state, moved, -1, true);
        return selected + 1;
    }

    /**
     * Takes a list a screen sends as the queue while shuffle is on. Screens send their whole list
     * again when the listener presses play or pause on a list that is already playing, picks one
     * of its rows, or when more of the list has loaded. When [list] is the list being shuffled (it
     * holds the current song and shares at least half of the shorter of the two lists), the
     * shuffled order is kept: the songs already played stay before the current song, songs no
     * longer in the list are dropped, and songs new to the list are placed at random positions
     * among the songs still to come. Without this the queue took the list's own order while the
     * selected position still counted in the shuffled one, and the next song came from the
     * unshuffled list.
     *
     * @return true when the queue was set here; false when the caller should set [list] itself.
     */
    public static boolean keep(CurrentSongState state, List<SongsModel> list, SpotifyPlaybackContext context) {
        try {
            if (state == null || list == null || list.isEmpty() || current() == OFF) {
                return false;
            }
            List<SongsModel> queue = PlaybackQueue.list(state);
            int at = PlaybackQueue.row(state);
            if (!owns(state) || at < 0 || at >= queue.size()) {
                return false;
            }
            int id = queue.get(at).getId();
            List<SongsModel> songs = copiesLeftOut() ? ShuffleRules.withoutCopies(list, queue) : list;
            Merge result = mergeKeepingOrder(queue, at, songs, id, RANDOM);
            if (result == null) {
                return false;
            }
            synchronized (LOCK) {
                original = new ArrayList<SongsModel>(list);
                if (context != null) {
                    savedContext = context;
                }
            }
            publish(state, result.list, result.index, true);
            synchronized (LOCK) {
                keptList = ours;
                keptSongId = songId(state);
                keptRow = result.index;
            }
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "keep failed: " + error);
            return false;
        }
    }

    /** A queue built by [mergeKeepingOrder] and the position of the current song in it. */
    static final class Merge {
        final List<SongsModel> list;
        final int index;

        Merge(List<SongsModel> list, int index) {
            this.list = list;
            this.index = index;
        }
    }

    /**
     * The shuffled [queue] (current song at [at]) brought up to date with [list], or null when
     * [list] is another list: it does not hold the song [currentId], or less than half of the
     * shorter list is shared. Songs are matched by id, copy for copy, and the copies from [list]
     * are used, so new metadata is taken. Songs only in [list] are inserted at random positions
     * after the current song.
     */
    static Merge mergeKeepingOrder(List<SongsModel> queue, int at, List<SongsModel> list, int currentId, Random random) {
        java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> fresh = byId(list);
        if (!fresh.containsKey(currentId)) {
            return null;
        }
        List<SongsModel> played = new ArrayList<SongsModel>();
        List<SongsModel> upcoming = new ArrayList<SongsModel>();
        int shared = 0;
        for (int i = 0; i < queue.size(); i++) {
            java.util.ArrayDeque<SongsModel> copies = fresh.get(queue.get(i).getId());
            if (copies == null || copies.isEmpty()) {
                continue;
            }
            shared++;
            (i <= at ? played : upcoming).add(copies.poll());
        }
        if (shared * 2 < Math.min(list.size(), queue.size())) {
            return null;
        }
        List<SongsModel> added = new ArrayList<SongsModel>();
        for (SongsModel item : list) {
            java.util.ArrayDeque<SongsModel> copies = fresh.get(item.getId());
            if (copies != null && !copies.isEmpty() && copies.peek() == item) {
                added.add(copies.poll());
            }
        }
        for (SongsModel item : added) {
            upcoming.add(random.nextInt(upcoming.size() + 1), item);
        }
        List<SongsModel> out = new ArrayList<SongsModel>(played.size() + upcoming.size());
        out.addAll(played);
        out.addAll(upcoming);
        // The current song is the last of the songs already played; when the list holds fewer
        // copies of it than the queue did, its first copy is used.
        int index = -1;
        for (int i = played.size() - 1; i >= 0 && index < 0; i--) {
            if (played.get(i).getId() == currentId) {
                index = i;
            }
        }
        if (index < 0) {
            index = indexOf(out, currentId);
        }
        return new Merge(out, index);
    }

    /**
     * Shuffles the queue again: the current song stays where it is and every other song of the
     * list, including the ones already played, follows in a new random order. Used by the
     * "Shuffle again" item of the shuffle menus. Returns false when shuffle is off or nothing is
     * queued.
     */
    public static boolean reshuffle() {
        try {
            if (current() == OFF) {
                return false;
            }
            CurrentSongState state = state();
            List<SongsModel> queue = state == null ? null : PlaybackQueue.list(state);
            if (queue == null || queue.isEmpty()) {
                return false;
            }
            int row = PlaybackQueue.row(state);
            int id = row < 0 ? songId(state) : queue.get(row).getId();
            List<SongsModel> before = orderBefore();
            List<SongsModel> source = before == null ? queue : unshuffled(before, queue, row, copiesLeftOut()).list;
            List<SongsModel> shuffled = mixed(source, id);
            synchronized (LOCK) {
                original = new ArrayList<SongsModel>(source);
                copiesLeftOut = ShuffleRules.current().getOnce();
                keptList = null;
                keptSongId = -1;
            }
            publish(state, shuffled, Math.max(0, indexOf(shuffled, id)), true);
            if (current() == SMART) {
                SmartPicker.kick(state);
            }
            Log.i(TAG, "reshuffled " + shuffled.size());
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "reshuffle failed: " + error);
            return false;
        }
    }

    /** The songs of [songs] in a random order, by the listener's rules for a shuffle (see [ShuffleRules]). */
    public static List<SongsModel> order(List<SongsModel> songs) {
        return mixed(songs, null);
    }

    /**
     * [songs] in another order, by the rules of a new shuffle but with every song kept. The shuffle
     * mode and the player stay as they are. A short list is mixed again when it comes out in the
     * order it had, unless the rules allow no other one.
     */
    public static List<SongsModel> mixOnce(List<SongsModel> songs) {
        ShuffleRules rules = ShuffleRules.current();
        Set<SongsModel> recent = rules.recent(songs);
        Set<SongsModel> forgotten = rules.forgotten(songs);
        List<SongsModel> mixed = arranged(songs, null, recent, forgotten);
        for (int more = 0; more < 6 && mixed.equals(songs); more++) {
            mixed = arranged(songs, null, recent, forgotten);
        }
        return mixed;
    }

    static List<SongsModel> mixed(List<SongsModel> source, int firstId) {
        int at = indexOf(source, firstId);
        return mixed(source, at < 0 ? null : source.get(at));
    }

    private static List<SongsModel> mixed(List<SongsModel> source, SongsModel first) {
        ShuffleRules rules = ShuffleRules.current();
        List<SongsModel> songs = rules.once(source, first);
        return arranged(songs, first, rules.recent(songs), rules.forgotten(songs));
    }

    /** All [songs] in a new order for the mode: [first], the [forgotten] ones, the others, the [recent] ones. */
    private static List<SongsModel> arranged(
            List<SongsModel> songs, SongsModel first, Set<SongsModel> recent, Set<SongsModel> forgotten) {
        return current() == ALBUM
                ? albumOrder(songs, first, recent, forgotten)
                : songOrder(songs, first, recent, forgotten);
    }

    private static List<SongsModel> songOrder(
            List<SongsModel> songs, SongsModel first, Set<SongsModel> recent, Set<SongsModel> forgotten) {
        List<SongsModel> firstBucket = new ArrayList<SongsModel>();
        List<SongsModel> rest = new ArrayList<SongsModel>();
        List<SongsModel> last = new ArrayList<SongsModel>();
        boolean waiting = first != null;
        for (SongsModel item : songs) {
            if (waiting && item == first) {
                waiting = false;
            } else if (recent.contains(item)) {
                last.add(item);
            } else if (forgotten.contains(item)) {
                firstBucket.add(item);
            } else {
                rest.add(item);
            }
        }
        List<SongsModel> out = new ArrayList<SongsModel>(songs.size());
        if (first != null) {
            out.add(first);
        }
        for (List<SongsModel> part : java.util.Arrays.asList(firstBucket, rest, last)) {
            if (part.isEmpty()) {
                continue;
            }
            Collections.shuffle(part, RANDOM);
            spread(part);
            out.addAll(part);
        }
        return out;
    }

    /**
     * Album shuffle: groups songs by album, each in the order of the record where it is known and of
     * the list otherwise, shuffles the albums (including single-song albums mixed in between), spreads adjacent albums by the same artist,
     * and puts albums heard lately last and forgotten ones first. Runs in linear time for lists of
     * thousands of songs.
     */
    private static List<SongsModel> albumOrder(
            List<SongsModel> songs, SongsModel first, Set<SongsModel> recent, Set<SongsModel> forgotten) {
        java.util.LinkedHashMap<String, List<SongsModel>> grouped = new java.util.LinkedHashMap<String, List<SongsModel>>();
        String firstKey = null;
        for (int i = 0; i < songs.size(); i++) {
            SongsModel item = songs.get(i);
            String key = albumGroupKey(item, i);
            List<SongsModel> group = grouped.get(key);
            if (group == null) {
                group = new ArrayList<SongsModel>(4);
                grouped.put(key, group);
            }
            if (first != null && firstKey == null && item == first) {
                firstKey = key;
            }
            group.add(item);
        }
        for (List<SongsModel> group : grouped.values()) {
            asOnRecord(group);
        }
        List<SongsModel> out = new ArrayList<SongsModel>(songs.size());
        List<SongsModel> earlierOfFirst = null;
        if (firstKey != null) {
            List<SongsModel> active = grouped.remove(firstKey);
            if (active != null) {
                int firstPos = 0;
                while (active.get(firstPos) != first) {
                    firstPos++;
                }
                for (int i = firstPos; i < active.size(); i++) {
                    out.add(active.get(i));
                }
                if (firstPos > 0) {
                    earlierOfFirst = new ArrayList<SongsModel>(active.subList(0, firstPos));
                }
            }
        }
        List<List<SongsModel>> firstBucket = new ArrayList<List<SongsModel>>();
        List<List<SongsModel>> rest = new ArrayList<List<SongsModel>>(grouped.size());
        List<List<SongsModel>> last = new ArrayList<List<SongsModel>>();
        for (List<SongsModel> group : grouped.values()) {
            boolean allRecent = !recent.isEmpty();
            boolean allForgotten = !forgotten.isEmpty();
            for (SongsModel item : group) {
                if (allRecent && !recent.contains(item)) {
                    allRecent = false;
                }
                if (allForgotten && (!forgotten.contains(item) || recent.contains(item))) {
                    allForgotten = false;
                }
                if (!allRecent && !allForgotten) {
                    break;
                }
            }
            if (allRecent) {
                last.add(group);
            } else if (allForgotten) {
                firstBucket.add(group);
            } else {
                rest.add(group);
            }
        }
        for (List<List<SongsModel>> bucket : java.util.Arrays.asList(firstBucket, rest, last)) {
            if (bucket.isEmpty()) {
                continue;
            }
            Collections.shuffle(bucket, RANDOM);
            spreadGroups(bucket);
            for (List<SongsModel> group : bucket) {
                out.addAll(group);
            }
        }
        if (earlierOfFirst != null) {
            out.addAll(earlierOfFirst);
        }
        return out;
    }

    /** Sorts the songs of one album by their place on it, unless one of them does not state its place. */
    private static void asOnRecord(List<SongsModel> group) {
        for (SongsModel item : group) {
            if (item.getAlbumPlace() <= 0) {
                return;
            }
        }
        Collections.sort(group, java.util.Comparator.comparingInt(SongsModel::getAlbumPlace));
    }

    private static String albumGroupKey(SongsModel song, int index) {
        String album = song.getAlbum() == null ? "" : song.getAlbum().trim();
        if (album.isEmpty()) {
            return "s:" + index;
        }
        String norm = album.toLowerCase(java.util.Locale.ROOT);
        String cover = song.getCoverUri() == null ? "" : song.getCoverUri().trim();
        if (!cover.isEmpty()) {
            return "c:" + norm + "\t" + cover;
        }
        return "a:" + norm + "\t" + PlayHistory.lead(song.getSinger());
    }

    /** Moves album groups so two by the same lead artist do not follow each other where avoidable. */
    private static void spreadGroups(List<List<SongsModel>> groups) {
        int n = groups.size();
        if (n < 3) {
            return;
        }
        String[] leads = new String[n];
        for (int i = 0; i < n; i++) {
            leads[i] = PlayHistory.lead(groups.get(i).get(0).getSinger());
        }
        for (int i = 1; i < n; i++) {
            String lead = leads[i - 1];
            if (lead.isEmpty() || !lead.equals(leads[i])) {
                continue;
            }
            int j = i + 1;
            while (j < n && leads[j].equals(lead)) {
                j++;
            }
            if (j == n) {
                return;
            }
            Collections.swap(groups, i, j);
            leads[i] = leads[j];
            leads[j] = lead;
        }
    }

    /** Moves songs so that two by the same artist do not follow each other where the list allows it. */
    private static void spread(List<SongsModel> list) {
        // Each artist is read once. A list by one artist compares every pair of its rows, and
        // reading the songs again for each pair held the main thread for seconds.
        String[] leads = new String[list.size()];
        for (int i = 0; i < leads.length; i++) {
            leads[i] = PlayHistory.lead(list.get(i).getSinger());
        }
        for (int i = 1; i < leads.length; i++) {
            String lead = leads[i - 1];
            if (lead.isEmpty() || !lead.equals(leads[i])) {
                continue;
            }
            int j = i + 1;
            while (j < leads.length && leads[j].equals(lead)) {
                j++;
            }
            if (j == leads.length) {
                // Only songs by this artist are left.
                return;
            }
            Collections.swap(list, i, j);
            leads[i] = leads[j];
            leads[j] = lead;
        }
    }

    /** The mode that {@code wire} names (see {@link #wire}), or -1. */
    private static int modeOf(String wire) {
        switch (wire == null ? "" : wire) {
            case "off": return OFF;
            case "shuffle": return SHUFFLE;
            case "smart_shuffle": return SMART;
            case "album_shuffle": return ALBUM;
            default: return -1;
        }
    }

    public static boolean set(String wire) {
        if (com.music.spotui.room.RoomGate.dimsRepeatAndShuffle() && !com.music.spotui.room.RoomGate.internalPlayerCall) {
            return false;
        }
        int next = modeOf(wire);
        if (next < 0) {
            return false;
        }
        int previous = current();
        synchronized (LOCK) {
            mode = next;
        }
        save(next);
        try {
            CurrentSongState state = state();
            if (state != null) {
                apply(state, (previous == ALBUM) != (next == ALBUM));
                state.offersChanged();
            }
        } catch (Throwable error) {
            Log.w(TAG, "apply failed: " + error);
        }
        Log.i(TAG, "mode=" + wire());
        ShuffleModeState.publish(wire());
        // While a paired TV is the output, the TV plays the queue, so it gets the same mode.
        com.music.spotui.tvsync.TvCast.forwardShuffleMode(wire());
        com.music.spotui.connect.RemoteFollow.forwardShuffle(next != OFF);
        LikeBus.refreshNotification();
        return true;
    }

    /**
     * Takes the mode reported by a paired TV that is the output, or the one of a saved queue. That
     * queue is in its order already, so nothing is reordered here and nothing is sent to the TV.
     */
    public static void adoptRemote(String wire) {
        int next = modeOf(wire);
        if (next < 0) {
            return;
        }
        if (next == current()) {
            return;
        }
        synchronized (LOCK) {
            mode = next;
        }
        save(next);
        try {
            CurrentSongState state = state();
            if (state != null) {
                setFlag(state, next != OFF);
            }
        } catch (Throwable error) {
            Log.w(TAG, "flag failed: " + error);
        }
        ShuffleModeState.publish(wire());
        LikeBus.refreshNotification();
    }

    private static void apply(CurrentSongState state, boolean orderChanged) {
        List<SongsModel> queue = PlaybackQueue.list(state);
        int row = PlaybackQueue.row(state);
        if (current() == OFF) {
            Merge restored = restore(queue, row);
            if (restored != null) {
                publish(state, restored.list, restored.index, false);
            } else {
                setFlag(state, false);
            }
            return;
        }
        if ((!owns(state) || orderChanged) && !queue.isEmpty()) {
            int id = row < 0 ? songId(state) : queue.get(row).getId();
            List<SongsModel> before = orderBefore();
            List<SongsModel> source = owns(state) && before != null
                    ? unshuffled(before, queue, row, copiesLeftOut()).list
                    : queue;
            start(state, source, id);
        } else {
            setFlag(state, true);
        }
        if (current() == SMART) {
            SmartPicker.kick(state);
        }
    }

    /** Shuffles [list] with the song [id] first, and keeps its order for when shuffle is off again. */
    private static void start(CurrentSongState state, List<SongsModel> list, int id) {
        List<SongsModel> shuffled = mixed(list, id);
        synchronized (LOCK) {
            original = new ArrayList<SongsModel>(list);
            copiesLeftOut = ShuffleRules.current().getOnce();
        }
        publish(state, shuffled, indexOf(shuffled, id), true);
    }

    /** The order before shuffling, brought up to date with [queue], or null when there is none. */
    private static Merge restore(List<SongsModel> queue, int row) {
        List<SongsModel> before;
        synchronized (LOCK) {
            before = original;
            original = null;
            ours = null;
            keptList = null;
            keptSongId = -1;
        }
        Merge restored = before == null || queue.isEmpty() ? null : unshuffled(before, queue, row, copiesLeftOut());
        SmartPicker.reset();
        return restored;
    }

    /**
     * The songs of the shuffled [queue] in the order [before] shuffling. Songs removed from the
     * queue meanwhile stay out; with [copiesLeftOut] the copies come back that the shuffle played
     * once (see [ShuffleRules]). Songs to come that were not in that order follow the current
     * song (row [at] of [queue]), except the picks of Smart Shuffle, which leave with it. A
     * current song that was not in that order itself comes after the song played before it.
     */
    static Merge unshuffled(List<SongsModel> before, List<SongsModel> queue, int at, boolean copiesLeftOut) {
        java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> left = byId(queue);
        List<SongsModel> out = new ArrayList<SongsModel>(queue.size());
        ShuffleRules.Met queued = copiesLeftOut ? ShuffleRules.met(queue) : null;
        for (SongsModel item : before) {
            java.util.ArrayDeque<SongsModel> copies = left.get(item.getId());
            if (copies != null && !copies.isEmpty()) {
                out.add(copies.poll());
            } else if (queued != null && queued.has(item)) {
                out.add(item);
            }
        }
        SongsModel now = at >= 0 && at < queue.size() ? queue.get(at) : null;
        int index = now == null ? -1 : rowOf(out, now);
        if (now != null && index < 0) {
            int after = -1;
            for (int i = at - 1; i >= 0 && after < 0; i--) {
                after = rowOf(out, queue.get(i));
            }
            index = after + 1;
            out.add(index, now);
        }
        Set<SongsModel> unplaced = Collections.newSetFromMap(new java.util.IdentityHashMap<SongsModel, Boolean>());
        for (java.util.ArrayDeque<SongsModel> copies : left.values()) {
            unplaced.addAll(copies);
        }
        List<SongsModel> added = new ArrayList<SongsModel>();
        for (int i = at + 1; i < queue.size(); i++) {
            SongsModel item = queue.get(i);
            if (unplaced.contains(item) && !SmartPicker.picked(item)) {
                added.add(item);
            }
        }
        out.addAll(index + 1, added);
        return new Merge(out, index);
    }

    /** The songs of [list] by id, the copies of a song in their order. */
    private static java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> byId(List<SongsModel> list) {
        java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> out = new java.util.HashMap<Integer, java.util.ArrayDeque<SongsModel>>();
        for (SongsModel item : list) {
            java.util.ArrayDeque<SongsModel> copies = out.get(item.getId());
            if (copies == null) {
                copies = new java.util.ArrayDeque<SongsModel>();
                out.put(item.getId(), copies);
            }
            copies.add(item);
        }
        return out;
    }

    /** The row of [list] that holds the object [song], or -1. */
    private static int rowOf(List<SongsModel> list, SongsModel song) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == song) {
                return i;
            }
        }
        return -1;
    }

    public static void onSong(CurrentSongState state, int id) {
        try {
            List<SongsModel> queue = queue(state);
            int at = indexOf(queue, id);
            if (at >= 0) {
                PlayHistory.started(Song.of(queue.get(at)));
            }
            List<SongsModel> kept;
            int keptFrom;
            int keptAt;
            synchronized (LOCK) {
                kept = keptList;
                keptFrom = keptSongId;
                keptAt = keptRow;
                keptList = null;
                keptSongId = -1;
            }
            if (current() == OFF || queue.isEmpty()) {
                return;
            }
            List<SongsModel> list = PlaybackQueue.list(state);
            if (kept != null && kept == list && id != keptFrom && pickedFromList(state, queue, keptAt, id)) {
                // As a new start of the list, the picked song plays first and the rest is shuffled anew.
                List<SongsModel> before = orderBefore();
                start(state, before != null && indexOf(before, id) >= 0 ? before : list, id);
            } else if (!owns(state)) {
                // A new list. While a song added by hand starts, the list waits for its own next song.
                int row = PlaybackQueue.row(state);
                if (PlaybackQueue.active(state) && (row < 0 || list.get(row).getId() != id)) {
                    return;
                }
                start(state, list, id);
            } else {
                state.applyQueueState(null, null, PlaybackQueue.active(state) ? -1 : indexFor(state, queue, id), true, 0);
            }
            if (current() == SMART) {
                SmartPicker.kick(state);
            }
        } catch (Throwable error) {
            Log.w(TAG, "onSong failed: " + error);
        }
    }

    /**
     * True when the song [id] was picked on the screen that sent its list again, and not reached
     * through the shuffled [queue]. The screen selects the row the song has in its own list, which
     * in the queue nearly always holds another song. When both hold the same song there, only
     * Next or Previous from the row [from] go on in the queue.
     */
    private static boolean pickedFromList(CurrentSongState state, List<SongsModel> queue, int from, int id) {
        if (!selectedHolds(state, queue, id)) {
            return true;
        }
        List<SongsModel> sent = orderBefore();
        int steps = Math.floorMod(state.getSongIndex().getValue() - from, queue.size());
        return sent != null && selectedHolds(state, sent, id) && steps != 1 && steps != queue.size() - 1;
    }

    /** True when the selected index of [state] holds the song [songId] in [list]. */
    private static boolean selectedHolds(CurrentSongState state, List<SongsModel> list, int songId) {
        int at = state.getSongIndex().getValue();
        return at >= 0 && at < list.size() && list.get(at).getId() == songId;
    }

    public static void noted(CurrentSongState state, boolean shuffled, List<SongsModel> source) {
        try {
            if (shuffled) {
                if (current() == OFF) {
                    synchronized (LOCK) {
                        mode = SHUFFLE;
                    }
                    save(SHUFFLE);
                }
                List<SongsModel> now = queue(state);
                synchronized (LOCK) {
                    original = source == null ? null : new ArrayList<SongsModel>(source);
                    copiesLeftOut = ShuffleRules.current().getOnce();
                    ours = now;
                    keptList = null;
                    keptSongId = -1;
                }
            } else if (current() != OFF) {
                synchronized (LOCK) {
                    mode = OFF;
                    original = null;
                    ours = null;
                    keptList = null;
                    keptSongId = -1;
                }
                save(OFF);
                SmartPicker.reset();
            }
            ShuffleModeState.publish(wire());
            LikeBus.refreshNotification();
        } catch (Throwable error) {
            Log.w(TAG, "noted failed: " + error);
        }
    }

    public static void legacy(CurrentSongState state) {
        setFlag(state, current() != OFF);
    }
}
