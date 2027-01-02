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
import android.view.View;
import androidx.navigation.NavController;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.LikedSongPrefKt;
import com.music.spotui.playlistedit.Added;
import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.data.preferences.RecentItemsPrefKt;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.podcast.EpisodePages;
import com.music.spotui.ui.components.SaveSheet;
import com.music.spotui.ui.components.SongTapAsk;
import com.music.spotui.ui.navigation.RoutesKt;
import com.music.spotui.ui.viewmodel.SearchViewModel;
import kotlin.Unit;

/** What the rows of an opened search do: play, save and open pages. */
final class SearchActions {
    private static final String TAG = "SearchOverlay";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final SearchPage page;
    private final SearchHistory history;

    SearchActions(SearchPage page, SearchHistory history) {
        this.page = page;
        this.history = history;
    }

    /** Opens or plays what a tapped row stands for. */
    void open(SearchRow row) {
        if (row.hit != null) {
            openHit(row.hit);
        } else if (row.recent != null) {
            openRecent(row.recent);
        }
    }

    private void openHit(SearchApi.Hit hit) {
        switch (hit.type) {
            case SearchApi.QUERY -> page.submit(hit.title);
            case SearchApi.TRACK -> {
                SongsModel song = SearchSongs.of(hit);
                playTapped(song, SearchSongs.recent(song));
            }
            case SearchApi.EPISODE -> {
                SongsModel episode = SearchSongs.of(hit);
                history.add(SearchSongs.recent(episode));
                goTo(EpisodePages.route(episode));
            }
            case SearchApi.ARTIST -> {
                history.add(SearchSongs.recentArtist(hit));
                goTo(RoutesKt.artistRoute(hit.title, hit.id));
            }
            case SearchApi.ALBUM -> {
                String key = hit.id.isEmpty() ? hit.title : hit.id;
                history.add(SearchSongs.recent("album", key, hit.title, hit.artists, hit.image));
                goTo(RoutesKt.albumRoute(hit.title, hit.artists, "", hit.id));
            }
            case SearchApi.PLAYLIST -> {
                history.add(
                        SearchSongs.recent("playlist", hit.id, hit.title, hit.detail, hit.image));
                goTo(RoutesKt.playlistRoute(hit.id, hit.title));
            }
            case SearchApi.SHOW -> {
                history.add(SearchSongs.recent("show", hit.id, hit.title, hit.detail, hit.image));
                goTo(showRoute(hit));
            }
            case SearchApi.GENRE -> goTo(RoutesKt.categoryRoute(hit.title, hit.title));
            default -> {
                // Every type of SearchApi has its case.
            }
        }
    }

    /** Audiobooks open their own page, which looks for a free recording. */
    private static String showRoute(SearchApi.Hit hit) {
        if (!"Audiobook".equals(hit.kind)) {
            return RoutesKt.showRoute(hit.id, hit.title);
        }
        return RoutesKt.audiobookRoute(
                SearchSongs.orEmpty(hit.id),
                SearchSongs.orEmpty(hit.title),
                SearchSongs.orEmpty(hit.detail),
                SearchSongs.orEmpty(hit.image));
    }

    private void openRecent(RecentItem recent) {
        String name = recent.getName();
        String key = recent.getKey();
        if ("song".equals(recent.getType()) && !SearchSongs.isEpisode(recent)) {
            playTapped(SearchSongs.of(recent), recent);
            return;
        }
        history.add(recent);
        switch (recent.getType()) {
            case "artist" -> goTo(RoutesKt.artistRoute(name, RecentItemsPrefKt.getCatalogId(recent)));
            case "show" -> goTo(RoutesKt.showRoute(key, name));
            case "album" ->
                    goTo(
                            RoutesKt.albumRoute(
                                    name, recent.getSinger(), "", RecentItemsPrefKt.getCatalogId(recent)));
            case "playlist" -> goTo(RoutesKt.playlistRoute(key, name));
            case "song" -> goTo(EpisodePages.route(SearchSongs.of(recent)));
            default -> {
                // An entry of a newer version of the app, of which nothing is known.
            }
        }
    }

    /** Opens the page [route]; the search steps aside once the page is on its way. */
    void goTo(String route) {
        NavController navigation = page.host().navigation();
        page.hideKeyboard();
        try {
            navigation.navigate(route);
        } catch (RuntimeException error) {
            Log.w(TAG, "navigate failed: " + error);
        }
        MAIN.post(() -> SearchOverlay.close(true));
    }

    /** Plays the song or episode of [row], or pauses it when it is the current one. */
    void playOrPause(SearchRow row) {
        SongsModel song = row.song();
        if (song.getId() == page.playingId()) {
            SongPlayer.INSTANCE.togglePlayback();
            return;
        }
        history.add(row.recent == null ? SearchSongs.recent(song) : row.recent);
        page.hideKeyboard();
        play(song);
    }

    /** Plays [song], or asks first when the listener wants that, and keeps it in the history as [recent]. */
    private void playTapped(SongsModel song, RecentItem recent) {
        SongTapAsk.INSTANCE.handle(song, () -> {
            history.add(recent);
            page.hideKeyboard();
            play(song);
            page.recentsChanged();
            return Unit.INSTANCE;
        });
    }

    private void play(SongsModel song) {
        SearchViewModel viewModel = page.host().viewModel();
        viewModel.startRadioFromSong(song);
        SongPlayer.playPicked(song.getUrl(), page.host().context());
        viewModel.updateSongState(
                song.getCoverUri(),
                song.getTitle(),
                song.getSinger(),
                true,
                song.getId(),
                0,
                song.getAlbum());
        page.nowPlays(song.getId());
    }

    /** Adds the song or episode of [row] to the queue, as a swipe does in the other lists of songs. */
    void addToQueue(SearchRow row) {
        SongsModel song = row.song();
        if (song != null) {
            page.host().viewModel().addToQueue(song);
        }
    }

    /** Whether the song of [row] is in Liked Songs or in a playlist of the listener. */
    boolean isAdded(SearchRow row) {
        if (row.songId == 0) {
            return false;
        }
        if (LikedSongPrefKt.isSongLiked(page.host().context(), String.valueOf(row.songId))) {
            return true;
        }
        SongsModel song = row.song();
        if (song == null) {
            return false;
        }
        Added.ask(song.getSpotifyTrackId());
        return Added.known(song.getSpotifyTrackId());
    }

    /** A tap on a row's save button: likes the song and shows where it is saved. */
    void save(View button, SearchRow row) {
        SongsModel song = row.song();
        if (song != null) {
            SaveSheet.tap(page.host().context(), button, song);
        }
    }
}
