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

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.music.spotui.ui.drive.DriveActivity;
import com.music.spotui.update.ReleaseNotesKt;
import com.music.spotui.vibes.Vibes;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The full-screen pages the app opens by itself, at most one for each start: the notes of this
 * release after an update, then in December the Christmas look, then the offer of Google Drive.
 * Each one stays due until the listener closes it.
 */
public final class WhatsNew {
    static final String VERSION = "2.4.1";
    private static final String PREFS = "spotishit_whats_new";
    private static final String SHOWN_VERSION = "shown_version";
    private static final String CHRISTMAS_DUE = "christmas_due";

    private final Activity activity;
    private final Typeface regular, bold, heavy;

    /** Whether the listener closed one of the pages since the app was started; the others wait for the next start. */
    private static boolean closedOne;

    /** The name of today's holiday. */
    static Supplier<String> holiday = Vibes.INSTANCE::holidayName;

    private WhatsNew(Activity a) {
        activity = a;
        regular = PlaybackSettingsUi.font(a, 0);
        bold = PlaybackSettingsUi.font(a, 1);
        heavy = PlaybackSettingsUi.font(a, 2);
    }

    /** Opens the page that is due at this start. A window that is made anew ([state] is kept) is no new start. */
    public static void launched(Activity activity, Bundle state) {
        if (state == null) closedOne = false;
        show(activity);
    }

    /** Opens the page that is due, once the language is chosen: its page would lie under this one. */
    public static void show(Activity activity) {
        if (closedOne || !Lang.chosen(activity)) return;
        if (notesDue(activity)) {
            openSoon(activity, WhatsNew::notesDue, WhatsNew::openNotes);
        } else if (christmasDue(activity)) {
            openSoon(activity, WhatsNew::christmasDue, WhatsNew::openChristmas);
        } else {
            DriveActivity.introduce(activity);
        }
    }

    /** Whether this start opens one of the pages. */
    static boolean pageDue(Context context) {
        return !closedOne && (notesDue(context) || christmasDue(context) || DriveActivity.introDue(context));
    }

    /** Whether the notes of this release were not shown yet. */
    static boolean notesDue(Context context) {
        return !VERSION.equals(prefs(context).getString(SHOWN_VERSION, null));
    }

    /** Whether the Christmas look is still to be introduced: once after each release that was new in December. */
    static boolean christmasDue(Context context) {
        return prefs(context).getBoolean(CHRISTMAS_DUE, false) && christmasSeason();
    }

