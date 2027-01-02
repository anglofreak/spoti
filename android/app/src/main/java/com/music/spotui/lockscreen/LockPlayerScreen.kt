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

package com.music.spotui.lockscreen

import android.graphics.Bitmap
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.lyrics.SpicyBackdrop
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.SaveSheet
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.components.awaitTextFrame
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.widget.WidgetCommands
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Panel = Color(0x8C06080F)
private val Quiet = Color(0xB3FFFFFF)

/** Song time that a frame may stay behind while neither the words nor the glow move. */
private const val LOOK_MS = 250L

/** Stands for the glow of a song without a cover. */
private const val NO_COVER = "none"

/** What the page shows of the song. The parts change on their own, so only what changed is laid out again. */
private class LockPlayerModel(private val reader: NowSinging.Reader, density: Float, typeface: android.graphics.Typeface, private val accent: Int) {
    val words = LockGlowLyrics(density, typeface)
    val backdrop = GlowBackdrop()

    /** The last moment taken from the player; drawing works out the position between two moments. */
    var now: NowSinging? = null
        private set
    var title by mutableStateOf("")
        private set
    var artist by mutableStateOf("")
        private set
    var playing by mutableStateOf(false)
        private set
    var liked by mutableStateOf(false)
        private set
    var canLike by mutableStateOf(false)
        private set
    var shuffled by mutableStateOf(false)
        private set

    /** Whether there are lines to show; true until that is known, so that the page opens in one piece. */
    var sings by mutableStateOf(true)
        private set
    var second by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var cover by mutableStateOf<Bitmap?>(null)
        private set
    private var coverKey = ""

    /** Set by the drawing of the words while they move on in the next frame. */
    var moving = true

    /** Counts what needs a new picture although nothing moves by itself. */
    var changes = 0
        private set

    /** Takes the current moment. Main thread. */
    suspend fun look() {
        val before = now
        val taken = reader.now()
        now = taken
        if (before?.linesKey != taken?.linesKey || before?.playing != taken?.playing) changes++
        if (taken == null) return
        val state = SongPlayer.currentState() ?: return
        title = taken.song.title
        artist = taken.song.singer
        playing = taken.playing
        sings = taken.lines.isNotEmpty()
        liked = state.likeState.value
        canLike = SaveSheet.canSave(taken.song.url)
        shuffled = SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled()
        second = taken.position(SystemClock.uptimeMillis()) / 1000L
        duration = taken.durationMs
        takeCover(taken.cover)
    }

    /** Shows the cover of [key] once the session has it; a song without one gets a glow in the accent colour. */
    private suspend fun takeCover(key: String?) {
        val loaded = SessionCover.latest?.takeIf { it.key == key }
        val wanted = loaded?.key ?: if (key == null || !backdrop.ready) NO_COVER else return
        if (wanted == coverKey) return
        val (picture, glow) = withContext(Dispatchers.Default) {
            if (loaded == null) null to GlowBackdrop.plain(accent)
            else GlowBackdrop.decode(loaded.bytes, 220) to GlowBackdrop.blur(loaded.bytes)
        }
        // Noted only now: the page can be stopped while the cover is read, and then reads it again.
        coverKey = wanted
        cover = picture
        if (glow != null) backdrop.cover(glow, SystemClock.uptimeMillis())
        changes++
    }

    fun release() {
        words.release()
        backdrop.release()
    }
}

/**
 * The page: clock and date, a card with the song and its controls, and the line being sung below it,
 * over the moving glow of the cover. A swipe up runs [onUnlock]; a tap on the song runs [onOpenApp].
 */
