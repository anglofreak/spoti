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

import android.content.Context;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.widget.TextViewCompat;
import com.music.spotui.lyrics.studio.PageLook;
import com.music.spotui.stream.Lang;

/** The head of the lyrics page: the cover, the title and the artist of the song. */
final class LyricsHeader extends LinearLayout {
    private final boolean inline;
    private final LyricsMeasures measures;
    private final TextView titleView;
    private final TextView artistView;
    private final LyricsFonts fonts;
    private final LinearLayout identity;
    private float titleSize;
    /** Whether the title stands below the cover, in a column beside the lines. */
    private boolean beside;
    final ImageView artView;

    LyricsHeader(Context context, boolean inline, LyricsMeasures measures, LyricsFonts fonts) {
        super(context);
        this.inline = inline;
        this.measures = measures;
        this.fonts = fonts;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        shade();
        if (inline) {
            setPadding(measures.dp(22), measures.dp(22), measures.dp(22), measures.dp(18));
        } else {
            setPadding(measures.dp(25), measures.dp(48), measures.dp(25), measures.dp(24));
        }

        artView = makeArt(context);
        int artSize = measures.dp(inline ? 62 : 96);
        LayoutParams artLp = new LayoutParams(artSize, artSize);
        artLp.setMarginEnd(measures.dp(inline ? 15 : 20));
        addView(artView, artLp);

        identity = new LinearLayout(context);
        identity.setOrientation(VERTICAL);
        titleView = new TextView(context);
        titleView.setTypeface(fonts.bold);
        titleView.setTextColor(0xFFFFFFFF);
        titleSize = inline ? 17f : 22f;
        setTextSize(titleView, titleSize, 1.18f);
        titleView.setMaxLines(inline ? 2 : 3);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setLetterSpacing(-0.015f);
        titleView.setIncludeFontPadding(false);
        identity.addView(titleView, new LayoutParams(-1, -2));

        artistView = new TextView(context);
        artistView.setTypeface(fonts.regular);
        artistView.setTextColor(0xA6FFFFFF);
        setTextSize(artistView, artistSize(), 1.4f);
        artistView.setMaxLines(2);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        artistView.setIncludeFontPadding(false);
        LayoutParams artistLp = new LayoutParams(-1, -2);
        artistLp.topMargin = measures.dp(inline ? 6 : 8);
        identity.addView(artistView, artistLp);
        addView(identity, new LayoutParams(0, -2, 1f));
    }

    private void shade() {
        setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x32101018, 0x00101018}));
    }

    /**
     * Puts the title below the cover for a column beside the lines, with {@code top} pixels above the cover,
     * or beside the cover again for the head of the page.
     */
    void standBeside(boolean column, int top) {
        if (column) setPaddingRelative(measures.dp(25), top, 0, measures.dp(4));
        if (column == beside) return;
        beside = column;
        setOrientation(column ? VERTICAL : HORIZONTAL);
        setGravity(column ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        if (column) {
            setBackground(null);
        } else {
            shade();
            setPadding(measures.dp(25), measures.dp(48), measures.dp(25), measures.dp(24));
        }
        LayoutParams art = (LayoutParams) artView.getLayoutParams();
        art.setMarginEnd(column ? 0 : measures.dp(20));
        art.bottomMargin = column ? measures.dp(12) : 0;
        LayoutParams text = (LayoutParams) identity.getLayoutParams();
        text.width = column ? LayoutParams.MATCH_PARENT : 0;
        text.weight = column ? 0f : 1f;
        identity.setLayoutParams(text);
        for (TextView view : new TextView[] {titleView, artistView}) {
            view.setGravity(column ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        }
        titleView.setMaxLines(column ? 2 : 3);
        artistView.setMaxLines(column ? 1 : 2);
    }

    /** In a column the cover is as large as the title leaves room for. */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (beside) {
            int width = MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight();
            int height = MeasureSpec.getSize(heightMeasureSpec) - getPaddingTop() - getPaddingBottom();
            identity.measure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int size = Math.max(0, Math.min(width, height - identity.getMeasuredHeight() - measures.dp(12)));
            ViewGroup.LayoutParams art = artView.getLayoutParams();
            art.width = size;
            art.height = size;
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    @Override
    public void onRtlPropertiesChanged(int layoutDirection) {
        super.onRtlPropertiesChanged(layoutDirection);
        // Android 14 and older cut the end off a title with "…" from right to left when its letters are spaced.
        titleView.setLetterSpacing(layoutDirection == LAYOUT_DIRECTION_RTL ? 0f : -0.015f);
    }

    private ImageView makeArt(Context context) {
        ImageView art = new ImageView(context);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setContentDescription(Lang.t("Track artwork"));
        art.setImageDrawable(new LyricsCoverPlaceholder());
        final int radius = measures.dp(inline ? 13 : 19);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        art.setClipToOutline(true);
        art.setElevation(measures.dpF(10));
        return art;
    }

    private float artistSize() {
        return inline ? 12f : 14f;
    }

    /** Draws the title and the artist in the font and the colour the listener chose. */
    void setLook(PageLook look) {
        Typeface bold = look.typeface(getContext(), true);
        Typeface regular = look.typeface(getContext(), false);
        titleView.setTypeface(bold == null ? fonts.bold : bold);
        titleView.setTextColor(look.getColour());
        artistView.setTypeface(regular == null ? fonts.regular : regular);
        artistView.setTextColor(look.faded(0xA6));
        // The distance between lines is worked out from the font.
        setTextSize(titleView, titleSize, 1.18f);
        setTextSize(artistView, artistSize(), 1.4f);
    }

    void setSong(String title, String artist) {
        titleView.setText(title == null ? "" : Lang.view(Lang.name(title)));
        artistView.setText(artist == null ? "" : Lang.view(Lang.name(artist)));
    }

    /** The title as it is shown. */
    String title() {
        return titleView.getText().toString();
    }

    /** The artist as shown. */
    String artist() {
        return artistView.getText().toString();
    }

    /** Fits the cover and the title of the full screen to the width of the page. */
    void fitTo(int pageWidth) {
        if (beside) {
            titleSize = 18f;
            setTextSize(titleView, titleSize, 1.18f);
            return;
        }
        int artSize = Math.round(LyricsMeasures.clamp(measures.dpF(84), pageWidth * 0.25f, measures.dpF(112)));
        ViewGroup.LayoutParams alp = artView.getLayoutParams();
        if (alp != null && alp.width != artSize) {
            alp.width = artSize;
            alp.height = artSize;
            artView.setLayoutParams(alp);
        }
        float density = getResources().getDisplayMetrics().density;
        titleSize = LyricsMeasures.clamp(18f, (pageWidth / density) * 0.055f, 25f);
        setTextSize(titleView, titleSize, 1.18f);
    }

    /** Sets the text size in dp, and the distance from line to line as a multiple of it. */
    private static void setTextSize(TextView view, float sizeDp, float lineHeight) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        TextViewCompat.setLineHeight(view, Math.round(view.getTextSize() * lineHeight));
    }
}
