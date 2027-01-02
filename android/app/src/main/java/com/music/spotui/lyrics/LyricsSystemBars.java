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

import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import androidx.annotation.RequiresApi;
import androidx.core.graphics.Insets;

/**
 * The system bars while the lyrics fill the screen. With gesture navigation both bars are hidden and
 * a swipe brings them back. With two- or three-button navigation only the status bar is hidden: the
 * buttons stay where the listener expects them, the lyrics background still reaches the screen edge
 * behind them, and the renderer keeps its controls above them (see {@link #edges}).
 */
final class LyricsSystemBars {
    private boolean immersive;

    /** Whether the navigation buttons stay on screen (two- or three-button navigation). */
    private boolean keepButtons;

    /** The flags of the window before the lyrics filled it, for versions before Android 11. */
    private int savedSystemUi;

    /** Whether the lyrics fill the screen. */
    boolean immersive() {
        return immersive;
    }

    /** Lets the lyrics fill the window of {@code decor}, or brings its bars back. */
    void show(View decor, boolean full) {
        if (full && !immersive) {
            savedSystemUi = decor.getSystemUiVisibility();
            keepButtons = buttonNavigation(decor);
        }
        immersive = full;
        if (Build.VERSION.SDK_INT >= 30) {
            showBars(decor, full);
        } else {
            decor.setSystemUiVisibility(full ? hiddenBars() : savedSystemUi);
        }
        if (!full) keepButtons = false;
    }

    @RequiresApi(30)
    private void showBars(View decor, boolean full) {
        WindowInsetsController controller = decor.getWindowInsetsController();
        if (controller == null) return;
        controller.setSystemBarsBehavior(
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if (!full) {
            controller.show(WindowInsets.Type.systemBars());
        } else if (keepButtons) {
            controller.hide(WindowInsets.Type.statusBars());
            controller.show(WindowInsets.Type.navigationBars());
        } else {
            controller.hide(WindowInsets.Type.systemBars());
        }
    }

    /** The window flags that hide the bars before Android 11. */
    private int hiddenBars() {
        int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        if (keepButtons) return flags;
        return flags | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
    }

    /**
     * Whether the phone uses two- or three-button navigation. The tappable-element insets cover
     * only bars that take taps, so they are zero with gesture navigation. Before Android 10 every
     * navigation bar has buttons.
     */
    private static boolean buttonNavigation(View decor) {
        if (Build.VERSION.SDK_INT < 29) return true;
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets == null) return false;
        Insets tappable = tappable(insets);
        return tappable.bottom > 0 || tappable.left > 0 || tappable.right > 0;
    }

    /**
     * The space at the edges of {@code view} for the navigation buttons, unless they are hidden, and for a
     * cutout at the side of a phone that lies on its side.
     */
    Insets edges(View view) {
        WindowInsets insets = immersive ? view.getRootWindowInsets() : null;
        if (insets == null) return Insets.NONE;
        Insets buttons = keepButtons ? buttons(insets) : Insets.NONE;
        return Build.VERSION.SDK_INT >= 28 ? withCutout(buttons, insets.getDisplayCutout()) : buttons;
    }

    /** {@code buttons} with the room that a {@code cutout} at a side needs. */
    @RequiresApi(28)
    private static Insets withCutout(Insets buttons, DisplayCutout cutout) {
        if (cutout == null) return buttons;
        return Insets.of(
                Math.max(buttons.left, cutout.getSafeInsetLeft()),
                buttons.top,
                Math.max(buttons.right, cutout.getSafeInsetRight()),
                buttons.bottom);
    }

    private static Insets buttons(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 29) return tappable(insets);
        return Insets.of(
                insets.getStableInsetLeft(),
                0,
                insets.getStableInsetRight(),
                insets.getStableInsetBottom());
    }

    @RequiresApi(29)
    private static Insets tappable(WindowInsets insets) {
        return Insets.toCompatInsets(
                Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(WindowInsets.Type.tappableElement())
                        : insets.getTappableElementInsets());
    }
}
