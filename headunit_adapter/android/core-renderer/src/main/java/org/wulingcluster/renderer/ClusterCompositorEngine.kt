package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.math.roundToLong
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.protocol.RestartSupport
import org.wulingcluster.protocol.VehicleAdapter
import org.wulingcluster.protocol.VehicleSample
import org.wulingcluster.protocol.VideoCodec
import org.wulingcluster.protocol.VideoReceipt
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.sdk.ClusterNavDataSource
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.ClusterThemeCapabilities
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.theme.L31AuroraWingLogic
import org.wulingcluster.theme.L31Regions
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.resolveThemeCapabilities
import org.wulingcluster.theme.ClusterComponent
import org.wulingcluster.theme.ClusterIconProvider
import org.wulingcluster.theme.DirtyRects
import org.wulingcluster.theme.F510sSafetyOverlayRenderer
import org.wulingcluster.theme.LiveScene
import org.wulingcluster.theme.NavAssistDisplay
import org.wulingcluster.theme.NavCarSignals
import org.wulingcluster.theme.NavDriverAssist
import org.wulingcluster.theme.NavParkingRadar
import org.wulingcluster.theme.NavRoadMessages
import org.wulingcluster.theme.PriorityRegions
import org.wulingcluster.theme.SafetyRenderResult
import org.wulingcluster.theme.ThemeCanvasRenderer
import org.wulingcluster.theme.ThemeMediaState
import org.wulingcluster.theme.ThemePackage
import org.wulingcluster.theme.WallpaperPlayback
import org.wulingcluster.theme.ThemePages
import org.wulingcluster.theme.isGpuVideoBackdrop
import org.wulingcluster.theme.videoBackdrop

