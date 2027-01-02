package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.wulingcluster.protocol.Xg10Protocol
import org.wulingcluster.theme.GpuWallpaperQuad
import org.wulingcluster.theme.GpuWallpaperSink

internal class ExternalGpuSlot(
    val id: Int,
    val surface: Surface,
    val width: Int,
    val height: Int,
)

internal data class ExternalGpuLayerDraw(
    val slotId: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val alpha: Float,
    val cornerRadius: Float,
)

internal interface ExternalGpuSurfaceBridge {
    fun createExternalSurface(width: Int, height: Int, onFrame: () -> Unit): ExternalGpuSlot?

    fun readbackExternalSlot(slot: ExternalGpuSlot, reuse: Bitmap?): Bitmap?

    fun releaseExternalSlot(slot: ExternalGpuSlot)
}

internal object GlGeometry {
    /**
     * Convert Android top-left pixel rectangle to OpenGL NDC bounds [left, top, right, bottom].
     */
    fun computeNdcBounds(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        screenW: Int,
        screenH: Int,
    ): FloatArray {
        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        val left = (2f * x / sw) - 1f
        val right = (2f * (x + w) / sw) - 1f
        val top = 1f - (2f * y / sh)
        val bottom = 1f - (2f * (y + h) / sh)
        return floatArrayOf(left, top, right, bottom)
    }

    /**
     * Fill 16 floats (4 vertices x [ndcX, ndcY, u, v]) for GL_TRIANGLE_STRIP order: TL, TR, BL, BR.
     */
    fun writeTexturedQuad(
        dst: FloatArray,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        tlU: Float,
        tlV: Float,
        trU: Float,
        trV: Float,
        blU: Float,
        blV: Float,
        brU: Float,
        brV: Float,
    ) {
        // Top-Left
        dst[0] = left; dst[1] = top; dst[2] = tlU; dst[3] = tlV
        // Top-Right
        dst[4] = right; dst[5] = top; dst[6] = trU; dst[7] = trV
        // Bottom-Left
        dst[8] = left; dst[9] = bottom; dst[10] = blU; dst[11] = blV
        // Bottom-Right
        dst[12] = right; dst[13] = bottom; dst[14] = brU; dst[15] = brV
    }
}

internal object GlCodecSelector {
    @Suppress("DEPRECATION")
    fun selectSurfaceAvcEncoder(): String? {
        val list = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
            ?: return null
        val candidates = list.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
        }
        val ordered = candidates.sortedBy { info ->
            val n = info.name
            when {
                n.equals("OMX.MTK.VIDEO.ENCODER.AVC", ignoreCase = true) -> 0
                !n.startsWith("OMX.google.", ignoreCase = true) && !n.startsWith("c2.android.", ignoreCase = true) -> 1
                else -> 2
            }
        }
        for (info in ordered) {
            val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
                ?: continue
            if (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) {
                return info.name
            }
        }
        return null
    }
}

/**
 * Single-thread persistent EGL14 / GLES20 zero-copy pipeline unifying all 3 GPU offload stages:
 * - Stage 1: MediaCodec COLOR_FormatSurface hardware H.264 encoder (zero CPU YUV conversion / copy)
 * - Stage 2: External AIDL video SurfaceTexture OES pool (zero CPU ImageReader readback for Sentry/CarPlay,
 *            with hardware SDF rounded corners and stable Surface handles across H.264/MJPEG toggles)
 * - Stage 3: MP4 video wallpaper direct GPU Surface sink (zero glReadPixels / CPU YUV readback)
 *
 * All EGL/GL calls run strictly sequentially on one dedicated thread ("ClusterGlPipeline").
 * Reconfiguring or closing MediaCodec NEVER destroys the EGLContext or any SurfaceTexture.
 */