@Composable
internal fun LockPlayerScreen(onUnlock: () -> Unit, onOpenApp: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val model = remember { LockPlayerModel(NowSinging.Reader(context), density, AppFonts.montserrat(context, 800), ZiroRed.toArgb()) }
    DisposableEffect(model) { onDispose { model.release() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val glowFrame = remember { mutableLongStateOf(0L) }
    val textFrame = remember { mutableLongStateOf(0L) }

    LaunchedEffect(model) {
        // Everything stops while the display is off or another window covers the page.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.look()
            model.words.jump()
            launch {
                while (true) {
                    delay(LOOK_MS)
                    model.look()
                }
            }
            launch {
                var last = SystemClock.uptimeMillis()
                var drawn = -1
                while (true) {
                    val motion = SpicyBackdrop.motion(context)
                    val uptime = SystemClock.uptimeMillis()
                    if ((model.playing && motion) || model.backdrop.blending(uptime) || drawn != model.changes) {
                        awaitFrameStep(GLOW_FRAME_MS) {
                            val at = SystemClock.uptimeMillis()
                            model.backdrop.advance(((at - last) / 1000f).coerceAtMost(0.1f), model.playing && motion)
                            last = at
                            drawn = model.changes
                            glowFrame.longValue = at
                        }
                    } else {
                        delay(LOOK_MS)
                    }
                }
            }
            var last = 0L
            var drawn = -1
            while (true) {
                val now = model.now
                val changed = drawn != model.changes
                val rest = if (now?.playing == true) model.words.restAfter(now.lyricsAt(SystemClock.uptimeMillis())) else LockGlowLyrics.RESTS
                if (changed || model.moving || rest == 0L) {
                    last = awaitTextFrame(last) {
                        drawn = model.changes
                        textFrame.longValue = it
                    }
                } else {
                    val wait = if (now == null || rest == LockGlowLyrics.RESTS) LOOK_MS else now.realTime(rest).coerceIn(1L, LOOK_MS)
                    delay(wait)
                    if (rest != LockGlowLyrics.RESTS && wait < LOOK_MS) model.moving = true
                }
            }
        }
    }

    val pull = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val unlock by rememberUpdatedState(onUnlock)
    val reach = 96f * density
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .draggable(
                state = rememberDraggableState { moved -> scope.launch { pull.snapTo((pull.value + moved).coerceAtMost(0f)) } },
                orientation = Orientation.Vertical,
                onDragStopped = { speed ->
                    if (pull.value < -reach || speed < -1_200f * density) unlock()
                    pull.animateTo(0f, tween(180))
                },
            )
            .drawBehind {
                val at = glowFrame.longValue
                drawIntoCanvas { model.backdrop.draw(it.nativeCanvas, size.width.toInt(), size.height.toInt(), 1f, max(at, 1L)) }
                drawRect(Color.Black, alpha = 0.22f)
            },
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = pull.value * 0.6f
                    alpha = 1f - (-pull.value / (reach * 3f)).coerceIn(0f, 0.7f)
                }
                .safeDrawingPadding()
                .padding(horizontal = 20.dp),
        ) {
            val sideways = maxWidth > maxHeight
            if (sideways) {
                // Without lines the clock and the song stand in the middle.
                val beside by animateFloatAsState(if (model.sings) 0f else 1f, tween(260), label = "beside the lines")
                val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).graphicsLayer { translationX = direction * beside * (size.width + 28.dp.toPx()) / 2f }) {
                        Clock(big = false)
                        Spacer(Modifier.height(16.dp))
                        SongCard(model, onOpenApp)
                    }
                    Spacer(Modifier.width(28.dp))
                    Words(model, textFrame, Modifier.weight(1f).fillMaxHeight().padding(vertical = 24.dp))
                }
            } else {
                Column(Modifier.widthIn(max = 520.dp).fillMaxSize().align(Alignment.TopCenter)) {
                    Spacer(Modifier.height(44.dp))
                    Clock(big = true)
                    Spacer(Modifier.height(28.dp))
                    SongCard(model, onOpenApp)
                    Spacer(Modifier.height(20.dp))
                    Words(model, textFrame, Modifier.fillMaxWidth().weight(1f).heightIn(max = 260.dp))
                    Spacer(Modifier.height(72.dp))
                }
            }
            UnlockButton(Modifier.align(if (sideways) Alignment.BottomEnd else Alignment.BottomCenter).padding(bottom = 12.dp), onUnlock)
        }
    }
}