/** One worker owns both live and full-frame rendering. Session policy lives in the vehicle adapter. */
class ClusterCompositorEngine(
    private val width: Int,
    private val height: Int,
    private val adapter: VehicleAdapter,
    private val videoManager: ExternalVideoManager,
    private val onStats: (RenderStats) -> Unit,
) {
    @Volatile private var themePages: ThemePages? = null
    private val theme get() = themePages?.theme
    @Volatile private var mode = ClusterOutputMode.FULL_THEME
    @Volatile private var worker: Thread? = null
    @Volatile private var previewVisible = false
    @Volatile private var previewSurface: Surface? = null
    private val previewLock = Any()

    private val l31MusicDataSourceRef = AtomicReference<L31MusicDataSource?>()
    private val l31VisualPrefsRef = AtomicReference(L31VisualPrefs())
    @Volatile private var navDataSource: ClusterNavDataSource? = null
    private val allowSimulationNavOnCluster = false
    @Volatile private var iconProviderRef: ClusterIconProvider? = null

    private val isolatedPreviewLock = Any()
    private var isolatedPreviewRenderer: ThemeCanvasRenderer? = null
    private var isolatedRoadResetToken: Long = 0L

    private val latestBitmapLock = Any()
    private var latestBitmap: Bitmap? = null
    private var latestBitmapReady: Boolean = false
    private val jpegCapture = AtomicReference<CompletableFuture<DeliveredJpegSnapshot?>?>()
    private val glPipeline = ClusterGlPipeline<FrameTicket>(width, height, ::wake)
    @Volatile private var lastFrameGpuComposited = false

    init {
        videoManager.attachGpuBridge(glPipeline)
    }

    private val inputs = AtomicInteger()
    private val trimRequested = AtomicInteger()
    private val assetInvalidationSeq = AtomicLong()

    /** Original NORMAL/widget ordering control. The optional 45-lamp bar is independent. */
    @Volatile
    var widgetsAboveNormalVideo: Boolean = true
        set(value) {
            field = value
            wake()
        }

    @Volatile
    var targetFps: Int = DEFAULT_DYNAMIC_FPS
        set(value) {
            field = value.coerceIn(MIN_DYNAMIC_FPS, MAX_DYNAMIC_FPS)
            wake()
        }

    @Volatile
    var fixedDrawFps: Int = DEFAULT_DRAW_FPS
        set(value) {
            field = DrawCadence.requested(value)
            wake()
        }

    @Volatile
    var thermalLimited: Boolean = false
        set(value) {
            field = value
            wake()
        }

    /** AUTO_JPEG_QUALITY is resolved to an actual target before budgeting or encoding. */
    @Volatile
    var jpegQuality: Int = AUTO_JPEG_QUALITY
        set(value) {
            field = if (value == AUTO_JPEG_QUALITY) value
                else value.coerceIn(JpegBudgetController.MIN_QUALITY, JpegBudgetController.MAX_QUALITY)
            wake()
        }

    /** Applies to the outgoing full theme only. Preview pixels and OEM layers stay unchanged. */
    @Volatile
    var fullRangeJpeg: Boolean = true
        set(value) {
            field = value
            wake()
        }

    @Volatile
    var hudThreshold: Int = 24
        set(value) {
            field = value
            wake()
        }

    @Volatile
    var showSafetyOverlay: Boolean = DEFAULT_SHOW_SAFETY_OVERLAY
        set(value) {
            field = value
            wake()
        }

    @Volatile
    var showAllIconsPreview: Boolean = false
        set(value) {
            field = value
            wake()
        }

    @Volatile
    var showSlotGuidesInPreview: Boolean = false
        set(value) {
            field = value
            wake()
        }

    // Android's BufferQueue owns the preview buffers. Never mutate a Bitmap in a display list.
    fun attachPreview(surface: Surface) {
        synchronized(previewLock) { previewSurface = surface }
        wake()
    }

    fun detachPreview(surface: Surface) {
        synchronized(previewLock) {
            if (previewSurface === surface) previewSurface = null
            surface.release()
        }
        wake()
    }

    fun setPreviewVisible(visible: Boolean) {
        previewVisible = visible
        wake()
    }

    /** UI/lifecycle callbacks never touch worker-owned bitmaps or thread-local JNI state. */
    fun trimMemory() {
        trimRequested.set(1)
        synchronized(isolatedPreviewLock) {
            isolatedPreviewRenderer?.trimMemory()
        }
        wake()
    }

    fun setIconProvider(provider: ClusterIconProvider?) {
        iconProviderRef = provider
        wake()
    }

    fun setTheme(value: ThemePackage) = setTheme(ThemePages(value))

    fun setTheme(value: ThemePages) {
        themePages = value
        wake()
    }

    fun invalidateThemeAssets() {
        assetInvalidationSeq.incrementAndGet()
        synchronized(isolatedPreviewLock) {
            isolatedPreviewRenderer?.clearCache()
        }
        wake()
    }

    fun setOutputMode(value: ClusterOutputMode) {
        mode = value
        wake()
    }

    fun setL31MusicDataSource(source: L31MusicDataSource?) {
        l31MusicDataSourceRef.set(source)
        wake()
    }

    fun setL31VisualPrefs(prefs: L31VisualPrefs) {
        // Even a stale inspection preference must never enable samples on the JPEG source.
        l31VisualPrefsRef.set(formalVisualPrefs(prefs))
        wake()
    }

    fun setNavDataSource(source: ClusterNavDataSource?) {
        navDataSource = source
        notifyNavStateChanged()
    }

    /** 导航状态变更时唤醒合成线程重绘（不会触发线程中断退出）。 */
    fun notifyNavStateChanged() {
        wake()
    }

    fun notifyNavStateChanged(previous: ClusterNavSnapshot, next: ClusterNavSnapshot) {
        val caps = themePages?.capabilities
        if (!previewVisible && mode == ClusterOutputMode.FULL_THEME &&
            caps?.usesL31SafetyTopBar == true && caps.usesNavProtocol &&
            adapter.currentLink().sessionReady && !allowSimulationNavOnCluster &&
            sameRoadDisplay(previous, next)
        ) return
        wake()
    }

    fun onVehicleSample() {
        inputs.incrementAndGet()
        wake()
    }

    // unpark retains a permit even when an event arrives just before the worker parks.
    fun wake() {
        LockSupport.unpark(worker)
    }

    /**
     * 物理隔离的本地演示导航预览：在独立临时 Bitmap + Canvas 与独立渲染器上渲染副本，
     * 绝不写入合成缓冲，绝不触发 10010 推流。
     */
    fun renderIsolatedNavPreview(
        demoSnapshot: ClusterNavSnapshot,
        vehicleStateOverride: StandardVehicleState? = null,
    ): Bitmap? {
        val previewState = vehicleStateOverride ?: adapter.currentSample()?.state ?: StandardVehicleState()
        val nowMs = SystemClock.elapsedRealtime()
        return renderIsolatedNavPreview(
            demoSnapshot = demoSnapshot,
            vehicleStateOverride = previewState,
            frameTimeMs = nowMs,
            roadPhase = null,
            frozenRoad = true,
            resetMotion = false,
            fixedDateText = null,
        )
    }

    /**
     * 确定性离屏隔离导航预览：独占 [isolatedPreviewRenderer]，绝不碰主渲染器、主像素缓冲或 10010。
     */
    fun renderIsolatedNavPreview(
        demoSnapshot: ClusterNavSnapshot,
        vehicleStateOverride: StandardVehicleState,
        frameTimeMs: Long,
        roadPhase: Float?,
        frozenRoad: Boolean,
        resetMotion: Boolean = false,
        fixedDateText: String? = null,
    ): Bitmap? {
        if (width <= 0 || height <= 0 || theme == null) return null
        val tmpBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            val drawn =
                drawIsolatedNavPreview(
                    target = Canvas(tmpBitmap),
                    demoSnapshot = demoSnapshot,
                    vehicleStateOverride = vehicleStateOverride,
                    frameTimeMs = frameTimeMs,
                    roadPhase = roadPhase,
                    frozenRoad = frozenRoad,
                    resetMotion = resetMotion,
                    fixedDateText = fixedDateText,
                )
            if (drawn) tmpBitmap.copy(Bitmap.Config.ARGB_8888, false) else null
        } catch (_: Throwable) {
            null
        } finally {
            if (!tmpBitmap.isRecycled) {
                tmpBitmap.recycle()
            }
        }
    }

    /**
     * 将确定性离屏隔离导航预览直接绘制到外部 [target] Canvas（零中间合成缓冲污染，支持逐像素复现）。
     */
    fun drawIsolatedNavPreview(
        target: Canvas,
        demoSnapshot: ClusterNavSnapshot,
        vehicleStateOverride: StandardVehicleState,
        frameTimeMs: Long,
        roadPhase: Float?,
        frozenRoad: Boolean,
        resetMotion: Boolean = false,
        fixedDateText: String? = null,
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val barEnabled = showSafetyOverlay
        val activeTheme = themePages?.renderLayout(barEnabled) ?: return false
        val prefs = l31VisualPrefsRef.get()
        val caps = resolveThemeCapabilities(activeTheme.manifest.id)
        val navRoadAdvance = !frozenRoad
        val navRoadFrozenPhase = if (frozenRoad) (roadPhase ?: 0f) else null
        return try {
            synchronized(isolatedPreviewLock) {
                val renderer =
                    isolatedPreviewRenderer ?: ThemeCanvasRenderer().also {
                        isolatedPreviewRenderer = it
                    }
                if (resetMotion) {
                    isolatedRoadResetToken++
                }
                val roadResetToken = isolatedRoadResetToken
                renderer.setIconProvider(iconProviderRef)
                renderer.setL31VisualPrefs(prefs)
                renderer.setL31MusicDataSource(if (caps.supportsL31VisualPrefs || activeTheme.usesMusicWidgets) l31MusicDataSourceRef.get() else null)
                renderer.showAllIconsPreview = false
                target.drawColor(Color.BLACK)
                renderer.render(
                    canvas = target,
                    theme = activeTheme,
                    state = vehicleStateOverride,
                    safetyPassOnly = false,
                    showVideoSlotGuides = showSlotGuidesInPreview,
                    frozen = true,
                    elapsedMs = frameTimeMs,
                    navSnapshot = demoSnapshot,
                    nowElapsedMs = frameTimeMs,
                    navRoadAdvance = navRoadAdvance,
                    navRoadFrozenPhase = navRoadFrozenPhase,
                    navRoadResetToken = roadResetToken,
                    fixedDateText = fixedDateText,
                )
                renderer.render(
                    canvas = target,
                    theme = activeTheme,
                    state = vehicleStateOverride,
                    safetyPassOnly = true,
                    showVideoSlotGuides = false,
                    frozen = true,
                    elapsedMs = frameTimeMs,
                    navSnapshot = demoSnapshot,
                    nowElapsedMs = frameTimeMs,
                    navRoadAdvance = false,
                    navRoadFrozenPhase = navRoadFrozenPhase,
                    navRoadResetToken = roadResetToken,
                    fixedDateText = fixedDateText,
                )
                val builtInBar = caps.usesL31SafetyTopBar || renderer.isFullscreenPreviewTheme(activeTheme)
                val widgetBar = !builtInBar && activeTheme.scene.ordered.any {
                    it.component?.isSafetyTopBar == true && activeTheme.scene.shown(it, vehicleStateOverride)
                }
                if (builtInBar || (barEnabled && !widgetBar)) renderer.renderSafetyOverlay(
                    canvas = target,
                    state = vehicleStateOverride,
                    elapsedMs = frameTimeMs,
                    showAllIconsPreview = false,
                    fixedDateText = fixedDateText,
                )
                if (showAllIconsPreview) {
                    renderer.drawLocalLampPreview(
                        target, vehicleStateOverride, frameTimeMs, useThemeLayout = builtInBar || widgetBar || barEnabled,
                    )
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Copy a completed frame only. Local preview decorations never enter this bitmap. */
    fun captureLatestRenderedBitmap(): Bitmap? {
        if (lastFrameGpuComposited) {
            glPipeline.captureFrameBitmap()?.let { return it }
        }
        return synchronized(latestBitmapLock) {
            if (!latestBitmapReady) return@synchronized null
            latestBitmap?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)
        }
    }

    /** Debug receiver calls on a background thread. Only the compositor may read the reusable buffer. */
    fun captureLatestDeliveredJpeg(): DeliveredJpegSnapshot? {
        val owner = worker ?: return null
        if (owner === Thread.currentThread() || mode != ClusterOutputMode.FULL_THEME ||
            !adapter.currentLink().sessionReady
        ) return null
        val request = CompletableFuture<DeliveredJpegSnapshot?>()
        if (!jpegCapture.compareAndSet(null, request)) return null
        return try {
            LockSupport.unpark(owner)
            request.get(1, TimeUnit.SECONDS)?.takeIf { worker === owner }
        } catch (_: TimeoutException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            jpegCapture.compareAndSet(request, null)
        }
    }

    @Synchronized
    fun start() {
        if (worker != null) return
        inputs.set(0)
        videoManager.onFrameAvailable = ::wake
        val thread = Thread({ Worker().run() }, "ClusterCompositor")
        thread.priority = Thread.MAX_PRIORITY - 1
        worker = thread
        thread.start()
    }

    @Synchronized
    fun stop() {
        videoManager.onFrameAvailable = {}
        val thread = worker
        worker = null
        LockSupport.unpark(thread)
        synchronized(isolatedPreviewLock) {
            isolatedPreviewRenderer?.clearCache()
            isolatedPreviewRenderer = null
            isolatedRoadResetToken++
        }
    }

    private fun resolveFormalNavSnapshot(
        caps: ClusterThemeCapabilities,
        port10010Connected: Boolean,
    ): ClusterNavSnapshot =
        filterFormalNavSnapshot(
            raw = if (caps.usesNavProtocol) navDataSource?.snapshot() else null,
            usesNavProtocol = caps.usesNavProtocol,
            port10010Connected = port10010Connected,
            allowSimulationNavOnCluster = allowSimulationNavOnCluster,
        )

    internal data class VisibleFingerprint(
        val themeId: String,
        val themeIdentityHash: Int,
        val mode: ClusterOutputMode,
        val showAllIconsPreview: Boolean,
        val showSlotGuides: Boolean,
        val hudThreshold: Int,
        val jpegQuality: Int,
        val speedKmh: Int,
        val powerKw: Int,
        val powerPct: Int,
        val soc: Int,
        val evRangeKm: Int,
        val fuelRangeKm: Int,
        val fuelBars: Int,
        val hybridMode: Int,
        val fuelIndicator: Int,
        val odoKm: Long,
        val tripTenths: Long,
        val hevOdoKm: Long,
        val gear: String,
        val gearValid: Boolean,
        val driveMode: String,
        val powertrain: String,
        val themeDark: Boolean,
        val curPage: Int,
        val clockText: String,
        val faultPopupId: Int,
        val adasPopupId: Int,
        val lampWord1: Long,
        val lampWord2: Long,
        val activeLamps: List<String>,
        val autoHighBeamMode: Int,
        val hdcState: Int,
        val adasCollisionState: Int,
        val brakeRedActive: Boolean,
        val brakeYellowActive: Boolean,
        val unknownLampState: Boolean,
        val tireKpaValues: Long,
        val tireTempValues: Long,
        val tireAlertValues: Long,
        val animDone: Boolean,
        val allowDisp: Boolean,
        val screenWidth: Int,
        val screenHeight: Int,
        val musicStateVersion: Long,
        val l31VisualPrefs: L31VisualPrefs,
        val navVisibleVersion: Long,
        val navLightRemainingSec: Int,
        val navSafetyAlertHash: Int = 0,
        val navTrafficLightItemsHash: Int = 0,
        val navCarModelId: String = "",
        val navChargingFallbackId: Int = 0,
        val driveLabel: String = "",
        val navCarBodyWord: Int = 0,
        val navParkingRadarWord: Long = 0L,
        val navAssistDisplay: NavAssistDisplay = NavAssistDisplay.NONE,
        val navWorkingIndicator: Int = 0,
        val navSetSpeedStyle: Int = 0,
        val navSetSpeedKmh: Int? = null,
        val panelAlerts: Long = 0L,
        val tireReadingsUnavailable: Boolean = false,
        val yunhaiBatteryLow: Boolean? = null,
    )

    internal data class SafetyTopBarKey(
        val showAllIconsPreview: Boolean,
        val driveLabel: String,
        val dateText: String,
        val day: Boolean,
        val colorTone: L31ColorTone,
        val lampsOnly: Boolean,
        val gear: String,
        val gearValid: Boolean,
        val clockText: String,
        val lampWord1: Long,
        val lampWord2: Long,
        val activeLamps: List<String>,
        val autoHighBeamMode: Int,
        val hdcState: Int,
        val adasCollisionState: Int,
        val brakeRedActive: Boolean,
        val brakeYellowActive: Boolean,
        val unknownLampState: Boolean,
        val iconProviderHash: Int = 0,
    )

    /** Only the local Surface consumes this key. A blink changes the next deadline even on a static frame. */
    internal data class LocalLampPreviewKey(
        val topBar: SafetyTopBarKey,
        val useThemeLayout: Boolean,
        val showCruiseExample: Boolean,
        val nextBlinkMs: Long?,
    )

    private fun buildFingerprint(
        activeTheme: ThemePackage?,
        caps: ClusterThemeCapabilities,
        currentMode: ClusterOutputMode,
        state: StandardVehicleState,
        animDone: Boolean,
        allowDisp: Boolean,
        screenW: Int,
        screenH: Int,
        nowMs: Long,
        l31Prefs: L31VisualPrefs,
        navSnapshot: ClusterNavSnapshot,
        music: L31MusicRenderState?,
    ): VisibleFingerprint {
        return buildVisibleFingerprint(
            themeId = activeTheme?.manifest?.id.orEmpty(),
            themeIdentityHash = if (activeTheme != null) System.identityHashCode(activeTheme) else 0,
            caps = caps,
            mode = currentMode,
            showAllIconsPreview = false,
            showSlotGuides = showSlotGuidesInPreview,
            hudThreshold = hudThreshold,
            jpegQuality = jpegQuality,
            state = state,
            animDone = animDone,
            allowDisp = allowDisp,
            screenWidth = screenW,
            screenHeight = screenH,
            musicStateVersion = L31AuroraWingLogic.visibleMusicVersion(state, l31Prefs, caps.usesNavProtocol, music),
            l31Prefs = l31Prefs,
            navSnapshot = navSnapshot,
            nowMs = nowMs,
        )
    }

    private data class FrameTicket(
        val revision: Long,
        val epoch: Long,
        val session: Int,
        val quality: Int,
        val requestedQuality: Int,
        val sample: VehicleSample,
        val pages: ThemePages,
        val page: Int,
        val restart: Boolean,
        val layers: ExternalVideoManager.DrawnLayers,
        val assets: Long,
        val safety: Boolean,
        val bar: Boolean,
        val prefs: L31VisualPrefs,
        val receipt: VideoReceipt?,
        val protectedBlocks: Int,
        val backend: String,
        val refinement: Boolean,
        val videoOnlyAt: Long = -1L,
    )

    private inner class Worker {
        private val thread = Thread.currentThread()

        private inner class Pixels {
            var bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                private set
            val canvas = Canvas(bitmap)
            private val copyPaint = Paint().apply {
                xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
            }

            // Called under latestBitmapLock before mutation, release or a mode change. In the
            // common case JPEG has already finished and the same canvas is immediately writable.
            fun prepareWrite(preserve: Boolean) {
                val next = when {
                    fixedEncoder != null -> fixedEncoder!!.writable(bitmap)
                    asyncH264Encoder != null -> asyncH264Encoder!!.writable(bitmap)
                    else -> glPipeline.writable(bitmap)
                }
                if (next === bitmap) return
                val previous = bitmap
                bitmap = next
                canvas.setBitmap(next)
                if (preserve) {
                    canvas.drawBitmap(previous, 0f, 0f, copyPaint)
                    stats.canvasCopies++
                } else complete = false
                encoder?.bindFullFrame(next, wholeImage)
                if (latestBitmap === previous) {
                    latestBitmap = next
                    latestBitmapReady = complete
                }
            }
            val priority = PriorityRegions()
            var encoder: FrameEncoder? = null
            var complete = true

            fun releaseEncoder() {
                encoder?.releaseCompression()
                encoder = null
            }

            fun release() {
                releaseEncoder()
                canvas.setBitmap(null)
                bitmap.recycle()
            }
        }

        private var pixels: Pixels? = null
        private var idleAt = Long.MAX_VALUE

        private inline fun paintFrame(buffer: Pixels, draw: () -> Unit) {
            synchronized(latestBitmapLock) {
                buffer.prepareWrite(preserve = !damage.full)
                buffer.priority.begin(damage)
                try {
                    draw()
                } finally {
                    buffer.priority.end()
                }
            }
        }

        private fun ensurePixels(): Pixels =
            pixels
                ?: Pixels().also { p ->
                    pixels = p
                    synchronized(latestBitmapLock) {
                        if (worker === thread) {
                            latestBitmap = p.bitmap
                            latestBitmapReady = false
                        }
                    }
                }

        private fun releasePixels() {
            synchronized(latestBitmapLock) {
                pixels?.prepareWrite(preserve = false)
                if (latestBitmap === pixels?.bitmap) {
                    latestBitmapReady = false
                    latestBitmap = null
                }
                pixels?.release()
                pixels = null
            }
        }

        private fun releaseIdle() {
            wallpaper.close()
            closeFixedEncoder()
            closeH264Encoder()
            gpuTopBarCanvas?.setBitmap(null)
            gpuTopBarCanvas = null
            gpuTopBarBitmap?.recycle()
            gpuTopBarBitmap = null
            lastFrameGpuComposited = false
            invalidateOutput()
            writer?.close()
            writer = null
            releasePixels()
            renderer.clearCache()
            musicFrame.reset()
            ThemeMediaState.reset()
            lastMusicSignalVersion = Long.MIN_VALUE
            nextMediaAmbientTickMs = 0L
            live = null
            drawn = ExternalVideoManager.DrawnLayers(0, null, null)
            layers = emptyList()
            videoRevision = -1L
            directOwner = null
            directSession = null
            lastFingerprint = null
            lastSafetyTopBarKey = null
            lastBlinkDeadlineMs = null
            lastTriggeredNavDeadlineMs = Long.MIN_VALUE
            lastL31DynamicTickMs = 0L
            nextNavRoadTickMs = 0L
            nextRetryAllowedMs = 0L
            lastEvaluated = null
            earliestFrame = 0L
            nextMotion = 0L
            jpegBudgetController.resetFailureStreak()
            idleAt = Long.MAX_VALUE
        }

        private var previousSurface: Surface? = null
        private val previewDst = Rect()
        private val previewFilter = Paint(Paint.FILTER_BITMAP_FLAG)
        private val damage = DirtyRects(width, height)
        private val wholeImage = DirtyRects(width, height)
        private val renderer = ThemeCanvasRenderer()
        private val stats = Performance(inputs, SystemClock.elapsedRealtime())
        private var previousConfirmed = adapter.confirmationSnapshot().total
        private val delivery = FrameSchedule()
        private val deliveredJpeg = DeliveredJpeg()
        private var writer: LatestFrameWriter<FrameTicket>? = null
        // Only the latest ticket can settle delivery. The writer owns the older
        // ticket until its ACK (or failure), including the exact bytes sent.
        private var submitted: FrameTicket? = null
        private var confirmedBackend = "NONE"
        private var confirmedStill = false
        @Volatile private var outputEpoch = 0L
        private val load = AdaptiveRenderLoad()
        private val wallpaper = WallpaperPlayback { wake() }
        private val cadence = DrawCadence()
        private var fixedRate = 0
        private var activeFullRange = false
        private var currentDrawLimit = 0
        private var memoryUntil = 0L
        private var videoLimit = -1
        private var fixedEncoder: FixedFrameEncoder<FrameTicket>? = null
        private var asyncH264Encoder: AsyncH264Encoder<FrameTicket>? = null
        private var h264Encoder: H264FrameEncoder? = null
        private var submittedH264Epoch = -1L
        private var submittedH264Revision = -1L
        private var waitingForEncode = false

        // Stage 1/2/3 GPU compositor state (owned exclusively by Worker thread).
        private var gpuTopBarBitmap: Bitmap? = null
        private var gpuTopBarCanvas: Canvas? = null
        private var gpuUseWallpaper = false
        private var gpuHasUi = true
        private var gpuUiOpaque = true
        private var gpuUiUsesOverlayBitmap = false
        private var gpuHasTopBar = false
        private var gpuBelowLayers: List<ExternalGpuLayerDraw> = emptyList()
        private var gpuAboveLayers: List<ExternalGpuLayerDraw> = emptyList()
        private var gpuUiRevision = 0L
        private var gpuUploadedUiRevision = -1L
        private var gpuTopBarRevision = 0L
        private var gpuUploadedTopBarRevision = -1L
        private var gpuLastUiSourceTag = 0
        private var wallpaperWindow = RenderStats()
        private var nextWallpaperLog = 0L
        private var loggedWallpaperLimit = -1
        private var loggedWallpaperTier = -1
        private val pacing = ReceiverPacing()
        private var lastEvaluated: VehicleSample? = null
        private var earliestFrame = 0L
        private var nextMotion = 0L
        private var jpegBudgetController = JpegBudgetController()
        private val placeholder = StandardVehicleState()

        private var live: LiveScene? = null
        private var generation: Long? = null
        private var lastMode: ClusterOutputMode? = null
        private var lastTheme: ThemePackage? = null
        private var lastSafety = false
        private var lastBarEnabled = false
        private var lastLampPreview: LocalLampPreviewKey? = null
        private val sentFrames = AtomicLong()
        private var lastSamplePresent: Boolean? = null
        private var videoRevision = -1L
        private var layers = emptyList<LayerStamp>()
        private var drawn = ExternalVideoManager.DrawnLayers(0, null, null)
        private var nextFrame = 0L
        private var nextPreview = 0L
        private var pendingPreview = false
        private var previewing = false
        private var directSession: Int? = null
        private var directOwner: Any? = null

        private var lastAssetInvalidationSeq = assetInvalidationSeq.get()
        private var lastBoundIconProvider: ClusterIconProvider? = null
        private var lastBoundMusicSource: L31MusicDataSource? = null
        // Pin one immutable bridge state for both the visible key and all drawing passes.
        private val musicFrame = MusicFrameSource()
        private var lastMusicSignalVersion = Long.MIN_VALUE
        private var nextMediaAmbientTickMs = 0L
        private var lastBoundL31Prefs: L31VisualPrefs? = null

        private var lastFingerprint: VisibleFingerprint? = null
        private var lastSafetyTopBarKey: SafetyTopBarKey? = null
        private var lastBlinkDeadlineMs: Long? = null
        private var lastTriggeredNavDeadlineMs: Long = Long.MIN_VALUE
        private var lastL31DynamicTickMs: Long = 0L
        private var nextNavRoadTickMs: Long = 0L
        private var navRoadResetToken: Long = 0L
        private var nextRetryAllowedMs: Long = 0L
        private var lastBarError: String? = null

        // A paint diagnostic must not change the projection session or drop the frame.
        private inline fun renderTopBar(draw: () -> SafetyRenderResult) {
            val failure = try {
                draw().errorReason
            } catch (error: RuntimeException) {
                error.message ?: error.javaClass.simpleName
            }
            if (failure != null && failure != lastBarError) {
                android.util.Log.w("ClusterCompositor", "顶栏绘制异常 $failure")
            }
            lastBarError = failure
        }

        private fun isProceduralTheme(
            activeTheme: ThemePackage,
            caps: ClusterThemeCapabilities,
        ): Boolean =
            caps.usesL31SafetyTopBar ||
                renderer.isFullscreenPreviewTheme(activeTheme)

        private fun syncRendererConfig(desiredPrefs: L31VisualPrefs): Boolean {
            var assetsInvalidated = false
            val seq = assetInvalidationSeq.get()
            if (seq != lastAssetInvalidationSeq) {
                lastAssetInvalidationSeq = seq
                renderer.clearCache()
                live = null
                lastBoundIconProvider = null
                lastBoundMusicSource = null
                lastBoundL31Prefs = null
                assetsInvalidated = true
            }
            val desiredIcon = iconProviderRef
            if (desiredIcon !== lastBoundIconProvider) {
                assetsInvalidated = true
                lastBoundIconProvider = desiredIcon
                renderer.setIconProvider(desiredIcon)
            }
            val desiredMusic = l31MusicDataSourceRef.get()
            if (desiredMusic !== lastBoundMusicSource) {
                assetsInvalidated = true
                lastBoundMusicSource = desiredMusic
                lastMusicSignalVersion = Long.MIN_VALUE
                musicFrame.reset()
                renderer.setL31MusicDataSource(if (desiredMusic != null) musicFrame else null)
            }
            if (desiredPrefs != lastBoundL31Prefs) {
                lastBoundL31Prefs = desiredPrefs
                renderer.setL31VisualPrefs(desiredPrefs)
            }
            renderer.showAllIconsPreview = false
            return assetsInvalidated
        }

        fun run() {
            try {
                while (worker === thread) {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= stats.deadline) {
                        val measured = stats.sample(now)
                        val confirmation = adapter.confirmationSnapshot()
                        val confirmed = (confirmation.total - previousConfirmed).coerceAtLeast(0L)
                        previousConfirmed = confirmation.total
                        val videoSample = wallpaper.drainVideoStats()
                        val window = measured.copy(
                            fixedDrawFps = fixedDrawFps, thermalLimited = thermalLimited,
                            wallpaperVideo = videoSample,
                            videoDecodeFps = videoSample.decoded * 1000f / measured.windowMs.coerceAtLeast(1L),
                            videoDrops = videoSample.dropped, wallpaperLimit = videoLimit,
                            delivery = adapter.latencySnapshot(), confirmation = confirmation,
                            frameLimit = currentDrawLimit,
                            qualityLimit = jpegBudgetController.currentBaseQuality(),
                            sentQuality = deliveredJpeg.lastQuality,
                            protectedBlocks = deliveredJpeg.protectedBlocks,
                            backend = confirmedBackend, stillRefined = confirmedStill,
                            ackP75Ms = pacing.ackP75Ms, pacingTier = pacing.tier,
                            confirmedHz = confirmed * 1000f / measured.windowMs.coerceAtLeast(1),
                        )
                        stats.loadTier = load.observe(window)
                        wallpaperWindow = window
                        onStats(window.copy(loadTier = stats.loadTier))
                    }
                    val expiry = videoManager.expireStalledLayers(now)
                    val deadline = minOf(expiry, stats.deadline, tick(now))
                    val delay = deadline - SystemClock.elapsedRealtime()
                    if (delay > 0 && worker === thread) LockSupport.parkNanos(delay * 1_000_000L)
                }
            } finally {
                releaseIdle()
            }
        }

        private fun tick(now: Long): Long {
            collectWrite(now)
            val sample = adapter.currentSample()
            val link = adapter.currentLink()
            if (directSession != null && directSession == link.rejectedSession) {
                directOwner?.let(videoManager::disableDirect)
                directSession = null
                directOwner = null
            }
            val sending =
                sample != null &&
                    link.vehicleFresh &&
                    link.port10010Connected &&
                    link.animDone &&
                    link.allowDisp &&
                    link.deviceInfo.screenWidth == width &&
                    link.deviceInfo.screenHeight == height
            val surface = previewSurface
            val previewWanted =
                previewVisible && surface != null && (!link.port10010Connected || sample != null)
            val trim = trimRequested.getAndSet(0) != 0
            if (trim) {
                memoryUntil = now + 10_000L
                lastFingerprint = null
                deliveredJpeg.clear()
                renderer.trimMemory()
                pixels?.encoder?.releaseCompression()
            }
            val currentMode = mode
            val wanted = DrawCadence.fixed(
                fixedDrawFps, sending && currentMode == ClusterOutputMode.FULL_THEME,
                thermalLimited, now < memoryUntil,
            )
            val wantedRange = currentMode == ClusterOutputMode.FULL_THEME && fullRangeJpeg
            if (fixedRate != wanted || activeFullRange != wantedRange) {
                // Partial canvases, encoded strips and queued frames belong to the old
                // conversion. Start with one complete repaint, even on a static page.
                closeFixedEncoder()
                closeH264Encoder()
                pixels?.releaseEncoder()
                invalidateOutput()
                lastMode = null
                nextFrame = 0L
                cadence.reset()
                fixedRate = wanted
                activeFullRange = wantedRange
            }
            if (!sending || !link.sessionReady || currentMode != ClusterOutputMode.FULL_THEME)
                pacing.bind(null)
            if (!sending) {
                invalidateOutput()
                nextRetryAllowedMs = 0L
                jpegBudgetController.resetFailureStreak()
                if (previewWanted) pixels?.releaseEncoder()
                if (link.sessionReady) adapter.stopSession()
            }
            if (previewWanted != previewing || previousSurface !== surface) {
                if (!previewWanted) {
                    lastLampPreview = null
                    renderer.releaseStaging()
                    if (drawn.jpeg != null) releasePixels()
                }
                previousSurface = surface
                previewing = previewWanted
                pendingPreview = previewWanted
                nextPreview = 0L
            }
            if (!sending && !previewWanted) {
                currentDrawLimit = 0
                wallpaper.close()
                // Keep buffers across a short reconnect, never indefinitely in an idle service.
                if (
                    idleAt == Long.MAX_VALUE &&
                        (pixels != null || live != null || drawn.top != null)
                ) {
                    idleAt = now + 5000L
                }
                lastMode = null
                nextFrame = 0L
                lastFingerprint = null
                lastSafetyTopBarKey = null
                lastBlinkDeadlineMs = null
                lastL31DynamicTickMs = 0L
                nextNavRoadTickMs = 0L
                if (trim || now >= idleAt) releaseIdle()
                return idleAt
            }
            idleAt = Long.MAX_VALUE

            collectEncoded(now)
            val safety = widgetsAboveNormalVideo
            val barEnabled = showSafetyOverlay
            val pages = themePages
            val active = pages?.theme
            val full = active?.takeIf { currentMode == ClusterOutputMode.FULL_THEME }
            val outstanding = submitted
            if (sending && outstanding?.receipt != null && writer?.busy == true) {
                if (full == null || !link.sessionReady) {
                    invalidateOutput()
                    if (link.sessionReady) adapter.stopSession()
                    return now + MIN_DYNAMIC_INTERVAL_MS
                }
                // Do not speculate across the parked compatibility probe.
                if (outstanding.restart && link.restartSupport != RestartSupport.ACCEPTED)
                    return Long.MAX_VALUE
            }
            // Custom navigation nodes need the data bridge but retain the V2 compositor.
            val baseCaps = pages?.capabilities ?: resolveThemeCapabilities(null)
            val caps = if (full?.usesNavigationWidgets == true && !baseCaps.usesNavProtocol)
                baseCaps.copy(usesNavProtocol = true) else baseCaps
            // 副舱按键可能在合成中途到达。绘制与变化检测必须使用同一份偏好。
            val l31Prefs = l31VisualPrefsRef.get()
            val assetsInvalidated = syncRendererConfig(l31Prefs)
            val procedural = full != null && isProceduralTheme(full, caps)
            val layout = if (full != null && !procedural) pages.renderLayout(barEnabled) else null
            // 同一帧的布局、变化检测和绘制都使用逻辑页。会话及发送端仍使用原始 sample。
            val rawState = sample?.state ?: placeholder
            val state = if (full != null && sending) pages.project(rawState) else rawState
            // 同帧原子读取一次导航快照，同时供指纹/调度判定与主题渲染消费，杜绝跨代撕裂
            val frameNavSnapshot = resolveFormalNavSnapshot(caps, link.port10010Connected)

            // 仅正式道路示意图不消费定位。地图、预览和模拟保留完整快照。
            val roadOnly = procedural && caps.usesL31SafetyTopBar && caps.usesNavProtocol &&
                sending && link.port10010Connected && !frameNavSnapshot.isSimulation && !allowSimulationNavOnCluster
            val samplePresent = sample != null
            val samplePresenceChanged = lastSamplePresent != null && samplePresent != lastSamplePresent
            val blinkDeadlineMs = minOf(lastBlinkDeadlineMs ?: Long.MAX_VALUE,
                live?.nextBlink ?: Long.MAX_VALUE).takeIf { it != Long.MAX_VALUE }
            val blinkDue = blinkDeadlineMs != null && now >= blinkDeadlineMs
            val reset =
                assetsInvalidated ||
                    lastMode != currentMode ||
                    generation != sample?.generation ||
                    lastTheme !== active ||
                    (layout != null && live?.theme !== layout)

            // While a sampled ACK is pending, keep at most one prepared successor. Ordinary
            // updates coalesce while both slots are occupied. A safety edge or
            // reset must still be able to replace a stale, unsent image.
            if (fixedRate == 0 && sending && outstanding?.receipt != null && writer?.saturated == true &&
                !reset && !blinkDue && !samplePresenceChanged && outstanding.pages === pages &&
                outstanding.page == state.curPage && outstanding.requestedQuality == jpegQuality &&
                outstanding.bar == barEnabled && outstanding.safety == safety && outstanding.prefs == l31Prefs &&
                CriticalFrames.current(outstanding.sample, sample, caps, full)
            ) return Long.MAX_VALUE

            val admission = if (full != null && sending)
                CriticalFrames.admission(now, nextFrame, earliestFrame, lastEvaluated, sample, caps, full)
            else nextFrame
            if (now < admission && !blinkDue && !samplePresenceChanged && !reset) {
                val earlyBlink = blinkDeadlineMs?.takeIf { it > now } ?: Long.MAX_VALUE
                val next = minOf(admission, earlyBlink)
                // Reuse only a completed non-navigation frame and leave the output schedule untouched.
                if (previewWanted && surface != null && !procedural && !frameNavSnapshot.isSimulation &&
                    (showAllIconsPreview || lastLampPreview != null) && pixels?.complete == true &&
                    videoRevision == videoManager.revision
                ) {
                    return minOf(next, tickPreview(surface, state, now, currentMode, caps))
                }
                return next
            }

            val criticalEdge = sample?.criticalKey != lastEvaluated?.criticalKey
            lastEvaluated = sample
            if (layout != null) {
                if (live?.theme !== layout) {
                    renderer.clearCache()
                    live = LiveScene(layout)
                }
            } else if (live != null) {
                wallpaper.close()
                renderer.clearCache()
                live = null
            }

            val navDeadlineMs =
                when {
                    roadOnly -> frameNavSnapshot.roadDeadlineElapsedMs ?: frameNavSnapshot.nextVisualDeadlineElapsedMs
                    caps.usesNavProtocol -> frameNavSnapshot.nextVisualDeadlineElapsedMs
                    else -> Long.MAX_VALUE
                }
            if (navDeadlineMs == Long.MAX_VALUE) {
                lastTriggeredNavDeadlineMs = Long.MIN_VALUE
            }
            val navDeadlineDue =
                navDeadlineMs < Long.MAX_VALUE &&
                    now >= navDeadlineMs &&
                    lastTriggeredNavDeadlineMs != navDeadlineMs
            val musicBound = caps.supportsL31VisualPrefs || live?.usesMusic == true
            val music = if (musicBound) lastBoundMusicSource?.snapshotMusic()?.let {
                musicFrame.select(it, now, load.musicMs)
            } else null
            val l31DynamicActive =
                currentMode == ClusterOutputMode.FULL_THEME &&
                    full != null &&
                    caps.supportsL31VisualPrefs &&
                    renderer.isL31DynamicTickNeeded(now)
            if (!l31DynamicActive) {
                lastL31DynamicTickMs = 0L
            }
            val inBackoff = isInSendBackoff(sending, now, nextRetryAllowedMs)
            val hasOutputConsumer = sending || previewWanted
            val allowOfflineFallback = !link.port10010Connected
            val allowSimSpeed = allowSimulationNavOnCluster || !link.port10010Connected
            val roadVisible = procedural || reset || live?.navRoadVisible == true
            val vehicleRoad = (live?.assistRoadVisible == true ||
                (reset && full?.components?.contains(ClusterComponent.ASSIST_ROAD) == true)) &&
                state.gearValid && state.gear == "D" && state.speedKmh > 0
            val navRoadActive = roadVisible &&
                isNavRoadTickActive(
                    mode = currentMode,
                    caps = caps,
                    vehicleRoadActive = vehicleRoad,
                    roadAnimationActive = (procedural || reset || live?.navigationRoadVisible == true) &&
                        renderer.isNavRoadAnimationActive(
                            theme = full,
                            state = state,
                            navSnapshot = frameNavSnapshot,
                            allowSimSpeed = allowSimSpeed,
                            allowOfflineFallback = allowOfflineFallback,
                        ),
                    hasOutputConsumer = hasOutputConsumer,
                    inBackoff = inBackoff,
                )
            // Sustained frame cost is handled by AdaptiveRenderLoad. A single late
            // render must not stall the road for 125 ms. Keep immediate JPEG protection.
            val navRoadDegraded =
                jpegBudgetController.currentEffectiveQuality() < jpegBudgetController.currentBaseQuality() ||
                    jpegBudgetController.currentConsecutiveFailures() > 0
            // One rate snapshot for all layers, including the ACK cap and preview-only throttle.
            val fixed = fixedRate > 0
            val outputFps = DrawCadence.limit(sending, fixedRate, pacing.fps(targetFps),
                thermalLimited || now < memoryUntil)
            currentDrawLimit = outputFps
            val interval = 1000L / outputFps
            val navRoadIntervalMs = if (fixed && !navRoadDegraded) interval
                else maxOf(load.roadMs, resolveNavRoadTickIntervalMs(outputFps, degraded = navRoadDegraded))
            if (!navRoadActive) {
                nextNavRoadTickMs = 0L
            } else if (nextNavRoadTickMs <= 0L) {
                nextNavRoadTickMs = now + navRoadIntervalMs
            }
            val navRoadTickDue = navRoadActive && nextNavRoadTickMs > 0L && now >= nextNavRoadTickMs

            // A background canvas can contain overdraw outside its last dirty region.
            // Never expose it to a newly attached preview before rebuilding the full image.
            val restorePreview = previewWanted && drawn.jpeg == null && pixels?.complete != true
            val revision = videoManager.revision
            val videoChanged = videoRevision != revision

            val canPaintRegions = caps.usesL31SafetyTopBar && width == 1280 && height == 480 &&
                pixels?.complete == true && !reset && !restorePreview && !trim && !videoChanged &&
                !samplePresenceChanged && lastSafety == safety && lastBarError == null &&
                !showSlotGuidesInPreview && !l31Prefs.inspectAll45Lamps &&
                layers.isEmpty() && drawn.top == null && drawn.jpeg == null && !renderer.l31PalettePending()
            // 只提高可见长句的局部绘制频率，元数据采样、降载及发送限帧仍由原调度控制。
            val allowLyricTick = caps.usesRoadMessages && canPaintRegions && !inBackoff && !navRoadDegraded
            val dynamicInterval = l31TickIntervalMs(
                load.musicMs, interval, allowLyricTick && renderer.isNavLyricScrolling(),
            )
            val l31TickDue = l31DynamicActive &&
                (lastL31DynamicTickMs == 0L || (now - lastL31DynamicTickMs) >= dynamicInterval)
            val motionInterval = if (fixed) interval else maxOf(interval, load.motionMs)
            val tickStartNs = System.nanoTime()
            stats.rendered = false
            val scene = live
            var videoOnlyDraw = false
            var videoRetryAt = 0L

            val musicVersion = music?.stateVersion ?: Long.MIN_VALUE
            val musicSignalsDirty = musicVersion != lastMusicSignalVersion
            lastMusicSignalVersion = musicVersion
            val mediaAmbientDue = scene?.ambientVisible == true && now >= nextMediaAmbientTickMs &&
                ThemeMediaState.playing && ThemeMediaState.coverBitmap != null

            if (procedural && full != null) {
                videoLimit = -1
                val fingerprint =
                    buildFingerprint(
                        activeTheme = active,
                        caps = caps,
                        currentMode = currentMode,
                        state = state,
                        animDone = link.animDone,
                        allowDisp = link.allowDisp,
                        screenW = link.deviceInfo.screenWidth,
                        screenH = link.deviceInfo.screenHeight,
                        nowMs = now,
                        l31Prefs = l31Prefs,
                        navSnapshot = frameNavSnapshot,
                        music = music,
                    ).let { key ->
                        val version = frameNavSnapshot.roadVisibleVersion
                        if (roadOnly && version != null && version != key.navVisibleVersion)
                            key.copy(navVisibleVersion = version) else key
                    }
                val fingerprintChanged = fingerprint != lastFingerprint
                val motionActive =
                    !renderer.isFullscreenPreviewTheme(full) && renderer.isSmoothingActive() && now >= nextMotion
                val needDraw =
                    fingerprintChanged ||
                        lastSafety != safety ||
                        reset ||
                        restorePreview ||
                        blinkDue ||
                        motionActive ||
                        l31TickDue ||
                        navDeadlineDue ||
                        navRoadTickDue ||
                        videoChanged ||
                        samplePresenceChanged ||
                        pixels == null

                if (needDraw) {
                    val begin = System.nanoTime()
                    val resetMotion =
                        generation != sample?.generation || lastTheme !== active || assetsInvalidated
                    if (resetMotion) {
                        navRoadResetToken++
                    }
                    val advanceNavRoadThisFrame = navRoadActive && navRoadTickDue && !resetMotion
                    if (navRoadActive) {
                        if (resetMotion) {
                            nextNavRoadTickMs = now + navRoadIntervalMs
                        } else if (navRoadTickDue) {
                            nextNavRoadTickMs =
                                advanceNavRoadTickDeadline(nextNavRoadTickMs, now, navRoadIntervalMs)
                        }
                    }
                    if (navDeadlineMs < Long.MAX_VALUE && now >= navDeadlineMs) {
                        lastTriggeredNavDeadlineMs = navDeadlineMs
                    }
                    if (l31TickDue || resetMotion) {
                        lastL31DynamicTickMs = now
                    }

                    val snapshot =
                        if (videoRevision == revision) layers
                        else videoManager.snapshot()
                    val buffer = ensurePixels()
                    val requestedRegions = if (canPaintRegions && buffer.complete && snapshot.isEmpty()) partialRegion(
                        lastFingerprint, fingerprint, caps.usesNavProtocol,
                        road = navRoadTickDue || navDeadlineDue, blink = blinkDue,
                        motion = renderer.isSmoothingActive(), musicTick = l31TickDue,
                        motionRegion = renderer.l31MotionRegion(),
                    ) else L31Regions.ALL
                    val regions = paintRegions(requestedRegions, damage, caps.usesRoadMessages)
                    if (caps.usesRoadMessages && regions and L31Regions.BAY != 0) {
                        lastL31DynamicTickMs = now
                    }
                    if (!damage.full) stats.partial++
                    if (lastMode != currentMode) buffer.releaseEncoder()
                    buffer.encoder?.invalidate(damage)

                    // Full-frame themes use the same channel order as incremental themes.
                    paintFrame(buffer) {
                        if (regions == L31Regions.ALL) buffer.canvas.drawColor(Color.BLACK)
                        renderer.render(
                            canvas = buffer.canvas,
                            theme = full,
                            state = state,
                            safetyPassOnly = false,
                            showVideoSlotGuides = showSlotGuidesInPreview,
                            frozen = resetMotion,
                            elapsedMs = now,
                            navSnapshot = frameNavSnapshot,
                            nowElapsedMs = now,
                            navRoadAdvance = advanceNavRoadThisFrame,
                            navRoadResetToken = navRoadResetToken,
                            allowNavRoadSimSpeed = allowSimSpeed,
                            allowNavRoadOfflineFallback = allowOfflineFallback,
                            regions = regions,
                        )
                        fun drawWidgets(protect: Boolean) {
                            renderer.render(
                                canvas = buffer.canvas,
                                theme = full,
                                state = state,
                                safetyPassOnly = true,
                                showVideoSlotGuides = false,
                                frozen = resetMotion,
                                elapsedMs = now,
                                protectSpeedBackdrop = protect,
                                navSnapshot = frameNavSnapshot,
                                nowElapsedMs = now,
                                navRoadResetToken = navRoadResetToken,
                            )
                        }
                        if (!safety) drawWidgets(false)
                        // A visible opaque fullscreen external video layer (CarPlay Ultra theme /
                        // map projection) owns the whole 1280x480 area: the procedural theme must
                        // not paint its speed wing or READY/gear/clock top bar over the phone's
                        // picture, leaving only the statutory safety lamps.
                        val fullscreenVideo = videoManager.hasFullscreenLayer()
                        drawn = snapshot.composeVideoPasses(
                            separateTop = true,
                            below = { end ->
                                videoManager.compositeOnto(buffer.canvas, snapshot, damage, end = end)
                            },
                            overlay = { normal ->
                                if (safety && !fullscreenVideo) drawWidgets(normal.count > 0)
                                if (regions and L31Regions.TOP != 0) renderTopBar {
                                    renderer.renderSafetyOverlay(
                                        canvas = buffer.canvas,
                                        state = state,
                                        elapsedMs = now,
                                        showAllIconsPreview = false,
                                        lampsOnly = fullscreenVideo,
                                    )
                                }
                            },
                            top = { start, normal ->
                                videoManager.compositeOnto(
                                    buffer.canvas, snapshot, damage, start = start, previous = normal,
                                )
                            },
                        )
                        lastBlinkDeadlineMs = nextProceduralBlinkDeadlineMs(caps, state, now, fingerprint.navAssistDisplay)
                        buffer.complete = true
                        if (latestBitmap === buffer.bitmap) latestBitmapReady = true
                    }

                    layers = snapshot
                    lastFingerprint = fingerprint
                    lastSafetyTopBarKey = null
                    stats.draw(System.nanoTime() - begin)
                    delivery.changed(now)
                    pendingPreview = previewWanted
                    videoRevision = revision
                    lastMode = currentMode
                    lastSafety = safety
                    lastTheme = active
                    generation = sample?.generation
                    lastSamplePresent = samplePresent
                }
            } else {
                if (navRoadTickDue) nextNavRoadTickMs =
                    advanceNavRoadTickDeadline(nextNavRoadTickMs, now, navRoadIntervalMs)
                if (navDeadlineDue) lastTriggeredNavDeadlineMs = navDeadlineMs
                val fullscreenVideo = scene != null && videoManager.hasFullscreenLayer()
                val changed = scene?.update(
                    state, now, reset, frameNavSnapshot, music,
                    advanceRoad = navRoadTickDue && !reset, navDue = navDeadlineDue,
                    mediaDirty = musicSignalsDirty, ambientDue = mediaAmbientDue, prefs = l31Prefs,
                    musicIntervalMs = if (scene.lyricsScrolling && !inBackoff && !navRoadDegraded)
                        l31TickIntervalMs(load.musicMs, interval, true) else load.musicMs,
                    allowSimSpeed = allowSimSpeed, allowOfflineFallback = allowOfflineFallback,
                    advanceMotion = now >= nextMotion,
                    overlayNeedsDate = barEnabled && !fullscreenVideo,
                ) == true
                val wallpaperLimit = if (trim) 0 else load.wallpaperFps(
                    now, outputFps,
                    inBackoff, jpegBudgetController.currentConsecutiveFailures(),
                    jpegBudgetController.currentEffectiveQuality() < jpegBudgetController.currentBaseQuality(),
                    fixed = fixed,
                )
                val safetyTopBarKey =
                    if (scene != null && barEnabled && !scene.officialTopVisible) {
                        buildSafetyTopBarKey(
                            state = state,
                            showAllIcons = false,
                            iconProviderHash = System.identityHashCode(iconProviderRef),
                            prefs = l31Prefs,
                            dateText = if (fullscreenVideo) "" else scene.dateText,
                            lampsOnly = fullscreenVideo,
                        )
                    } else {
                        null
                    }
                val safetyEnabled = safetyTopBarKey != null
                // 主题自己的顶栏刚变为可见时，也要擦掉上帧叠加层的全部像素。
                val safetyTopBarChanged = safetyTopBarKey != lastSafetyTopBarKey
                // A date or playback poll may wake this scene without changing any pixels.
                val barBlinkDue = lastBlinkDeadlineMs?.let { now >= it } == true
                val safetyTopBarDirty = safetyTopBarChanged || (safetyEnabled && barBlinkDue)
                val sceneChanged = changed || reset || restorePreview || lastSafety != safety ||
                    videoChanged || safetyTopBarDirty || lastBarEnabled != barEnabled || samplePresenceChanged
                val ordinaryVideo = fixed && !sceneChanged && !criticalEdge && !blinkDue &&
                    !fullscreenVideo && layers.isEmpty() && !inBackoff && !navRoadDegraded &&
                    wallpaperLimit == fixedRate && wallpaper.currentLimit == fixedRate &&
                    wallpaper.next != Long.MAX_VALUE && scene?.videoBackdrop() != null
                // The latest-frame handoff keeps the newest decoded image until we poll.
                // Do not paint or compress another video-only frame over a fresh staged
                // one while a receipt is pending. All telemetry is evaluated above first.
                val queued = submitted
                if (queued != null) {
                    val deadline = delivery.videoPollDeadline(
                        ordinaryVideo, queued.revision, queued.videoOnlyAt, now, fixedRate,
                    )
                    if (deadline > 0L && queued.epoch == outputEpoch && queued.pages === pages &&
                        queued.page == state.curPage && queued.requestedQuality == jpegQuality &&
                        queued.quality == jpegBudgetController.currentEffectiveQuality() &&
                        queued.bar == barEnabled && queued.safety == safety && queued.prefs == l31Prefs &&
                        queued.assets == lastAssetInvalidationSeq && fixedDrawFps == fixedRate &&
                        CriticalFrames.current(queued.sample, sample, caps, full) &&
                        writer?.pendingBehindReceipt(queued) { it.receipt?.state == VideoReceipt.State.WAITING } == true
                    ) {
                        videoRetryAt = deadline
                        stats.videoPollDeferrals++
                    }
                }
                val glH264Eligible =
                    sending &&
                        link.activeCodec == VideoCodec.H264 &&
                        currentMode == ClusterOutputMode.FULL_THEME &&
                        glPipeline.surfaceEncoderAvailable &&
                        now >= memoryUntil &&
                        !thermalLimited
                val wallpaperChanged = wallpaper.update(
                    scene, now, wallpaperLimit, tier = if (fixed) 0 else load.tier,
                    defer = criticalEdge || blinkDue || videoRetryAt > 0L, fixed = fixed,
                    gpuSink = if (glH264Eligible && !fullscreenVideo) glPipeline.wallpaperSink else null,
                )
                videoLimit = wallpaper.currentLimit
                if (!wallpaper.hasVideo) loggedWallpaperLimit = -1
                else if (now >= nextWallpaperLog &&
                    (loggedWallpaperLimit != wallpaperLimit || loggedWallpaperTier != load.tier)) {
                    val window = wallpaperWindow
                    val reason = if (trim) "memory-trim" else load.wallpaperReason
                    android.util.Log.i("Wallpaper", "tier=${load.tier} limit=$wallpaperLimit " +
                        "reason=$reason cpu=${window.cpuPercent.toInt()}% p95=${window.frameP95Ms}ms " +
                        "write=${window.longestWriteMs.toInt()}ms ack=${window.delivery.ackP95Ms}ms " +
                        "retry=${window.retries} gc=${window.gcCount}")
                    loggedWallpaperLimit = wallpaperLimit
                    loggedWallpaperTier = load.tier
                    nextWallpaperLog = now + 1_000L
                }
                videoOnlyDraw = ordinaryVideo && wallpaperChanged
                if (sceneChanged || wallpaperChanged) {
                    val begin = System.nanoTime()
                    // OEM_PIP 直通层仅在非 FULL_THEME 时启用
                    val direct =
                        if (currentMode == ClusterOutputMode.OEM_PIP) videoManager.directLayer()
                        else null
                    val forceFull =
                        reset ||
                            restorePreview ||
                            lastSafety != safety ||
                            direct != null ||
                            drawn.jpeg != null ||
                            pixels == null ||
                            lastBarEnabled != barEnabled
                    val snapshot =
                        if (videoRevision == revision) layers
                        else videoManager.snapshot()
                    val separateTop = safety || safetyEnabled
                    val split = snapshot.topPassStart(separateTop)
                    val gpuTopExtract =
                        if (glH264Eligible && direct == null && scene != null && split < snapshot.size) {
                            videoManager.extractGpuLayers(snapshot, start = split)
                        } else null
                    val gpuBelowExtract =
                        if (glH264Eligible && direct == null && scene != null && split > 0 &&
                            (!separateTop || fullscreenVideo)
                        ) {
                            videoManager.extractGpuLayers(snapshot, start = 0, end = split)
                        } else null
                    val skipCpuTop = split < snapshot.size && gpuTopExtract != null
                    val skipCpuBelow = split > 0 && gpuBelowExtract != null
                    val hasNormalCpuLayers = split > 0 && !skipCpuBelow
                    val allowVideoOverlay =
                        fixed && !trim && !fullscreenVideo &&
                            (snapshot.isEmpty() || (glH264Eligible && !hasNormalCpuLayers && !skipCpuBelow))
                    if (scene != null) {
                        // Keep a single immutable layer snapshot through preparation and
                        // composition. Even a lamp-only update must refresh the retained HUD.
                        renderer.prepareLive(scene, state, damage, forceFull,
                            cacheVideoOverlay = allowVideoOverlay)
                        renderer.invalidateLegacyMusicOverlay(scene.theme, damage)
                    } else damage.reset(forceFull)
                    val useGpuWallpaper =
                        glH264Eligible && direct == null && scene != null &&
                            scene.isGpuVideoBackdrop() && renderer.videoOverlayBitmap != null &&
                            !fullscreenVideo && !hasNormalCpuLayers
                    if (skipCpuBelow && skipCpuTop) {
                        // All external video layers (e.g. Sentry TOP / CarPlay) composite on GPU: zero CPU damage!
                    } else if (skipCpuTop && !skipCpuBelow) {
                        val oldSplit = layers.topPassStart(separateTop)
                        damage.includeLayers(layers.subList(0, oldSplit), snapshot.subList(0, split))
                    } else {
                        damage.includeLayers(layers, snapshot)
                    }
                    // 仅当安全顶栏开启且自身变化/闪烁、或局部脏区与顶栏重叠时才标脏顶栏区域，保留上游局部重绘收益
                    val topBarOverlapped =
                        safetyEnabled &&
                            !damage.full &&
                            damage.intersects(0, 0, width, SAFETY_OVERLAY_DIRTY_HEIGHT)
                    val effectiveSafetyTopBarDirty =
                        safetyTopBarDirty || topBarOverlapped || (safetyEnabled && forceFull)
                    if (effectiveSafetyTopBarDirty && !damage.full) {
                        damage.add(0, 0, width, SAFETY_OVERLAY_DIRTY_HEIGHT)
                    }
                    val gpuLayersChanged = (layers != snapshot) && (skipCpuTop || skipCpuBelow)
                    val gpuWallpaperTick = useGpuWallpaper && wallpaperChanged
                    if (damage.full || damage.count > 0 || layers != snapshot || gpuWallpaperTick) {
                        val gpuOnlySkipCpuPaint =
                            glH264Eligible && direct == null && scene != null &&
                                !damage.full && damage.count == 0 && !effectiveSafetyTopBarDirty &&
                                (gpuLayersChanged || gpuWallpaperTick) &&
                                pixels != null && pixels!!.complete &&
                                (useGpuWallpaper == gpuUseWallpaper) &&
                                (!useGpuWallpaper || renderer.videoOverlayBitmap != null)
                        if (gpuOnlySkipCpuPaint) {
                            // Pure GPU wallpaper or Sentry-mirror tick with 0 UI damage: skip CPU draw AND UI upload!
                            val belowDrawn = gpuBelowExtract?.drawn ?: ExternalVideoManager.DrawnLayers(0, null, null)
                            drawn = if (skipCpuTop) {
                                val topList = gpuTopExtract!!
                                ExternalVideoManager.DrawnLayers(
                                    count = belowDrawn.count + topList.drawn.count,
                                    top = topList.drawn.top ?: belowDrawn.top,
                                    token = topList.drawn.token ?: belowDrawn.token,
                                )
                            } else belowDrawn
                            gpuBelowLayers = if (skipCpuBelow && fullscreenVideo && separateTop) {
                                gpuBelowExtract!!.gpuLayers
                            } else emptyList()
                            gpuAboveLayers = buildList {
                                if (skipCpuBelow && !(fullscreenVideo && separateTop)) addAll(gpuBelowExtract!!.gpuLayers)
                                if (skipCpuTop) addAll(gpuTopExtract!!.gpuLayers)
                            }
                            gpuUseWallpaper = useGpuWallpaper
                        } else {
                            if (damage.count == 0) damage.reset(true)
                            if (direct != null) {
                                if (!previewWanted) releasePixels() else pixels?.releaseEncoder()
                                drawn = direct
                                lastBlinkDeadlineMs = null
                                gpuUseWallpaper = false
                                gpuBelowLayers = emptyList()
                                gpuAboveLayers = emptyList()
                            } else if (scene == null && !previewWanted && snapshot.isEmpty()) {
                                // No source in OEM PiP/HUD. Let the cluster display its own UI.
                                releasePixels()
                                drawn = ExternalVideoManager.DrawnLayers(0, null, null)
                                lastBlinkDeadlineMs = null
                                gpuUseWallpaper = false
                                gpuBelowLayers = emptyList()
                                gpuAboveLayers = emptyList()
                            } else {
                                val buffer = ensurePixels()
                                if (lastMode != currentMode) buffer.releaseEncoder()
                                val scratch =
                                    scene != null &&
                                        sending && !fixed &&
                                        !previewWanted &&
                                        !damage.full &&
                                        buffer.encoder?.canUseScratch == true
                                // If an intermediate frame was never converted (e.g. waiting for
                                // START), neither cache is a valid source for another partial update.
                                if (!buffer.complete && !scratch) damage.reset(true)
                                val redrawSafetyTopBar =
                                    shouldRedrawDeclarativeSafetyTopBar(
                                        showSafetyOverlay = safetyEnabled,
                                        damageFull = damage.full,
                                        safetyTopBarDirty = effectiveSafetyTopBarDirty,
                                        scratch = scratch,
                                    )
                                if (redrawSafetyTopBar && !damage.full) {
                                    damage.add(0, 0, width, SAFETY_OVERLAY_DIRTY_HEIGHT)
                                }
                                buffer.encoder?.invalidate(damage)
                                if (!damage.full) stats.partial++
                                if (useGpuWallpaper) glPipeline.waitOverlayUploadIdle()
                                paintFrame(buffer) {
                                    if (scene == null) {
                                        clearVideoBackground(buffer.canvas)
                                        drawn = videoManager.compositeOnto(buffer.canvas, snapshot, damage)
                                        lastBlinkDeadlineMs = null
                                        gpuUseWallpaper = false
                                        gpuHasUi = true
                                        gpuUiOpaque = true
                                        gpuUiUsesOverlayBitmap = false
                                        gpuHasTopBar = false
                                        gpuBelowLayers = emptyList()
                                        gpuAboveLayers = emptyList()
                                        gpuLastUiSourceTag = 1
                                        gpuUiRevision++
                                    } else {
                                        val gpuFullscreenBelow = fullscreenVideo && skipCpuBelow && separateTop
                                        if (gpuFullscreenBelow) {
                                            buffer.canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                                        }
                                        drawn = snapshot.composeVideoPasses(
                                            separateTop = separateTop,
                                            below = { end ->
                                                renderer.composeLive(
                                                    buffer.canvas, scene, state, damage, safety,
                                                    scratchOnly = scratch,
                                                    lampOnlySafety = fullscreenVideo,
                                                    reuseVideoDecor = fixed && wallpaperChanged && !trim && snapshot.isEmpty(),
                                                    skipVideoComposite = useGpuWallpaper,
                                                ) { target ->
                                                    if (skipCpuBelow) {
                                                        gpuBelowExtract!!.drawn
                                                    } else {
                                                        videoManager.compositeOnto(target, snapshot, damage, end = end)
                                                    }
                                                }
                                            },
                                            overlay = {
                                                if (redrawSafetyTopBar) {
                                                    if (useGpuWallpaper) {
                                                        if (gpuTopBarBitmap == null) {
                                                            val bmp = Bitmap.createBitmap(
                                                                width,
                                                                SAFETY_OVERLAY_DIRTY_HEIGHT,
                                                                Bitmap.Config.ARGB_8888,
                                                            )
                                                            gpuTopBarBitmap = bmp
                                                            gpuTopBarCanvas = Canvas(bmp)
                                                        }
                                                        val tbCanvas = checkNotNull(gpuTopBarCanvas)
                                                        tbCanvas.drawColor(
                                                            Color.TRANSPARENT,
                                                            android.graphics.PorterDuff.Mode.CLEAR,
                                                        )
                                                        renderer.renderSafetyOverlay(
                                                            tbCanvas, state, now,
                                                            showAllIconsPreview = false,
                                                            fixedDateText = scene.dateText,
                                                            lampsOnly = fullscreenVideo,
                                                        )
                                                        gpuTopBarRevision++
                                                    } else {
                                                        renderTopBar {
                                                            renderer.renderSafetyOverlay(
                                                                buffer.canvas, state, now,
                                                                showAllIconsPreview = false,
                                                                fixedDateText = scene.dateText,
                                                                lampsOnly = fullscreenVideo,
                                                            )
                                                        }
                                                    }
                                                    lastBlinkDeadlineMs =
                                                        F510sSafetyOverlayRenderer.nextBlinkDeadlineMs(state, now)
                                                } else if (!safetyEnabled) {
                                                    lastBlinkDeadlineMs = null
                                                }
                                            },
                                            top = { start, normal ->
                                                if (skipCpuTop) {
                                                    val topExt = gpuTopExtract!!
                                                    ExternalVideoManager.DrawnLayers(
                                                        count = normal.count + topExt.drawn.count,
                                                        top = topExt.drawn.top ?: normal.top,
                                                        token = topExt.drawn.token ?: normal.token,
                                                    )
                                                } else {
                                                    videoManager.compositeOnto(
                                                        buffer.canvas, snapshot, damage, start = start, previous = normal,
                                                    )
                                                }
                                            },
                                        )
                                        when (renderer.lastOverlayPass) {
                                            ThemeCanvasRenderer.OverlayPass.REBUILD -> stats.overlayRebuilds++
                                            ThemeCanvasRenderer.OverlayPass.PATCH -> stats.overlayPatches++
                                            ThemeCanvasRenderer.OverlayPass.REUSE -> stats.overlayReuses++
                                            ThemeCanvasRenderer.OverlayPass.OFF -> Unit
                                        }
                                        stats.overlayUpdateNs += renderer.lastOverlayUpdateNs

                                        gpuUseWallpaper = useGpuWallpaper
                                        gpuBelowLayers = if (gpuFullscreenBelow) gpuBelowExtract!!.gpuLayers else emptyList()
                                        gpuAboveLayers = buildList {
                                            if (skipCpuBelow && !gpuFullscreenBelow) addAll(gpuBelowExtract!!.gpuLayers)
                                            if (skipCpuTop) addAll(gpuTopExtract!!.gpuLayers)
                                        }
                                        if (useGpuWallpaper) {
                                            gpuHasUi = true
                                            gpuUiOpaque = false
                                            gpuUiUsesOverlayBitmap = true
                                            gpuHasTopBar = safetyEnabled
                                            if (renderer.lastOverlayPass != ThemeCanvasRenderer.OverlayPass.REUSE ||
                                                gpuLastUiSourceTag != 2
                                            ) {
                                                gpuLastUiSourceTag = 2
                                                gpuUiRevision++
                                            }
                                        } else {
                                            gpuHasUi = true
                                            gpuUiOpaque = !gpuFullscreenBelow
                                            gpuUiUsesOverlayBitmap = false
                                            gpuHasTopBar = false
                                            gpuLastUiSourceTag = 1
                                            gpuUiRevision++
                                        }
                                    }
                                    buffer.complete = !scratch
                                    if (latestBitmap === buffer.bitmap) latestBitmapReady = buffer.complete
                                }
                            }
                        }
                        lastFrameGpuComposited = glH264Eligible &&
                            (gpuUseWallpaper || gpuBelowLayers.isNotEmpty() || gpuAboveLayers.isNotEmpty())
                        layers = snapshot
                        lastSafetyTopBarKey = safetyTopBarKey
                        lastFingerprint = null
                        stats.draw(System.nanoTime() - begin)
                        delivery.changed(now)
                        pendingPreview = previewWanted
                    }
                    videoRevision = revision
                    lastMode = currentMode
                    lastSafety = safety
                    lastTheme = active
                    generation = sample?.generation
                    lastBarEnabled = barEnabled
                    lastSamplePresent = samplePresent
                }
            }

            if (stats.rendered) {
                if (waitingForEncode) {
                    stats.drawDrops++
                    waitingForEncode = false
                }
                nextFrame = if (fixed) cadence.afterDraw(now, outputFps)
                    else now + delivery.nextIntervalMs(outputFps)
                earliestFrame = if (outputFps == MAX_DYNAMIC_FPS) nextFrame else now + MIN_DYNAMIC_INTERVAL_MS
            }
            if ((procedural && stats.rendered) || (scene?.needsMotionFrames == true && now >= nextMotion)) {
                nextMotion = maxOf(nextFrame, now + motionInterval)
            }
            var next = minOf(scene?.nextBlink ?: Long.MAX_VALUE, wallpaper.next,
                scene?.nextWallpaperChange ?: Long.MAX_VALUE)
            // The sender wakes us on ACK. Keep a bounded retry even if the video
            // stopped publishing immediately after the last frame.
            if (videoRetryAt > 0L) next = minOf(next, videoRetryAt)
            if (scene?.needsMotionFrames == true) next = minOf(next, maxOf(now + 1L, nextMotion))
            // Bridge versions may change without a vehicle packet. Polling metadata never forces a paint.
            if (musicBound && lastBoundMusicSource != null) next = minOf(next, now + load.musicMs)
            if (scene?.ambientVisible == true && ThemeMediaState.playing && ThemeMediaState.coverBitmap != null) {
                if (nextMediaAmbientTickMs <= now) nextMediaAmbientTickMs =
                    if (fixed && load.tier == 0) nextFrame.coerceAtLeast(now + interval)
                    else now + load.ambientMs
                next = minOf(next, nextMediaAmbientTickMs)
            } else nextMediaAmbientTickMs = 0L
            if (!roadVisible && scene?.navRoadVisible == true) next = minOf(next, now + 1L)
            if (procedural && full != null && !renderer.isFullscreenPreviewTheme(full) && renderer.isSmoothingActive()) {
                next = minOf(next, maxOf(now + 1L, nextMotion))
            }
            lastBlinkDeadlineMs?.let { next = minOf(next, it) }
            if (l31DynamicActive || (procedural && stats.rendered && caps.supportsL31VisualPrefs &&
                    renderer.isL31DynamicTickNeeded(now))) {
                // 本帧可能刚切句或翻页。再次读取绘制后的状态，避免长句首帧等待整轮媒体采样。
                val nextInterval = l31TickIntervalMs(
                    load.musicMs, interval, allowLyricTick && renderer.isNavLyricScrolling(),
                )
                val nextL31At =
                    if (lastL31DynamicTickMs == 0L) now + nextInterval
                    else lastL31DynamicTickMs + nextInterval
                next = minOf(next, nextL31At)
            }
            if ((procedural || scene?.navigationVisible == true) && lastTriggeredNavDeadlineMs != navDeadlineMs) {
                computeNavDeadlineDelayMs(caps.usesNavProtocol, navDeadlineMs, now)?.let { delayMs ->
                    next = minOf(next, now + delayMs)
                }
            }
            if (navRoadActive && !inBackoff && nextNavRoadTickMs > 0L) {
                next = minOf(next, maxOf(nextFrame, nextNavRoadTickMs))
            }

            // 防 TOCTOU：渲染期间若 10010 刚连接且本帧为模拟导航，严禁推流上车
            val simBlockedOn10010 =
                frameNavSnapshot.isSimulation &&
                    !allowSimulationNavOnCluster &&
                    adapter.currentLink().port10010Connected

            if (sending && sample != null && pages === themePages && currentMode == mode) {
                if (simBlockedOn10010) {
                    wake()
                    next = minOf(next, now + MIN_DYNAMIC_INTERVAL_MS)
                } else {
                    val window =
                        when (currentMode) {
                            ClusterOutputMode.FULL_THEME ->
                                full?.let { VideoWindow(currentMode, 0, 0, width, height) }
                            ClusterOutputMode.OEM_PIP -> drawn.top?.let(videoManager::pipWindow)
                            ClusterOutputMode.OEM_HUD ->
                                drawn.top?.let {
                                    VideoWindow(currentMode, 0, 0, width, height, hudThreshold)
                                }
                        }
                    if (window == null) {
                        invalidateOutput()
                        adapter.stopSession()
                        jpegBudgetController.resetFailureStreak()
                    } else if (inBackoff) {
                        // Still evaluate STOP and refresh the local preview. No encode, retry or PING.
                        next = minOf(next, nextRetryAllowedMs)
                    } else {
                        next =
                            minOf(
                                next,
                                output(
                                    window = window,
                                    sample = sample,
                                    active = active,
                                    pages = pages,
                                    page = state.curPage,
                                    barEnabled = barEnabled,
                                    frameNavSnapshot = frameNavSnapshot,
                                    caps = caps,
                                    frameStartNs = tickStartNs,
                                    now = now,
                                    videoOnlyDraw = videoOnlyDraw && stats.rendered,
                                ),
                            )
                    }
                }
            }

            if (stats.rendered) {
                val duration = System.nanoTime() - tickStartNs
                stats.frame(duration)
            }

            if (previewWanted && surface != null && !simBlockedOn10010) {
                next = minOf(next, tickPreview(surface, state, now, currentMode, caps))
            }
            return next
        }

        private fun tickPreview(
            surface: Surface,
            state: StandardVehicleState,
            now: Long,
            currentMode: ClusterOutputMode,
            caps: ClusterThemeCapabilities,
        ): Long {
            if (!previewVisible || worker !== thread) return Long.MAX_VALUE
            // A hidden V2 top bar and OEM PiP/HUD can have an unchanged base image while lamps change.
            // A local repaint never invalidates the encoder, advances delivery or changes the vehicle state.
            val lampPreview = localLampPreviewKey(
                enabled = showAllIconsPreview,
                mode = currentMode,
                caps = caps,
                state = state,
                iconProviderHash = System.identityHashCode(lastBoundIconProvider),
                nowMs = now,
                hasDeclarativeBar = lastSafetyTopBarKey != null || live?.officialTopVisible == true,
            )
            if (lastLampPreview != lampPreview) {
                if (lastLampPreview == null || lampPreview == null) nextPreview = 0L
                lastLampPreview = lampPreview
                pendingPreview = true
            }
            if (pendingPreview && now >= nextPreview) {
                val start = System.nanoTime()
                pendingPreview = !postPreview(surface, state, now, lampPreview)
                stats.previewPeakNs = maxOf(stats.previewPeakNs, System.nanoTime() - start)
                // A slow Surface lock must not schedule a second preview immediately.
                nextPreview = SystemClock.elapsedRealtime() + load.previewIntervalMs(fixedRate)
            }
            val blink = lampPreview?.nextBlinkMs ?: Long.MAX_VALUE
            return if (pendingPreview) minOf(blink, nextPreview) else blink
        }

        private fun clearVideoBackground(canvas: Canvas) {
            if (damage.full) return canvas.drawColor(Color.BLACK)
            val rects = damage.coordinates
            for (i in 0 until damage.count * 4 step 4) {
                canvas.save()
                canvas.clipRect(rects[i], rects[i + 1], rects[i + 2], rects[i + 3])
                canvas.drawColor(Color.BLACK)
                canvas.restore()
            }
        }

        private fun postPreview(
            surface: Surface,
            state: StandardVehicleState,
            now: Long,
            lampPreview: LocalLampPreviewKey?,
        ): Boolean {
            val buffer = ensurePixels()
            if (drawn.jpeg != null) {
                synchronized(latestBitmapLock) {
                    buffer.prepareWrite(preserve = false)
                    buffer.canvas.drawColor(Color.BLACK)
                    if (!videoManager.drawDirectPreview(buffer.canvas, drawn)) return false
                    buffer.complete = true
                    if (latestBitmap === buffer.bitmap) latestBitmapReady = true
                }
            }
            if (!buffer.complete) return false
            val gpuPreviewSnap = if (lastFrameGpuComposited && drawn.jpeg == null) {
                glPipeline.captureFrameBitmap()
            } else null
            try {
                synchronized(previewLock) {
                    if (previewSurface !== surface || !surface.isValid) return false
                    try {
                        val target = surface.lockCanvas(null)
                        try {
                            previewDst.set(0, 0, target.width, target.height)
                            if (gpuPreviewSnap != null && !gpuPreviewSnap.isRecycled) {
                                val nativeSize = target.width == gpuPreviewSnap.width && target.height == gpuPreviewSnap.height
                                target.drawBitmap(gpuPreviewSnap, null, previewDst, if (nativeSize) null else previewFilter)
                            } else {
                                synchronized(latestBitmapLock) {
                                    if (buffer.bitmap.isRecycled) return false
                                    // Filter only the downscaled local copy. A native preview stays pixel-exact.
                                    val nativeSize = target.width == buffer.bitmap.width && target.height == buffer.bitmap.height
                                    target.drawBitmap(buffer.bitmap, null, previewDst, if (nativeSize) null else previewFilter)
                                }
                            }
                            // Only the local Surface receives examples. Keep the captured bitmap untouched.
                            if (lampPreview != null) {
                                // lockCanvas can block while the operator switches the examples off.
                                if (!showAllIconsPreview) return false
                                val saved = target.save()
                                try {
                                    target.scale(target.width.toFloat() / width, target.height.toFloat() / height)
                                    renderer.drawLocalLampPreview(
                                        target, state, now, useThemeLayout = lampPreview.useThemeLayout,
                                    )
                                } finally {
                                    target.restoreToCount(saved)
                                }
                            }
                        } finally {
                            surface.unlockCanvasAndPost(target)
                        }
                    } catch (_: Surface.OutOfResourcesException) {
                        return false
                    } catch (_: RuntimeException) {
                        // A detached preview must not terminate cluster delivery.
                        return false
                    }
                }
            } finally {
                gpuPreviewSnap?.recycle()
            }
            stats.previews++
            return true
        }

        private fun sourceValid(window: VideoWindow, active: ThemePackage?) =
            worker === thread &&
                mode == window.mode &&
                theme === active &&
                (drawn.top == null || videoManager.stillActive(drawn))

        private fun invalidateOutput() {
            outputEpoch++
            submittedH264Epoch = -1L
            submittedH264Revision = -1L
            waitingForEncode = false
            submitted = null
            confirmedBackend = "NONE"
            confirmedStill = false
            if (writer?.cancelPending() == true) stats.replaced++
            deliveredJpeg.clear()
            delivery.invalidate()
        }

        private fun writeLatest(ticket: FrameTicket, bytes: ByteArray, length: Int): LatestFrameWriter.Result {
            // Never read Worker-owned mutable canvas/encoder state from this thread.
            val link = adapter.currentLink()
            val latest = adapter.currentSample() ?: return LatestFrameWriter.Result.STALE
            val ticketIsH264 = ticket.backend.startsWith("H264")
            if (worker !== thread || ticket.epoch != outputEpoch || mode != ClusterOutputMode.FULL_THEME ||
                ticketIsH264 != (link.activeCodec == VideoCodec.H264) ||
                themePages !== ticket.pages || jpegQuality != ticket.requestedQuality ||
                (ticket.pages.order.isNotEmpty() && ticket.pages.project(latest.state).curPage != ticket.page) ||
                ticket.assets != assetInvalidationSeq.get() || ticket.safety != widgetsAboveNormalVideo ||
                ticket.bar != showSafetyOverlay || ticket.prefs != l31VisualPrefsRef.get() ||
                !link.vehicleFresh || !link.port10010Connected || !link.allowDisp || !link.animDone ||
                !link.sessionReady || link.deviceInfo.screenWidth != width || link.deviceInfo.screenHeight != height ||
                (ticket.layers.top != null && !videoManager.stillActive(ticket.layers)) ||
                !CriticalFrames.current(ticket.sample, latest, ticket.pages.capabilities, ticket.pages.theme)
            ) return LatestFrameWriter.Result.STALE
            val ok = if (ticket.receipt != null) adapter.sendConfirmedFrame(
                ticket.session, ticket.sample, bytes, length, ticket.restart, ticket.receipt,
            ) else adapter.sendVideoFrame(
                ticket.session, ticket.sample, bytes, wantAck = sentFrames.getAndIncrement() % 90L == 0L,
                length = length, restart = ticket.restart,
            )
            return when {
                ok -> LatestFrameWriter.Result.SENT
                !CriticalFrames.current(ticket.sample, adapter.currentSample(), ticket.pages.capabilities, ticket.pages.theme) ->
                    LatestFrameWriter.Result.STALE
                else -> LatestFrameWriter.Result.FAILED
            }
        }

        private fun closeFixedEncoder() {
            // Detach any canvas still read by the old worker before it recycles its spare.
            synchronized(latestBitmapLock) {
                pixels?.prepareWrite(preserve = false)
                fixedEncoder?.close()
                fixedEncoder = null
            }
            waitingForEncode = false
            videoLimit = -1
        }

        private fun closeH264Encoder() {
            synchronized(latestBitmapLock) {
                pixels?.prepareWrite(preserve = false)
                asyncH264Encoder?.close()
                asyncH264Encoder = null
            }
            glPipeline.closeEncoder()
            gpuUploadedUiRevision = -1L
            gpuUploadedTopBarRevision = -1L
            h264Encoder?.close()
            h264Encoder = null
        }

        private fun requestH264KeyFrame() {
            glPipeline.requestKeyFrame()
            asyncH264Encoder?.requestKeyFrame()
            h264Encoder?.requestKeyFrame()
        }

        private fun socketWriter() = writer ?: LatestFrameWriter<FrameTicket>(
            send = ::writeLatest,
            confirmed = {
                when (it.receipt?.state) {
                    VideoReceipt.State.CONFIRMED, VideoReceipt.State.WRITTEN -> true
                    else -> false
                }
            },
            wake = { LockSupport.unpark(thread) },
        ).also { writer = it }

        private fun receiptFor(paced: Boolean, force: Boolean): VideoReceipt? {
            if (!paced) return null
            val queue = socketWriter()
            return VideoReceipt(sampled = true, forceAck = force) {
                queue.receiptChanged()
                LockSupport.unpark(thread)
            }
        }

        private fun offerFrame(ticket: FrameTicket, bytes: ByteArray, length: Int, busy: Boolean): Long {
            val queue = socketWriter()
            var offered = queue.tryOffer(ticket, bytes, length)
            if (offered == LatestFrameWriter.Offer.DRAIN) {
                // The preceding write settled while the compositor was working.
                val at = SystemClock.elapsedRealtime()
                collectWrite(at)
                if (ticket.epoch != outputEpoch) return maxOf(at, nextRetryAllowedMs)
                offered = queue.tryOffer(ticket, bytes, length)
            }
            when (offered) {
                LatestFrameWriter.Offer.REPLACED -> {
                    if (ticket.backend.startsWith("H264")) requestH264KeyFrame()
                    stats.replaced++
                    if (ticket.receipt != null) stats.preEncodeOverwrites++
                }
                LatestFrameWriter.Offer.ADDED ->
                    if (ticket.receipt != null && busy) stats.preEncodedFrames++
                LatestFrameWriter.Offer.CLOSED -> return Long.MAX_VALUE
                LatestFrameWriter.Offer.DRAIN -> return SystemClock.elapsedRealtime()
            }
            submitted = ticket
            return Long.MAX_VALUE
        }

        private fun collectEncoded(now: Long) {
            collectH264Encoded(now)
            val result = fixedEncoder?.poll(stats) ?: return
            val finished = result.getOrElse {
                if (it is OutOfMemoryError) trimRequested.set(1)
                stats.encodeFailures++
                // Keep an already validated successor (possibly a lamp change) in the writer.
                // A failed encode does not invalidate its session or its pixels.
                delivery.changed(now)
                nextRetryAllowedMs = now + RETRY_BACKOFF_MS
                return
            }
            val ticket = finished.tag
            if (ticket.epoch != outputEpoch || ticket.pages !== themePages ||
                ticket.requestedQuality != jpegQuality || !adapter.currentLink().sessionReady ||
                !CriticalFrames.current(ticket.sample, adapter.currentSample(),
                    ticket.pages.capabilities, ticket.pages.theme)
            ) {
                stats.replaced++
                return
            }
            jpegBudgetController = finished.budget
            val outcome = finished.outcome
            if (outcome.retried) stats.retries++
            if (!outcome.ok) {
                if (outcome.failureReason?.contains("OutOfMemoryError") == true) trimRequested.set(1)
                stats.encodeFailures++
                delivery.changed(now)
                nextRetryAllowedMs = now + RETRY_BACKOFF_MS
                return
            }
            val encoder = finished.encoder
            val busy = writer?.busy == true
            // Never clear a newer pending revision on completion of an older snapshot.
            if (!busy && ticket.revision == delivery.revision &&
                deliveredJpeg.matches(ticket.session, outcome.qualityUsed, encoder.bytes, encoder.length) &&
                delivery.reuse(ticket.session, outcome.qualityUsed)
            ) {
                stats.skipped++
                return
            }
            // The writer rechecks the session, page and all safety signals just before I/O.
            offerFrame(ticket.copy(quality = outcome.qualityUsed, protectedBlocks = encoder.protectedBlocks,
                backend = encoder.backend), encoder.bytes, encoder.length, busy)
        }

        private fun collectH264Encoded(now: Long) {
            // Drain GPU Surface H.264 pipeline first, then fallback ByteBuffer pipeline.
            while (writer?.hasPending != true && writer?.saturated != true) {
                val glRes = glPipeline.poll(stats) ?: break
                val finished = glRes.getOrElse {
                    if (it is OutOfMemoryError) trimRequested.set(1)
                    stats.encodeFailures++
                    submittedH264Revision = -1L
                    gpuUploadedUiRevision = -1L
                    gpuUploadedTopBarRevision = -1L
                    requestH264KeyFrame()
                    if (!glPipeline.surfaceEncoderAvailable) {
                        // Surface encoder rejected by device; force full CPU redraw for ByteBuffer fallback.
                        lastMode = null
                        lastFrameGpuComposited = false
                    }
                    delivery.changed(now)
                    nextRetryAllowedMs = now + RETRY_BACKOFF_MS
                    return
                }
                val ticket = finished.tag
                val link = adapter.currentLink()
                if (ticket.epoch != outputEpoch || ticket.pages !== themePages ||
                    ticket.requestedQuality != jpegQuality || !link.sessionReady ||
                    link.activeCodec != VideoCodec.H264 ||
                    !CriticalFrames.current(ticket.sample, adapter.currentSample(),
                        ticket.pages.capabilities, ticket.pages.theme)
                ) {
                    glPipeline.recyclePayload(finished.bytes)
                    requestH264KeyFrame()
                    stats.replaced++
                    continue
                }
                val busy = writer?.busy == true
                offerFrame(ticket.copy(backend = finished.backend), finished.bytes, finished.length, busy)
                glPipeline.recyclePayload(finished.bytes)
            }
            val enc = asyncH264Encoder ?: return
            // Only drain into LatestFrameWriter when pending slot is free so H.264 P-frames are never overwritten.
            while (writer?.hasPending != true && writer?.saturated != true) {
                val result = enc.poll(stats) ?: return
                val finished = result.getOrElse {
                    if (it is OutOfMemoryError) trimRequested.set(1)
                    stats.encodeFailures++
                    submittedH264Revision = -1L
                    requestH264KeyFrame()
                    delivery.changed(now)
                    nextRetryAllowedMs = now + RETRY_BACKOFF_MS
                    return
                }
                val ticket = finished.tag
                val link = adapter.currentLink()
                if (ticket.epoch != outputEpoch || ticket.pages !== themePages ||
                    ticket.requestedQuality != jpegQuality || !link.sessionReady ||
                    link.activeCodec != VideoCodec.H264 ||
                    !CriticalFrames.current(ticket.sample, adapter.currentSample(),
                        ticket.pages.capabilities, ticket.pages.theme)
                ) {
                    enc.recyclePayload(finished.bytes)
                    requestH264KeyFrame()
                    stats.replaced++
                    continue
                }
                val busy = writer?.busy == true
                offerFrame(ticket.copy(backend = finished.backend), finished.bytes, finished.length, busy)
                enc.recyclePayload(finished.bytes)
            }
        }

        private fun collectWrite(now: Long) {
            val queue = writer ?: return
            // ACK and socket wakeups can coalesce. Settle both slots in submission order.
            while (true) {
                val done = queue.pollWhenSent(
                    confirmationFailed = { it.receipt?.state == VideoReceipt.State.FAILED },
                    readyToRelease = { it.receipt?.state != VideoReceipt.State.WAITING },
                ) ?: return
                settleWrite(done, now)
            }
        }

        private fun settleWrite(done: LatestFrameWriter.Completion<FrameTicket>, now: Long) {
            val ticket = done.ticket
            val latest = submitted === ticket
            if (latest) submitted = null
            if (done.result != LatestFrameWriter.Result.STALE) {
                stats.write(done.nanos, done.result == LatestFrameWriter.Result.SENT)
            }
            if (ticket.epoch != outputEpoch) return
            val ticketIsH264 = ticket.backend.startsWith("H264")
            if (done.result == LatestFrameWriter.Result.SENT &&
                ticket.receipt?.state == VideoReceipt.State.FAILED
            ) {
                // STOP or disconnect already cleared the adapter. Repaint on the next session.
                if (ticketIsH264) requestH264KeyFrame()
                invalidateOutput()
                lastMode = null
                nextFrame = 0L
                return
            }
            when (done.result) {
                LatestFrameWriter.Result.SENT -> {
                    ticket.receipt?.takeIf { it.state == VideoReceipt.State.CONFIRMED }?.let {
                        pacing.confirmed(ticket.session, it.elapsedMs, done.length, ticket.quality)
                    }
                    val finished = now - ((System.nanoTime() - done.finishedNs).coerceAtLeast(0L) / 1_000_000L)
                    confirmedBackend = ticket.backend
                    confirmedStill = ticket.refinement
                    val current = delivery.completeFrame(
                        ticket.revision, latest, ticket.session, ticket.quality, finished,
                        deliveredJpeg, done.bytes, done.length, ticket.protectedBlocks,
                        recordBaseline = !ticketIsH264,
                    )
                    if (current) nextRetryAllowedMs = 0L
                }
                LatestFrameWriter.Result.STALE -> {
                    if (ticketIsH264) requestH264KeyFrame()
                    stats.replaced++
                    if (latest && ticket.revision == delivery.revision) {
                        invalidateOutput()
                        lastMode = null
                        nextFrame = 0L
                    }
                }
                LatestFrameWriter.Result.FAILED -> {
                    if (ticketIsH264) requestH264KeyFrame()
                    invalidateOutput()
                    lastMode = null
                    nextRetryAllowedMs = now + RETRY_BACKOFF_MS
                }
            }
        }

        private fun output(
            window: VideoWindow,
            sample: VehicleSample,
            active: ThemePackage?,
            pages: ThemePages?,
            page: Int,
            barEnabled: Boolean,
            frameNavSnapshot: ClusterNavSnapshot,
            caps: ClusterThemeCapabilities,
            frameStartNs: Long,
            now: Long,
            videoOnlyDraw: Boolean,
        ): Long {
            if (!sourceValid(window, active) || themePages !== pages) return now + 33L
            // A JPEG or H.264 frame may have finished during a long repaint. Consume it before offering this draw.
            if (fixedEncoder?.busy == true ||
                glPipeline.hasCompleted || glPipeline.busy ||
                asyncH264Encoder?.hasCompleted == true || asyncH264Encoder?.busy == true
            ) {
                collectEncoded(SystemClock.elapsedRealtime())
                if (now < nextRetryAllowedMs) return nextRetryAllowedMs
            }
            val fullOutput = window.mode == ClusterOutputMode.FULL_THEME && pages != null && drawn.jpeg == null
            val busy = writer?.busy == true
            val paced = fullOutput && adapter.supportsFrameConfirmation(sample)
            // A retired epoch can still own a socket write. Drain it before
            // staging any work from the new session.
            if (busy && fullOutput && submitted?.epoch != outputEpoch) return Long.MAX_VALUE
            if (busy && !fullOutput) {
                invalidateOutput()
                return now + MIN_DYNAMIC_INTERVAL_MS
            }
            if (window.mode == ClusterOutputMode.FULL_THEME &&
                !CriticalFrames.current(sample, adapter.currentSample(), caps, active)
            ) {
                return resample()
            }
            val session = adapter.prepareSession(window, sample)
            if (session == null) {
                invalidateOutput()
                return now + 100L // ACK normally wakes us earlier
            }
            val isH264 = adapter.currentLink().activeCodec == VideoCodec.H264 && drawn.jpeg == null
            if (isH264) {
                if (fixedEncoder != null) closeFixedEncoder()
                pixels?.releaseEncoder()
            } else if (asyncH264Encoder != null || h264Encoder != null || lastFrameGpuComposited) {
                closeH264Encoder()
                lastFrameGpuComposited = false
            }
            // Validate the live session even on a static frame. Never encode or transmit for a dump.
            jpegCapture.get()?.let { request ->
                if (worker === thread && jpegCapture.compareAndSet(request, null)) {
                    request.complete(if (fullOutput && !isH264) deliveredJpeg.snapshot(session) else null)
                }
            }
            pacing.bind(if (paced && !isH264) session else null)
            val requestedQuality = jpegQuality
            delivery.requestQuality(requestedQuality, now)
            val lightweight = !isH264 && fixedRate == 0 && paced && drawn.count == 0 && !wallpaper.hasVideo && load.tier == 0 &&
                jpegBudgetController.currentConsecutiveFailures() == 0
            val targetQuality = if (isH264) H264_QUALITY_SENTINEL else pacing.targetQuality(requestedQuality, lightweight)
            if (!isH264) jpegBudgetController.syncBaseQuality(targetQuality)
            val dynamicQuality = if (isH264) H264_QUALITY_SENTINEL else jpegBudgetController.currentEffectiveQuality()
            if (!isH264 && !busy && paced && confirmedStill && delivery.canReuseRefinement(session)) {
                val buffer = pixels
                if (buffer != null && buffer.encoder?.unchangedRefinement(window, buffer.priority) == true &&
                    delivery.reuse(session, deliveredJpeg.lastQuality)
                ) stats.skipped++
            }
            val stillTarget = if (!isH264 && lightweight && !busy && dynamicQuality == targetQuality &&
                deliveredJpeg.protectedBlocks >= 0 && pixels?.encoder?.canUseScratch == true
            ) pacing.stillTargetQuality(requestedQuality) else null
            val refineAt = delivery.refineAt(session, stillTarget)
            val refining = !isH264 && now >= refineAt && stillTarget != null
            val scheduleQuality = when {
                isH264 -> H264_QUALITY_SENTINEL
                refining -> checkNotNull(stillTarget)
                paced && requestedQuality == AUTO_JPEG_QUALITY ->
                    delivery.holdRefinedQuality(session, dynamicQuality)
                else -> dynamicQuality
            }
            var deliveredQuality = scheduleQuality
            var action = delivery.action(session, scheduleQuality, now)
            if (busy) {
                val ticket = submitted
                if (action != FrameSchedule.Action.FRAME ||
                    (ticket?.revision == delivery.revision && ticket.session == session &&
                        ticket.requestedQuality == requestedQuality)
                ) return Long.MAX_VALUE // completion unparks the compositor
            }

            if (action == FrameSchedule.Action.FRAME && drawn.jpeg == null) {
                val buffer = pixels ?: return now + 33L
                if (isH264) {
                    if (submittedH264Epoch == outputEpoch && submittedH264Revision == delivery.revision) {
                        return Long.MAX_VALUE
                    }
                    val useGlEncoder = fullOutput && pages != null && now >= memoryUntil &&
                        !thermalLimited && buffer.complete && glPipeline.surfaceEncoderAvailable
                    if (useGlEncoder) {
                        if (glPipeline.busy) {
                            if (stats.rendered) waitingForEncode = true
                            return Long.MAX_VALUE
                        }
                        if (asyncH264Encoder != null) {
                            synchronized(latestBitmapLock) {
                                pixels?.prepareWrite(preserve = false)
                                asyncH264Encoder?.close()
                                asyncH264Encoder = null
                            }
                        }
                        h264Encoder?.close()
                        h264Encoder = null
                        val encFps = if (fixedRate == 30) 30 else H264FrameEncoder.DEFAULT_FRAME_RATE
                        val encBitrate = if (encFps == 30) 8_000_000 else H264FrameEncoder.DEFAULT_BITRATE_BPS
                        val ticket = FrameTicket(
                            delivery.revision, outputEpoch, session, deliveredQuality, requestedQuality,
                            sample, checkNotNull(pages), page, false, drawn, lastAssetInvalidationSeq, lastSafety,
                            barEnabled, checkNotNull(lastBoundL31Prefs),
                            receiptFor(paced, false), 0, "H264-GL", false,
                            videoOnlyAt = if (videoOnlyDraw) now else -1L,
                        )
                        val uiNeedsUpload = gpuUiRevision != gpuUploadedUiRevision
                        val uiBmp = if (uiNeedsUpload) {
                            if (gpuUiUsesOverlayBitmap) renderer.videoOverlayBitmap else buffer.bitmap
                        } else null
                        val topBarNeedsUpload = gpuHasTopBar && gpuTopBarRevision != gpuUploadedTopBarRevision
                        val tbBmp = if (topBarNeedsUpload) gpuTopBarBitmap else null
                        val req = ClusterGlPipeline.FrameRequest(
                            tag = ticket,
                            session = session,
                            bitrateBps = encBitrate,
                            frameRate = encFps,
                            fullRange = activeFullRange,
                            useGpuWallpaper = gpuUseWallpaper,
                            uiBitmap = uiBmp,
                            uiOpaque = gpuUiOpaque,
                            hasUiTexture = gpuHasUi,
                            uiBorrowedFromLease = uiBmp != null && !gpuUiUsesOverlayBitmap,
                            topBarBitmap = tbBmp,
                            hasTopBar = gpuHasTopBar,
                            topBarHeight = SAFETY_OVERLAY_DIRTY_HEIGHT,
                            belowLayers = gpuBelowLayers,
                            aboveLayers = gpuAboveLayers,
                            previewSurface = null,
                        )
                        waitingForEncode = false
                        if (glPipeline.trySubmit(req)) {
                            if (uiBmp != null) gpuUploadedUiRevision = gpuUiRevision
                            if (tbBmp != null) gpuUploadedTopBarRevision = gpuTopBarRevision
                            submittedH264Epoch = outputEpoch
                            submittedH264Revision = delivery.revision
                            if (req.uiBorrowedFromLease) stats.borrowedFrames++
                            return Long.MAX_VALUE
                        } else if (!glPipeline.surfaceEncoderAvailable) {
                            // Immediate runtime fallback to ByteBuffer AsyncH264Encoder if EGL init failed.
                            if (lastFrameGpuComposited) {
                                lastMode = null
                                lastFrameGpuComposited = false
                                delivery.changed(now)
                                return now + MIN_DYNAMIC_INTERVAL_MS
                            }
                        } else {
                            if (stats.rendered) waitingForEncode = true
                            return Long.MAX_VALUE
                        }
                    }
                    if (asyncH264Encoder?.busy == true) {
                        if (stats.rendered) waitingForEncode = true
                        return Long.MAX_VALUE
                    }
                    if (fullOutput && pages != null && now >= memoryUntil && !thermalLimited && buffer.complete) {
                        h264Encoder?.close()
                        h264Encoder = null
                        val encFps = if (fixedRate == 30) 30 else H264FrameEncoder.DEFAULT_FRAME_RATE
                        val encBitrate = if (encFps == 30) 8_000_000 else H264FrameEncoder.DEFAULT_BITRATE_BPS
                        val jobs = try {
                            asyncH264Encoder ?: AsyncH264Encoder<FrameTicket>(
                                width = width,
                                height = height,
                                fullRange = activeFullRange,
                                wake = { LockSupport.unpark(thread) },
                                bitrateBps = encBitrate,
                                frameRate = encFps,
                            ).also { asyncH264Encoder = it }
                        } catch (_: OutOfMemoryError) {
                            trimRequested.set(1)
                            return now + MIN_DYNAMIC_INTERVAL_MS
                        }
                        val ticket = FrameTicket(
                            delivery.revision, outputEpoch, session, deliveredQuality, requestedQuality,
                            sample, pages, page, false, drawn, lastAssetInvalidationSeq, lastSafety,
                            barEnabled, checkNotNull(lastBoundL31Prefs),
                            receiptFor(paced, false), 0, "H264", false,
                            videoOnlyAt = if (videoOnlyDraw) now else -1L,
                        )
                        waitingForEncode = false
                        try {
                            if (jobs.trySubmit(ticket, buffer.bitmap, window, session)) {
                                submittedH264Epoch = outputEpoch
                                submittedH264Revision = delivery.revision
                                stats.borrowedFrames++
                            } else if (stats.rendered) {
                                waitingForEncode = true
                            }
                        } catch (_: OutOfMemoryError) {
                            trimRequested.set(1)
                            return now + MIN_DYNAMIC_INTERVAL_MS
                        }
                        return Long.MAX_VALUE
                    }
                    // Non-full-screen sync H.264 fallback: never overwrite pending P-frame.
                    if (writer?.hasPending == true || writer?.saturated == true) return Long.MAX_VALUE
                    val fallbackFps = if (fixedRate == 30) 30 else H264FrameEncoder.DEFAULT_FRAME_RATE
                    val h264 = h264Encoder ?: H264FrameEncoder(
                        fullRange = activeFullRange,
                        bitrateBps = if (fallbackFps == 30) 8_000_000 else H264FrameEncoder.DEFAULT_BITRATE_BPS,
                        frameRate = fallbackFps,
                    ).also { h264Encoder = it }
                    val encoded = h264.encode(buffer.bitmap, window, stats, session)
                    if (!encoded) {
                        stats.encodeFailures++
                        invalidateOutput()
                        nextRetryAllowedMs = SystemClock.elapsedRealtime() + RETRY_BACKOFF_MS
                        return nextRetryAllowedMs
                    }
                    if (!sourceValid(window, active)) {
                        h264.requestKeyFrame()
                        invalidateOutput()
                        return SystemClock.elapsedRealtime() + 100L
                    }
                } else {
                    val encoder =
                        buffer.encoder ?: FrameEncoder(buffer.bitmap, activeFullRange).also { buffer.encoder = it }
                    val allowed = encoder.restartAvailable && adapter.mayEncodeRestart(sample)
                    val probe = adapter.currentLink().restartSupport == RestartSupport.UNKNOWN
                    val maxJpegBytesExclusive = resolveMaxJpegBytesExclusive(window.mode, caps)
                    // Never let a synchronous capability probe overtake a still-running full JPEG.
                    if (fixedEncoder?.busy == true) {
                        if (stats.rendered) waitingForEncode = true
                        return Long.MAX_VALUE
                    }
                    if (fixedRate != 0 && fullOutput && pages != null &&
                        !(probe && allowed && buffer.priority.mask == null) &&
                        now >= memoryUntil && !thermalLimited && buffer.complete
                    ) {
                        val jobs = try {
                            fixedEncoder ?: FixedFrameEncoder<FrameTicket>(width, height, activeFullRange) {
                                LockSupport.unpark(thread)
                            }.also { fixedEncoder = it }
                        } catch (_: OutOfMemoryError) {
                            // Return to the ordinary path on the next tick, allowing memory to recover.
                            trimRequested.set(1)
                            return now + MIN_DYNAMIC_INTERVAL_MS
                        }
                        val ticket = FrameTicket(
                            delivery.revision, outputEpoch, session, scheduleQuality, requestedQuality,
                            sample, pages, page, false, drawn, lastAssetInvalidationSeq, lastSafety,
                            barEnabled, checkNotNull(lastBoundL31Prefs),
                            receiptFor(paced, false), 0, "NONE", false,
                            videoOnlyAt = if (videoOnlyDraw) now else -1L,
                        )
                        waitingForEncode = false
                        try {
                            jobs.submit(ticket, buffer.bitmap, buffer.priority, window, targetQuality,
                                maxJpegBytesExclusive, jpegBudgetController, frameStartNs)
                            stats.borrowedFrames++
                        } catch (_: OutOfMemoryError) {
                            trimRequested.set(1)
                            return now + MIN_DYNAMIC_INTERVAL_MS
                        }
                        return Long.MAX_VALUE
                    }
                    if (refining) {
                        // Optional work must never lower the dynamic budget or undo
                        // lamp protection. Even an oversize refinement is one-shot.
                        delivery.attemptedRefinement()
                        val ok = try {
                            encoder.encode(window, scheduleQuality, stats, false, false,
                                buffer.priority, minOf(maxJpegBytesExclusive, ReceiverPacing.MAX_DETAIL_BYTES + 1),
                                refinement = true)
                        } catch (_: RuntimeException) { false }
                        if (!ok || encoder.protectedBlocks < 0) return delivery.pingAt
                    } else {
                        var convertFailed = false
                        val encodeOutcome =
                            jpegBudgetController.encodeWithLength(
                                targetQuality = targetQuality,
                                elapsedMsProvider = { (System.nanoTime() - frameStartNs) / 1_000_000L },
                                maxBytesExclusive = maxJpegBytesExclusive,
                                encodeOnce = { q ->
                                    val encoded = encoder.encode(window, q, stats, allowed, probe,
                                        buffer.priority, maxJpegBytesExclusive)
                                    if (encoded) {
                                        convertFailed = false
                                        encoder.length
                                    } else {
                                        convertFailed = encoder.overBudgetBytes == 0
                                        if (convertFailed) -1 else encoder.overBudgetBytes
                                    }
                                },
                            )
                        if (encodeOutcome.retried) stats.retries++
                        if (!encodeOutcome.ok) {
                            stats.encodeFailures++
                            if (convertFailed) {
                                // A conversion failure may leave only part of the RGBA surface valid.
                                lastMode = null
                            }
                            invalidateOutput()
                            nextRetryAllowedMs = SystemClock.elapsedRealtime() + RETRY_BACKOFF_MS
                            return nextRetryAllowedMs
                        }
                        deliveredQuality = encodeOutcome.qualityUsed
                        if (encoder.protectedBlocks < 0) jpegBudgetController.priorityOverflow(deliveredQuality)
                    }
                    if (!sourceValid(window, active)) {
                        invalidateOutput()
                        return SystemClock.elapsedRealtime() + 100L
                    }
                    // Compare only with a completed write, never with a speculative encode.
                    val identical = !busy && fullOutput &&
                        deliveredJpeg.matches(session, deliveredQuality, encoder.bytes, encoder.length)
                    if (identical && delivery.reuse(session, deliveredQuality)) {
                        stats.skipped++
                        action = delivery.action(session, deliveredQuality, SystemClock.elapsedRealtime())
                    }
                }
            }

            // 编码后二次防 TOCTOU + 发帧前复核安全纪元门禁
            val simBlockedBeforeSend =
                frameNavSnapshot.isSimulation &&
                    !allowSimulationNavOnCluster &&
                    adapter.currentLink().port10010Connected
            if (simBlockedBeforeSend) {
                if (isH264) h264Encoder?.requestKeyFrame()
                invalidateOutput()
                wake()
                return SystemClock.elapsedRealtime() + MIN_DYNAMIC_INTERVAL_MS
            }

            if (action != FrameSchedule.Action.WAIT && window.mode == ClusterOutputMode.FULL_THEME &&
                !CriticalFrames.current(sample, adapter.currentSample(), caps, active)
            ) {
                if (isH264 && action == FrameSchedule.Action.FRAME) h264Encoder?.requestKeyFrame()
                return resample()
            }
            if (action == FrameSchedule.Action.FRAME && fullOutput && pages != null) {
                if (isH264) {
                    val h264 = checkNotNull(h264Encoder)
                    val receipt = receiptFor(paced, false)
                    val ticket = FrameTicket(
                        delivery.revision, outputEpoch, session, deliveredQuality, requestedQuality, sample, pages,
                        page, false, drawn, lastAssetInvalidationSeq, lastSafety, barEnabled,
                        checkNotNull(lastBoundL31Prefs),
                        receipt,
                        0, h264.backend, false,
                    )
                    return offerFrame(ticket, h264.bytes, h264.length, busy)
                }
                val encoder = checkNotNull(pixels?.encoder)
                // Paced probes already serialize through ACK, including the initial parked F510S probe.
                val probe = encoder.restart && adapter.currentLink().restartSupport != RestartSupport.ACCEPTED
                if (paced || !probe) {
                    val receipt = receiptFor(paced, refining || probe)
                    val ticket = FrameTicket(
                        delivery.revision, outputEpoch, session, deliveredQuality, requestedQuality, sample, pages,
                        page, encoder.restart, drawn, lastAssetInvalidationSeq, lastSafety, barEnabled,
                        checkNotNull(lastBoundL31Prefs),
                        receipt,
                        encoder.protectedBlocks, encoder.backend, refining,
                    )
                    return offerFrame(ticket, encoder.bytes, encoder.length, busy)
                }
                if (busy) return now + MIN_DYNAMIC_INTERVAL_MS
            }
            val ok =
                when (action) {
                    FrameSchedule.Action.WAIT -> return minOf(delivery.pingAt, delivery.refineAt(session, stillTarget))
                    FrameSchedule.Action.PING ->
                        adapter.keepAlive(session, sample).also { if (it) stats.pings++ }
                    FrameSchedule.Action.FRAME -> sendFrame(window, sample, active, session, isH264)
                }
            if (!ok) {
                if (isH264 && action == FrameSchedule.Action.FRAME) h264Encoder?.requestKeyFrame()
                if (window.mode == ClusterOutputMode.FULL_THEME &&
                    !CriticalFrames.current(sample, adapter.currentSample(), caps, active)
                ) return resample()
                invalidateOutput()
                nextRetryAllowedMs = SystemClock.elapsedRealtime() + RETRY_BACKOFF_MS
                return nextRetryAllowedMs
            }
            nextRetryAllowedMs = 0L
            if (action == FrameSchedule.Action.FRAME) {
                if (isH264) {
                    confirmedBackend = h264Encoder?.backend ?: "H264"
                    confirmedStill = false
                    deliveredJpeg.clear()
                } else {
                    val encoder = pixels?.encoder
                    confirmedBackend = if (drawn.jpeg != null) "DIRECT" else encoder?.backend ?: "NONE"
                    confirmedStill = false
                    if (window.mode == ClusterOutputMode.FULL_THEME && drawn.jpeg == null && encoder != null && !encoder.restart)
                        deliveredJpeg.record(session, deliveredQuality, encoder.bytes, encoder.length, encoder.protectedBlocks)
                    else deliveredJpeg.clear()
                }
            }
            delivery.delivered(session, deliveredQuality, SystemClock.elapsedRealtime())
            return delivery.pingAt
        }

        private fun resample(): Long {
            // A burst of changes must not make us spin or associate new telemetry with stale pixels.
            invalidateOutput()
            stats.replaced++
            nextFrame = earliestFrame
            return maxOf(earliestFrame, SystemClock.elapsedRealtime())
        }

        private fun sendFrame(
            window: VideoWindow,
            sample: VehicleSample,
            active: ThemePackage?,
            session: Int,
            isH264: Boolean = false,
        ): Boolean {
            val start = System.nanoTime()
            drawn.jpeg?.let { packet ->
                if (!sourceValid(window, active)) return false
                directSession = session
                directOwner = drawn.token
                val ok = adapter.sendVideoFrame(session, sample, packet, wantAck = true)
                stats.write(System.nanoTime() - start, ok)
                return ok
            }
            if (!sourceValid(window, active)) return false
            val ok = if (isH264) {
                val h264 = checkNotNull(h264Encoder)
                adapter.sendVideoFrame(
                    session,
                    sample,
                    h264.bytes,
                    wantAck = sentFrames.getAndIncrement() % 90L == 0L,
                    length = h264.length,
                    restart = false,
                )
            } else {
                val encoder = checkNotNull(pixels?.encoder)
                adapter.sendVideoFrame(
                    session,
                    sample,
                    encoder.bytes,
                    wantAck = sentFrames.getAndIncrement() % 90L == 0L,
                    length = encoder.length,
                    restart = encoder.restart,
                )
            }
            stats.write(System.nanoTime() - start, ok)
            return ok
        }
    }

    internal data class ScheduleDecision(
        val keepaliveDue: Boolean,
        val mustRender: Boolean,
        val idleSleepMs: Long,
    )

    companion object {
        const val AUTO_JPEG_QUALITY = 0
        private const val H264_QUALITY_SENTINEL = 100
        const val DEFAULT_SHOW_SAFETY_OVERLAY = false
        const val MIN_DYNAMIC_FPS = 30
        const val DEFAULT_DYNAMIC_FPS = MIN_DYNAMIC_FPS
        const val DEFAULT_DRAW_FPS = 30
        const val MAX_DYNAMIC_FPS = 60
        internal const val MIN_DYNAMIC_INTERVAL_MS = 1000L / MAX_DYNAMIC_FPS
        private const val SAFETY_OVERLAY_DIRTY_HEIGHT = F510sSafetyOverlayRenderer.BODY_TOP
        const val L31_DYNAMIC_TICK_INTERVAL_MS = 250L

        internal fun l31TickIntervalMs(musicMs: Long, outputMs: Long, scrolling: Boolean): Long {
            val standard = maxOf(L31_DYNAMIC_TICK_INTERVAL_MS, musicMs)
            return if (scrolling && musicMs <= L31_DYNAMIC_TICK_INTERVAL_MS)
                maxOf(100L, outputMs).coerceAtMost(standard) else standard
        }

        const val MUSIC_SIGNAL_POLL_MS = 200L
        const val MEDIA_AMBIENT_TICK_MS = 100L
        const val NAV_ROAD_TICK_INTERVAL_MS = MIN_DYNAMIC_INTERVAL_MS
        const val NAV_ROAD_DEGRADED_INTERVAL_MS = 125L
        const val NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE = 384_000
        const val STATIC_KEEPALIVE_MS = 1000L
        const val RETRY_BACKOFF_MS = 250L
        private const val IDLE_SLEEP_CAP_MS = 40L
        const val PREVIEW_MIN_INTERVAL_MS = 80L
        const val PREVIEW_FULL_MIN_INTERVAL_MS = 140L

        internal fun formalVisualPrefs(prefs: L31VisualPrefs): L31VisualPrefs =
            if (prefs.inspectAll45Lamps) prefs.copy(inspectAll45Lamps = false) else prefs

        internal fun localLampPreviewKey(
            enabled: Boolean,
            mode: ClusterOutputMode,
            caps: ClusterThemeCapabilities,
            state: StandardVehicleState,
            iconProviderHash: Int,
            nowMs: Long,
            hasDeclarativeBar: Boolean = false,
        ): LocalLampPreviewKey? {
            if (!enabled) return null
            val useThemeLayout = mode == ClusterOutputMode.FULL_THEME &&
                (caps.usesL31SafetyTopBar || hasDeclarativeBar)
            return LocalLampPreviewKey(
                topBar = buildSafetyTopBarKey(state, showAllIcons = true, iconProviderHash = iconProviderHash),
                useThemeLayout = useThemeLayout,
                // An invalid working state and a switched-off cruise icon are both blank on the real frame.
                showCruiseExample = useThemeLayout && caps.usesL31SafetyTopBar && caps.usesNavProtocol &&
                    NavDriverAssist.canShowLocalExample(state),
                nextBlinkMs = F510sSafetyOverlayRenderer.nextBlinkDeadlineMs(state, nowMs),
            )
        }

        /** 构建声明式主题 45 灯安全顶栏输入指纹，屏蔽无关车速/电量/导航字段。 */
        internal fun buildSafetyTopBarKey(
            state: StandardVehicleState,
            showAllIcons: Boolean,
            iconProviderHash: Int = 0,
            prefs: L31VisualPrefs = L31VisualPrefs(),
            dateText: String = "",
            lampsOnly: Boolean = false,
        ): SafetyTopBarKey =
            SafetyTopBarKey(
                showAllIconsPreview = showAllIcons,
                driveLabel = L31AuroraWingLogic.driveLabel(state),
                dateText = dateText,
                day = if (prefs.followVehicleDayNight) !state.themeDark else prefs.manualDayMode,
                colorTone = prefs.colorTone,
                lampsOnly = lampsOnly,
                gear = state.gear,
                gearValid = state.gearValid,
                clockText = state.clockText,
                lampWord1 = state.lampWord1,
                lampWord2 = state.lampWord2,
                activeLamps = state.activeLamps,
                autoHighBeamMode = state.autoHighBeamMode,
                hdcState = state.hdcState,
                adasCollisionState = state.adasCollisionState,
                brakeRedActive = state.brakeRedActive,
                brakeYellowActive = state.brakeYellowActive,
                unknownLampState = state.unknownLampState,
                iconProviderHash = iconProviderHash,
            )

        /**
         * 声明式主题安全顶栏重绘判定：
         * - showSafetyOverlay == false 时恒不重绘；
         * - showSafetyOverlay == true 时，仅在全帧、顶栏输入/脏区变更或非 scratch 路径重绘，保留 scratch 增量收益。
         */
        internal fun shouldRedrawDeclarativeSafetyTopBar(
            showSafetyOverlay: Boolean,
            damageFull: Boolean,
            safetyTopBarDirty: Boolean,
            scratch: Boolean,
        ): Boolean = showSafetyOverlay && (damageFull || safetyTopBarDirty || !scratch)

        /** 预览帧最小节流间隔：半分辨率 80ms (~12.5fps)，全分辨率 140ms (~7fps)。 */
        internal fun previewMinIntervalMs(fullResolution: Boolean): Long =
            if (fullResolution) PREVIEW_FULL_MIN_INTERVAL_MS else PREVIEW_MIN_INTERVAL_MS

        /** 计算预览目标尺寸，半分辨率至少保持 1×1。 */
        internal fun resolvePreviewDimensions(
            sourceWidth: Int,
            sourceHeight: Int,
            fullResolution: Boolean,
        ): Pair<Int, Int> =
            if (fullResolution) {
                sourceWidth to sourceHeight
            } else {
                (sourceWidth / 2).coerceAtLeast(1) to (sourceHeight / 2).coerceAtLeast(1)
            }

        private fun hasDemoSource(snapshot: ClusterNavSnapshot): Boolean =
            snapshot.isDemo ||
                snapshot.guide?.source == NavChannelSource.DEMO ||
                snapshot.lanes?.source == NavChannelSource.DEMO ||
                snapshot.trafficLight?.source == NavChannelSource.DEMO ||
                snapshot.camera?.source == NavChannelSource.DEMO ||
                snapshot.safetyAlert?.source == NavChannelSource.DEMO ||
                snapshot.tmc?.source == NavChannelSource.DEMO ||
                snapshot.location?.source == NavChannelSource.DEMO ||
                snapshot.maneuverVector?.source == NavChannelSource.DEMO ||
                snapshot.routeOverview?.source == NavChannelSource.DEMO

        private fun computeSafetyAlertHash(alert: NavSafetyAlertData?, nowMs: Long): Int {
            if (alert == null || !alert.isValidAt(nowMs)) return 0
            var hash = 17
            hash = 31 * hash + 1
            hash = 31 * hash + alert.facilityType
            hash = 31 * hash + alert.distanceMeters
            hash = 31 * hash + alert.limitSpeed
            return hash
        }

        private fun computeTrafficLightItemsHash(light: NavTrafficLightData?, nowMs: Long): Int {
            if (light == null || light.isExpiredAt(nowMs)) return 0
            val items = light.items
            if (items.isEmpty()) return if (light.isUntimedGreenActive(nowMs)) 31 + light.dir else 0
            var hash = 0
            var activeCount = 0
            for (i in 0 until items.size) {
                val item = items[i]
                val rem = light.itemRemainingSec(item, nowMs)
                if (item.status == 3 || rem > 0 || light.isUntimedGreenActive(nowMs, item)) {
                    if (activeCount == 0) hash = 17
                    hash = 31 * hash + item.dir
                    hash = 31 * hash + item.status
                    hash = 31 * hash + rem
                    hash = 31 * hash + item.waitRound
                    activeCount++
                }
            }
            return if (activeCount == 0) 0 else 31 * hash + activeCount
        }

        /**
         * 过滤正式合成链导航快照：
         * - 非导航主题或空输入 -> EMPTY
         * - isDemo 或任一子域 source==DEMO -> 一律替换为 EMPTY（绝对禁止演示数据上车）
         * - isSimulation 且已连 10010 且未显式放行 -> EMPTY（仅离线本地预览透传）
         */
        internal fun filterFormalNavSnapshot(
            raw: ClusterNavSnapshot?,
            usesNavProtocol: Boolean,
            port10010Connected: Boolean,
            allowSimulationNavOnCluster: Boolean,
        ): ClusterNavSnapshot {
            if (!usesNavProtocol || raw == null) return ClusterNavSnapshot.EMPTY
            if (hasDemoSource(raw)) return ClusterNavSnapshot.EMPTY
            if (raw.isSimulation && port10010Connected && !allowSimulationNavOnCluster) {
                return ClusterNavSnapshot.EMPTY
            }
            return raw
        }

        /** 按主题能力构建可见指纹，严格隔离非导航/非飞屏主题字段并剔除诊断计数与收包时间戳。 */
        // Four XG10 channels, each derived from one byte. Signed temperatures and
        // scaled pressures fit in 16 bits. A polynomial array hash can hide a warning.
        private fun IntArray.wheelValues(): Long {
            var result = 0L
            for (i in 0..3) result = (result shl 16) or (getOrElse(i) { 0 }.toLong() and 0xffffL)
            return result
        }

        internal fun buildVisibleFingerprint(
            themeId: String,
            themeIdentityHash: Int,
            caps: ClusterThemeCapabilities,
            mode: ClusterOutputMode,
            showAllIconsPreview: Boolean,
            showSlotGuides: Boolean,
            hudThreshold: Int,
            jpegQuality: Int,
            state: StandardVehicleState,
            animDone: Boolean,
            allowDisp: Boolean,
            screenWidth: Int,
            screenHeight: Int,
            musicStateVersion: Long,
            l31Prefs: L31VisualPrefs,
            navSnapshot: ClusterNavSnapshot,
            nowMs: Long,
        ): VisibleFingerprint {
            val useNav = caps.usesNavProtocol
            val navCarModelId = if (useNav) state.modelId else ""
            val assist = if (mode == ClusterOutputMode.FULL_THEME) navAssist(caps, state) else null
            val speedStyle = NavDriverAssist.visibleStyle(assist)
            val roadMessages = mode == ClusterOutputMode.FULL_THEME && caps.usesRoadMessages
            val roadAssist = if (roadMessages) NavAssistDisplay.resolve(state) else NavAssistDisplay.NONE
            return VisibleFingerprint(
                themeId = themeId,
                themeIdentityHash = themeIdentityHash,
                mode = mode,
                showAllIconsPreview = showAllIconsPreview,
                showSlotGuides = showSlotGuides,
                hudThreshold = hudThreshold,
                jpegQuality = jpegQuality,
                speedKmh = state.speedKmh,
                powerKw = state.powerKw,
                powerPct = state.powerPct,
                soc = state.soc,
                evRangeKm = state.evRangeKm,
                fuelRangeKm = state.fuelRangeKm,
                fuelBars = state.fuelBars,
                hybridMode = if (caps.usesL31SafetyTopBar) state.hybridMode else 0,
                fuelIndicator = if (caps.usesL31SafetyTopBar) state.fuelIndicator else 0,
                odoKm = state.odoKm,
                tripTenths = (state.tripKm * 10.0).roundToLong(),
                hevOdoKm = state.hevOdoKm,
                gear = state.gear,
                gearValid = state.gearValid,
                driveMode = state.driveMode,
                powertrain = state.powertrain,
                themeDark = state.themeDark,
                curPage = state.curPage,
                clockText = state.clockText,
                faultPopupId = state.faultPopupId,
                adasPopupId = state.adasPopupId,
                lampWord1 = state.lampWord1,
                lampWord2 = state.lampWord2,
                activeLamps = state.activeLamps,
                autoHighBeamMode = state.autoHighBeamMode,
                hdcState = state.hdcState,
                adasCollisionState = state.adasCollisionState,
                brakeRedActive = state.brakeRedActive,
                brakeYellowActive = state.brakeYellowActive,
                unknownLampState = state.unknownLampState,
                tireKpaValues = state.tireKpa.wheelValues(),
                tireTempValues = state.tireTempC.wheelValues(),
                tireAlertValues = state.tireAlert.wheelValues(),
                panelAlerts = L31AuroraWingLogic.panelAlerts(state),
                tireReadingsUnavailable = state.tirePageUnavailable || state.vehicleFresh == false,
                yunhaiBatteryLow = if (state.modelId == "F410S")
                    state.vehicleFresh != false && state.hasLamp("soc_low") else null,
                animDone = animDone,
                allowDisp = allowDisp,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                musicStateVersion = if (caps.supportsL31VisualPrefs) musicStateVersion else 0L,
                l31VisualPrefs = if (caps.supportsL31VisualPrefs) l31Prefs else L31VisualPrefs(),
                navVisibleVersion = if (useNav) navSnapshot.visibleVersion else 0L,
                navLightRemainingSec = if (useNav) navSnapshot.effectiveLightRemainingSec(nowMs) else 0,
                navSafetyAlertHash = if (useNav) computeSafetyAlertHash(navSnapshot.safetyAlert, nowMs) else 0,
                navTrafficLightItemsHash =
                    if (useNav) computeTrafficLightItemsHash(navSnapshot.trafficLight, nowMs) else 0,
                navCarModelId = navCarModelId,
                navChargingFallbackId = if (roadMessages) NavRoadMessages.chargingFallbackId(state) else 0,
                driveLabel = if (caps.usesL31SafetyTopBar) L31AuroraWingLogic.driveLabel(state) else "",
                navCarBodyWord = NavCarSignals.visibleWord(navCarModelId, state.carBodyWord),
                navParkingRadarWord = if (roadMessages)
                    NavParkingRadar.visibleWord(state, navSnapshot, nowMs, roadAssist) else 0L,
                navAssistDisplay = roadAssist,
                navWorkingIndicator = NavDriverAssist.visibleIndicator(assist),
                navSetSpeedStyle = speedStyle,
                navSetSpeedKmh = if (speedStyle != 0) assist?.setSpeedKmh else null,
            )
        }

        private fun navAssist(caps: ClusterThemeCapabilities, state: StandardVehicleState): DriverAssistState? =
            if (caps.usesNavProtocol && DriverAssistState.supports(state.modelId)) state.driverAssist else null

        /** 共用单调时钟，停车、高德待机时也能按最早截止时间刷新，不增加轮询线程。 */
        internal fun nextProceduralBlinkDeadlineMs(
            caps: ClusterThemeCapabilities,
            state: StandardVehicleState,
            nowMs: Long,
            display: NavAssistDisplay = if (caps.usesRoadMessages) NavAssistDisplay.resolve(state) else NavAssistDisplay.NONE,
        ): Long? {
            val safety = F510sSafetyOverlayRenderer.nextBlinkDeadlineMs(state, nowMs)
            val cruise = NavDriverAssist.nextBlinkDeadlineMs(navAssist(caps, state), nowMs)
            val assist = display.nextBlinkDeadlineMs(nowMs)
            val first = minOf(safety ?: Long.MAX_VALUE, cruise ?: Long.MAX_VALUE, assist ?: Long.MAX_VALUE)
            return first.takeUnless { it == Long.MAX_VALUE }
        }

        /** 仅导航主题的有限截止点需要唤醒，最短延迟跟随合成器的最小帧间隔。 */
        internal fun computeNavDeadlineDelayMs(
            usesNavProtocol: Boolean,
            nextVisualDeadlineElapsedMs: Long,
            nowMs: Long,
        ): Long? {
            if (!usesNavProtocol || nextVisualDeadlineElapsedMs == Long.MAX_VALUE) return null
            return (nextVisualDeadlineElapsedMs - nowMs).coerceAtLeast(MIN_DYNAMIC_INTERVAL_MS)
        }

        /** 判定是否处于 10010 发送失败退避窗口内（纯本地离线预览不视作发送退避）。 */
        internal fun isInSendBackoff(
            canAttemptSend: Boolean,
            nowMs: Long,
            nextRetryAllowedMs: Long,
        ): Boolean = canAttemptSend && nowMs < nextRetryAllowedMs

        /** 判定是否允许导航道路节拍驱动合成唤醒。 */
        internal fun isNavRoadTickActive(
            mode: ClusterOutputMode,
            caps: ClusterThemeCapabilities,
            roadAnimationActive: Boolean,
            hasOutputConsumer: Boolean,
            inBackoff: Boolean,
            vehicleRoadActive: Boolean = false,
        ): Boolean =
            mode == ClusterOutputMode.FULL_THEME &&
                (vehicleRoadActive || caps.usesNavProtocol && roadAnimationActive) &&
                hasOutputConsumer &&
                !inBackoff

        /** 道路常态跟随实际输出上限，降档时最多 8 fps。合成器统一处理毫秒取整。 */
        internal fun resolveNavRoadTickIntervalMs(
            targetFps: Int,
            degraded: Boolean,
        ): Long {
            val globalIntervalMs =
                (1000L / targetFps.coerceIn(5, MAX_DYNAMIC_FPS)).coerceAtLeast(MIN_DYNAMIC_INTERVAL_MS)
            val roadBaseIntervalMs = if (degraded) NAV_ROAD_DEGRADED_INTERVAL_MS else NAV_ROAD_TICK_INTERVAL_MS
            return maxOf(roadBaseIntervalMs, globalIntervalMs)
        }

        /** 按周期递推下一次道路节拍截止点；发生延误时直接跳过过期周期不补帧。 */
        internal fun advanceNavRoadTickDeadline(
            previousDeadlineMs: Long,
            nowMs: Long,
            intervalMs: Long,
        ): Long {
            val safeInterval = intervalMs.coerceAtLeast(1L)
            if (previousDeadlineMs <= 0L) return nowMs + safeInterval
            if (nowMs < previousDeadlineMs) return previousDeadlineMs
            val missedSteps = (nowMs - previousDeadlineMs) / safeInterval + 1L
            return previousDeadlineMs + missedSteps * safeInterval
        }

        /** 计算距下一次导航道路节拍的休眠延迟；非活跃或未初始化时返回 null。 */
        internal fun computeNavRoadDelayMs(
            navRoadActive: Boolean,
            nextNavRoadTickMs: Long,
            nowMs: Long,
        ): Long? {
            if (!navRoadActive || nextNavRoadTickMs <= 0L) return null
            return (nextNavRoadTickMs - nowMs).coerceAtLeast(1L)
        }

        /** 导航矢量主题推流施加 384,000 独占字节上限（最大 383,999B），其他主题维持既有协议上限。 */
        internal fun resolveMaxJpegBytesExclusive(
            mode: ClusterOutputMode,
            caps: ClusterThemeCapabilities,
        ): Int =
            if (mode == ClusterOutputMode.FULL_THEME && caps.usesNavProtocol) {
                NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE
            } else {
                JpegBudgetController.DEFAULT_MAX_BYTES_EXCLUSIVE
            }

        /**
         * 评估按需渲染、保活与失败退避调度，避免在等待重试时空转。
         * 且退避期间严禁被道路节拍提前唤醒绕过。
         */
        internal fun evaluateRenderSchedule(
            nowMs: Long,
            hasPreviousFrame: Boolean,
            canAttemptSend: Boolean,
            samplePresenceChanged: Boolean,
            blinkDue: Boolean,
            fingerprintChanged: Boolean,
            motionActive: Boolean,
            lastSendMs: Long,
            nextRetryAllowedMs: Long,
            staticKeepaliveMs: Long = STATIC_KEEPALIVE_MS,
            idleSleepCapMs: Long = IDLE_SLEEP_CAP_MS,
            l31TickDue: Boolean = false,
            navDeadlineDue: Boolean = false,
            navDeadlineDelayMs: Long? = null,
            navRoadTickDue: Boolean = false,
            navRoadDelayMs: Long? = null,
        ): ScheduleDecision {
            val retryAllowed = nowMs >= nextRetryAllowedMs
            val inBackoff = isInSendBackoff(canAttemptSend, nowMs, nextRetryAllowedMs)
            val keepaliveDue =
                canAttemptSend &&
                    ((lastSendMs > 0L && (nowMs - lastSendMs) >= staticKeepaliveMs) ||
                        (lastSendMs == 0L && retryAllowed))
            val effectiveNavRoadTickDue = navRoadTickDue && !inBackoff
            val mustRender =
                !hasPreviousFrame ||
                    samplePresenceChanged ||
                    blinkDue ||
                    fingerprintChanged ||
                    motionActive ||
                    l31TickDue ||
                    navDeadlineDue ||
                    effectiveNavRoadTickDue ||
                    keepaliveDue
            val untilWake =
                if (canAttemptSend) {
                    if (lastSendMs > 0L) (lastSendMs + staticKeepaliveMs - nowMs).coerceAtLeast(1L)
                    else (nextRetryAllowedMs - nowMs).coerceAtLeast(1L)
                } else {
                    idleSleepCapMs
                }
            val navWakeDelay = navDeadlineDelayMs ?: Long.MAX_VALUE
            val navRoadWakeDelay =
                if (inBackoff) {
                    Long.MAX_VALUE
                } else {
                    navRoadDelayMs?.coerceAtLeast(1L) ?: Long.MAX_VALUE
                }
            return ScheduleDecision(
                keepaliveDue = keepaliveDue,
                mustRender = mustRender,
                idleSleepMs = minOf(idleSleepCapMs, untilWake, navWakeDelay, navRoadWakeDelay),
            )
        }
    }
}
