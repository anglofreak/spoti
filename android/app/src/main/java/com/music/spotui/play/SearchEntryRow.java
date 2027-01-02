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

import static com.music.spotui.play.SearchStyle.MATCH;
import static com.music.spotui.play.SearchStyle.WRAP;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.R;
import com.music.spotui.stream.Lang;
import com.music.spotui.ui.artist.FollowButton;
import com.music.spotui.ui.artist.VerifiedDrawable;
import com.music.spotui.ui.components.Haptics;
import com.music.spotui.ui.components.QueueSwipeView;
import com.music.spotui.ui.components.SaveMarkDrawable;

/**
 * The view of a song, artist, album, playlist or podcast in an opened search: the picture, two
 * lines of text, and the buttons that the row has. A swipe to the right adds a song or episode to
 * the queue, as in every other list of songs.
 */
final class SearchEntryRow extends SearchRowAdapter.RowView {
    private static final float PICTURE = 48;

    private final SearchPage page;
    private final SearchStyle style;
    private final QueueSwipeView swipe;

    /** What the swipe moves: everything the row shows. */
    private final LinearLayout line;

    private final ImageView picture;
    private final TextView title;
    private final TextView explicitMark;
    private final TextView detail;
    private final FollowButton followButton;
    private final ImageView menuButton;

    /** Saves a song, or plays an episode. */
    private final ImageView mainButton;

    private final SaveMarkDrawable savedMark;
    private final ImageView removeButton;

    /** The badge behind the name of a verified artist, made when a row first needs it. */
    private Drawable badge;

    /** The row that the view shows now. */
    private SearchRow row;

    SearchEntryRow(Context context, SearchPage page, SearchStyle style) {
        super(new QueueSwipeView(context, style.row()));
        this.page = page;
        this.style = style;
        swipe = (QueueSwipeView) view;
        line = (LinearLayout) swipe.getRow();
        picture = style.picture(SearchApi.SQUARE, PICTURE);
        title = style.label(16, style.text, style.regular);
        explicitMark = createExplicitMark();
        detail = style.label(14, style.subtext, style.regular);
        followButton = new FollowButton(context);
        menuButton = style.button(SearchIcons.MORE, style.subtext, 24, 0);
        Lang.describe(menuButton, "More options");
        savedMark =
                new SaveMarkDrawable(
                        style.dp(22),
                        style.dp(1.6f),
                        style.subtext,
                        style.accent,
                        style.background);
        mainButton = new ImageView(context);
        mainButton.setScaleType(ImageView.ScaleType.CENTER);
        mainButton.setImageDrawable(savedMark);
        mainButton.setBackground(SearchStyle.iconRipple());
        removeButton = style.button(SearchIcons.CLOSE, style.subtext, 24, 0);
        Lang.describe(removeButton, "Remove");
        arrange();
        listen();
    }

    private TextView createExplicitMark() {
        TextView mark = style.label(9, style.background, style.bold);
        Lang.setText(mark, "E");
        mark.setGravity(Gravity.CENTER);
        mark.setIncludeFontPadding(false);
        mark.setBackground(SearchStyle.round(style.subtext, style.dp(2)));
        return mark;
    }

    private void arrange() {
        LinearLayout detailLine = style.row();
        LinearLayout.LayoutParams markParams = style.size(15, 15);
        markParams.setMarginEnd(style.dp(6));
        detailLine.addView(explicitMark, markParams);
        detailLine.addView(detail, style.remainingWidth(0));

        LinearLayout words = style.column();
        words.setGravity(Gravity.CENTER_VERTICAL);
        // As wide as its text, so that the badge follows the last letter.
        words.addView(title, new LinearLayout.LayoutParams(WRAP, WRAP));
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(MATCH, WRAP);
        detailParams.topMargin = style.dp(2);
        words.addView(detailLine, detailParams);

        line.setMinimumHeight(style.dp(64));
        line.setBackground(SearchStyle.rowRipple());
        line.addView(picture, style.size(PICTURE, PICTURE));
        line.addView(words, style.remainingWidth(12));
        LinearLayout.LayoutParams followParams = new LinearLayout.LayoutParams(WRAP, style.dp(48));
        followParams.setMarginStart(style.dp(12));
        line.addView(followButton, followParams);
        line.addView(menuButton, style.size(48, 48));
        line.addView(mainButton, style.size(48, 48));
        line.addView(removeButton, style.size(48, 48));
    }

