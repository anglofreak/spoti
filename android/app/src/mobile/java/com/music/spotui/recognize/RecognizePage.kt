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
package com.music.spotui.recognize

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.modes.AppModes
import com.music.spotui.play.LikeBus
import com.music.spotui.play.SearchOverlay
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.components.ArtworkSkeleton
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.SaveSheet
import com.music.spotui.ui.components.SongMenu
import com.music.spotui.ui.components.SongTapAsk
import com.music.spotui.ui.components.artworkSkeleton
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.components.rememberPermissionQuestion
import com.music.spotui.ui.components.rememberSecondTap
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.components.turn
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.screens.HistoryRow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.SearchViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.update.AppNotice
import com.music.spotui.update.findActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile

/** What can be done on the page. */
internal class RecognizeActions(
    val back: () -> Unit = {},
    val listen: () -> Unit = {},
    val stop: () -> Unit = {},
    val play: (SongsModel) -> Unit = {},
    val search: ((NamedSong) -> Unit)? = null,
    val playHeard: (HeardSong) -> Unit = {},
    val queueHeard: (HeardSong) -> Unit = {},
    val menuHeard: (HeardSong) -> Unit = {},
    val forget: (HeardSong) -> Unit = {},
    val forgetAll: () -> Unit = {},
)

/**
 * Listens to the music in the room and shows which song it is. It begins by itself when the listener
 * opened it to listen ([Recognition.open]), and asks for the microphone then. It ends when the page is
 * left or the app is no longer in sight, also behind a locked display.
 */
@Composable
internal fun RecognizeScreen(nav: NavController) {
    val context = LocalContext.current
    val app = context.applicationContext
    val model: RecognizeModel = viewModel { RecognizeModel(app) }
    val search: SearchViewModel = hiltViewModel()
    var refused by remember { mutableStateOf(false) }
    val question = rememberPermissionQuestion(Manifest.permission.RECORD_AUDIO) { granted ->
        refused = !granted
        if (granted) model.start()
    }
    fun listen(settingsInstead: Boolean) {
        if (mayRecord(context)) {
            refused = false
            model.start()
        } else {
            question.ask(settingsInstead)
        }
    }
    LifecycleStartEffect(Unit) {
        // The listener may have allowed it in the system settings.
        if (mayRecord(context)) refused = false
        onStopOrDispose { model.stop() }
    }
    WhileInFront(nav, listen = { listen(settingsInstead = false) }, stop = model::stop)

    fun play(song: SongsModel) = SongTapAsk.handle(song) {
        search.startRadioFromSong(song)
        search.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.playPicked(song.url, context)
        NativePrefetch.row(song)
    }
    fun withTrack(row: HeardSong, use: (SongsModel) -> Unit) = model.withTrack(row) { song ->
        if (song != null) use(song) else AppNotice.error(Lang.t("Couldn't play this track"))
    }
    val actions = RecognizeActions(
        back = { nav.navigateUp() },
        listen = { listen(settingsInstead = true) },
        stop = model::stop,
        play = ::play,
        search = if (AppModes.spotifyEnabled(context)) ({ song -> SearchOverlay.openResults(nav, "${song.title} ${song.artist}".trim()) }) else null,
        playHeard = { row -> withTrack(row, ::play) },
        queueHeard = { row -> withTrack(row, search::addToQueue) },
        menuHeard = { row -> withTrack(row) { SongMenu.open(it, "") } },
        forget = model::forget,
        forgetAll = model::forgetAll,
    )
    val state = if (refused && model.state !is RecognizeState.Listening) RecognizeState.Empty("The microphone is not allowed") else model.state
    RecognizeContent(state, { model.level }, model.heard, actions)
}

/** Calls [listen] once for each [Recognition.ask], as soon as the page is seen, and [stop] when it is left. */
@Composable
internal fun WhileInFront(nav: NavController, listen: () -> Unit, stop: () -> Unit) {
    var wanted by remember { mutableStateOf(false) }
    LaunchedEffect(Recognition.asked) { if (Recognition.take()) wanted = true }
    // Something else can lie over the page when it opens, such as What's New or the shade with the tile.
    val inFront = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(wanted, inFront) {
        if (!wanted || !inFront) return@LaunchedEffect
        wanted = false
        listen()
    }
    WhenLeaving(nav) {
        wanted = false
        stop()
    }
}

/**
 * Calls [leave] as soon as the listener leaves the page or the app, or something covers the page. The
 * page itself hears of that only after its way out, which can take two seconds.
 */
