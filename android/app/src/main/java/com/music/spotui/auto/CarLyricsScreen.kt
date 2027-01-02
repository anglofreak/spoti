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

package com.music.spotui.auto

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import androidx.activity.OnBackPressedCallback
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import com.music.spotui.R
import com.music.spotui.lockscreen.NowSinging
import com.music.spotui.stream.Lang
import com.music.spotui.ui.widget.WidgetCommands
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Synced lyrics in the car: one line at a time in large letters that light up word by word over the
 * moving glow of the cover, with the player's controls below it.
 *
 * Templates cannot show text that moves, so the page uses the template that gives the app a surface
 * and draws on it itself (see [CarLyricsSurface]). The car's own buttons on it are Queue and, in a car
 * without a touchscreen, whose rotary control cannot reach drawn buttons, Back and the controls.
 * The buttons at the right are the ones the session offers a car, so they act and look the same
 * as on the car's player page.
 */
@UnstableApi
class CarLyricsScreen(carContext: CarContext, link: CarLink) : CarScreen(carContext, link) {

    private val touch = carContext.resources.configuration.touchscreen != Configuration.TOUCHSCREEN_NOTOUCH
    private val reader = NowSinging.Reader(carContext)
    private val surface = CarLyricsSurface(carContext, touch) { hit -> scope.launch { touched(hit) } }
    private var follow: Job? = null
    private var playing = false
    private var songKey = ""
    private var songSince = SystemClock.elapsedRealtime()

    init {
        remember(carContext, true)
        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.onBackPressedDispatcher.addCallback(owner, back)
                runCatching { carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface) }
                    .onFailure { Log.w(TAG, "The car gave no surface for the lyrics", it) }
            }

            override fun onStart(owner: LifecycleOwner) {
                surface.open(true)
                follow?.cancel()
                follow = scope.launch {
                    // Connects, so the session's buttons are known; the words do not wait for it.
                    launch { link.browser() }
                    while (isActive) {
                        tick()
                        delay(TICK_MS)
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                follow?.cancel()
                follow = null
                surface.open(false)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                runCatching { carContext.getCarService(AppManager::class.java).setSurfaceCallback(null) }
                surface.release()
            }
        })
    }

    /** Tells the surface where the song is. */
    private fun tick() {
        val now = reader.now()
        val key = now?.song?.id?.toString().orEmpty()
        if (key != songKey) {
            songKey = key
            songSince = SystemClock.elapsedRealtime()
        }
        val text = when {
            now == null -> Lang.t("Nothing is playing")
            now.lines.isEmpty() && SystemClock.elapsedRealtime() - songSince > MISSING_AFTER_MS -> Lang.t("No synced lyrics")
            else -> ""
        }
        val extras = buttons().map { CarLyricsSurface.Extra(it.iconResId) }
        surface.show(CarLyricsSurface.Content(now, extras, text))
        val plays = now?.playing == true
        if (plays != playing) {
            playing = plays
            if (!touch) invalidate()
        }
    }

    /** The buttons the session offers this car: Like, Shuffle, Repeat and Song radio. */
    private fun buttons() = link.connected()?.mediaButtonPreferences.orEmpty().filter { it.sessionCommand != null && it.iconResId != 0 }

    private fun touched(hit: CarLyricsSurface.Touch) {
        val control = hit.control
        when (control?.kind) {
            null -> close()
            CarLyricsLayout.Kind.TOGGLE -> run(WidgetCommands.TOGGLE)
            CarLyricsLayout.Kind.PREVIOUS -> run(WidgetCommands.PREVIOUS)
            CarLyricsLayout.Kind.NEXT -> run(WidgetCommands.NEXT)
            CarLyricsLayout.Kind.EXTRA -> {
                val browser = link.connected() ?: return
                val command = buttons().getOrNull(control.index)?.sessionCommand ?: return
                browser.sendCustomCommand(command, android.os.Bundle.EMPTY)
            }
        }
        tick()
    }

    private fun run(action: String) {
        val args = WidgetCommands.args(action)
        if (!WidgetCommands.runInProcess(args)) WidgetCommands.viaSession(carContext, args)
    }

    /** Back to the player, which then opens without the lyrics the next time. */
    private fun close() {
        remember(carContext, false)
        screenManager.remove(this)
    }

    override fun onGetTemplate(): Template {
        val strip = ActionStrip.Builder()
        if (!touch) strip.addAction(action(R.drawable.car_back) { close() })
        strip.addAction(action(R.drawable.car_queue) { screenManager.push(CarQueueScreen(carContext, link)) })
        val template = NavigationTemplate.Builder().setActionStrip(strip.build())
        if (!touch) {
            template.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(action(R.drawable.wgt_ic_prev) { run(WidgetCommands.PREVIOUS) })
                    .addAction(action(if (playing) R.drawable.wgt_ic_pause else R.drawable.wgt_ic_play) { run(WidgetCommands.TOGGLE) })
                    .addAction(action(R.drawable.wgt_ic_next) { run(WidgetCommands.NEXT) })
                    .build(),
            )
        }
        return template.build()
    }

    private fun action(icon: Int, onClick: () -> Unit): Action =
        Action.Builder().setIcon(CarStyle.icon(carContext, icon)).setOnClickListener { onClick() }.build()

    companion object {
        private const val TAG = "SpotishitCar"
        private const val TICK_MS = 250L

        /** After this long without lyrics the page says the song has none. */
        private const val MISSING_AFTER_MS = 10_000L
        private const val PREFS = "spotishit_car"
        private const val KEY_LYRICS = "lyrics"

        private fun remember(context: Context, lyrics: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_LYRICS, lyrics).apply()
        }

        /** True when the listener last left the car with the lyrics open, so the player opens with them. */
        fun wanted(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LYRICS, false)
    }
}
