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

import static com.music.spotui.stream.CardStyle.dp;
import static com.music.spotui.stream.CardStyle.round;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.music.spotui.extensions.ExtensionOverlays;
import com.music.spotui.library.FollowedArtists;
import com.music.spotui.stream.PlaybackTrackInfo.Credit;
import com.music.spotui.stream.PlaybackTrackInfo.CreditGroup;
import com.music.spotui.stream.PlaybackTrackInfo.Holder;
import com.music.spotui.stream.PlaybackTrackInfo.Info;
import com.music.spotui.ui.artist.CreditsSheet;
import com.music.spotui.ui.artist.FollowButton;
import com.music.spotui.ui.artist.ShortTextView;
import com.music.spotui.ui.artist.VerifiedDrawable;
import com.music.spotui.ui.theme.AppFonts;
import com.music.spotui.ui.theme.ColorKt;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Draws the cards "About the artist" and "Credits" below the lyrics of the song that plays. What
 * stands on them, its sizes and its places follow the same cards of the official app; the round
 * corners and the space around the cards are those of the page's other cards.
 */
final class TrackInfoCards {
    private static final int SURFACE = 0xff2b363a;
    private static final int TEXT = 0xffc8ecfa;
    private static final int HIGHLIGHT = 0xffff5364;

    /** What stands in the place of the picture until it is loaded. */
    private static final int PICTURE_SURFACE = 0xff344044;

    /** The height of the artist's picture, as a part of its width. */
    private static final float PICTURE_RATIO = 0.67f;

    /** How many people the card names. The sheet behind "Show all" has them all. */
    private static final int SHOWN_CREDITS = 3;

    /** The part of the credits that names the artists of the song. */
    private static final String ARTISTS = "Artist";

    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    private TrackInfoCards() {}

