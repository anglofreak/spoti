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

import android.os.Handler;
import android.os.Looper;
import androidx.navigation.NavController;
import com.music.spotui.ui.artist.ArtistsSheet;
import com.music.spotui.ui.navigation.RoutesKt;
import java.lang.ref.WeakReference;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/** Opens the pages of artists from code that has no navigation of its own. */
public final class PlaybackArtists {
    private static WeakReference<NavController> navigation = new WeakReference<>(null);

    private PlaybackArtists() {}

    /** Notes the navigation that opens the pages when a caller of {@link #show} has none. */
    public static void bindNav(NavController controller) {
        navigation = new WeakReference<>(controller);
    }

    static boolean openArtist(String id, String name) {
        if (!PlaybackArtistsData.isId(id)) {
            return false;
        }
        return open(RoutesKt.artistRoute(name, id));
    }

    /** Opens the page with the whole text about an artist. */
    static void openAbout(String id, String name) {
        if (PlaybackArtistsData.isId(id)) {
            open(RoutesKt.artistAboutRoute(name, id));
        }
    }

    private static boolean open(String route) {
        NavController controller = navigation.get();
        if (controller == null) {
            return false;
        }
        try {
            controller.navigate(route);
            return true;
        } catch (RuntimeException ignored) {
            // The page that held the navigation has just been closed.
            return false;
        }
    }

    /**
     * Opens the artist of a song, or the sheet that asks for one of several ({@link ArtistsSheet}).
     * The address of the chosen page goes to {@code callback}, or to the app's navigation without
     * one. Returns false when the song is not in the catalog.
     */
    public static boolean show(String trackId, String names, Function1<String, Unit> callback) {
        if (!PlaybackArtistsData.isId(trackId)) {
            return false;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(() -> show(trackId, names, callback));
            return true;
        }
        ArtistsSheet.INSTANCE.open(trackId, names, route -> {
            if (callback == null) {
                open(route);
            } else {
                callback.invoke(route);
            }
            return Unit.INSTANCE;
        });
        return true;
    }
}
