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

package com.music.spotui.desk

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.plugin.host.registry.SharedPreferencesProviderOrderingStorage
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SeekStudio
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.vibes.Appearance
import com.music.spotui.vibes.AppearanceSnapshot
import com.music.spotui.vibes.Decor
import com.music.spotui.vibes.Design
import com.music.spotui.vibes.PageStyle
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.PartColour
import com.music.spotui.vibes.Particles
import com.music.spotui.vibes.VibeSettings
import com.music.spotui.vibes.Vibes
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

/** What the app looks like, for a linked computer, and the notice when the look or the extensions change. */
internal object DeskLook {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val onLook = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> DeskLink.lookChanged() }
    private val onOrder = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> DeskLink.extensionsChanged() }
    private var watched: List<Pair<SharedPreferences, SharedPreferences.OnSharedPreferenceChangeListener>> = emptyList()
    private var extensions: Job? = null

    /**
     * The colours and the names of the chosen styles. A name that is missing means the look of a new
     * install; a missing decoration means that nothing hangs, also when the season has none today. Main thread.
     */
    fun now(context: Context): JSONObject {
        val look = Appearance.capture(context)
        return names(look, Vibes.effective, Design.ALL.firstOrNull { it.inUse(look) }?.name, seekBar())
            .put("palette", look.palette).put("black", look.amoled)
    }

    /** The names for [look] with the effects [shown], a premade [design] and the ready-made style of the [seek] bar. */
    internal fun names(look: AppearanceSnapshot, shown: VibeSettings, design: String?, seek: String?): JSONObject {
        val names = JSONObject()
        val vibes = VibeSettings()
        val pages = PageStyle()
        fun put(key: String, value: String?) {
            if (value != null) names.put(key, value.lowercase(Locale.ROOT))
        }
        fun put(key: String, value: Enum<*>, usual: Enum<*>) = put(key, value.name.takeIf { value != usual })
        put("design", design)
        put("font", look.fonts.text.takeIf { it != AppFonts.DEFAULT })
        put("seek", seek)
        put("button", shown.button, vibes.button)
        put("chips", shown.chips, vibes.chips)
        put("rows", look.pages.rows, pages.rows)
        put("title", look.pages.libraryTitle, pages.libraryTitle)
        put("covers", look.pages.libraryCovers, pages.libraryCovers)
        put("playerCover", look.pages.playerCover, pages.playerCover)
        put("backdrop", look.pages.playerBackdrop, pages.playerBackdrop)
        put("decor", shown.decor, Decor.NONE)
        put("where", shown.where, vibes.where)
        // The colour of a part of the player is a number, as in [PartColour].
        fun put(key: String, colour: Int) {
            if (colour != PartColour.OWN) names.put(key, colour)
        }
        // A font file that the listener added stays on this phone.
        put("title_font", look.pages.titleFont.takeIf(AppFonts::isBuiltIn))
        put("title_colour", look.pages.titleColour)
        put("lyric_font", look.pages.lyricFont.takeIf(AppFonts::isBuiltIn))
        put("lyric_colour", look.pages.lyricColour)
        put("button_colour", look.pages.buttonColour)
        put("glyph", shown.glyph, vibes.glyph)
        put("skip", shown.skip, vibes.skip)
        if (shown.falling) {
            put("particles", shown.particles, Particles.OFF)
            put("amount", shown.amount.label.takeIf { shown.amount != vibes.amount })
        }
        if (shown.snowcap) put("snow", "always")
        if (shown.likeBurst) put("like", shown.likeEffect, vibes.likeEffect) else put("like", "off")
        return names
    }

    /** The ready-made style of the seek bar, or null for the first one and for the listener's own. */
    private fun seekBar(): String? {
        val name = SeekStudio.styleName()
        val at = (0 until SeekStudio.presetCount()).indexOfFirst { SeekStudio.presetName(it) == name }
        return name.takeIf { at > 0 && !SeekStudio.skin() }
    }

    /** Watches the stores of the look and of the extensions while a computer is connected. */
    @Synchronized
    fun watch(context: Context, on: Boolean) {
        if (on == (extensions != null)) return
        if (!on) {
            watched.forEach { (store, listener) -> store.unregisterOnSharedPreferenceChangeListener(listener) }
            watched = emptyList()
            extensions?.cancel()
            extensions = null
            return
        }
        val looks = listOf(
            ThemeStore.prefs(context), Looks.prefs(context), HomeGlow.prefs(context), Vibes.prefs(context),
            SeekStudio.prefs(context), AppFonts.prefs(context), PageStyles.prefs(context),
        )
        val order = context.getSharedPreferences(SharedPreferencesProviderOrderingStorage.DEFAULT_PREFS_NAME, Context.MODE_PRIVATE)
        watched = looks.map { it to onLook } + (order to onOrder)
        watched.forEach { (store, listener) -> store.registerOnSharedPreferenceChangeListener(listener) }
        extensions = scope.launch {
            // The store belongs to the running app; where that is missing, there are no extensions to watch.
            val store = runCatching { DeskExtensions.store(context) }.getOrNull() ?: return@launch
            store.state
                .map { state -> (state.installed + state.advanced).map { Triple(it.id, it.version, it.enabled) } }
                .distinctUntilChanged().drop(1)
                .collect { DeskLink.extensionsChanged() }
        }
    }
}
