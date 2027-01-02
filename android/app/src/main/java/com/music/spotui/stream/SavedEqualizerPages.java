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

import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.hint;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.radioRow;
import static com.music.spotui.stream.SettingsRows.slider;
import static com.music.spotui.stream.SettingsRows.switchRow;
import static com.music.spotui.stream.SettingsRows.toast;

import android.content.Context;
import android.widget.LinearLayout;
import com.music.spotui.BuildConfig;
import com.music.spotui.device.AutoplayReceiver;
import com.music.spotui.device.BluetoothQuestion;
import com.music.spotui.device.DeviceChoices;
import com.music.spotui.device.OnConnect;
import com.music.spotui.play.ChosenList;
import com.music.spotui.play.ListPicker;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import kotlin.Unit;

/**
 * The pages "Equalizer devices", with a page for each device, and "Song equalizers", where a tap
 * forgets the equalizer of a song.
 */
final class SavedEqualizerPages {
    private static final String DEVICES = "Equalizer devices";
    static final String SONG_EQS = "Song equalizers";

    private SavedEqualizerPages() {}

    static void devices(Context context, SoundSettings.Host host) {
        host.open(DEVICES, SoundSettings.EQUALIZER, () -> {
            LinearLayout content = host.content();
            switchRow(
                    context, content, SoundIcons.DEVICE, "Separate equalizer for each device",
                    "Headphones, speakers and your car each remember their own sound",
                    SavedEqualizers.perDevice(context),
                    (button, on) -> {
                        SoundFx.prefs(context).edit().putBoolean("per_device", on).apply();
                        SoundFx.changed();
                        devices(context, host);
                    });
            addSavedDevices(context, host, content);
            group(context, content, "Everything else");
            EqualizerProfile shared =
                    EqualizerProfile.parse(SoundFx.prefs(context).getString(SavedEqualizers.EQ_ALL, null));
            navRow(
                    context, content, SoundIcons.ALL, "Default equalizer",
                    (shared.on ? shared.preset : "Off")
                            + " · Used by devices without their own settings",
                    () -> {
                        if (SavedEqualizers.ownProfile(context)) {
                            toast(context, "This device has its own sound");
                        } else {
                            EqualizerPage.open(context, host);
                        }
                    });
        });
    }

    /** The device in use, and every other one that has an equalizer or a choice of its own. */
    private static void addSavedDevices(
            Context context, SoundSettings.Host host, LinearLayout content) {
        group(context, content, "Saved devices");
        SoundRoute now = SoundFx.route();
        Map<String, DeviceChoices.Device> devices = new LinkedHashMap<>();
        devices.put(now.key, new DeviceChoices.Device(now.key, now.name, now.kind));
        Map<String, String> presets = new HashMap<>();
        for (String[] device : SavedEqualizers.savedDevices(context)) {
            presets.put(device[0], device[3]);
            devices.putIfAbsent(
                    device[0],
                    new DeviceChoices.Device(device[0], device[1], Integer.parseInt(device[2])));
        }
        for (DeviceChoices.Device device : DeviceChoices.devices(context)) {
            devices.putIfAbsent(device.key, device);
        }
        for (DeviceChoices.Device device : devices.values()) {
            navRow(
                    context, content, SoundIcons.forRoute(device.kind),
                    name(device) + (device.key.equals(now.key) ? " (now)" : ""),
                    presets.getOrDefault(device.key, ""),
                    () -> device(context, host, device));
        }
        if (presets.isEmpty()) {
            hint(
                    context, content,
                    "No device has its own equalizer yet. Change the equalizer while a device is connected and it is saved here automatically.");
        }
    }

    /** The phone's own outputs have names of the app, everything else a name of its maker. */
    private static String name(DeviceChoices.Device device) {
        boolean own = device.kind == SoundRoute.BLUETOOTH || device.kind == SoundRoute.USB || device.kind == SoundRoute.OTHER;
        return own ? Lang.name(device.name) : device.name;
    }