internal class ClusterGlPipeline<T : Any>(
    private val width: Int,
    private val height: Int,
    private val wake: () -> Unit,
) : ExternalGpuSurfaceBridge, AutoCloseable {

    class Encoded<T>(
        val tag: T,
        val bytes: ByteArray,
        val length: Int,
        val backend: String,
    )

    class FrameRequest<T : Any>(
        val tag: T,
        val session: Int,
        val bitrateBps: Int,
        val frameRate: Int,
        val fullRange: Boolean,
        val useGpuWallpaper: Boolean,
        val uiBitmap: Bitmap?,
        val uiOpaque: Boolean,
        val hasUiTexture: Boolean,
        val uiBorrowedFromLease: Boolean,
        val topBarBitmap: Bitmap?,
        val hasTopBar: Boolean,
        val topBarHeight: Int,
        val belowLayers: List<ExternalGpuLayerDraw>,
        val aboveLayers: List<ExternalGpuLayerDraw>,
        val previewSurface: Surface?,
    )

    private class InFlight<T>(
        val tag: T,
        val session: Int,
        val renderNs: Long,
        val queuedAtNs: Long,
    )

    private class OesSlotState(
        val id: Int,
        val texId: Int,
        val surfaceTexture: SurfaceTexture,
        val surface: Surface,
        val width: Int,
        val height: Int,
    ) {
        val dirty = AtomicBoolean(false)
        val hasFrame = AtomicBoolean(false)
        val stMatrix = IDENTITY_4X4.copyOf()
    }

    private var lease: FrameLease<Bitmap>? = null
    private fun ensureLease(): FrameLease<Bitmap> =
        lease ?: FrameLease(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)).also { lease = it }

    fun writable(current: Bitmap): Bitmap = lease?.writable(current) ?: current

    private val lifecycleLock = Any()
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var notifyThread: HandlerThread? = null
    private var notifyHandler: Handler? = null
    @Volatile private var closed = false
    @Volatile private var eglReady = false
    @Volatile private var eglFailed = false
    @Volatile private var encoderFailed = false

    val surfaceEncoderAvailable: Boolean
        get() = !closed && !eglFailed && !encoderFailed

    // Output pipeline state guarded by queueLock (identical lock discipline to AsyncH264Encoder).
    private val queueLock = ReentrantLock()
    private val inFlight = ArrayDeque<InFlight<T>>(4)
    private var outputWorking = 0
    private val completed = ArrayDeque<Result<Encoded<T>>>(4)
    private val payloadPool = ArrayDeque<ByteArray>(3)

    private val metricsLock = Any()
    private var metrics: Performance? = null
    private fun ensureMetrics(): Performance =
        metrics ?: Performance(AtomicInteger(), SystemClock.elapsedRealtime()).also { metrics = it }

    private val keyFrameRequested = AtomicBoolean(true)
    private val forceReconfigure = AtomicBoolean(false)
    @Volatile private var inputSubmitting = false
    @Volatile private var overlayUploadBusy = false
    private val overlayUploadLock = Object()

    // Owned exclusively by ClusterGlPipeline thread.
    private var eglDisplay: EGLDisplay? = null
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext? = null
    private var pbufferSurface: EGLSurface? = null
    private var currentEglSurface: EGLSurface? = null
    private var rgbaProgram = 0
    private var oesProgram = 0
    private var uiTexId = 0
    private var uiTexInitialized = false
    private var topBarTexId = 0
    private var topBarTexW = 0
    private var topBarTexH = 0
    private var readbackFbo = 0
    private var readbackTexId = 0
    private var readbackW = 0
    private var readbackH = 0
    private var readbackBuf: ByteBuffer? = null
    private val quadFloats = FloatArray(16)
    private val quadBuf: FloatBuffer =
        ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val identityMatrix = IDENTITY_4X4.copyOf()

    // Shader uniform/attribute locations.
    private var rgbaPosLoc = -1
    private var rgbaTexLoc = -1
    private var rgbaMatLoc = -1
    private var rgbaSamplerLoc = -1
    private var rgbaAlphaLoc = -1

    private var oesPosLoc = -1
    private var oesTexLoc = -1
    private var oesMatLoc = -1
    private var oesSamplerLoc = -1
    private var oesGainLoc = -1
    private var oesAlphaLoc = -1
    private var oesUseTexAlphaLoc = -1
    private var oesSizeLoc = -1
    private var oesRadiusLoc = -1

    // Persistent OES slots (survive MediaCodec reconfigures).
    private val nextSlotId = AtomicInteger(1)
    private val externalSlots = ConcurrentHashMap<Int, OesSlotState>()

    // Wallpaper OES slot (Stage 3).
    private var wallpaperSlot: OesSlotState? = null
    @Volatile private var wallpaperQuad: GpuWallpaperQuad = DEFAULT_WALLPAPER_QUAD
    @Volatile private var wallpaperActive = false

    // MediaCodec surface encoder (reconfigurable without touching EGLContext).
    private var codec: MediaCodec? = null
    private var encInputSurface: Surface? = null
    private var encEglSurface: EGLSurface? = null
    private var outputThread: Thread? = null
    @Volatile private var outputStop = false
    private var codecName = "NONE"
    private var backend = "H264-GL"
    private var configuredBitrate = 0
    private var configuredFps = 0
    private var configuredFullRange = true
    private var ptsUs = 0L
    private var lastSubmittedSession = -1

    // Optional foreground preview window surface on the same GL thread.
    private var boundPreviewSurface: Surface? = null
    private var previewEglSurface: EGLSurface? = null

    // Owned by output drainer thread.
    private var cachedSpsPps: ByteArray? = null
    private var loggedFirstConfig = false
    private var lastEmittedSession = -1
    private var nonKeyDropStreak = 0

    // Last rendered scene parameters for on-demand screenshot capture.
    private var lastUseWallpaper = false
    private var lastHasUi = false
    private var lastUiOpaque = true
    private var lastHasTopBar = false
    private var lastTopBarHeight = 0
    private var lastBelowLayers: List<ExternalGpuLayerDraw> = emptyList()
    private var lastAboveLayers: List<ExternalGpuLayerDraw> = emptyList()

    val busy: Boolean
        get() = inputSubmitting || queueLock.withLock {
            inFlight.size + outputWorking + completed.size >= MAX_PIPELINE_DEPTH
        }

    val hasCompleted: Boolean
        get() = queueLock.withLock { completed.isNotEmpty() }

    /** Wait briefly if an async overlay Bitmap upload is still reading from VideoOverlay.bitmap. */
    fun waitOverlayUploadIdle() {
        if (!overlayUploadBusy) return
        synchronized(overlayUploadLock) {
            val deadline = SystemClock.elapsedRealtime() + 200L
            while (overlayUploadBusy && !closed) {
                val rem = deadline - SystemClock.elapsedRealtime()
                if (rem <= 0L) break
                runCatching { overlayUploadLock.wait(rem) }
            }
        }
    }

    fun requestKeyFrame() {
        keyFrameRequested.set(true)
        val c = codec ?: return
        runCatching {
            val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
            c.setParameters(params)
        }
    }

    /** Stage 3: Zero-copy GPU Surface sink handed to WallpaperPlayback when H.264 GPU mode is active. */
    val wallpaperSink: GpuWallpaperSink = object : GpuWallpaperSink {
        override fun acquireSurface(width: Int, height: Int, quad: GpuWallpaperQuad): Surface? {
            if (!ensureGlStarted()) return null
            wallpaperQuad = quad
            return runOnGlSync(500L) {
                if (!eglReady) return@runOnGlSync null
                val existing = wallpaperSlot
                if (existing != null && existing.width == width && existing.height == height) {
                    existing.surfaceTexture.setDefaultBufferSize(width, height)
                    existing.dirty.set(false)
                    wallpaperActive = true
                    return@runOnGlSync existing.surface
                }
                if (existing != null) {
                    destroyOesSlotLocked(existing)
                    wallpaperSlot = null
                }
                val created = createOesSlotLocked(0, width, height) {
                    wallpaperSlot?.dirty?.set(true)
                    wallpaperSlot?.hasFrame?.set(true)
                } ?: return@runOnGlSync null
                wallpaperSlot = created
                wallpaperActive = true
                created.surface
            }
        }

        override fun onFramePublished(ptsUs: Long) {
            wallpaperSlot?.dirty?.set(true)
            wallpaperSlot?.hasFrame?.set(true)
        }

        override fun releaseSurface() {
            wallpaperActive = false
            // Keep OES slot reusable or release when idle; mark inactive immediately.
            val h = glHandler ?: return
            h.post {
                if (!wallpaperActive) {
                    wallpaperSlot?.let {
                        destroyOesSlotLocked(it)
                        wallpaperSlot = null
                    }
                }
            }
        }
    }

    // ---- Stage 2: ExternalGpuSurfaceBridge (Sentry / CarPlay AIDL Surface) ----

    override fun createExternalSurface(width: Int, height: Int, onFrame: () -> Unit): ExternalGpuSlot? {
        if (!ensureGlStarted()) return null
        val id = nextSlotId.getAndIncrement()
        return runOnGlSync(800L) {
            if (!eglReady) return@runOnGlSync null
            val state = createOesSlotLocked(id, width, height) {
                onFrame()
            } ?: return@runOnGlSync null
            externalSlots[id] = state
            ExternalGpuSlot(id, state.surface, width, height)
        }
    }

    override fun readbackExternalSlot(slot: ExternalGpuSlot, reuse: Bitmap?): Bitmap? {
        if (!eglReady || closed) return null
        return runOnGlSync(400L) {
            val state = externalSlots[slot.id] ?: return@runOnGlSync null
            if (!makeCurrentPbuffer()) return@runOnGlSync null
            if (state.dirty.compareAndSet(true, false)) {
                runCatching {
                    state.surfaceTexture.updateTexImage()
                    state.surfaceTexture.getTransformMatrix(state.stMatrix)
                    state.hasFrame.set(true)
                }
            }
            if (!state.hasFrame.get()) return@runOnGlSync null
            readbackOesToBitmapLocked(state, reuse)
        }
    }

    override fun releaseExternalSlot(slot: ExternalGpuSlot) {
        val h = glHandler
        if (h == null || closed) {
            externalSlots.remove(slot.id)
            return
        }
        h.post {
            val removed = externalSlots.remove(slot.id) ?: return@post
            if (eglReady) {
                makeCurrentPbuffer()
                destroyOesSlotLocked(removed)
            }
        }
    }

    // ---- Stage 1/2/3 Frame Submission ----

    fun trySubmit(req: FrameRequest<T>): Boolean {
        if (!surfaceEncoderAvailable || busy) return false
        if (!ensureGlStarted()) return false
        val h = glHandler ?: return false
        inputSubmitting = true
        if (req.uiBorrowedFromLease && req.uiBitmap != null) {
            ensureLease().borrow(req.uiBitmap)
        } else if (req.uiBitmap != null || req.topBarBitmap != null) {
            synchronized(overlayUploadLock) { overlayUploadBusy = true }
        }
        val posted = h.post {
            try {
                renderAndEncodeOnGlThread(req)
            } catch (t: Throwable) {
                Log.w(TAG, "GPU H.264 render/encode error: ${t.message}")
                forceReconfigure.set(true)
                enqueueResult(Result.failure(t))
            } finally {
                if (req.uiBorrowedFromLease && req.uiBitmap != null) {
                    lease?.release()
                } else if (req.uiBitmap != null || req.topBarBitmap != null) {
                    synchronized(overlayUploadLock) {
                        overlayUploadBusy = false
                        overlayUploadLock.notifyAll()
                    }
                }
                inputSubmitting = false
            }
        }
        if (!posted) {
            if (req.uiBorrowedFromLease && req.uiBitmap != null) lease?.release()
            else if (req.uiBitmap != null || req.topBarBitmap != null) {
                synchronized(overlayUploadLock) {
                    overlayUploadBusy = false
                    overlayUploadLock.notifyAll()
                }
            }
            inputSubmitting = false
            return false
        }
        return true
    }

    fun poll(stats: Performance): Result<Encoded<T>>? {
        val item = queueLock.withLock { completed.pollFirst() } ?: return null
        synchronized(metricsLock) {
            metrics?.let { stats.collectEncoding(it) }
        }
        return item
    }

    fun recyclePayload(buf: ByteArray) {
        if (buf.size < Xg10Protocol.MAX_H264_BYTES) return
        queueLock.withLock {
            if (payloadPool.size < 3) payloadPool.addLast(buf)
        }
    }

    /** Close ONLY MediaCodec + encoder EGLWindowSurface, keeping EGLContext and all SurfaceTextures alive. */
    fun closeEncoder() {
        if (glHandler == null || closed) return
        runOnGlSync(1000L) {
            tearDownCodecOnGlThread()
            destroyPreviewSurfaceOnGlThread()
        }
        queueLock.withLock {
            inFlight.clear()
            outputWorking = 0
            completed.clear()
        }
        lastSubmittedSession = -1
        keyFrameRequested.set(true)
    }

    /** Detach foreground preview EGLSurface when app goes to background. */
    fun detachPreviewSurface() {
        val h = glHandler ?: return
        if (closed) return
        h.post { destroyPreviewSurfaceOnGlThread() }
    }

    /** On-demand screenshot of the current GPU-composited frame (only called by explicit capture). */
    fun captureFrameBitmap(): Bitmap? {
        if (!eglReady || closed) return null
        return runOnGlSync(600L) {
            if (!makeCurrentPbuffer()) return@runOnGlSync null
            captureLastSceneLocked()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val h = glHandler
        if (h != null) {
            runOnGlSync(1200L) {
                tearDownCodecOnGlThread()
                destroyPreviewSurfaceOnGlThread()
                wallpaperSlot?.let { destroyOesSlotLocked(it) }
                wallpaperSlot = null
                for (slot in externalSlots.values) destroyOesSlotLocked(slot)
                externalSlots.clear()
                tearDownGlOnGlThread()
            }
        }
        synchronized(lifecycleLock) {
            runCatching { glThread?.quitSafely() }
            runCatching { notifyThread?.quitSafely() }
            glThread = null
            glHandler = null
            notifyThread = null
            notifyHandler = null
        }
        queueLock.withLock {
            inFlight.clear()
            outputWorking = 0
            completed.clear()
            payloadPool.clear()
        }
        lease?.spare?.recycle()
        lease = null
    }

    // ---- GL Thread Lifecycle & Setup ----

    private fun ensureGlStarted(): Boolean {
        if (closed || eglFailed) return false
        if (eglReady && glHandler != null) return true
        try {
            synchronized(lifecycleLock) {
                if (closed || eglFailed) return false
                if (eglReady && glHandler != null) return true
                if (glThread == null) {
                    val nt = HandlerThread("ClusterGlNotify", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
                    val gt = HandlerThread("ClusterGlPipeline", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
                    notifyThread = nt
                    notifyHandler = Handler(nt.looper)
                    glThread = gt
                    glHandler = Handler(gt.looper)
                }
            }
            val ok = runOnGlSync(1500L) {
                if (!eglReady && !eglFailed) initGlOnGlThread()
                eglReady
            } ?: false
            if (!ok) eglFailed = true
            return ok
        } catch (_: Throwable) {
            eglFailed = true
            return false
        }
    }

    private fun <R> runOnGlSync(timeoutMs: Long, block: () -> R): R? {
        val h = glHandler ?: return null
        if (Thread.currentThread() === glThread) return block()
        val latch = CountDownLatch(1)
        val out = AtomicReference<R?>(null)
        val err = AtomicReference<Throwable?>(null)
        if (!h.post {
                try {
                    out.set(block())
                } catch (t: Throwable) {
                    err.set(t)
                } finally {
                    latch.countDown()
                }
            }
        ) return null
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        err.get()?.let { Log.w(TAG, "GL sync task failed: ${it.message}") }
        return out.get()
    }

    private fun initGlOnGlThread() {
        try {
            val disp = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(disp != EGL14.EGL_NO_DISPLAY) { "EGL_NO_DISPLAY" }
            val vers = IntArray(2)
            check(EGL14.eglInitialize(disp, vers, 0, vers, 1)) { "eglInitialize failed" }
            eglDisplay = disp

            val cfg = chooseEglConfig(disp, recordable = true)
                ?: chooseEglConfig(disp, recordable = false)
                ?: error("eglChooseConfig failed")
            eglConfig = cfg

            val ctx = EGL14.eglCreateContext(
                disp, cfg, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            eglContext = ctx

            val pb = EGL14.eglCreatePbufferSurface(
                disp, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            check(pb != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
            pbufferSurface = pb

            check(EGL14.eglMakeCurrent(disp, pb, pb, ctx)) { "eglMakeCurrent(pbuffer) failed" }
            currentEglSurface = pb

            buildShadersLocked()
            val texIds = IntArray(2)
            GLES20.glGenTextures(2, texIds, 0)
            uiTexId = texIds[0]
            topBarTexId = texIds[1]
            for (tid in texIds) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tid)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }
            eglReady = true
            Log.i(TAG, "ClusterGlPipeline EGL14/GLES20 initialized (${width}x${height})")
        } catch (t: Throwable) {
            Log.w(TAG, "ClusterGlPipeline EGL init failed, using CPU fallback: ${t.message}")
            eglFailed = true
            tearDownGlOnGlThread()
        }
    }

    private fun chooseEglConfig(display: EGLDisplay, recordable: Boolean): EGLConfig? {
        val attrs = if (recordable) {
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
        } else {
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
        }
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, num, 0) || num[0] <= 0) {
            return null
        }
        return configs[0]
    }

    private fun buildShadersLocked() {
        val vs = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            varying vec2 vLocalUv;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
                vLocalUv = aTex;
            }
        """.trimIndent()

        val rgbaFs = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            uniform float uAlpha;
            void main() {
                gl_FragColor = texture2D(uTex, vTex) * uAlpha;
            }
        """.trimIndent()

        val oesFs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            varying vec2 vLocalUv;
            uniform samplerExternalOES uTex;
            uniform float uGain;
            uniform float uAlpha;
            uniform float uUseTexAlpha;
            uniform vec2 uSizePx;
            uniform float uRadiusPx;
            void main() {
                vec4 tex = texture2D(uTex, vTex);
                float mask = uAlpha;
                if (uRadiusPx > 0.5) {
                    vec2 halfSize = uSizePx * 0.5;
                    vec2 p = (vLocalUv - 0.5) * uSizePx;
                    vec2 q = abs(p) - (halfSize - vec2(uRadiusPx));
                    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadiusPx;
                    mask *= 1.0 - smoothstep(-0.75, 0.75, dist);
                }
                float a = mix(1.0, tex.a, uUseTexAlpha) * mask;
                gl_FragColor = vec4(tex.rgb * uGain * mask, a);
            }
        """.trimIndent()

        rgbaProgram = linkProgram(vs, rgbaFs)
        rgbaPosLoc = GLES20.glGetAttribLocation(rgbaProgram, "aPos")
        rgbaTexLoc = GLES20.glGetAttribLocation(rgbaProgram, "aTex")
        rgbaMatLoc = GLES20.glGetUniformLocation(rgbaProgram, "uTexMatrix")
        rgbaSamplerLoc = GLES20.glGetUniformLocation(rgbaProgram, "uTex")
        rgbaAlphaLoc = GLES20.glGetUniformLocation(rgbaProgram, "uAlpha")

        oesProgram = linkProgram(vs, oesFs)
        oesPosLoc = GLES20.glGetAttribLocation(oesProgram, "aPos")
        oesTexLoc = GLES20.glGetAttribLocation(oesProgram, "aTex")
        oesMatLoc = GLES20.glGetUniformLocation(oesProgram, "uTexMatrix")
        oesSamplerLoc = GLES20.glGetUniformLocation(oesProgram, "uTex")
        oesGainLoc = GLES20.glGetUniformLocation(oesProgram, "uGain")
        oesAlphaLoc = GLES20.glGetUniformLocation(oesProgram, "uAlpha")
        oesUseTexAlphaLoc = GLES20.glGetUniformLocation(oesProgram, "uUseTexAlpha")
        oesSizeLoc = GLES20.glGetUniformLocation(oesProgram, "uSizePx")
        oesRadiusLoc = GLES20.glGetUniformLocation(oesProgram, "uRadiusPx")
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val status = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { "Shader compile failed: ${GLES20.glGetShaderInfoLog(s)}" }
            return s
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Program link failed: ${GLES20.glGetProgramInfoLog(prog)}" }
        return prog
    }

    private fun createOesSlotLocked(
        id: Int,
        slotW: Int,
        slotH: Int,
        onFrame: () -> Unit,
    ): OesSlotState? {
        if (!makeCurrentPbuffer()) return null
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val tid = ids[0]
        if (tid == 0) return null
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tid)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val st = SurfaceTexture(tid).apply {
            setDefaultBufferSize(slotW, slotH)
        }
        val surface = Surface(st)
        val state = OesSlotState(id, tid, st, surface, slotW, slotH)
        val listener = SurfaceTexture.OnFrameAvailableListener {
            state.dirty.set(true)
            state.hasFrame.set(true)
            onFrame()
        }
        val nh = notifyHandler
        if (nh != null && Build.VERSION.SDK_INT >= 21) {
            st.setOnFrameAvailableListener(listener, nh)
        } else {
            st.setOnFrameAvailableListener(listener)
        }
        return state
    }

    private fun destroyOesSlotLocked(slot: OesSlotState) {
        runCatching { slot.surfaceTexture.setOnFrameAvailableListener(null) }
        runCatching { slot.surface.release() }
        runCatching { slot.surfaceTexture.release() }
        if (slot.texId != 0) {
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(slot.texId), 0) }
        }
    }

    private fun makeCurrentSurface(target: EGLSurface?): Boolean {
        val disp = eglDisplay ?: return false
        val ctx = eglContext ?: return false
        val surf = target ?: return false
        if (disp == EGL14.EGL_NO_DISPLAY || ctx == EGL14.EGL_NO_CONTEXT || surf == EGL14.EGL_NO_SURFACE) {
            return false
        }
        if (currentEglSurface === surf) return true
        val ok = EGL14.eglMakeCurrent(disp, surf, surf, ctx)
        if (ok) currentEglSurface = surf else currentEglSurface = null
        return ok
    }

    private fun makeCurrentPbuffer(): Boolean = makeCurrentSurface(pbufferSurface)

    // ---- Surface H.264 Codec Management ----

    private fun ensureCodecOnGlThread(bitrateBps: Int, frameRate: Int, fullRange: Boolean): MediaCodec? {
        val reconfigure = forceReconfigure.compareAndSet(true, false)
        val existing = codec
        if (!reconfigure && existing != null &&
            encEglSurface != null && encEglSurface != EGL14.EGL_NO_SURFACE &&
            configuredBitrate == bitrateBps &&
            configuredFps == frameRate &&
            configuredFullRange == fullRange
        ) {
            return existing
        }
        tearDownCodecOnGlThread()
        val selected = GlCodecSelector.selectSurfaceAvcEncoder()
        if (selected == null) {
            Log.w(TAG, "No COLOR_FormatSurface H.264 encoder available; falling back to ByteBuffer encoder")
            encoderFailed = true
            return null
        }
        val disp = eglDisplay ?: run {
            encoderFailed = true
            return null
        }
        val cfg = eglConfig ?: run {
            encoderFailed = true
            return null
        }
        for (attempt in H264FrameEncoder.profileAttempts()) {
            var c: MediaCodec? = null
            var inSurf: Surface? = null
            var eglSurf: EGLSurface? = null
            try {
                c = MediaCodec.createByCodecName(selected)
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
                    if (attempt.realtime) {
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(frameRate, 60))
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        setInteger(
                            MediaFormat.KEY_COLOR_RANGE,
                            if (fullRange) MediaFormat.COLOR_RANGE_FULL else MediaFormat.COLOR_RANGE_LIMITED,
                        )
                    }
                    attempt.prof?.let { setInteger(MediaFormat.KEY_PROFILE, it) }
                    attempt.lvl?.let { setInteger(MediaFormat.KEY_LEVEL, it) }
                }
                c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inSurf = c.createInputSurface()
                eglSurf = EGL14.eglCreateWindowSurface(
                    disp, cfg, inSurf, intArrayOf(EGL14.EGL_NONE), 0,
                )
                check(eglSurf != null && eglSurf != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface(inputSurface) failed" }
                c.start()

                codec = c
                encInputSurface = inSurf
                encEglSurface = eglSurf
                codecName = selected
                backend = "${H264FrameEncoder.backendLabel(selected)}-GL"
                configuredBitrate = bitrateBps
                configuredFps = frameRate
                configuredFullRange = fullRange
                ptsUs = 0L
                lastSubmittedSession = -1
                cachedSpsPps = null
                loggedFirstConfig = false
                lastEmittedSession = -1
                nonKeyDropStreak = 0
                keyFrameRequested.set(true)
                startOutputDrainer(c)
                Log.i(
                    TAG,
                    "Surface H.264 encoder configured: $selected ($backend) ${width}x${height} " +
                        "prof=${attempt.prof} lvl=${attempt.lvl} rt=${attempt.realtime} " +
                        "bitrate=${bitrateBps / 1000}kbps fps=$frameRate fullRange=$fullRange",
                )
                return c
            } catch (t: Throwable) {
                Log.w(TAG, "Surface H.264 attempt failed ($selected prof=${attempt.prof}): ${t.message}")
                if (eglSurf != null && eglSurf != EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(disp, eglSurf) }
                }
                runCatching { inSurf?.release() }
                runCatching { c?.release() }
            }
        }
        Log.w(TAG, "All COLOR_FormatSurface H.264 attempts failed; falling back to ByteBuffer encoder")
        encoderFailed = true
        return null
    }

    private fun startOutputDrainer(c: MediaCodec) {
        outputStop = false
        val t = Thread({ drainOutputLoop(c) }, "ClusterGlH264Out").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
        outputThread = t
    }

    private fun tearDownCodecOnGlThread() {
        outputStop = true
        val c = codec
        codec = null
        val t = outputThread
        outputThread = null
        if (t != null) {
            t.interrupt()
            runCatching { t.join(500L) }
        }
        makeCurrentPbuffer()
        val disp = eglDisplay
        val es = encEglSurface
        if (disp != null && es != null && es != EGL14.EGL_NO_SURFACE) {
            runCatching { EGL14.eglDestroySurface(disp, es) }
        }
        encEglSurface = null
        runCatching { encInputSurface?.release() }
        encInputSurface = null
        if (c != null) {
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        queueLock.withLock {
            inFlight.clear()
            outputWorking = 0
        }
        cachedSpsPps = null
        lastEmittedSession = -1
        nonKeyDropStreak = 0
    }

    // ---- GPU Scene Rendering & Submission ----

    private fun renderAndEncodeOnGlThread(req: FrameRequest<T>) {
        val t0 = System.nanoTime()
        val c = ensureCodecOnGlThread(req.bitrateBps, req.frameRate, req.fullRange)
        if (c == null) {
            enqueueResult(Result.failure(IllegalStateException("Surface H.264 encoder unavailable")))
            return
        }
        val disp = eglDisplay
        val es = encEglSurface
        if (disp == null || es == null || !makeCurrentSurface(es)) {
            forceReconfigure.set(true)
            enqueueResult(Result.failure(IllegalStateException("eglMakeCurrent(encSurface) failed")))
            return
        }

        // Upload UI / TopBar textures ONLY when the compositor marks them changed (0 upload on video-only frames).
        req.uiBitmap?.let { bmp ->
            if (!bmp.isRecycled) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uiTexId)
                if (!uiTexInitialized) {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                    uiTexInitialized = true
                } else {
                    GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
                }
            }
        }
        req.topBarBitmap?.let { bmp ->
            if (!bmp.isRecycled) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, topBarTexId)
                if (topBarTexW != bmp.width || topBarTexH != bmp.height) {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                    topBarTexW = bmp.width
                    topBarTexH = bmp.height
                } else {
                    GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
                }
            }
        }

        // Latch latest OES SurfaceTextures once per frame (zero CPU copy).
        if (req.useGpuWallpaper) {
            wallpaperSlot?.let { ws ->
                if (ws.dirty.compareAndSet(true, false)) {
                    runCatching {
                        ws.surfaceTexture.updateTexImage()
                        ws.surfaceTexture.getTransformMatrix(ws.stMatrix)
                        ws.hasFrame.set(true)
                    }
                }
            }
        }
        for (layer in req.belowLayers) latchExternalSlotLocked(layer.slotId)
        for (layer in req.aboveLayers) latchExternalSlotLocked(layer.slotId)

        // Record scene state for on-demand screenshot capture.
        lastUseWallpaper = req.useGpuWallpaper
        lastHasUi = req.hasUiTexture && uiTexInitialized
        lastUiOpaque = req.uiOpaque
        lastHasTopBar = req.hasTopBar && topBarTexW > 0 && topBarTexH > 0
        lastTopBarHeight = req.topBarHeight
        lastBelowLayers = req.belowLayers
        lastAboveLayers = req.aboveLayers

        // Render full composite directly into MediaCodec's hardware InputSurface.
        GLES20.glViewport(0, 0, width, height)
        drawCompositeSceneLocked(
            useWallpaper = lastUseWallpaper,
            hasUi = lastHasUi,
            uiOpaque = lastUiOpaque,
            hasTopBar = lastHasTopBar,
            topBarHeight = lastTopBarHeight,
            belowLayers = lastBelowLayers,
            aboveLayers = lastAboveLayers,
            flipY = false,
        )

        val needKey = (req.session != lastSubmittedSession) || keyFrameRequested.compareAndSet(true, false)
        if (needKey) {
            lastSubmittedSession = req.session
            runCatching {
                val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
                c.setParameters(params)
            }
        }

        val frameStepUs = (1_000_000L / req.frameRate.coerceIn(1, 60))
        ptsUs += frameStepUs
        val renderNs = System.nanoTime() - t0
        val queuedAtNs = System.nanoTime()
        queueLock.withLock {
            inFlight.addLast(InFlight(req.tag, req.session, renderNs, queuedAtNs))
        }

        EGLExt.eglPresentationTimeANDROID(disp, es, ptsUs * 1000L)
        if (!EGL14.eglSwapBuffers(disp, es)) {
            queueLock.withLock { if (inFlight.isNotEmpty()) inFlight.removeLast() }
            forceReconfigure.set(true)
            enqueueResult(Result.failure(IllegalStateException("eglSwapBuffers(encSurface) failed")))
            return
        }

        // Optional foreground in-app preview blit (only when preview Surface is attached & valid).
        renderPreviewIfNeededOnGlThread(req.previewSurface)
    }

    private fun latchExternalSlotLocked(slotId: Int) {
        val state = externalSlots[slotId] ?: return
        if (state.dirty.compareAndSet(true, false)) {
            runCatching {
                state.surfaceTexture.updateTexImage()
                state.surfaceTexture.getTransformMatrix(state.stMatrix)
                state.hasFrame.set(true)
            }
        }
    }

    private fun drawCompositeSceneLocked(
        useWallpaper: Boolean,
        hasUi: Boolean,
        uiOpaque: Boolean,
        hasTopBar: Boolean,
        topBarHeight: Int,
        belowLayers: List<ExternalGpuLayerDraw>,
        aboveLayers: List<ExternalGpuLayerDraw>,
        flipY: Boolean,
    ) {
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // 1. Optional fullscreen GPU MP4 Wallpaper (Stage 3).
        if (useWallpaper) {
            val ws = wallpaperSlot
            if (ws != null && ws.hasFrame.get()) {
                val q = wallpaperQuad
                val topY = if (flipY) -1f else 1f
                val botY = if (flipY) 1f else -1f
                drawOesQuadLocked(
                    texId = ws.texId,
                    stMatrix = ws.stMatrix,
                    left = -1f, top = topY, right = 1f, bottom = botY,
                    tlU = q.tlU, tlV = q.tlV,
                    trU = q.trU, trV = q.trV,
                    blU = q.blU, blV = q.blV,
                    brU = q.brU, brV = q.brV,
                    gain = q.gain, alpha = 1f, useTexAlpha = false,
                    sizePxW = width.toFloat(), sizePxH = height.toFloat(),
                    radiusPx = 0f, blend = false,
                )
            }
        }

        // 2. Below-UI GPU external video layers (e.g. fullscreen CarPlay NORMAL channel).
        for (layer in belowLayers) {
            drawExternalLayerLocked(layer, flipY)
        }

        // 3. UI / VideoOverlay texture (premultiplied ARGB8888 from Android Skia Canvas).
        if (hasUi) {
            val topY = if (flipY) -1f else 1f
            val botY = if (flipY) 1f else -1f
            drawRgbaQuadLocked(
                texId = uiTexId,
                left = -1f, top = topY, right = 1f, bottom = botY,
                alpha = 1f,
                blend = !uiOpaque,
            )
        }

        // 4. Optional transparent Safety Top Bar above UI.
        if (hasTopBar && topBarHeight > 0) {
            val bounds = GlGeometry.computeNdcBounds(0, 0, width, topBarHeight, width, height)
            val topY = if (flipY) -bounds[1] else bounds[1]
            val botY = if (flipY) -bounds[3] else bounds[3]
            drawRgbaQuadLocked(
                texId = topBarTexId,
                left = bounds[0], top = topY, right = bounds[2], bottom = botY,
                alpha = 1f,
                blend = true,
            )
        }

        // 5. Above-UI GPU external video layers (Stage 2: Sentry side-mirror TOP layers, etc.).
        for (layer in aboveLayers) {
            drawExternalLayerLocked(layer, flipY)
        }
    }

    private fun drawExternalLayerLocked(layer: ExternalGpuLayerDraw, flipY: Boolean) {
        val state = externalSlots[layer.slotId] ?: return
        if (!state.hasFrame.get()) return
        val b = GlGeometry.computeNdcBounds(layer.x, layer.y, layer.width, layer.height, width, height)
        val topY = if (flipY) -b[1] else b[1]
        val botY = if (flipY) -b[3] else b[3]
        drawOesQuadLocked(
            texId = state.texId,
            stMatrix = state.stMatrix,
            left = b[0], top = topY, right = b[2], bottom = botY,
            tlU = 0f, tlV = 1f,
            trU = 1f, trV = 1f,
            blU = 0f, blV = 0f,
            brU = 1f, brV = 0f,
            gain = 1f,
            alpha = layer.alpha,
            useTexAlpha = true,
            sizePxW = layer.width.toFloat(),
            sizePxH = layer.height.toFloat(),
            radiusPx = layer.cornerRadius,
            blend = true,
        )
    }

    private fun drawRgbaQuadLocked(
        texId: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        alpha: Float,
        blend: Boolean,
    ) {
        if (blend) {
            GLES20.glEnable(GLES20.GL_BLEND)
            // Android Bitmap uploaded via GLUtils.texImage2D uses premultiplied alpha.
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        } else {
            GLES20.glDisable(GLES20.GL_BLEND)
        }
        GlGeometry.writeTexturedQuad(
            quadFloats, left, top, right, bottom,
            0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f,
        )
        quadBuf.clear()
        quadBuf.put(quadFloats)
        quadBuf.position(0)

        GLES20.glUseProgram(rgbaProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(rgbaSamplerLoc, 0)
        GLES20.glUniformMatrix4fv(rgbaMatLoc, 1, false, identityMatrix, 0)
        GLES20.glUniform1f(rgbaAlphaLoc, alpha)

        GLES20.glEnableVertexAttribArray(rgbaPosLoc)
        GLES20.glVertexAttribPointer(rgbaPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(2)
        GLES20.glEnableVertexAttribArray(rgbaTexLoc)
        GLES20.glVertexAttribPointer(rgbaTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(rgbaPosLoc)
        GLES20.glDisableVertexAttribArray(rgbaTexLoc)
    }

    private fun drawOesQuadLocked(
        texId: Int,
        stMatrix: FloatArray,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        tlU: Float,
        tlV: Float,
        trU: Float,
        trV: Float,
        blU: Float,
        blV: Float,
        brU: Float,
        brV: Float,
        gain: Float,
        alpha: Float,
        useTexAlpha: Boolean,
        sizePxW: Float,
        sizePxH: Float,
        radiusPx: Float,
        blend: Boolean,
    ) {
        if (blend) {
            GLES20.glEnable(GLES20.GL_BLEND)
            // External Android Surface RGBA_8888 layers (e.g. Sentry feathered mirror) use premultiplied alpha,
            // matching Android Skia Canvas.drawBitmap() semantics; opaque layers (tex.a == 1) also blend identically.
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        } else {
            GLES20.glDisable(GLES20.GL_BLEND)
        }
        GlGeometry.writeTexturedQuad(
            quadFloats, left, top, right, bottom,
            tlU, tlV, trU, trV, blU, blV, brU, brV,
        )
        quadBuf.clear()
        quadBuf.put(quadFloats)
        quadBuf.position(0)

        GLES20.glUseProgram(oesProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(oesSamplerLoc, 0)
        GLES20.glUniformMatrix4fv(oesMatLoc, 1, false, stMatrix, 0)
        GLES20.glUniform1f(oesGainLoc, gain)
        GLES20.glUniform1f(oesAlphaLoc, alpha)
        GLES20.glUniform1f(oesUseTexAlphaLoc, if (useTexAlpha) 1f else 0f)
        GLES20.glUniform2f(oesSizeLoc, sizePxW, sizePxH)
        GLES20.glUniform1f(oesRadiusLoc, radiusPx)

        GLES20.glEnableVertexAttribArray(oesPosLoc)
        GLES20.glVertexAttribPointer(oesPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(2)
        GLES20.glEnableVertexAttribArray(oesTexLoc)
        GLES20.glVertexAttribPointer(oesTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(oesPosLoc)
        GLES20.glDisableVertexAttribArray(oesTexLoc)
    }

    // ---- Foreground Preview Surface Blit ----

    private fun renderPreviewIfNeededOnGlThread(surface: Surface?) {
        val disp = eglDisplay ?: return
        if (surface == null || !surface.isValid) {
            if (previewEglSurface != null && previewEglSurface != EGL14.EGL_NO_SURFACE) destroyPreviewSurfaceOnGlThread()
            return
        }
        val cfg = eglConfig ?: return
        if (boundPreviewSurface !== surface || previewEglSurface == null || previewEglSurface == EGL14.EGL_NO_SURFACE) {
            destroyPreviewSurfaceOnGlThread()
            val eglSurf = runCatching {
                EGL14.eglCreateWindowSurface(disp, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
            }.getOrNull() ?: return
            if (eglSurf == EGL14.EGL_NO_SURFACE) return
            boundPreviewSurface = surface
            previewEglSurface = eglSurf
        }
        val ps = previewEglSurface ?: return
        if (!makeCurrentSurface(ps)) {
            destroyPreviewSurfaceOnGlThread()
            return
        }
        val dims = IntArray(2)
        EGL14.eglQuerySurface(disp, ps, EGL14.EGL_WIDTH, dims, 0)
        EGL14.eglQuerySurface(disp, ps, EGL14.EGL_HEIGHT, dims, 1)
        val pw = dims[0].coerceAtLeast(1)
        val ph = dims[1].coerceAtLeast(1)
        GLES20.glViewport(0, 0, pw, ph)
        drawCompositeSceneLocked(
            useWallpaper = lastUseWallpaper,
            hasUi = lastHasUi,
            uiOpaque = lastUiOpaque,
            hasTopBar = lastHasTopBar,
            topBarHeight = lastTopBarHeight,
            belowLayers = lastBelowLayers,
            aboveLayers = lastAboveLayers,
            flipY = false,
        )
        if (!EGL14.eglSwapBuffers(disp, ps)) {
            destroyPreviewSurfaceOnGlThread()
        }
    }

    private fun destroyPreviewSurfaceOnGlThread() {
        val disp = eglDisplay
        val ps = previewEglSurface
        if (disp != null && ps != null && ps != EGL14.EGL_NO_SURFACE) {
            makeCurrentPbuffer()
            runCatching { EGL14.eglDestroySurface(disp, ps) }
        }
        previewEglSurface = null
        boundPreviewSurface = null
    }

    // ---- On-Demand FBO Readback (MJPEG fallback & Screenshot ONLY) ----

    private fun ensureReadbackFboLocked(w: Int, h: Int): Boolean {
        if (readbackFbo != 0 && readbackW == w && readbackH == h) return true
        if (readbackFbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(readbackFbo), 0)
            readbackFbo = 0
        }
        if (readbackTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(readbackTexId), 0)
            readbackTexId = 0
        }
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        GLES20.glGenTextures(1, texs, 0)
        readbackFbo = fbos[0]
        readbackTexId = texs[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, readbackTexId)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, readbackFbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, readbackTexId, 0,
        )
        val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (!ok) return false
        readbackW = w
        readbackH = h
        val needed = w * h * 4
        if (readbackBuf == null || readbackBuf!!.capacity() < needed) {
            readbackBuf = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
        }
        return true
    }

    private fun readbackOesToBitmapLocked(state: OesSlotState, reuse: Bitmap?): Bitmap? {
        val w = state.width
        val h = state.height
        if (!ensureReadbackFboLocked(w, h)) return null
        val buf = readbackBuf ?: return null
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, readbackFbo)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glDisable(GLES20.GL_BLEND)
        // glReadPixels reads from bottom row; flip Y so row 0 of Bitmap is top of video.
        drawOesQuadLocked(
            texId = state.texId,
            stMatrix = state.stMatrix,
            left = -1f, top = -1f, right = 1f, bottom = 1f,
            tlU = 0f, tlV = 1f,
            trU = 1f, trV = 1f,
            blU = 0f, blV = 0f,
            brU = 1f, brV = 0f,
            gain = 1f, alpha = 1f, useTexAlpha = true,
            sizePxW = w.toFloat(), sizePxH = h.toFloat(),
            radiusPx = 0f, blend = false,
        )
        buf.clear()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        buf.rewind()
        val out = if (reuse != null && !reuse.isRecycled && reuse.width == w && reuse.height == h && reuse.isMutable) {
            reuse
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        out.copyPixelsFromBuffer(buf)
        return out
    }

    private fun captureLastSceneLocked(): Bitmap? {
        if (!ensureReadbackFboLocked(width, height)) return null
        val buf = readbackBuf ?: return null
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, readbackFbo)
        GLES20.glViewport(0, 0, width, height)
        drawCompositeSceneLocked(
            useWallpaper = lastUseWallpaper,
            hasUi = lastHasUi,
            uiOpaque = lastUiOpaque,
            hasTopBar = lastHasTopBar,
            topBarHeight = lastTopBarHeight,
            belowLayers = lastBelowLayers,
            aboveLayers = lastAboveLayers,
            flipY = true,
        )
        buf.clear()
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        buf.rewind()
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.copyPixelsFromBuffer(buf)
        return out
    }

    // ---- Output Drainer Thread (Identical IDR-safe & 0-GC discipline as AsyncH264Encoder) ----

    private fun drainOutputLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (!outputStop && !closed) {
            val outIdx = try {
                c.dequeueOutputBuffer(info, OUTPUT_POLL_TIMEOUT_US)
            } catch (_: Throwable) {
                if (!outputStop && !closed) forceReconfigure.set(true)
                break
            }
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = runCatching { c.outputFormat }.getOrNull()
                    if (fmt != null) {
                        H264FrameEncoder.extractCsd(fmt)?.let { cachedSpsPps = it }
                    }
                }
                outIdx >= 0 -> {
                    try {
                        val outBuf = c.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (isConfig) {
                                val cfg = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.get(cfg)
                                cachedSpsPps = cfg
                                if (!loggedFirstConfig) {
                                    loggedFirstConfig = true
                                    Log.i(TAG, "Surface H.264 CSD (${cfg.size} B): ${H264FrameEncoder.hexPrefix(cfg, 24)}")
                                }
                            } else {
                                val item = queueLock.withLock {
                                    val popped = inFlight.pollFirst()
                                    if (popped != null) outputWorking++
                                    popped
                                }
                                if (item != null) {
                                    try {
                                        handleEncodedOutput(c, item, outBuf, info)
                                    } finally {
                                        queueLock.withLock { outputWorking = (outputWorking - 1).coerceAtLeast(0) }
                                    }
                                }
                            }
                        }
                    } finally {
                        runCatching { c.releaseOutputBuffer(outIdx, false) }
                    }
                }
            }
        }
    }

    private fun handleEncodedOutput(
        c: MediaCodec,
        item: InFlight<T>,
        outBuf: ByteBuffer,
        info: MediaCodec.BufferInfo,
    ) {
        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
        val needsKey = item.session != lastEmittedSession
        if (needsKey && !isKey) {
            nonKeyDropStreak++
            keyFrameRequested.set(true)
            runCatching {
                val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
                c.setParameters(params)
            }
            if (nonKeyDropStreak >= 2) {
                Log.w(TAG, "Surface H.264 encoder ignored REQUEST_SYNC_FRAME ($nonKeyDropStreak P-frames); forcing reconfigure")
                forceReconfigure.set(true)
                nonKeyDropStreak = 0
            }
            wake()
            return
        }
        nonKeyDropStreak = 0

        val csd = cachedSpsPps
        val prependCsd = isKey && csd != null && !H264FrameEncoder.startsWithSps(outBuf, info.offset, info.size)
        val totalLen = info.size + if (prependCsd) csd!!.size else 0
        if (totalLen > Xg10Protocol.MAX_H264_BYTES) {
            Log.w(TAG, "Surface H.264 frame exceeds ${Xg10Protocol.MAX_H264_BYTES} B ($totalLen B); dropping & requesting IDR")
            lastEmittedSession = -1
            keyFrameRequested.set(true)
            enqueueResult(Result.failure(IllegalStateException("H.264 AU too large: $totalLen")))
            return
        }
        val payload = acquirePayload(totalLen)
        var pos = 0
        if (prependCsd) {
            System.arraycopy(csd!!, 0, payload, 0, csd.size)
            pos = csd.size
        }
        outBuf.position(info.offset)
        outBuf.limit(info.offset + info.size)
        outBuf.get(payload, pos, info.size)
        val totalEncodeNs = (System.nanoTime() - item.queuedAtNs).coerceAtLeast(0L)
        synchronized(metricsLock) {
            ensureMetrics().encode(item.renderNs, totalEncodeNs)
        }
        lastEmittedSession = item.session
        enqueueResult(Result.success(Encoded(item.tag, payload, totalLen, backend)))
    }

    private fun acquirePayload(minSize: Int): ByteArray {
        val pooled = queueLock.withLock { payloadPool.pollFirst() }
        return if (pooled != null && pooled.size >= minSize) pooled
        else ByteArray(maxOf(minSize, Xg10Protocol.MAX_H264_BYTES))
    }

    private fun enqueueResult(res: Result<Encoded<T>>) {
        queueLock.withLock {
            if (closed) return
            completed.addLast(res)
        }
        wake()
    }

    private fun tearDownGlOnGlThread() {
        val disp = eglDisplay
        if (disp != null && disp != EGL14.EGL_NO_DISPLAY) {
            makeCurrentPbuffer()
            if (readbackFbo != 0) {
                runCatching { GLES20.glDeleteFramebuffers(1, intArrayOf(readbackFbo), 0) }
                readbackFbo = 0
            }
            if (readbackTexId != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(readbackTexId), 0) }
                readbackTexId = 0
            }
            if (uiTexId != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(uiTexId), 0) }
                uiTexId = 0
                uiTexInitialized = false
            }
            if (topBarTexId != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(topBarTexId), 0) }
                topBarTexId = 0
                topBarTexW = 0
                topBarTexH = 0
            }
            if (rgbaProgram != 0) {
                runCatching { GLES20.glDeleteProgram(rgbaProgram) }
                rgbaProgram = 0
            }
            if (oesProgram != 0) {
                runCatching { GLES20.glDeleteProgram(oesProgram) }
                oesProgram = 0
            }
            runCatching {
                EGL14.eglMakeCurrent(disp, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            currentEglSurface = null
            pbufferSurface?.takeIf { it != EGL14.EGL_NO_SURFACE }?.let {
                runCatching { EGL14.eglDestroySurface(disp, it) }
            }
            pbufferSurface = null
            eglContext?.takeIf { it != EGL14.EGL_NO_CONTEXT }?.let {
                runCatching { EGL14.eglDestroyContext(disp, it) }
            }
            eglContext = null
            runCatching { EGL14.eglTerminate(disp) }
            eglDisplay = null
        }
        eglReady = false
    }

    companion object {
        private const val TAG = "ClusterGlH264"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val I_FRAME_INTERVAL_SEC = 2
        private const val OUTPUT_POLL_TIMEOUT_US = 8_000L
        private const val MAX_PIPELINE_DEPTH = 3
        private val IDENTITY_4X4 = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        private val DEFAULT_WALLPAPER_QUAD = GpuWallpaperQuad(
            tlU = 0f, tlV = 1f,
            trU = 1f, trV = 1f,
            blU = 0f, blV = 0f,
            brU = 1f, brV = 0f,
            gain = 1f,
        )
    }
}
