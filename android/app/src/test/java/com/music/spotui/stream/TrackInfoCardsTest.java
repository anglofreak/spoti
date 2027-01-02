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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import com.music.spotui.ui.artist.FollowButton;
import com.music.spotui.ui.artist.ShortTextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The cards "About the artist" and "Credits" in another language. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class TrackInfoCardsTest {
    private final Context context = RuntimeEnvironment.getApplication();

    @After
    public void tearDown() {
        TestLanguage.reset(context);
    }

    private static List<String> texts(View view) {
        List<String> texts = new ArrayList<>();
        if (view instanceof TextView text) {
            texts.add(text.getText().toString());
        }
        if (view instanceof ShortTextView) {
            texts.add(view.getContentDescription().toString());
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                texts.addAll(texts(group.getChildAt(i)));
            }
        }
        return texts;
    }

    @Test
    public void namesAndTheBiographyAreShownAsWritten() {
        TestLanguage.use(
                context,
                "es",
                Map.of(
                        "Home", "Inicio",
                        "Queue", "Cola",
                        "Library", "Biblioteca",
                        "Lyrics", "Letra",
                        "Composer", "Compositor",
                        "Producer", "Productor",
                        "Credits", "Créditos"));
        PlaybackTrackInfo.Info info = new PlaybackTrackInfo.Info();
        info.artistId = "4cOdK2wGLETKBW3PvgPWqT";
        info.artistName = "Home";
        info.biography = "Queue";
        info.credits.add(new PlaybackTrackInfo.Credit("Library", "Composer • Producer", ""));
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        PlaybackTrackInfo.Holder holder = new PlaybackTrackInfo.Holder(activity, new View(activity));
        TrackInfoCards.show(holder, info);

        List<String> texts = texts(holder.cards);
        assertTrue(texts.toString(), texts.containsAll(List.of("Créditos", "Compositor • Productor")));
        assertTrue(texts.contains("Home"));
        assertTrue(texts.contains("Queue"));
        assertTrue(texts.contains("Library"));
        assertFalse(texts.contains("Inicio"));
        assertEquals(1, texts.stream().filter("Library"::equals).count());
    }

    private static List<FollowButton> followButtons(View view) {
        List<FollowButton> found = new ArrayList<>();
        if (view instanceof FollowButton button) {
            found.add(button);
        } else if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                found.addAll(followButtons(group.getChildAt(i)));
            }
        }
        return found;
    }

    @Test
    public void onlyTheSongsOwnArtistsCanBeFollowedInTheCredits() {
        PlaybackTrackInfo.Info info = new PlaybackTrackInfo.Info();
        info.artistId = "3YQKmKGau1PzlVlkL1iodx";
        info.artistName = "Main";
        PlaybackTrackInfo.Credit main = new PlaybackTrackInfo.Credit("Main", "Main Artist", info.artistId);
        info.credits.add(main);
        info.groups.add(new PlaybackTrackInfo.CreditGroup("Artist", List.of(main)));
        info.credits.add(new PlaybackTrackInfo.Credit("Writer", "Composer", "4cOdK2wGLETKBW3PvgPWqT"));
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        PlaybackTrackInfo.Holder holder = new PlaybackTrackInfo.Holder(activity, new View(activity));
        TrackInfoCards.show(holder, info);

        // One on the card about the artist and one beside the artist in the credits.
        assertEquals(2, followButtons(holder.cards).size());
    }
}