/** The time in the phone's own 12 or 24 hour form, and the date in the order of the language. */
@Composable
private fun Clock(big: Boolean) {
    val context = LocalContext.current
    var time by remember { mutableStateOf(LocalDateTime.now()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                time = LocalDateTime.now()
                delay(60_000L - System.currentTimeMillis() % 60_000L + 5L)
            }
        }
    }
    val form = remember { DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", Locale.ROOT) }
    val thin = remember { FontFamily(AppFonts.montserrat(context, 300)) }
    Column(Modifier.padding(horizontal = 8.dp)) {
        Text(
            text = Lang.name(form.format(time)),
            color = Color.White,
            fontFamily = thin,
            fontSize = if (big) 84.sp else 52.sp,
            lineHeight = if (big) 88.sp else 56.sp,
            maxLines = 1,
        )
        Text(
            text = Lang.name(DateText.of(time, "EEEEdMMMM")),
            color = Quiet,
            fontFamily = AppSans,
            fontWeight = FontWeight.Medium,
            fontSize = 17.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun SongCard(model: LockPlayerModel, onOpenApp: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Panel)
            .padding(18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = onOpenApp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cover = model.cover
            Box(Modifier.size(60.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x33FFFFFF))) {
                if (cover != null) {
                    Image(remember(cover) { cover.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    Lang.name(model.title), color = Color.White, fontFamily = AppTitle, fontWeight = FontWeight.Bold,
                    fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    Lang.name(model.artist), color = Quiet, fontFamily = AppSans, fontWeight = FontWeight.Medium,
                    fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            val shuffle = if (model.shuffled) R.drawable.spotishit_np_shuffle_on else R.drawable.spotishit_np_shuffle
            Control(shuffle, "Shuffle", 24, WidgetCommands.SHUFFLE, model.shuffled)
            Control(R.drawable.wgt_ic_prev, "Previous track", 32, WidgetCommands.PREVIOUS)
            Control(if (model.playing) R.drawable.wgt_ic_pause else R.drawable.wgt_ic_play, "Play or pause", 42, WidgetCommands.TOGGLE)
            Control(R.drawable.wgt_ic_next, "Next track", 32, WidgetCommands.NEXT)
            if (model.canLike) {
                Control(if (model.liked) R.drawable.spotishit_np_added else R.drawable.spotishit_np_add, "Like", 24, WidgetCommands.LIKE, model.liked)
            } else {
                Spacer(Modifier.size(52.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Progress(model)
    }
}

@Composable
private fun Control(@DrawableRes icon: Int, label: String, size: Int, action: String, on: Boolean = true) {
    val context = LocalContext.current
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button) {
                val args = WidgetCommands.args(action)
                if (!WidgetCommands.runInProcess(args)) WidgetCommands.viaSession(context, args)
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), label, Modifier.size(size.dp), tint = if (on) Color.White else Quiet)
    }
}

/** The song's progress with its times. A tap or a drag along the line moves the song. */
@Composable
private fun Progress(model: LockPlayerModel) {
    var held by remember { mutableFloatStateOf(-1f) }
    val length = model.duration
    val share = if (length > 0L) (model.second * 1000f / length).coerceIn(0f, 1f) else 0f
    val shown = if (held >= 0f) held else share
    fun seek(to: Float) {
        if (length > 0L) SongPlayer.seekTo((to * length).toLong())
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Time(if (held >= 0f) (held * length / 1000f).toLong() else model.second)
        Box(
            Modifier
                .weight(1f)
                .height(32.dp)
                .padding(horizontal = 10.dp)
                .semantics { contentDescription = "Seek" }
                .pointerInput(length) {
                    detectTapGestures { seek((it.x / size.width).coerceIn(0f, 1f)) }
                }
                .pointerInput(length) {
                    detectHorizontalDragGestures(
                        onDragStart = { held = (it.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = {
                            if (held >= 0f) seek(held)
                            held = -1f
                        },
                        onDragCancel = { held = -1f },
                    ) { change, moved ->
                        change.consume()
                        held = (held + moved / size.width).coerceIn(0f, 1f)
                    }
                }
                .drawBehind {
                    val thick = 5.dp.toPx()
                    val top = (size.height - thick) / 2f
                    val round = CornerRadius(thick / 2f)
                    drawRoundRect(Color(0x33FFFFFF), topLeft = androidx.compose.ui.geometry.Offset(0f, top), size = Size(size.width, thick), cornerRadius = round)
                    drawRoundRect(
                        Color.White, topLeft = androidx.compose.ui.geometry.Offset(0f, top),
                        size = Size(max(thick, size.width * shown), thick), cornerRadius = round,
                    )
                },
        )
        Time(length / 1000L)
    }
}

@Composable
private fun Time(seconds: Long) {
    Text(
        Lang.name(if (seconds >= 3_600L) "%d:%02d:%02d".format(Locale.ROOT, seconds / 3_600L, seconds / 60L % 60L, seconds % 60L) else "%d:%02d".format(Locale.ROOT, seconds / 60L, seconds % 60L)),
        color = Quiet, fontFamily = AppSans, fontWeight = FontWeight.Medium, fontSize = 12.sp, maxLines = 1,
    )
}

/** The line being sung. */
@Composable
private fun Words(model: LockPlayerModel, frame: androidx.compose.runtime.LongState, modifier: Modifier) {
    val style = remember { LockGlowLyrics.Style(position = 40, size = 32, rows = 4, margin = 8, align = 0, glow = 45) }
    Box(
        modifier.redrawnAlone(24.dp).drawBehind {
            frame.longValue
            val now = model.now
            val words = model.words
            words.style(style)
            words.resize(size.width.toInt(), size.height.toInt())
            if (now == null || now.lines.isEmpty()) {
                model.moving = false
                return@drawBehind
            }
            words.setLines(now.linesKey, now.lines)
            val uptime = SystemClock.uptimeMillis()
            drawIntoCanvas {
                model.moving = words.draw(it.nativeCanvas, 1f, now.lyricsAt(uptime), uptime, model.backdrop.accent, now.playing) && now.playing
            }
        },
    )
}

@Composable
private fun UnlockButton(modifier: Modifier, onUnlock: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onUnlock),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Lock, "Unlock", Modifier.size(22.dp), tint = Quiet)
    }
}

/** Time between two pictures of the drifting glow. */
private const val GLOW_FRAME_MS = 50L
