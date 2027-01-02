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
package com.music.spotui.share.video

import android.app.Presentation
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.HardwareRenderer
import android.graphics.RenderNode
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.music.spotui.lyrics.studio.LyricsClock
import com.music.spotui.lyrics.studio.StudioConfig
import com.music.spotui.lyrics.studio.StudioLine
import com.music.spotui.lyrics.studio.StudioShareStage
import com.music.spotui.lyrics.studio.StudioUiState
import com.music.spotui.share.ShareCache
import com.music.spotui.stream.ClipSound
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Parameters for exporting a timed lyric clip as an MP4 file. */
internal data class LyricVideoSpec(
    val title: String,
    val artist: String,
    val trackId: String,
    val lines: List<StudioLine>,
    val config: StudioConfig,
    val cover: Bitmap?,
    val blurred: Bitmap?,
    val accent: Int?,
    val startMs: Long,
    val endMs: Long,
    val portrait: Boolean,
    val sound: ClipSound,
)

/**
 * Exports the Studio lyrics page ([StudioShareStage]) as an H.264/AAC-LC MP4 video.
 *
 * The composition runs inside an off-screen [Presentation] on a private [VirtualDisplay] driven
 * strictly by a [BroadcastFrameClock] and [LyricsClock], so every frame is rendered at its exact
 * presentation timestamp (`startMs + n / 30 s`) regardless of device speed. On Android 10+, each
 * frame is recorded into a [RenderNode] and rasterized with [HardwareRenderer] (preserving blur
 * and shader effects) onto a [SurfaceTexture], then blitted via [EglBlitter] into the H.264
 * encoder's input surface. On Android 8–9, each frame draws through `Surface.lockHardwareCanvas`.
 */
internal object LyricVideoEncoder {
    private const val TAG = "ShareVideoEncoder"
    private const val FPS = LyricClipRange.FPS
    private const val IFRAME_INTERVAL_S = 2