    private void listen() {
        SearchActions actions = page.actions();
        line.setOnClickListener(v -> actions.open(row));
        line.setOnLongClickListener(
                v -> {
                    Haptics.follow(v);
                    page.openMenu(row);
                    return true;
                });
        menuButton.setOnClickListener(v -> page.openMenu(row));
        removeButton.setOnClickListener(v -> page.removeRecent(row.recent));
        mainButton.setOnClickListener(
                v -> {
                    if (row.playButton) {
                        actions.playOrPause(row);
                    } else {
                        actions.save(v, row);
                    }
                });
    }

    @Override
    void show(SearchRow row) {
        if (this.row != null && this.row.songId != row.songId) {
            // The same song can be shown again while it is swiped; another one starts in its place.
            swipe.reset();
        }
        this.row = row;
        swipe.onAddToQueue(row.hasMenu() ? () -> page.actions().addToQueue(row) : null);
        boolean playing = row.songId != 0 && row.songId == page.playingId();
        title.setText(row.title);
        title.setTextColor(playing ? style.brand : style.text);
        showBadge(row.verified);
        Lang.setText(detail, row.detail);
        // Without a second line the name stands in the middle of the picture.
        show((View) detail.getParent(), !row.detail.isEmpty() || row.explicit);
        show(explicitMark, row.explicit);
        show(followButton, !row.followId.isEmpty());
        if (!row.followId.isEmpty()) {
            followButton.show(row.followId, row.title);
        }
        show(menuButton, row.menuButton);
        show(mainButton, row.saveButton || row.playButton);
        show(removeButton, row.removeButton);
        line.setPaddingRelative(
                style.dp(16), style.dp(8), row.hasButtons() ? 0 : style.dp(16), style.dp(8));
        line.setLongClickable(row.hasMenu());
        if (row.playButton) {
            showPlay();
        } else {
            showSaved(row);
        }
        showPicture(row);
    }

    private void showBadge(boolean verified) {
        if (verified && badge == null) {
            badge = new VerifiedDrawable(style.dp(12.2f));
            title.setCompoundDrawablePadding(style.dp(4.2f));
        }
        title.setCompoundDrawablesRelative(null, null, verified ? badge : null, null);
        title.setContentDescription(
                verified ? title.getText() + ", " + Lang.t("Verified by Spotify") : null);
    }

    private static void show(View part, boolean shown) {
        part.setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    private void showPlay() {
        mainButton.setImageResource(R.drawable.wgt_ic_play);
        mainButton.setImageTintList(ColorStateList.valueOf(style.text));
        Lang.describe(mainButton, "Play");
    }

    private void showSaved(SearchRow row) {
        if (mainButton.getDrawable() != savedMark) {
            mainButton.setImageTintList(null);
            mainButton.setImageDrawable(savedMark);
        }
        if (row.saveButton) {
            boolean saved = page.actions().isAdded(row);
            savedMark.show(row.songId, saved);
            Lang.describe(mainButton, saved ? "Saved" : "Add to Liked Songs");
        }
    }

    private void showPicture(SearchRow row) {
        style.setShape(picture, row.shape, PICTURE);
        if (!row.image.isEmpty()) {
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            CoverLoader.load(picture, row.image, style.dp(PICTURE));
            return;
        }
        CoverLoader.clear(picture);
        picture.setScaleType(ImageView.ScaleType.CENTER);
        picture.setImageDrawable(new SearchIcons(iconOf(row), style.subtext, style.dp(24), 0));
    }

    /** The icon of a row without a picture. */
    private static int iconOf(SearchRow row) {
        if (row.shape == SearchApi.ROUND) {
            return SearchIcons.ARTIST;
        }
        boolean query = row.hit != null && row.hit.type == SearchApi.QUERY;
        return query ? SearchIcons.SEARCH : SearchIcons.ALBUM;
    }
}
