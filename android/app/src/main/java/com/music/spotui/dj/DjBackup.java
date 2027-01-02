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
package com.music.spotui.dj;

import android.content.Context;
import org.json.JSONObject;

/**
 * The DJ's settings together with the listener's own API keys, for the part of a backup that only
 * the app can read. On the phone the keys are sealed with a key of this phone, so they are opened
 * for the backup and sealed again on the phone that restores it.
 */
public final class DjBackup {
    private static final String KEY = "key";
    private static final String TTS_KEY = "ttsKey";
    private static final String CHOICES = "choices";
    private static final String[] TEXTS = {"base", "model", "fastModel", "ttsVoice", "ttsModel", "nickname"};
    private static final String[] SWITCHES = {"breakMode", "voice", "modelsPinned", "explicit", "aiCurate"};
    private static final String[] NUMBERS = {"talk", "voiceEngine", "localVoice"};
    private static final String RATE = "rate";

    private DjBackup() { }

    public static JSONObject collect(Context context) throws org.json.JSONException {
        DjSettings settings = new DjSettings(context);
        JSONObject choices = new JSONObject();
        for (String[] names : new String[][] {TEXTS, SWITCHES, NUMBERS}) {
            for (String name : names) choices.putOpt(name, settings.chosen(name));
        }
        // A plain Float would be written with the digits that its conversion adds.
        if (settings.chosen(RATE) != null) choices.put(RATE, Math.round(settings.speechRate() * 100) / 100.0);
        return new JSONObject().put(CHOICES, choices).put(KEY, settings.key()).put(TTS_KEY, settings.ttsKey());
    }

    /** What the listener has a key for, by the names the settings of the DJ use. */
    public static java.util.List<String> keyNames(Context context) {
        DjSettings settings = new DjSettings(context);
        java.util.List<String> names = new java.util.ArrayList<>();
        if (settings.hasKey()) names.add("DJ");
        if (settings.hasTtsKey()) names.add("DJ voice");
        return names;
    }

    /** Applies [saved]. A key the listener already typed in on this phone stays. */
    public static void apply(Context context, JSONObject saved) {
        DjSettings settings = new DjSettings(context);
        choose(settings, saved.optJSONObject(CHOICES));
        String key = saved.optString(KEY);
        if (!settings.hasKey() && !key.isEmpty()) settings.setKey(key);
        String ttsKey = saved.optString(TTS_KEY);
        if (!settings.hasTtsKey() && !ttsKey.isEmpty()) settings.setTtsKey(ttsKey);
    }

    private static void choose(DjSettings settings, JSONObject choices) {
        if (choices == null) return;
        for (String name : TEXTS) if (choices.has(name)) settings.put(name, choices.optString(name));
        for (String name : SWITCHES) if (choices.has(name)) settings.put(name, choices.optBoolean(name));
        for (String name : NUMBERS) if (choices.has(name)) settings.put(name, choices.optInt(name));
        if (choices.has(RATE)) settings.put(RATE, (float) Math.max(0.7, Math.min(1.5, choices.optDouble(RATE, 1.05))));
    }

    /** Takes what the listener changed on a linked computer, in the form of [collect]. A key counts there even when it is empty. */
    static void change(Context context, JSONObject changed) {
        DjSettings settings = new DjSettings(context);
        choose(settings, changed.optJSONObject(CHOICES));
        if (changed.has(KEY)) settings.setKey(changed.optString(KEY));
        if (changed.has(TTS_KEY)) settings.setTtsKey(changed.optString(TTS_KEY));
    }
}
