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

import static com.music.spotui.stream.SettingsRows.hint;
import static com.music.spotui.stream.SettingsRows.slider;
import static com.music.spotui.stream.SettingsRows.status;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import com.music.spotui.audio.dac.DacMode;
import com.music.spotui.audio.dac.DacOutput;
import com.music.spotui.audio.dac.DacProblem;
import com.music.spotui.audio.dac.DacStatusText;
import com.music.spotui.audio.dac.DacVolume;

/** The page "Bit-perfect": how songs reach a DAC without being changed on the way. */
final class BitPerfectPage {
    static final String TITLE = "Bit-perfect";

    private final Context context;
    private final SoundSettings.Host host;

    private BitPerfectPage(Context context, SoundSettings.Host host) {
        this.context = context;
        this.host = host;
    }

    static void open(Context context, SoundSettings.Host host) {
        new BitPerfectPage(context, host).show();
    }

    private void show() {
        host.open(TITLE, SoundSettings.SOUND, () -> {
            LinearLayout content = host.content();
            DacMode mode = DacOutput.mode();
            if (mode != DacMode.OFF) addStatus(content);
            SettingsKit.group(content);
            mode(content, DacMode.OFF, "Off", "", "");
            mode(content, DacMode.USB_DIRECT, "USB DAC (direct driver)", "On every Android version", "");
            mode(content, DacMode.BUILT_IN, "Built-in DAC (AAudio exclusive)",
                    "For music players with their own DAC", "Needs Android 8.1 or later");
            mode(content, DacMode.USB_ANDROID, "USB DAC (Android 14)",
                    "Through Android's bit-perfect mixer", "Needs Android 14 or later");
            hint(context, content,
                    "Songs reach the DAC unchanged. The equalizer, leveling, crossfade and Automix are bypassed.");
            if (mode != DacMode.OFF) addOptions(content, mode);
        });
    }

    /** One of the choices; {@code needs} says why this phone does not offer it. */
    private void mode(LinearLayout content, DacMode mode, String title, String note, String needs) {
        boolean offered = mode.isSupported();
        SettingsKit.choice(
                content, null, title, offered ? note : needs, DacOutput.mode() == mode, offered,
                () -> {
                    if (!offered || DacOutput.mode() == mode) return;
                    if (mode == DacMode.OFF) {
                        choose(mode);
                        return;
                    }
                    AppAlert.confirm(
                            context, "Turn on bit-perfect output?",
                            "The DAC gets the music at full volume, and the volume buttons may stop working. "
                                    + "Turn the DAC or amplifier down first.",
                            "Turn on", () -> choose(mode));
                });
    }

    private void choose(DacMode mode) {
        DacOutput.setMode(context, mode);
        show();
    }

    /** The DAC, what it gets, and its volume or the button that allows access to it. */
    private void addStatus(LinearLayout content) {
        TextView[] line = status(
                context, content, SoundIcons.USB, DacStatusText.device(), DacStatusText.line());
        boolean asks = needsAccess();
        Float level = DacVolume.INSTANCE.getLevel().getValue();
        if (asks) {
            SettingsKit.action(
                    content, null, "Allow access", SettingsKit.ACCENT,
                    () -> DacOutput.setMode(context, DacOutput.mode()));
        }
        SeekBar volume = level == null ? null : slider(
                context, content, -1, "DAC volume", 100, Math.round(level * 100),
                value -> value + "%",
                (value, user) -> {
                    if (user) DacVolume.set(value / 100f);
                },
                null);
        DacStatusText.follow(line[0], () -> {
            Float now = DacVolume.INSTANCE.getLevel().getValue();
            if (asks != needsAccess() || (level == null) != (now == null)) {
                show();
                return;
            }
            Lang.setText(line[0], DacStatusText.device());
            Lang.setText(line[1], DacStatusText.line());
            if (volume != null && now != null && !volume.isPressed()) {
                volume.setProgress(Math.round(now * 100));
            }
        });
    }

    private static boolean needsAccess() {
        return DacOutput.INSTANCE.getStatus().getValue().getProblem() == DacProblem.PERMISSION;
    }

    private void addOptions(LinearLayout content, DacMode mode) {
        SettingsKit.group(content);
        SettingsKit.switchRow(
                content, null, "Convert for lower-spec DACs",
                "Songs above its limit play in its best format",
                DacOutput.convertsForDac(),
                (button, on) -> DacOutput.setConvert(context, on));
        if (mode != DacMode.USB_DIRECT) return;
        Switch[] row = new Switch[1];
        row[0] = SettingsKit.switchRow(
                content, null, "Allow DACs without volume control", "", DacOutput.allowsFixedVolume(),
                (button, on) -> {
                    if (!on) {
                        DacOutput.setFixedVolume(context, false);
                        return;
                    }
                    if (DacOutput.allowsFixedVolume()) return;
                    // It stays off until the question is answered.
                    row[0].setChecked(false);
                    AppAlert.confirm(
                            context, "Play at full volume?",
                            "Spoti cannot set the volume of such a DAC. It can be dangerously loud with headphones.",
                            "Turn on",
                            () -> {
                                DacOutput.setFixedVolume(context, true);
                                row[0].setChecked(true);
                            });
                });
    }
}