    /** Records that the notes of this release were closed, or are of no use because the app was just installed. */
    public static void markNotesShown(Context context) {
        prefs(context).edit().putString(SHOWN_VERSION, VERSION).putBoolean(CHRISTMAS_DUE, christmasSeason()).apply();
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS, 0); }

    /** Opens a page over the first screen of the app, after that was seen for a moment. */
    private static void openSoon(Activity activity, Predicate<Activity> due, Consumer<WhatsNew> open) {
        activity.getWindow().getDecorView().postDelayed(() -> {
            try {
                if (activity.isFinishing() || activity.isDestroyed() || !due.test(activity)) return;
                open.accept(new WhatsNew(activity));
            } catch (Throwable error) {
                Log.w("WhatsNew", "unavailable " + error);
            }
        }, 700);
    }

    private int dp(float n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    private TextView text(String value, float size, Typeface face, int color) {
        TextView view = new TextView(activity);
        Lang.setText(view, value);
        view.setTextSize(size);
        view.setTypeface(face);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(3), 1f);
        return view;
    }

    private GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(activity);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams margins(int w, int h, int start, int t, int end, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(0, dp(t), 0, dp(b));
        p.setMarginStart(dp(start));
        p.setMarginEnd(dp(end));
        return p;
    }

    private TextView pill(String label, int fill, int ink, Runnable click) {
        TextView view = text(label, 16, bold, ink);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(52));
        view.setPadding(dp(20), 0, dp(20), 0);
        view.setFocusable(true);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape(fill, 26), null));
        view.setOnClickListener(v -> click.run());
        return view;
    }

    /** Opens the notes of this release from Settings. */
    static void openAgain(Activity activity) {
        if (activity != null) ReleaseNotesKt.openReleaseNotes(activity, VERSION, () -> { });
    }

    private void openNotes() {
        // The notes count as shown once they are closed. A window that is made anew, for example
        // for another text size, takes its dialogs with it without closing them; the next one
        // shows the notes again.
        Dialog dialog = ReleaseNotesKt.openReleaseNotes(activity, VERSION, () -> {
            closedOne = true;
            markNotesShown(activity);
        });
        dialog.getWindow().setWindowAnimations(com.music.spotui.ui.motion.WindowMotion.zoom(activity));
    }

    /** True from 1 to 30 December, when the Christmas look is shown (see Vibes.holiday). */
    static boolean christmasSeason() {
        try {
            return "Christmas".equals(holiday.get());
        } catch (Throwable error) {
            return false;
        }
    }

    /**
     * Introduces the Christmas look (fairy lights along the top and snow on the player bar) and
     * opens the Customize editor.
     */
    private void openChristmas() {
        Dialog page = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        LinearLayout body = new LinearLayout(activity);
        LinearLayout middle = column();
        LinearLayout buttons = column();
        TextView tree = text("🎄", 72, regular, 0xffffffff);
        FrameLayout frame = new FrameLayout(activity) {
            @Override
            protected void onConfigurationChanged(Configuration now) {
                arrange(body, middle, buttons, tree);
            }
        };
        GradientDrawable night = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xff0b1d2e, 0xff123a2a, 0xff3a0f16});
        frame.setBackground(night);
        frame.addView(body);
        // The words scroll when a large text size needs more room than there is.
        ScrollView words = new ScrollView(activity);
        words.setFillViewport(true);
        words.setVerticalScrollBarEnabled(false);
        words.addView(middle, new ScrollView.LayoutParams(-1, -2));
        body.addView(words);
        body.addView(buttons);
        arrange(body, middle, buttons, tree);

        middle.setGravity(Gravity.CENTER_HORIZONTAL);
        middle.addView(new View(activity), new LinearLayout.LayoutParams(-1, 0, 1));
        tree.setGravity(Gravity.CENTER);
        middle.addView(tree, new LinearLayout.LayoutParams(-2, -2));
        TextView title = text("Merry Christmas!", 34, heavy, 0xffffffff);
        title.setGravity(Gravity.CENTER);
        middle.addView(title, margins(-1, -2, 0, 18, 0, 0));
        TextView line = text("Our new Christmas look is here ❄️", 18, bold, 0xffffe08a);
        line.setGravity(Gravity.CENTER);
        middle.addView(line, margins(-1, -2, 0, 10, 0, 0));
        TextView pitch = text("Fairy lights hang along the top of the app and snow settles on the player bar, all through December. "
                + "Want falling snow, baubles or icicles, or your own colors? You can change your theme any time in the appearance editor.", 15, regular, 0xe6ffffff);
        pitch.setGravity(Gravity.CENTER);
        middle.addView(pitch, margins(-1, -2, 0, 14, 0, 0));
        middle.addView(new View(activity), new LinearLayout.LayoutParams(-1, 0, 1));

        page.setOnDismissListener(closed -> {
            closedOne = true;
            prefs(activity).edit().remove(CHRISTMAS_DUE).apply();
        });
        buttons.addView(pill("✨  Open the appearance editor", 0xffffffff, 0xff123a2a, () -> {
            page.dismiss();
            try {
                com.music.spotui.vibes.Customize.open(activity, "decorations");
            } catch (Throwable error) {
                Log.w("WhatsNew", "editor unavailable " + error);
            }
        }), new LinearLayout.LayoutParams(-1, -2));
        TextView later = text("Maybe later", 15, bold, 0xccffffff);
        later.setGravity(Gravity.CENTER);
        later.setMinHeight(dp(48));
        later.setFocusable(true);
        later.setOnClickListener(v -> page.dismiss());
        buttons.addView(later, margins(-1, -2, 0, 6, 0, 0));

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        page.setContentView(frame);
        page.show();
        page.getWindow().setLayout(-1, -1);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(page.getWindow(), false);
        page.getWindow().setStatusBarColor(0xff0b1d2e);
        page.getWindow().setNavigationBarColor(0xff3a0f16);
        page.getWindow().setWindowAnimations(com.music.spotui.ui.motion.WindowMotion.zoom(activity));
        frame.requestApplyInsets();
        for (int i = 0; i < middle.getChildCount(); i++) {
            View child = middle.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dp(18));
            child.animate().alpha(1f).translationY(0f).setStartDelay(90L * i).setDuration(380).start();
        }
    }

    /** Puts the [buttons] of the Christmas page under its [words], or beside them in a window too low for both. */
    private void arrange(LinearLayout body, LinearLayout words, LinearLayout buttons, TextView tree) {
        Configuration window = activity.getResources().getConfiguration();
        boolean low = window.screenHeightDp < 480 && window.screenWidthDp >= 560;
        body.setOrientation(low ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        body.setGravity(low ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(28), dp(low ? 12 : 28), dp(28), dp(low ? 12 : 24));
        int width = Math.min(dp(low ? 840 : 560), activity.getResources().getDisplayMetrics().widthPixels);
        body.setLayoutParams(new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));
        ((View) words.getParent()).setLayoutParams(low ? new LinearLayout.LayoutParams(0, -1, 5) : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams beside = low ? new LinearLayout.LayoutParams(0, -2, 4) : new LinearLayout.LayoutParams(-1, -2);
        if (low) beside.setMarginStart(dp(24));
        buttons.setLayoutParams(beside);
        tree.setTextSize(low ? 48 : 72);
    }
}