    private const val CODEC_TIMEOUT_US = 10_000L
    private const val VIRTUAL_DENSITY_1080P = 2.5f
    private const val VIRTUAL_DENSITY_720P = 1.6666666f
    private const val WARMUP_FRAMES = 32
    private const val WARMUP_STEP_NS = 33_333_333L

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Encodes the picture of [spec], trying 1080p first and falling back to 720p if the device's encoder rejects 1080p.
     * Must be called on a background thread.
     */
    fun encode(
        context: Context,
        spec: LyricVideoSpec,
        cancelled: AtomicBoolean,
        onProgress: (Float) -> Unit,
    ): EncodedTrack? {
        val app = context.applicationContext
        val primary = if (spec.portrait) Triple(1080, 1920, VIRTUAL_DENSITY_1080P) else Triple(1920, 1080, VIRTUAL_DENSITY_1080P)
        val fallback = if (spec.portrait) Triple(720, 1280, VIRTUAL_DENSITY_720P) else Triple(1280, 720, VIRTUAL_DENSITY_720P)
        for ((width, height, density) in listOf(primary, fallback)) {
            if (cancelled.get()) return null
            val result = runCatching {
                encodeAtSize(context, app, spec, width, height, density, cancelled, onProgress)
            }.onFailure { err ->
                Log.w(TAG, "Video encode failed at ${width}x$height", err)
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    /** Puts [video] and its [sound] into one MP4 file of [ShareCache], or null when it cannot be written. Blocking. */
    fun write(context: Context, video: EncodedTrack, sound: EncodedTrack?): File? {
        val dir = ShareCache.directory(context)
        val rawFile = File(dir, "video-raw-${System.currentTimeMillis()}.mp4")
        val finalFile = File(dir, "lyrics-${System.currentTimeMillis()}.mp4")
        return runCatching {
            val muxer = MediaMuxer(rawFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val videoTrack = muxer.addTrack(video.format)
                val soundTrack = sound?.let { muxer.addTrack(it.format) } ?: -1
                muxer.start()
                val info = MediaCodec.BufferInfo()
                fun put(track: Int, packet: EncodedPacket) {
                    info.set(0, packet.data.size, packet.ptsUs, packet.flags)
                    muxer.writeSampleData(track, ByteBuffer.wrap(packet.data), info)
                }
                val sounds = sound?.packets.orEmpty()
                var next = 0
                for (frame in video.packets) {
                    while (next < sounds.size && sounds[next].ptsUs <= frame.ptsUs) put(soundTrack, sounds[next++])
                    put(videoTrack, frame)
                }
                while (next < sounds.size) put(soundTrack, sounds[next++])
                muxer.stop()
            } finally {
                muxer.release()
            }
            // Place moov ahead of mdat for instant playback in receiving apps; keep raw if unchanged.
            val fastStarted = Mp4FastStart.moveMoovToFront(rawFile, finalFile) && finalFile.length() > 0L
            if (!fastStarted) {
                finalFile.delete()
                if (!rawFile.renameTo(finalFile)) throw IOException("The video cannot be renamed")
            }
            ShareCache.keepOnly(context, keep = finalFile)
            finalFile
        }.onFailure { err ->
            Log.w(TAG, "Video file failed", err)
            rawFile.delete()
            finalFile.delete()
        }.getOrNull()
    }

    private fun encodeAtSize(
        context: Context,
        app: Context,
        spec: LyricVideoSpec,
        width: Int,
        height: Int,
        virtualDensity: Float,
        cancelled: AtomicBoolean,
        onProgress: (Float) -> Unit,
    ): EncodedTrack? {
        val durationMs = ((spec.endMs - spec.startMs) / spec.sound.speed).toLong().coerceAtLeast(LyricClipRange.MIN_CLIP_MS)
        val totalFrames = LyricClipRange.frameCount(durationMs, FPS)

        var codec: MediaCodec? = null
        var blitter: EglBlitter? = null
        var stage: OffscreenStage? = null
        var hwRenderer: HardwareRenderer? = null
        var renderNode: RenderNode? = null

        try {
            val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, LyricClipRange.bitrateFor(durationMs))
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, IFRAME_INTERVAL_S)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val encoderSurface = codec.createInputSurface()
            codec.start()

            blitter = EglBlitter(encoderSurface, width, height)

            if (Build.VERSION.SDK_INT >= 29) {
                renderNode = RenderNode("SpotishitVideoFrame").apply { setPosition(0, 0, width, height) }
                hwRenderer = HardwareRenderer().apply {
                    setSurface(blitter.inputSurface)
                    setContentRoot(renderNode)
                }
            }

            stage = runOnMainSync {
                OffscreenStage(context, app, spec, width, height, virtualDensity)
            }

            val info = MediaCodec.BufferInfo()
            var format: MediaFormat? = null
            // Kept in memory (10 MB for 30 seconds), as the file needs the sound too, which is made meanwhile.
            val packets = ArrayList<EncodedPacket>(totalFrames)

            fun drainVideo(endOfStream: Boolean) {
                while (!cancelled.get()) {
                    val outIdx = codec.dequeueOutputBuffer(info, if (endOfStream) CODEC_TIMEOUT_US else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = codec.outputFormat
                        outIdx >= 0 -> {
                            val buf = codec.getOutputBuffer(outIdx)
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (buf != null && info.size > 0 && !isConfig) {
                                val data = ByteArray(info.size)
                                buf.position(info.offset)
                                buf.get(data)
                                packets += EncodedPacket(data, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                        }
                    }
                }
            }

            // Warm up composition and settle scroll/fade/blur on the starting line before frame 0.
            var virtualTimeNs = 1_000_000_000L
            for (w in 0 until WARMUP_FRAMES) {
                if (cancelled.get()) return null
                val t = virtualTimeNs
                runOnMainSync { stage.step(spec.startMs, t) }
                virtualTimeNs += WARMUP_STEP_NS
            }

            val baseTimeNs = virtualTimeNs
            /** Begins to put frame [n] together on the main thread; the result waits until it is there. */
            fun compose(n: Int): () -> Unit = onMain {
                val posMs = LyricClipRange.framePositionMs(spec.startMs, n, FPS, spec.sound.speed)
                val timeNs = baseTimeNs + LyricClipRange.framePtsNs(n, FPS)
                val node = renderNode
                if (node != null) stage.stepAndRecord(posMs, timeNs, node) else stage.stepAndDrawToSurface(posMs, timeNs, blitter.inputSurface)
            }

            var composed = if (hwRenderer != null) compose(0) else null
            for (frame in 0 until totalFrames) {
                if (cancelled.get()) return null
                val latch: CountDownLatch
                if (Build.VERSION.SDK_INT >= 29 && hwRenderer != null) {
                    composed!!()
                    latch = blitter.prepareForFrame()
                    hwRenderer.createRenderRequest().syncAndDraw()
                    // This frame is handed over, so the next one is put together while the graphics chip draws it.
                    if (frame + 1 < totalFrames) composed = compose(frame + 1)
                } else {
                    latch = blitter.prepareForFrame()
                    compose(frame)()
                }
                blitter.awaitAndBlit(latch, LyricClipRange.framePtsNs(frame, FPS))
                drainVideo(false)
                onProgress((frame + 1).toFloat() / totalFrames)
            }

            codec.signalEndOfInputStream()
            drainVideo(true)
            val finished = format
            return if (cancelled.get() || finished == null || packets.isEmpty()) null else EncodedTrack(finished, packets)
        } finally {
            // First, because a frame may still be put together on the main thread after a stop.
            val stageToClose = stage
            if (stageToClose != null) {
                runCatching { runOnMainSync { stageToClose.dispose() } }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                runCatching { hwRenderer?.destroy() }
                runCatching { renderNode?.discardDisplayList() }
            }
            runCatching { blitter?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun <T> runOnMainSync(block: () -> T): T = onMain(block)()

    /** Runs [block] on the main thread, and gives what waits for its result. */
    private fun <T> onMain(block: () -> T): () -> T {
        val task = FutureTask(block)
        mainHandler.post(task)
        return { task.get(15L, TimeUnit.SECONDS) }
    }

    /**
     * Hosts [StudioShareStage] inside an off-screen [Presentation] attached to a private
     * [VirtualDisplay], controlled deterministically by a [BroadcastFrameClock].
     */
    private class OffscreenStage(
        callerContext: Context,
        app: Context,
        spec: LyricVideoSpec,
        private val width: Int,
        private val height: Int,
        virtualDensity: Float,
    ) {
        private val dummyTexture = SurfaceTexture(0).apply { setDefaultBufferSize(1, 1) }
        private val dummySurface = Surface(dummyTexture)
        private val dpi = (virtualDensity * DisplayMetrics.DENSITY_DEFAULT).toInt().coerceAtLeast(160)
        private val virtualDisplay: VirtualDisplay
        private var presentation: StagePresentation? = null
        private val clock = LyricsClock(spec.startMs)
        private val frameClock = BroadcastFrameClock()
        private val recomposerJob = SupervisorJob()
        private val recomposerScope = CoroutineScope(Dispatchers.Main.immediate + recomposerJob + frameClock)
        private val recomposer = Recomposer(recomposerScope.coroutineContext)
        private val composeView: ComposeView
        private val lifecycleOwner = StageLifecycleOwner()

        init {
            val dm = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            virtualDisplay = dm.createVirtualDisplay("spotishit-share-stage", width, height, dpi, dummySurface, 0)

            val uiState = StudioUiState().apply {
                title = spec.title
                artist = spec.artist
                trackId = spec.trackId
                lines = spec.lines
                loading = false
                config = spec.config
                isPlaying = true
                active = true
                cover = spec.cover?.takeUnless { it.isRecycled }?.asImageBitmap()
                blurred = spec.blurred?.takeUnless { it.isRecycled }?.asImageBitmap()
                accent = spec.accent?.let { Color(it) }
            }

            val widthDp = (width / virtualDensity).toInt()
            val heightDp = (height / virtualDensity).toInt()
            val virtualConfig = Configuration(app.resources.configuration).apply {
                screenWidthDp = widthDp
                screenHeightDp = heightDp
                smallestScreenWidthDp = minOf(widthDp, heightDp)
                densityDpi = dpi
                fontScale = 1f
                orientation = if (width >= height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
            val displayContext = app.createDisplayContext(virtualDisplay.display).createConfigurationContext(virtualConfig)

            lifecycleOwner.start()
            composeView = ComposeView(displayContext).apply {
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeSavedStateRegistryOwner(lifecycleOwner)
                setViewCompositionStrategy(object : ViewCompositionStrategy {
                    override fun installFor(view: AbstractComposeView): () -> Unit = {}
                })
                setParentCompositionContext(recomposer)
                setContent {
                    CompositionLocalProvider(
                        LocalDensity provides Density(virtualDensity, fontScale = 1f),
                        LocalConfiguration provides virtualConfig,
                    ) {
                        StudioShareStage(
                            state = uiState,
                            clock = clock,
                            landscape = !spec.portrait,
                        )
                    }
                }
            }

            recomposerScope.launch { recomposer.runRecomposeAndApplyChanges() }

            // Attach through a Presentation on the private VirtualDisplay when an Activity token is available,
            // falling back to direct off-screen composition otherwise.
            val hostCtx = callerContext.findActivityOrNull() ?: displayContext
            val shown = runCatching {
                val p = StagePresentation(hostCtx, virtualDisplay.display, composeView, width, height)
                p.show()
                presentation = p
                true
            }.getOrDefault(false)
            if (!shown) {
                composeView.createComposition()
            }
            layoutNow()
        }

        private fun Context.findActivityOrNull(): android.app.Activity? {
            var cur: Context? = this
            while (cur is android.content.ContextWrapper) {
                if (cur is android.app.Activity) return cur
                cur = cur.baseContext
            }
            return cur as? android.app.Activity
        }

        fun step(posMs: Long, frameTimeNs: Long) {
            clock.moveTo(posMs)
            Snapshot.sendApplyNotifications()
            frameClock.sendFrame(frameTimeNs)
            Snapshot.sendApplyNotifications()
            layoutNow()
        }

        fun stepAndRecord(posMs: Long, frameTimeNs: Long, node: RenderNode) {
            step(posMs, frameTimeNs)
            if (Build.VERSION.SDK_INT >= 29) {
                val canvas = node.beginRecording(width, height)
                try {
                    composeView.draw(canvas)
                } finally {
                    node.endRecording()
                }
            }
        }

        fun stepAndDrawToSurface(posMs: Long, frameTimeNs: Long, surface: Surface) {
            step(posMs, frameTimeNs)
            val canvas = surface.lockHardwareCanvas()
            try {
                composeView.draw(canvas)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
        }

        private fun layoutNow() {
            val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            composeView.measure(wSpec, hSpec)
            composeView.layout(0, 0, width, height)
        }

        fun dispose() {
            runCatching { presentation?.dismiss() }
            presentation = null
            runCatching { composeView.disposeComposition() }
            runCatching { recomposer.cancel() }
            runCatching { recomposerScope.cancel() }
            runCatching { lifecycleOwner.stop() }
            runCatching { virtualDisplay.release() }
            runCatching { dummySurface.release() }
            runCatching { dummyTexture.release() }
        }
    }

    private class StagePresentation(
        context: Context,
        display: Display,
        private val content: View,
        private val width: Int,
        private val height: Int,
    ) : Presentation(context, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val root = FrameLayout(context)
            root.addView(content, FrameLayout.LayoutParams(width, height))
            setContentView(root)
        }
    }

    private class StageLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

        fun start() {
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
