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

package com.music.spotui.preview

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.library.BlockedArtists
import com.music.spotui.net.DataMode
import com.music.spotui.ui.components.FRAME_STEP_MS
import com.music.spotui.ui.components.WhenCovered
import com.music.spotui.ui.components.PreviewCover
import com.music.spotui.ui.components.PreviewFrame
import com.music.spotui.ui.components.rememberAnimationsActive
import com.music.spotui.ui.nowplaying.PageBehind
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The border of the card on the pages of artists and podcasts. */
internal val ArtistBorder = Color(0xFFB3B3B3)

/** The space between the card and the control after it. It belongs to the card and goes with it. */
private val AfterCard = 16.dp

/** The part of a page below the status bar that its bar at the top covers. */
private val PageBar = 53.dp

/**
 * The previews card in the button row of an artist's page, with the space after it: the Canvas video
 * of the first song, without sound, or that song's cover when it has none. A tap opens the feed.
 *
 * The card shows at once when the artist has popular [songs], while the answer of the preview service
 * is still on its way, so nothing moves in the row when it arrives. It takes no space for an artist
 * without previews and without a connection. Its border has the same grey on every page.
 */
@Composable
internal fun ArtistPreviewCard(
    artistId: String,
    name: String,
    songs: List<SongsModel>,
    navController: NavController,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val blocked by BlockedArtists.all.collectAsState()
    var online by remember(artistId) { mutableStateOf(!NetworkNotice.isOffline(context)) }
    if (!online) LaunchedEffect(artistId) {
        NetworkNoticeStore.state.first { !it.offline && !NetworkNotice.isOffline(context) }
        online = true
    }
    var previews by remember(artistId) { mutableStateOf(ArtistFeed.known(artistId)) }
    // Decided once, when the row is drawn first.
    val expected = remember(artistId) { ReelItem.validId(artistId) && (previews != null || songs.isNotEmpty()) }
    val popular by rememberUpdatedState(songs)
    LaunchedEffect(artistId, online) {
        if (previews == null && expected && online) previews = ArtistFeed.find(context, artistId, popular) ?: ArtistFeed.Previews.None
    }
    val allowed = remember(previews, blocked) { previews?.let { ArtistFeed.allowed(context, it, artistId, name) } }
    AnimatedVisibility(
        visible = expected && online && (previews == null || allowed != null),
        enter = fadeIn() + expandHorizontally(),
        exit = fadeOut() + shrinkHorizontally(),
        modifier = modifier,
    ) {
        Box(Modifier.padding(end = AfterCard)) {
            PreviewFrame(
                border = { ArtistBorder },
                played = rememberBorderPlayed(navController),
                onClick = {
                    PlaylistPreviews.open(
                        navController,
                        PlaylistPreviews.Request(
                            title = name,
                            songs = (allowed as? ArtistFeed.Previews.Clips)?.songs.orEmpty(),
                            source = PlaylistPreviews.Source(SpotifyWatchFeed.ARTIST, artistId).takeIf { allowed !is ArtistFeed.Previews.Clips },
                            page = (allowed as? ArtistFeed.Previews.Feed)?.page,
                            backup = songs,
                            artistId = artistId,
                        ),
                    )
                },
            ) { allowed?.let { CardPicture(it) } }
        }
    }
}

/** The page whose card has finished the movement of its border, as long as that page is open. */
private var finishedOn: String? = null

/**
 * Whether the border has run. It runs once each time the page is shown, also when the listener comes
 * back to it, but not again when the row was only scrolled away.
 */
@Composable
private fun rememberBorderPlayed(navController: NavController): MutableState<Boolean> {
    val page = remember { navController.currentBackStackEntry?.id }
    val played = remember { mutableStateOf(page != null && finishedOn == page) }
    DisposableEffect(Unit) {
        onDispose { finishedOn = page.takeIf { played.value && navController.currentBackStackEntry?.id == page } }
    }
    return played
}

/** What moves on the card: the Canvas of the first song, or its cover. */
@Composable
private fun CardPicture(previews: ArtistFeed.Previews) {
    val context = LocalContext.current
    val canvas = previews.canvas.takeUnless { DataMode.saverNow(context) }.orEmpty()
    var failed by remember(canvas) { mutableStateOf(false) }
    if (canvas.isEmpty() || failed) PreviewCover(previews.cover) else MovingPicture(canvas, previews.cover) { failed = true }
}