    static LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(MATCH, WRAP);
    }

    /** Replaces the cards in [holder] by the ones for [info]. */
    static void show(Holder holder, Info info) {
        Context context = holder.getContext();
        holder.cards.removeAllViews();
        if (!info.artistId.isEmpty()) {
            holder.cards.addView(about(context, info), cardPlace(context));
        }
        List<Credit> credits = new ArrayList<>(info.credits);
        String extensionLine = ExtensionOverlays.creditLineFor(holder.trackId);
        if (extensionLine != null && !extensionLine.isEmpty()) {
            credits.add(new Credit("Blocks Demo", extensionLine, ""));
        }
        Set<String> artists = artistsOf(info);
        if (!credits.isEmpty()) {
            holder.cards.addView(
                    credits(context, holder.trackId, credits, artists), cardPlace(context));
        }
        artists.add(info.artistId);
        FollowedArtists.look(context, artists);
    }

    /** The ids of the song's own artists, who can be followed from the credits. */
    private static Set<String> artistsOf(Info info) {
        Set<String> artists = new HashSet<>();
        for (CreditGroup group : info.groups) {
            if (group.name.equals(ARTISTS)) {
                for (Credit credit : group.people) {
                    artists.add(credit.artistId);
                }
            }
        }
        artists.remove("");
        return artists;
    }

    private static LinearLayout.LayoutParams cardPlace(Context context) {
        LinearLayout.LayoutParams params = fullWidth();
        params.setMargins(dp(context, 16), 0, dp(context, 16), dp(context, 24));
        return params;
    }

    private static LinearLayout card(Context context) {
        LinearLayout card = column(context);
        card.setBackground(round(ThemeStore.map(SURFACE), dp(context, 25)));
        card.setClipToOutline(true);
        return card;
    }

    private static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private static LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    /** Layout parameters for the part of a row that takes the width the others leave. */
    private static LinearLayout.LayoutParams remainingWidth() {
        return new LinearLayout.LayoutParams(0, WRAP, 1);
    }

    /** One line of text in letters of [size], in a row that is [height] tall; both grow with the system's text size. */
    private static TextView line(
            Context context, String value, float size, float height, int color, int weight) {
        TextView view = new TextView(context);
        Lang.setText(view, value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(AppFonts.face(context, weight, weight >= 700));
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        view.setMinHeight(sp(context, height));
        view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private static TextView heading(Context context, String value, int color) {
        TextView heading = line(context, value, 16, 22.1f, color, 700);
        ViewCompat.setAccessibilityHeading(heading, true);
        return heading;
    }

    private static TextView small(Context context, String value) {
        return line(context, value, 13, 17.9f, grey(), 400);
    }

    /** The grey of small text. A Compose colour holds the ARGB value in its upper half. */
    private static int grey() {
        return (int) (ColorKt.getPageGrey() >>> 32);
    }

    private static int sp(Context context, float value) {
        return Math.round(
                TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP,
                        value,
                        context.getResources().getDisplayMetrics()));
    }

    /** A tap on the card opens the artist's page, and one on the text the page with all of it. */
    private static View about(Context context, Info info) {
        LinearLayout card = card(context);
        card.setOnClickListener(
                view -> PlaybackArtists.openArtist(info.artistId, info.artistName));
        if (info.image.isEmpty()) {
            TextView heading = heading(context, "About the artist", ThemeStore.map(TEXT));
            heading.setPadding(dp(context, 16), dp(context, 16), dp(context, 16), 0);
            card.addView(heading);
        } else {
            card.addView(picture(context, info), fullWidth());
        }
        LinearLayout body = column(context);
        int side = dp(context, 16);
        body.setPadding(side, side, side, side);
        LinearLayout row = row(context);
        row.addView(nameAndNumbers(context, info), remainingWidth());
        row.addView(followButton(context, info.artistId, info.artistName), followPlace(context));
        body.addView(row);
        if (!info.biography.isEmpty()) {
            LinearLayout.LayoutParams place = fullWidth();
            place.topMargin = dp(context, 16);
            ShortTextView text =
                    new ShortTextView(
                            context,
                            info.biography,
                            grey(),
                            ThemeStore.map(TEXT));
            text.setOnClickListener(
                    view -> PlaybackArtists.openAbout(info.artistId, info.artistName));
            body.addView(text, place);
        }
        card.addView(body);
        return card;
    }

    /** The artist's picture with the heading of the card on a shade at its top. */
    private static View picture(Context context, Info info) {
        PictureFrame frame = new PictureFrame(context);
        ImageView image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(ThemeStore.map(PICTURE_SURFACE));
        image.setContentDescription(info.artistName);
        frame.addView(image, new FrameLayout.LayoutParams(MATCH, MATCH));
        View shade = new View(context);
        shade.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x40000000, 0x00000000}));
        frame.addView(shade, new FrameLayout.LayoutParams(MATCH, MATCH));
        TextView heading = heading(context, "About the artist", Color.WHITE);
        heading.setShadowLayer(dp(context, 3), 0, 0, 0x60000000);
        FrameLayout.LayoutParams place =
                new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
        place.setMargins(dp(context, 16), dp(context, 16), dp(context, 16), 0);
        frame.addView(heading, place);
        // The size to load is known once the picture has its place on the page.
        int widest = context.getResources().getDisplayMetrics().widthPixels - dp(context, 32);
        image.post(() -> {
            int width = image.getWidth() > 0 ? image.getWidth() : widest;
            int height =
                    image.getHeight() > 0 ? image.getHeight() : Math.round(widest * PICTURE_RATIO);
            load(image, info.image, width, height);
        });
        return frame;
    }

    /** Takes its height from its width. */
    private static final class PictureFrame extends FrameLayout {
        PictureFrame(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int height = Math.round(MeasureSpec.getSize(widthSpec) * PICTURE_RATIO);
            super.onMeasure(
                    widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    private static void load(ImageView view, String url, int width, int height) {
        try {
            ((RequestBuilder)
                            Glide.with(view)
                                    .load(url)
                                    .override(Math.max(1, width), Math.max(1, height))
                                    .centerCrop())
                    .into(view);
        } catch (Throwable ignored) {
            // Glide refuses a page that has just been closed.
        }
    }

    private static LinearLayout nameAndNumbers(Context context, Info info) {
        LinearLayout words = column(context);
        if (info.worldRank > 0) {
            String rank = NumberFormat.getIntegerInstance().format(info.worldRank);
            words.addView(small(context, Lang.format("#{} in Top Artists", rank)));
        }
        TextView name =
                line(context, Lang.name(info.artistName), 20, 24, ThemeStore.map(TEXT), 700);
        name.setMaxLines(2);
        if (info.verified) {
            Drawable badge = new VerifiedDrawable(dp(context, 16));
            name.setCompoundDrawablesRelative(null, null, badge, null);
            name.setCompoundDrawablePadding(dp(context, 4.2f));
            name.setContentDescription(info.artistName + ", " + Lang.t("Verified by Spotify"));
        }
        // As wide as the name, so that the badge follows its last letter.
        words.addView(name, below(context, info.worldRank > 0 ? 4.2f : 0));
        String count = PlaybackTrackInfo.listeners(info.listeners);
        if (!count.isEmpty()) {
            words.addView(small(context, count), below(context, 4.2f));
        }
        return words;
    }

    private static LinearLayout.LayoutParams below(Context context, float space) {
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(WRAP, WRAP);
        place.topMargin = dp(context, space);
        return place;
    }

    private static View credits(
            Context context, String trackId, List<Credit> credits, Set<String> artists) {
        LinearLayout card = card(context);
        card.setPadding(dp(context, 24), dp(context, 3), dp(context, 24), dp(context, 8));
        LinearLayout header = row(context);
        header.setMinimumHeight(dp(context, 48));
        header.addView(heading(context, "Credits", ThemeStore.map(TEXT)), remainingWidth());
        if (!trackId.isEmpty()) {
            TextView all =
                    line(context, "Show all", 13, 17.9f, ThemeStore.map(HIGHLIGHT), 700);
            all.setMinHeight(dp(context, 48));
            all.setPaddingRelative(dp(context, 16), 0, 0, 0);
            all.setOnClickListener(view -> CreditsSheet.INSTANCE.open(trackId));
            header.addView(all);
        }
        card.addView(header, below(context, 0));
        header.getLayoutParams().width = MATCH;
        for (Credit credit : credits.subList(0, Math.min(SHOWN_CREDITS, credits.size()))) {
            card.addView(credit(context, credit, artists.contains(credit.artistId)), fullWidth());
        }
        return card;
    }

    /** Someone who worked on the song. Only its artists have the button Follow, as in the official app. */
    private static View credit(Context context, Credit credit, boolean artist) {
        LinearLayout row = row(context);
        row.setPadding(0, dp(context, 8), 0, dp(context, 8));
        LinearLayout words = column(context);
        words.addView(line(context, Lang.name(credit.name), 16, 22.1f, ThemeStore.map(TEXT), 400));
        if (!credit.role.isEmpty()) {
            // Each role is translated by itself.
            List<String> roles = new ArrayList<>();
            for (String role : credit.role.split(Credit.ROLE_SEPARATOR)) {
                roles.add(Lang.t(role));
            }
            words.addView(
                    small(context, Lang.name(String.join(" • ", roles))), below(context, 6));
        }
        row.addView(words, remainingWidth());
        if (!credit.artistId.isEmpty()) {
            words.setOnClickListener(
                    view -> PlaybackArtists.openArtist(credit.artistId, credit.name));
        }
        if (artist) {
            row.addView(
                    followButton(context, credit.artistId, credit.name), followPlace(context));
        }
        return row;
    }

    private static LinearLayout.LayoutParams followPlace(Context context) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP, WRAP);
        params.setMarginStart(dp(context, 12));
        return params;
    }

    private static View followButton(Context context, String artistId, String artistName) {
        FollowButton button = new FollowButton(context);
        button.show(artistId, artistName);
        return button;
    }
}