    /** What is saved for one device: the music that starts with it, its volume limit and its equalizer. */
    private static void device(
            Context context, SoundSettings.Host host, DeviceChoices.Device device) {
        host.open(name(device), DEVICES, () -> {
            LinearLayout content = host.content();
            // Only Bluetooth wakes an app that is closed. A car with Android Auto has settings of its own.
            if (device.kind == SoundRoute.BLUETOOTH && !BuildConfig.IS_TV) addOnConnect(context, host, content, device);
            if (DeviceLevel.isFixed(device.kind)) {
                group(context, content, "Volume limit");
                hint(context, content, "Bit-perfect has no limit");
            } else {
                // The slider names itself, so its group has no heading.
                SettingsKit.group(content);
                addLimit(context, content, device);
            }
            boolean saved = DeviceChoices.onConnect(context, device.key) != null
                    || DeviceChoices.limit(context, device.key) != DeviceChoices.NO_LIMIT;
            for (String[] other : SavedEqualizers.savedDevices(context)) saved |= other[0].equals(device.key);
            if (!saved) return;
            SettingsKit.action(
                    SettingsKit.group(content), null, "Forget", SettingsKit.DANGER,
                    () -> AppAlert.confirm(
                            context, "Forget " + device.name + "?",
                            "This device goes back to your default equalizer.", "Forget",
                            () -> {
                                SavedEqualizers.forgetDevice(context, device.key);
                                DeviceChoices.forget(context, device.key);
                                SoundFx.changed();
                                devices(context, host);
                            }));
        });
    }

    private static void addOnConnect(
            Context context, SoundSettings.Host host, LinearLayout content,
            DeviceChoices.Device device) {
        group(context, content, "When it connects");
        OnConnect chosen = DeviceChoices.onConnect(context, device.key);
        ChosenList list = chosen == null ? null : chosen.getList();
        radioRow(
                context, content, -1, "Nothing", "", chosen == null, true,
                () -> choose(context, host, device, null));
        radioRow(
                context, content, -1, "Continue playing", "", chosen != null && list == null, true,
                () -> BluetoothQuestion.ask(
                        context, () -> choose(context, host, device, new OnConnect(null))));
        radioRow(
                context, content, -1, list == null ? "Choose music" : ListPicker.title(list),
                list == null ? "" : ListPicker.kind(list), list != null, true,
                () -> BluetoothQuestion.ask(context, () -> ListPicker.open(context, picked -> {
                    choose(context, host, device, new OnConnect(picked));
                    return Unit.INSTANCE;
                })));
        if (chosen != null && !AutoplayReceiver.isAllowed(context)) {
            SettingsKit.action(
                    SettingsKit.group(content), null, "Allow access", SettingsKit.DANGER,
                    () -> BluetoothQuestion.ask(context, () -> device(context, host, device)));
        }
    }

    private static void choose(
            Context context, SoundSettings.Host host, DeviceChoices.Device device,
            OnConnect choice) {
        DeviceChoices.setOnConnect(context, device, choice);
        device(context, host, device);
    }

    /** The limit at a step of the slider. */
    private static int percent(int step) {
        return DeviceChoices.LOWEST + step * DeviceChoices.LIMIT_STEP;
    }

    private static void addLimit(
            Context context, LinearLayout content, DeviceChoices.Device device) {
        slider(
                context, content, -1, "Volume limit",
                (DeviceChoices.NO_LIMIT - DeviceChoices.LOWEST) / DeviceChoices.LIMIT_STEP,
                (DeviceChoices.limit(context, device.key) - DeviceChoices.LOWEST) / DeviceChoices.LIMIT_STEP,
                step -> percent(step) == DeviceChoices.NO_LIMIT ? "No limit" : percent(step) + "%",
                (step, user) -> {
                    if (!user) return;
                    if (device.key.equals(SoundFx.route().key)) DeviceLevel.preview(percent(step));
                    DeviceChoices.setLimit(context, device, percent(step));
                },
                null);
    }

    /** Lists the songs that have an equalizer of their own; tapping one forgets it. */
    static void songs(Context context, SoundSettings.Host host) {
        host.open(SONG_EQS, SoundSettings.EQUALIZER, () -> {
            LinearLayout content = host.content();
            List<String[]> saved = SavedEqualizers.savedSongEqs(context);
            if (saved.isEmpty()) {
                hint(
                        context, content,
                        "No song has its own equalizer yet. Open the equalizer while a song plays and choose This song.");
                return;
            }
            hint(
                    context, content,
                    "These songs play with their own equalizer wherever they come up. Tap one to forget it.");
            for (String[] song : saved) {
                String title = Lang.name(song[1]);
                String artist = song[2].isEmpty() ? "" : Lang.name(song[2]) + " \u00b7 ";
                navRow(
                        context, content, SoundIcons.EQ, title, artist + "Equalizer: " + song[3],
                        () -> AppAlert.confirm(
                                context, "Forget the sound of " + Lang.name(song[1]) + "?",
                                "This song goes back to the shared equalizer.", "Forget",
                                () -> {
                                    SavedEqualizers.forgetSongProfile(context, song[0]);
                                    songs(context, host);
                                }));
            }
        });
    }
}