@Composable
internal fun WhenLeaving(nav: NavController, leave: () -> Unit) {
    val activity = LocalContext.current.findActivity()
    val left by rememberUpdatedState(leave)
    DisposableEffect(nav, activity) {
        val onPage = NavController.OnDestinationChangedListener { _, destination, _ -> if (destination.route != Recognition.ROUTE) left() }
        val onApp = LifecycleEventObserver { _, event ->
            // Before Android 10 the half of a split screen that is not touched is paused while it is still seen.
            val seen = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && activity?.isInMultiWindowMode == true
            if (event == Lifecycle.Event.ON_PAUSE && !seen) left()
        }
        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        nav.addOnDestinationChangedListener(onPage)
        lifecycle?.addObserver(onApp)
        onDispose {
            nav.removeOnDestinationChangedListener(onPage)
            lifecycle?.removeObserver(onApp)
        }
    }
    // The recent apps, the notification shade and windows of the app itself lie over the page without a pause
    // of the app. In a split screen the listener may well touch the other half, for example to play what
    // should be heard.
    val window = LocalWindowInfo.current
    LaunchedEffect(window, activity) {
        snapshotFlow { window.isWindowFocused }.dropWhile { !it }.collectLatest { focused ->
            // The focus can come and go while the shade closes after a tap on the tile.
            if (!focused) delay(FOCUS_SETTLES_MS)
            if (!focused && activity?.isInMultiWindowMode != true) left()
        }
    }
    val covered = NowPlayingPane.fillsWindow
    LaunchedEffect(covered) { if (covered) left() }
}

private fun mayRecord(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PermissionChecker.PERMISSION_GRANTED

/** The page itself. [level] is read while drawing only. */
@Composable
internal fun RecognizeContent(state: RecognizeState, level: () -> Float, heard: List<HeardSong>, actions: RecognizeActions) {
    val low = windowLayout().lowLandscape
    LazyColumn(
        contentPadding = pagePadding(bottom = bottomChromeInset()),
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground).statusBarsPadding(),
    ) {
        item(key = "top") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = if (low) 0.dp else 4.dp)) {
                IconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = actions.back)
                Spacer(Modifier.weight(1f))
                if (state is RecognizeState.Found) IconButton(MenuGlyphs.Microphone, IDENTIFY, onClick = actions.listen)
            }
        }
        item(key = "song") {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().heightIn(min = if (low) 210.dp else 380.dp)) {
                if (state is RecognizeState.Found) Found(state, low, actions) else Listener(state, level, low, actions)
            }
        }
        if (heard.isNotEmpty()) {
            item(key = "history") { HistoryHeader(actions.forgetAll) }
            items(heard, key = { it.at }) { row ->
                HistoryRow(
                    row.entry(),
                    onPlay = { actions.playHeard(row) },
                    onQueue = { actions.queueHeard(row) },
                    onMenu = { actions.menuHeard(row) },
                    onRemove = { actions.forget(row) },
                )
            }
        }
    }
}

/** The microphone in the middle, and what it does or why it found nothing. A tap on it begins and ends the listening. */
@Composable
private fun Listener(state: RecognizeState, level: () -> Float, low: Boolean, actions: RecognizeActions) {
    val listening = state is RecognizeState.Listening
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(if (low) 132.dp else 220.dp)) {
            if (listening) Rings(level, moving = state == RecognizeState.Listening(heard = false))
            val accent = ZiroRed
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(if (low) 72.dp else 96.dp)
                    .clip(CircleShape)
                    .background(accent)
                    .clickable(role = Role.Button, onClick = if (listening) actions.stop else actions.listen)
                    .semantics { contentDescription = Lang.t(if (listening) "Stop" else IDENTIFY) },
            ) {
                Icon(MenuGlyphs.Microphone, null, tint = onAccent(), modifier = Modifier.size(if (low) 32.dp else 42.dp))
            }
        }
        Spacer(Modifier.height(if (low) 4.dp else 12.dp))
        Text(
            text = Lang.t(
                when (state) {
                    is RecognizeState.Listening -> if (state.heard) "Identifying the song" else "Listening for music…"
                    is RecognizeState.Empty -> state.text
                    else -> IDENTIFY
                },
            ),
            color = ZiroTextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // The place stays when there is nothing to try, so that the text above does not move.
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(top = if (low) 6.dp else 16.dp).heightIn(min = 44.dp)) {
            if (state is RecognizeState.Empty) Pill("Try again", accent = false, onClick = actions.listen)
        }
    }
}