/**
 * The Canvas video at [url], over and over. It moves only while it can be seen; on a phone on which
 * animations are off or energy is saved, its first picture stands still. The [cover] shows when the
 * video takes long.
 *
 * The pictures have a small surface of their own below the app's window, as the feed's videos do: the
 * system puts them together, and the page itself is not drawn again while they change.
 */
@Composable
private fun MovingPicture(url: String, cover: String, onFailed: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val barEnd = WindowInsets.statusBars.getTop(density) + with(density) { PageBar.toPx() }
    val area = with(density) { IntSize(24.dp.roundToPx(), 36.dp.roundToPx()) }
    val seen = rememberAnimationsActive(respectReducedMotion = false)
    val moving = rememberAnimationsActive()
    var inSight by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    WhenCovered(url) { hidden = it }
    var late by remember(url) { mutableStateOf(false) }
    // What the card shows while its surface has no picture: the first one, later the one at which the video stopped.
    var still by remember(url) { mutableStateOf<Bitmap?>(null) }
    var surface by remember(url) { mutableStateOf<CardSurface?>(null) }
    var running by remember(url) { mutableStateOf(false) }
    val step = remember(url) { longArrayOf(0L) }
    var shows by remember(url) { mutableStateOf<CanvasLoop?>(null) }
    val place = remember { Rect() }
    DisposableEffect(url) {
        val card = { (shows?.last ?: still)?.takeIf { inSight }?.let { it.copy(Bitmap.Config.ARGB_8888, false) to Rect(place) } }
        PageBehind.surfaces += card
        onDispose { PageBehind.surfaces -= card }
    }
    val fail by rememberUpdatedState(onFailed)
    if (seen && inSight && !hidden) LaunchedEffect(url, moving) {
        try {
            CanvasLoop.play(context, url, area.width, area.height) { loop ->
                shows = loop
                try {
                    coroutineScope {
                        launch { loop.decode(firstOnly = !moving) }
                        val lateness = launch {
                            delay(LATE_MS)
                            late = still == null
                        }
                        var first = loop.picture(step[0])
                        while (first == null) {
                            delay(FRAME_STEP_MS)
                            first = loop.picture(step[0])
                        }
                        lateness.cancel()
                        late = false
                        still = first.copy(Bitmap.Config.RGB_565, false)
                        if (moving) snapshotFlow { surface }.filterNotNull().collectLatest { given ->
                            val shown = CompletableDeferred<Unit>()
                            coroutineScope {
                                launch {
                                    shown.await()
                                    repeat(FRAMES_TO_SCREEN) { withFrameMillis {} }
                                    running = surface === given
                                }
                                loop.show(given.holder, step) { shown.complete(Unit) }
                            }
                        }
                    }
                } finally {
                    loop.last?.let { still = it }
                    shows = null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CanvasLoop.failed(e)
            if (still == null) fail()
        }
    }
    Box(
        Modifier.fillMaxSize().onGloballyPositioned { at ->
            val bounds = at.boundsInWindow()
            val corner = at.positionInWindow().round()
            place.set(corner.x, corner.y, corner.x + at.size.width, corner.y + at.size.height)
            inSight = at.isAttached && !bounds.isEmpty && bounds.bottom > barEnd
        },
    ) {
        if (late && still == null) PreviewCover(cover)
        if (moving && still != null) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        val size = CanvasLoop.pictureSize(area.width, area.height)
                        holder.setFormat(PixelFormat.RGB_565)
                        holder.setFixedSize(size.width, size.height)
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                surface = CardSurface(holder)
                            }

                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

                            // The system takes the surface away while the app is hidden.
                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                surface = null
                                running = false
                            }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        still?.takeIf { !running }?.let { picture ->
            Canvas(Modifier.fillMaxSize()) { drawImage(picture.asImageBitmap(), dstSize = size.roundToIntSize()) }
        }
    }
}

/** A surface that the system gave the card. A new one after a loss is told apart from it, although the [holder] is the same. */
private class CardSurface(val holder: SurfaceHolder)

/** How long the video may take before the cover shows. */
private const val LATE_MS = 1_500L