/** Rings that run outwards from a disc that grows with the sound. They rest while the answer is awaited. */
@Composable
private fun Rings(level: () -> Float, moving: Boolean) {
    val clock = rememberStepClock(moving)
    val color = ZiroRed
    Canvas(Modifier.fillMaxSize().redrawnAlone()) {
        val most = size.minDimension / 2
        val disc = most * DISC_SHARE
        val turn = clock?.turn(ROUND_MS) ?: 0f
        for (ring in 0 until RINGS) {
            val way = (turn + ring / RINGS.toFloat()) % 1f
            drawCircle(color, radius = disc + (most - disc) * way, alpha = (1f - way) * 0.45f, style = Stroke(1.5.dp.toPx()))
        }
        drawCircle(color, radius = disc * (1f + (if (clock != null) level() else 0f) * 0.5f), alpha = 0.28f)
    }
}

/** The song: its cover above its name, or beside it in a low window. */
@Composable
private fun Found(state: RecognizeState.Found, low: Boolean, actions: RecognizeActions) {
    val cover = state.track?.let { pictureOf(it, state.song) } ?: state.song.cover
    if (low) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            Cover(cover, 180.dp)
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(1f)) { Named(state, TextAlign.Start, Alignment.Start, actions) }
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            Cover(cover, 232.dp)
            Spacer(Modifier.height(20.dp))
            Named(state, TextAlign.Center, Alignment.CenterHorizontally, actions)
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Cover(address: String, size: Dp) {
    GlideImage(
        model = address,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        requestBuilderTransform = LeanArtwork.transform,
        failure = placeholder(ArtworkSkeleton.failed),
        loading = placeholder(artworkSkeleton()),
        modifier = Modifier.size(size).clip(LookUi.round(8f)),
    )
}

/** Title, artist and what can be done with the song. Without an entry to play it can be searched for. */
@Composable
private fun Named(state: RecognizeState.Found, align: TextAlign, side: Alignment.Horizontal, actions: RecognizeActions) {
    val track = state.track
    Text(
        Lang.name(track?.title ?: state.song.title),
        color = ZiroTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = align, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Text(
        Lang.name(track?.singer ?: state.song.artist),
        color = ZiroTextSecondary, fontSize = 15.sp, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 4.dp),
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp, side),
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp).heightIn(min = 48.dp),
    ) {
        when {
            track != null -> {
                if (SaveSheet.canSave(track.url)) Like(track)
                Pill("Play", accent = true, Modifier.weight(1f, fill = false)) { actions.play(track) }
                IconButton(Icons.Default.MoreVert, "More options") { SongMenu.open(track, "") }
            }
            !state.looking && actions.search != null -> Pill("Search", accent = false) { actions.search.invoke(state.song) }
        }
    }
}

@Composable
private fun Like(song: SongsModel) {
    val context = LocalContext.current
    val view = LocalView.current
    var liked by remember(song.id) { mutableStateOf(LikeBus.expect(context, song.id.toString())).also { LikeBus.bind(it) } }
    LaunchedEffect(song.id) { liked = isSongLiked(context, song.id.toString()) }
    SaveButton(saved = liked, item = song.id, size = 24.dp, touch = 48.dp, off = PageGrey) { SaveSheet.tap(context, view, song) }
}

@Composable
private fun IconButton(icon: ImageVector, name: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = Lang.t(name) },
    ) { Icon(icon, null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp)) }
}

@Composable
private fun Pill(text: String, accent: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(CircleShape)
            .background(if (accent) ZiroRed else ZiroSurfaceRaised)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 28.dp, vertical = 8.dp),
    ) {
        // A long word at a large text size gets smaller, so that the buttons beside it keep their place.
        BasicText(
            Lang.t(text), style = LocalTextStyle.current.merge(color = if (accent) onAccent() else ZiroTextPrimary, fontWeight = FontWeight.Bold),
            maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrinkingFrom(15.sp, 12.sp),
        )
    }
}

@Composable
private fun HistoryHeader(onClear: () -> Unit) {
    val taps = rememberSecondTap()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp)) {
        Text(Lang.t("History"), color = ZiroTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { taps.tap(onClear) }.heightIn(min = 44.dp).padding(horizontal = 12.dp),
        ) {
            Text(
                Lang.t(if (taps.asked) "Tap again to remove" else "Clear all"),
                color = if (taps.asked) DownloadColors.Danger else PageGrey, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Spotify's name for it. */
private const val IDENTIFY = "Identify a song"
private const val RINGS = 3
private const val FOCUS_SETTLES_MS = 500L
private const val ROUND_MS = 3_600

/** How much of the room of the rings the disc behind the microphone takes. */
private const val DISC_SHARE = 0.46f
