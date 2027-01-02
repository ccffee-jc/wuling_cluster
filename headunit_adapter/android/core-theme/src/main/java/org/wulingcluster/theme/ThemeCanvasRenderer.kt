package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.resolveThemeCapabilities
import android.util.LruCache
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 声明式资产主题渲染器：
 * - 支持加载主题目录中的真实原厂 PNG 资产（黑/白双模式）与 TTF 字体
 * - 支持将渲染拆分为「底层仪表（topSafety=false）」与「安全置顶层（topSafety=true）」，以便外部视频夹层合成
 * - 内置车速/功率平滑插值，保证 30fps 丝滑无抖动
 */
class ThemeCanvasRenderer {

    // A renderer belongs to a single worker or editor. Never recycle bitmaps still in display lists.
    private val bitmapCache = object : LruCache<String,Bitmap>(
        (Runtime.getRuntime().maxMemory()/8).coerceIn(8L shl 20, 32L shl 20).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val fontCache = mutableMapOf<String, Typeface>()
    private val lampFaces = mutableMapOf<String, Typeface>()
    private val colors = mutableMapOf<String, Int>()
    private val textRuns = mutableMapOf<String, TextRun>()
    private val footprints = mutableMapOf<String, Rect>()
    private class TextRun {
        val ink = Rect()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        var initialized = false
        var baselineSize = -1f
        // Compare the unabridged signal on subsequent frames, even for a truncated label.
        var sourceText = ""
        var text = ""
        var advance = 0f
        var style: ThemeWidget? = null
        var colorActive = false
        var x = 0f
        var y = 0f
    }

    private var live: LiveScene? = null
    private val components = ComponentRenderer()
    private val shapes = ShapeRenderer()
    private val shadowPainter = WidgetShadowPainter()
    private val shadowTextPaint = Paint()
    private val imageCorners = Path()
    private val signBounds = Rect()
    private val signStyle by lazy { F510sNavVisualStyle() }
    private val previewPlayers = HashMap<String, EffectPlayer>()
    private var previewScene: Scene? = null
    private var previewTime = 0L
    private val wallpapers = WallpaperLayers()
    private val videoDecor = VideoDecorCache()

    /** Explicit editor preview only. Ordinary exports and thumbnails always use the poster. */
    fun setWallpaperPreview(style: WallpaperStyle?, bitmap: Bitmap?) = wallpapers.setPreview(style, bitmap)

    private var backdrop: Bitmap? = null
    private var staging: Bitmap? = null
    private var stagingCanvas: Canvas? = null
    private var videoOverlay: VideoOverlay? = null
    val videoOverlayBitmap: Bitmap?
        get() = videoOverlay?.bitmap
    private var overlayAllocationFailed = false
    enum class OverlayPass { OFF, REBUILD, PATCH, REUSE }
    var lastOverlayPass = OverlayPass.OFF
        private set
    var lastOverlayUpdateNs = 0L
        private set
    private val normalPatch = ArrayList<ThemeWidget>()
    private val safetyPatch = ArrayList<ThemeWidget>()
    private val bakedOnce = HashSet<String>()
    private var darkMode: Boolean? = null
    private val targetSizes = HashMap<String, ImageTarget>()
    private var livePaths: Map<String, File> = emptyMap()

    private var smoothSpeed = 0f
    private var smoothPower = 0f
    private var legacyFrameMs = Long.MIN_VALUE
    private var legacyNeedsMotion = false
    @Volatile private var iconProvider: ClusterIconProvider? = null
    @Volatile var showAllIconsPreview: Boolean = true
    private val l31Renderer = L31AuroraWingRenderer()
    @Volatile private var l31VisualPrefs: L31VisualPrefs = L31VisualPrefs()
    @Volatile private var l31MusicDataSource: L31MusicDataSource? = null
    @Volatile private var lastRenderKind: ActiveRenderKind = ActiveRenderKind.LEGACY
    @Volatile private var lastNavVectorMode: Boolean = false
    @Volatile private var lastSafetyState: StandardVehicleState? = null
    @Volatile private var lastSafetyElapsedMs: Long = Long.MIN_VALUE
    @Volatile private var lastFixedDateText: String? = null

    internal enum class ActiveRenderKind {
        LEGACY,
        L31,
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groundShadow = CarGroundShadow()
    private val partPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // 动态媒体背景/封面：按封面来源与版本缓存；切歌时重算，播放期间只做低帧率光晕漂移。
    private var ambientSource: Bitmap? = null
    private var ambientRevision: Long = -1L
    private var ambientBitmap: Bitmap? = null
    private var mediaAnimClockMs = 0L
    private var mediaAnimLastMs = 0L
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val screenXfer = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    private val scratchRect = RectF()

    fun setIconProvider(provider: ClusterIconProvider?) {
        iconProvider = provider
    }

    /** 供合成引擎判断当前活动渲染器插值是否仍在收敛中，收敛后即可降频进入 1fps 静态保活。 */
    fun isSmoothingActive(): Boolean = resolveSmoothingActive(
        activeKind = lastRenderKind,
        legacySmoothing = { legacyNeedsMotion },
        l31Smoothing = { l31Renderer.isSmoothingActive() },
    )

    fun l31MotionRegion(): Int = l31Renderer.motionRegion()

    private fun switchRenderKindIfNeeded(nextKind: ActiveRenderKind, nextNavVector: Boolean = false) {
        val prevKind = lastRenderKind
        val prevNavVector = lastNavVectorMode
        if (prevKind == nextKind && prevNavVector == nextNavVector) return
        l31Renderer.resetMotionState()
        if (nextKind == ActiveRenderKind.LEGACY) {
            legacyFrameMs = Long.MIN_VALUE
            legacyNeedsMotion = false
        }
        lastRenderKind = nextKind
        lastNavVectorMode = nextNavVector
    }

    fun isFullscreenPreviewTheme(theme: ThemePackage): Boolean = theme.fullscreenPreview

    fun isL31Theme(theme: ThemePackage): Boolean = Companion.isL31Theme(theme)

    fun isNavVectorTheme(theme: ThemePackage?): Boolean = Companion.isNavVectorTheme(theme)

    fun isL31TopBarTheme(theme: ThemePackage?): Boolean = Companion.isL31TopBarTheme(theme)

    /** 供合成引擎判定官方导航矢量主题是否处于需要持续道路滚动的活跃运动态（不暴露任何 internal 类型）。 */
    fun isNavRoadAnimationActive(
        theme: ThemePackage?,
        state: StandardVehicleState,
        navSnapshot: ClusterNavSnapshot,
        allowSimSpeed: Boolean = false,
        allowOfflineFallback: Boolean = false,
    ): Boolean = Companion.isNavRoadAnimationActive(
        theme = theme,
        state = state,
        navSnapshot = navSnapshot,
        allowSimSpeed = allowSimSpeed,
        allowOfflineFallback = allowOfflineFallback,
    )

    fun setL31VisualPrefs(prefs: L31VisualPrefs) {
        l31VisualPrefs = prefs
    }

    fun getL31VisualPrefs(): L31VisualPrefs = l31VisualPrefs

    fun setL31MusicDataSource(source: L31MusicDataSource?) {
        l31MusicDataSource = source
        if (source == null) ThemeMediaState.reset()
    }

    /**
     * 路线 A：把音乐桥接快照换算成 `media.*` 信号值（歌名/歌手/状态/进度/时间/相对歌词）。
     * 直接渲染与预览使用此入口。实时合成由 LiveScene 按当前页面的媒体依赖统一更新。
     */
    fun syncMusicSignals(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
        val source = l31MusicDataSource ?: return false
        return ThemeMediaState.update(source.snapshotMusic(), nowElapsedMs)
    }

    fun isL31DynamicTickNeeded(nowElapsedMs: Long): Boolean =
        l31Renderer.isDynamicTickNeeded(nowElapsedMs, l31MusicDataSource)

    fun isNavLyricScrolling(): Boolean = l31Renderer.navLyricsScrolling

    fun l31PalettePending(): Boolean = l31Renderer.palettePending()

    /**
     * 绘制 45 灯顶栏，随后由合成器绘制 TOP 视频。
     */
    fun renderSafetyOverlay(
        canvas: Canvas,
        state: StandardVehicleState,
        elapsedMs: Long,
        showAllIconsPreview: Boolean = this.showAllIconsPreview,
        fixedDateText: String? = null,
        lampsOnly: Boolean = false,
    ): SafetyRenderResult {
        val sameFrameState = if (elapsedMs == lastSafetyElapsedMs) lastSafetyState ?: state else state
        return when (lastRenderKind) {
            ActiveRenderKind.L31 -> {
                // L3.1 检修态严格仅受 l31VisualPrefs.inspectAll45Lamps 控制，不被旧预览开关污染
                l31Renderer.drawTopBar(
                    canvas = canvas,
                    state = sameFrameState,
                    prefs = l31VisualPrefs,
                    iconProvider = iconProvider,
                    elapsedMs = elapsedMs,
                    fixedDateText = fixedDateText ?: lastFixedDateText,
                    lampsOnly = lampsOnly,
                )
            }
            ActiveRenderKind.LEGACY -> {
                // 与主题内置顶栏共用绘制器和色板。底图已由主题或视频提供。
                val prefs = l31VisualPrefs
                components.officialWing.drawTopBar(
                    canvas = canvas,
                    state = state,
                    prefs = if (showAllIconsPreview == prefs.inspectAll45Lamps) prefs
                        else prefs.copy(inspectAll45Lamps = showAllIconsPreview),
                    iconProvider = iconProvider,
                    elapsedMs = elapsedMs,
                    drawOpaqueBackground = false,
                    fixedDateText = fixedDateText,
                    lampsOnly = lampsOnly,
                )
            }
        }
    }

    /** 仅供本机在已绘制的预览副本上使用。原车视频画面不得沿用上个主题的配色或巡航布局。 */
    fun drawLocalLampPreview(
        canvas: Canvas,
        state: StandardVehicleState,
        elapsedMs: Long,
        useThemeLayout: Boolean = true,
    ) {
        val wing = if (useThemeLayout && lastRenderKind == ActiveRenderKind.LEGACY)
            components.officialWing else l31Renderer
        wing.drawLocalLampPreview(
            canvas, state, iconProvider, elapsedMs, useThemeLayout, useThemeLayout && lastNavVectorMode,
        )
    }

    fun preview(
        canvas: Canvas,
        theme: ThemePackage,
        state: StandardVehicleState,
        guides: Boolean = false,
        sampleVideo: Boolean = false,
        elapsedMs: Long = SystemClock.elapsedRealtime(),
        navSnapshot: ClusterNavSnapshot? = null,
        navRoadFrozenPhase: Float? = null,
        fixedDateText: String? = null,
    ) {
        canvas.save()
        canvas.scale(canvas.width.toFloat() / theme.manifest.width, canvas.height.toFloat() / theme.manifest.height)
        render(
            canvas = canvas,
            theme = theme,
            state = state,
            safetyPassOnly = false,
            showVideoSlotGuides = guides,
            frozen = true,
            elapsedMs = elapsedMs,
            navSnapshot = navSnapshot,
            nowElapsedMs = elapsedMs,
            navRoadAdvance = false,
            navRoadFrozenPhase = navRoadFrozenPhase,
            fixedDateText = fixedDateText,
        )
        val drawSample = sampleVideo && !isNavVectorTheme(theme)
        if (drawSample) drawSlotSamples(canvas, theme, state)
        render(
            canvas,
            theme,
            state,
            safetyPassOnly = true,
            showVideoSlotGuides = guides,
            frozen = true,
            elapsedMs = elapsedMs,
            protectSpeedBackdrop = drawSample,
            navSnapshot = navSnapshot,
            nowElapsedMs = elapsedMs,
            navRoadAdvance = false,
            navRoadFrozenPhase = navRoadFrozenPhase,
            fixedDateText = fixedDateText,
        )
        if (isFullscreenPreviewTheme(theme) || isL31TopBarTheme(theme)) {
            renderSafetyOverlay(canvas, state, elapsedMs, showAllIconsPreview, fixedDateText = fixedDateText)
        }
        canvas.restore()
    }

    fun drawSlotSamples(c: Canvas, theme: ThemePackage, state: StandardVehicleState) {
        for (w in theme.scene.ordered) {
            if (w.type != WidgetType.VIDEO_SLOT || !theme.scene.shown(w, state)) continue
            val box = RectF(w.x.toFloat(),w.y.toFloat(),(w.x+w.width).toFloat(),(w.y+w.height).toFloat())
            fillPaint.color = 0xFF184457.toInt()
            c.drawRoundRect(box,w.cornerRadius,w.cornerRadius,fillPaint)
            textPaint.color = Color.WHITE
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 24f
            c.drawText("模拟视频  ·  ${w.slotName}",box.centerX(),box.centerY(),textPaint)
        }
    }

    private fun stagingFor(canvas: Canvas): Canvas = stagingCanvas ?: run {
        // Transparent staging also serves the HUD cache. The ordinary preview paints
        // an opaque backdrop into each patch before copying it out.
        val surface = Bitmap.createBitmap(canvas.width, canvas.height, Bitmap.Config.ARGB_8888)
        staging = surface
        Canvas(surface).also { stagingCanvas = it }
    }

    /** Staging is never published to a display list and belongs to this worker. */
    fun releaseStaging() {
        stagingCanvas?.setBitmap(null)
        stagingCanvas = null
        staging?.recycle()
        staging = null
    }

    /** Keep active text layouts and the backdrop needed to erase disappearing widgets. */
    fun trimMemory() {
        releaseStaging()
        videoOverlay?.release()
        videoOverlay = null
        lastOverlayPass = OverlayPass.OFF
        val assets = if (live != null) bitmapCache.snapshot().values else emptyList()
        bitmapCache.evictAll()
        shadowPainter.clear()
        // Live rendering uses synchronous software canvases. Editor bitmaps, however,
        // may still be referenced by Android display lists and must be left to GC.
        for (bmp in assets) bmp.recycle()
        fontCache.clear()
        lastFixedDateText = null
        l31Renderer.clearCache()
        components.clear()
        wallpapers.clear()
        videoDecor.clear()
    }

    fun clearCache() {
        legacyFrameMs = Long.MIN_VALUE
        legacyNeedsMotion = false
        trimMemory()
        overlayAllocationFailed = false
        bakedOnce.clear()
        darkMode = null
        targetSizes.clear()
        textRuns.clear()
        previewPlayers.clear()
        previewScene = null
        footprints.clear()
        colors.clear()
        lampFaces.clear()
        livePaths = emptyMap()
        live = null
        releaseBackdrop()
        releaseDynamicMedia()
        normalPatch.clear()
        safetyPatch.clear()
    }

    private fun releaseDynamicMedia() {
        ambientBitmap?.takeIf { !it.isRecycled }?.recycle()
        ambientBitmap = null
        ambientSource = null
        ambientRevision = -1L
        mediaAnimClockMs = 0L
        mediaAnimLastMs = 0L
    }

    /** Called only by the compositor. A published theme is immutable until replaced. */
    fun prepareLive(
        frame: LiveScene, state: StandardVehicleState, damage: DirtyRects, forceFull: Boolean,
        cacheVideoOverlay: Boolean = false,
    ) {
        frame.activateBindings()
        switchRenderKindIfNeeded(ActiveRenderKind.LEGACY, nextNavVector = false)
        lastSafetyState = null
        lastSafetyElapsedMs = Long.MIN_VALUE
        val theme = frame.theme
        if (live !== frame) {
            clearCache()
            live = frame
            if (theme.rootDirPath.isNotBlank()) {
                val root = File(theme.rootDirPath)
                // Resolve paths with the same containment check as the archive loader.
                // Decode only the assets actually used on this page and in this day/night mode.
                livePaths = theme.assets().associateWith { root.child(it) }
                for (node in frame.compiled.nodes) node.widget.indexImageTargets(targetSizes)
            }
            frame.baseDirty = true
        }
        if (darkMode != state.themeDark) {
            if (darkMode != null) {
                val retained = theme.scene.ordered.mapTo(HashSet()) { it.asset(state.themeDark) }
                theme.scene.ordered.forEach { w ->
                    w.carSkin?.let { retained.addAll(it.paths) }
                    w.effects?.let { retained.addAll(it.imagePaths) }
                }
                for (key in bitmapCache.snapshot().keys) {
                    if (key !in retained) bitmapCache.remove(key)?.recycle()
                }
                bakedOnce.retainAll(retained)
            }
            darkMode = state.themeDark
        }
        smoothSpeed = frame.speed
        smoothPower = frame.power
        lastOverlayPass = OverlayPass.OFF
        lastOverlayUpdateNs = 0L
        val movie = if (cacheVideoOverlay && !overlayAllocationFailed && !videoDecor.disabled)
            frame.videoBackdrop() else null
        val switchOverlay = movie !== videoOverlay?.background
        if (switchOverlay) {
            videoOverlay?.release()
            if (movie == null) releaseStaging() else releaseBackdrop()
            videoOverlay = if (movie == null) null else try {
                VideoOverlay(movie)
            } catch (_: OutOfMemoryError) {
                // Continue with the original compositing path until the theme changes.
                overlayAllocationFailed = true
                null
            }
        }
        val overlay = videoOverlay
        damage.reset(forceFull || frame.repaintAll || switchOverlay)
        if (frame.repaintAll) {
            textRuns.clear()
            overlay?.damage?.reset(true)
            return
        }
        val previous = frame.previous
        var movieChanged = false
        if (overlay != null && !damage.full) frame.refreshVideoAnimations(overlay.background)
        frame.dirtyWidgets { w, shown, toggled ->
            if (w === overlay?.background) {
                movieChanged = true
                return@dirtyWidgets
            }
            if ((w.isWingLeaf || w.isFooterText || w.visual.startsWith(BayAlertPaint.PREFIX)) && w.effects == null &&
                (w.type == WidgetType.TEXT || w.type == WidgetType.PROGRESS_BAR)) {
                // Adaptive numerals, unit position and optical baselines extend beyond
                // the regular text metrics. Invalidate both original and edited fits.
                textRuns.remove(w.id)
                damage.cover(footprint(w))
            } else if (w.effects != null) {
                val effect = checkNotNull(frame.effect(w.id))
                effect.previous?.let { damage.cover(it) }
                effect.area?.let { damage.cover(it) }
                // Layout only when the text or style changed. Scrolling is just an offset.
                if (w.type == WidgetType.TEXT && w.binding != "gear_strip") {
                    val pose = effect.frame
                    if (pose == null) textRuns.remove(w.id)
                    else textRuns[w.id]?.let { run ->
                        val style = pose.widget
                        val text = resolveBindingText(style, state)
                        if (style.modeTint || style != run.style || text != run.sourceText || pose.colorActive != run.colorActive) {
                            run.initialized = false
                            layoutText(run, theme, style, state, text, pose.colorActive)
                        }
                    }
                }
            } else if (w.type == WidgetType.TEXT && w.binding != "gear_strip") {
                val run = textRuns[w.id]
                if (!shown) {
                    if (run != null) damage.cover(run.ink)
                    textRuns.remove(w.id)
                } else {
                    val text = resolveBindingText(w, state)
                    if (!toggled && !w.modeTint && run?.sourceText == text) {
                        // The same glyphs can gain or lose Q100 protection independently.
                        if (previous != null && w.protectText(previous) != w.protectText(state)) damage.cover(run.ink)
                        return@dirtyWidgets
                    }
                    if (run != null) damage.cover(run.ink)
                    val next = run ?: TextRun().also { textRuns[w.id] = it }
                    layoutText(next, theme, w, state, text)
                    damage.cover(next.ink)
                }
            } else if (!toggled && previous != null && w.type == WidgetType.LAMP &&
                w.lampKey == "ALL_STRIP") {
                // ALL_STRIP 采用无截断自适应多行排布，整条标脏避免行/列重排漏刷
                damage.cover(footprint(w))
            } else if (!toggled && previous != null && w.type == WidgetType.PAGE_CARD) {
                damage.card(w, previous, state)
            } else if (previous != null && w.type == WidgetType.PROGRESS_BAR && w.binding == "soc" &&
                (previous.modelId == "F410S" || state.modelId == "F410S")) {
                // 灯位与数值可独立变化，1% 还有最小条宽，纯数值差量会漏刷。
                damage.cover(footprint(w))
            } else if (!toggled && !w.modeTint && previous != null &&
                (w.type == WidgetType.ARC_GAUGE || w.type == WidgetType.PROGRESS_BAR)) {
                val before = when (w.binding) {
                    "speed_kmh" -> frame.previousSpeed
                    "power_pct" -> frame.previousPower
                    else -> when {
                        w.binding.startsWith("media_") -> frame.previousMediaValues.number(w.binding)
                        w.binding.isRuntimeBinding || w.binding.isExtraMedia || w.binding.isNavBinding ->
                            frame.previousBindings.number(w.binding)
                        else -> Signals.number(w.binding, previous)
                    }
                }
                damage.gauge(w, before, numeric(w, state))
            } else {
                damage.cover(footprint(w))
            }
        }
        // Keep the original non-movie damage before the full-sized video invalidates
        // the output. The encoder must still see all the changed background pixels.
        overlay?.damage?.copyFrom(damage)
        if (movieChanged) damage.reset(true)
    }

    private fun DirtyRects.cover(area: PaintArea) {
        add(area.left - 3, area.top - 3, area.right + 3, area.bottom + 3)
    }

    private fun DirtyRects.cover(bounds: Rect) {
        if (!bounds.isEmpty) add(bounds.left-3,bounds.top-3,bounds.right+3,bounds.bottom+3)
    }

    // Keep the same conservative footprint for clipping, erasing and layer allocation.
    // Badges, fixed-size captions and legacy text may extend outside a small widget.
    private fun footprint(w: ThemeWidget): Rect = footprints.getOrPut(w.id) {
        val a = w.footprint(checkNotNull(live).theme.manifest.width)
        Rect(a.left, a.top, a.right, a.bottom)
    }

    private fun releaseBackdrop() {
        backdrop?.let { if (!BackdropCache.inUse(it)) it.recycle() }
        backdrop = null
    }

    private fun drawBase(canvas: Canvas, frame: LiveScene, state: StandardVehicleState) {
        if (frame.base.isEmpty() && frame.tracks.isEmpty()) {
            releaseBackdrop()
            frame.baseDirty = false
            canvas.drawColor(Color.BLACK)
            return
        }
        if (frame.baseDirty || backdrop == null) {
            val file = frame.compiled.cache?.backdrop(state.curPage,state.themeDark)
            // Skip disk reads for page switches in motion. New caches are populated
            // only while stationary, never on the compositor's critical write path.
            val parked = state.speedKmh == 0 && state.gear == "P"
            if (file != null && parked && file.isFile) {
                releaseBackdrop()
                backdrop = BackdropCache.load(file,canvas.width,canvas.height)
                if (backdrop != null) {
                    frame.baseDirty = false
                    canvas.drawBitmap(checkNotNull(backdrop),0f,0f,null)
                    return
                }
            }
            if (backdrop?.let(BackdropCache::inUse) == true) releaseBackdrop()
            val cached = backdrop ?: Bitmap.createBitmap(
                canvas.width, canvas.height, Bitmap.Config.ARGB_8888
            ).also {
                it.setHasAlpha(false)
                backdrop = it
            }
            val base = Canvas(cached)
            base.drawColor(Color.BLACK)
            for (w in frame.base) drawItem(base, frame.theme, w, state, false)
            for (w in frame.tracks) drawTrack(base, w, arcOval(w), state.themeDark)
            base.setBitmap(null)
            if (parked && file != null) BackdropCache.save(file,cached)
            // Release large sources already baked into the backdrop. If a subsequent
            // change needs one again, retain that hot asset rather than decoding on every blink.
            for (w in frame.base) {
                val key = w.asset(state.themeDark)
                if (key.isBlank() || key in bakedOnce) continue
                val source = bitmapCache.get(key) ?: continue
                if (source.allocationByteCount >= 256 * 1024) {
                    bakedOnce.add(key)
                    fun ThemeWidget.usesImage() = asset(state.themeDark) == key ||
                        carSkin?.paths?.contains(key) == true || effects?.imagePaths?.contains(key) == true
                    if (frame.normal.none { it.usesImage() } && frame.safety.none { it.usesImage() })
                        bitmapCache.remove(key)?.recycle()
                }
            }
            frame.baseDirty = false
        }
        canvas.drawBitmap(checkNotNull(backdrop), 0f, 0f, null)
    }

    /** Erase the old strip once when playback stops. Other updates only paint intersecting patches. */
    fun invalidateLegacyMusicOverlay(theme: ThemePackage, damage: DirtyRects) {
        if (theme.manifest.id != NAV_WIDE_THEME_ID || live?.wideCardDirty != true || damage.full) return
        damage.add(
            NavWideMusicCard.LEFT.toInt() - 2,
            NavWideMusicCard.TOP.toInt() - 2,
            NavWideMusicCard.RIGHT.toInt() + 2,
            NavWideMusicCard.BOTTOM.toInt() + 2,
        )
    }

    private fun touchesMusicOverlay(frame: LiveScene, damage: DirtyRects) =
        frame.wideCardVisible && damage.intersects(
            NavWideMusicCard.LEFT.toInt() - 2, NavWideMusicCard.TOP.toInt() - 2,
            NavWideMusicCard.RIGHT.toInt() + 2, NavWideMusicCard.BOTTOM.toInt() + 2,
        )

    private fun drawLegacyMusicOverlay(canvas: Canvas, frame: LiveScene, state: StandardVehicleState) {
        if (frame.wideCardVisible) NavWideMusicCard.draw(
            canvas = canvas,
            music = frame.media,
            dark = state.themeDark,
            nowElapsedMs = frame.frameTime,
        )
    }

    /**
     * Clipping a path before rasterization changes Skia's antialiasing at the cut.
     * Paint each intersecting node once with the same clip as a full frame. Only
     * the damaged pixels of the reusable staging surface are ever read back.
     */
    fun <T> composeLive(
        canvas: Canvas,
        frame: LiveScene,
        state: StandardVehicleState,
        damage: DirtyRects,
        safetyOverlay: Boolean,
        scratchOnly: Boolean = false,
        lampOnlySafety: Boolean = false,
        reuseVideoDecor: Boolean = false,
        skipVideoComposite: Boolean = false,
        video: (Canvas) -> T,
    ): T {
        val overlay = videoOverlay
        if (overlay != null && live === frame && !scratchOnly && !lampOnlySafety &&
            videoDecor.coversCanvas(canvas, frame, state.themeDark)) {
            frame.activateBindings()
            // The standby road records a stationary timestamp on every full draw.
            // Keep that clock running while the video reuses its pixels as well.
            if (damage.full && frame.assistRoadVisible &&
                (!state.gearValid || state.gear != "D" || state.speedKmh <= 0)) {
                components.holdVehicleRoad(frame.frameTime)
            }
            val dirty = overlay.damage
            if (dirty.full || dirty.count != 0) {
                val start = System.nanoTime()
                val fits = dirty.full || collect(frame, dirty, true, false, overlay.background)
                val target = if (fits) overlay.canvas else try {
                    stagingFor(canvas)
                } catch (_: OutOfMemoryError) {
                    overlayAllocationFailed = true
                    dirty.reset(true)
                    overlay.canvas
                }
                overlay.update(target, staging) { hud ->
                    val normal = if (dirty.full) frame.normal else normalPatch
                    for (w in normal) if (w !== overlay.background) drawOverVideo(hud, frame, state, w)
                    val safety = if (dirty.full) frame.safety else safetyPatch
                    for (w in safety) drawOverVideo(hud, frame, state, w)
                }
                lastOverlayUpdateNs = System.nanoTime() - start
                lastOverlayPass = if (dirty.full) OverlayPass.REBUILD else OverlayPass.PATCH
            } else lastOverlayPass = OverlayPass.REUSE
            if (!skipVideoComposite) {
                overlay.composite(canvas, damage) { drawItem(canvas, frame.theme, overlay.background, state, false) }
            }
            return video(canvas)
        }
        // Never reuse stale pixels after a draw that could not use the cache.
        if (overlay != null) {
            overlay.release()
            videoOverlay = null
        }
        val reuse = reuseVideoDecor && damage.full && !scratchOnly && live === frame &&
            videoDecor.coversCanvas(canvas, frame, state.themeDark)
        if (damage.full) {
            if (reuse) {
                // The first normal node covers the entire base. Leave baseDirty untouched
                // so the first fallback after a page change rebuilds the proper backdrop.
                renderOverVideo(canvas, frame, state, safety = false)
            } else renderLive(canvas, frame, state, false)
            drawLegacyMusicOverlay(canvas, frame, state)
            if (!safetyOverlay) {
                if (reuse) renderOverVideo(canvas, frame, state, safety = true)
                else renderLive(canvas, frame, state, true)
            }
            val result = video(canvas)
            if (safetyOverlay) {
                if (reuse && !lampOnlySafety) renderOverVideo(canvas, frame, state, safety = true)
                else renderLive(canvas, frame, state, true, lampOnlySafety)
            }
            return result
        }
        val paintMusic = touchesMusicOverlay(frame, damage)
        val fits = collect(frame, damage, !scratchOnly, lampOnlySafety && safetyOverlay) &&
            (!paintMusic || damage.contains(
                NavWideMusicCard.LEFT.toInt() - 2, NavWideMusicCard.TOP.toInt() - 2,
                NavWideMusicCard.RIGHT.toInt() + 2, NavWideMusicCard.BOTTOM.toInt() + 2,
            ))
        // With no preview, the previous NV21 frame owns pixels outside the patch.
        // The encoder only reads the rectangles below, so overdraw is harmless.
        val target = if (scratchOnly || fits) canvas else stagingFor(canvas)
        val a = damage.coordinates
        for (i in 0 until damage.count * 4 step 4) {
            target.save()
            target.clipRect(a[i], a[i+1], a[i+2], a[i+3])
            drawBase(target, frame, state)
            target.restore()
        }
        for (w in normalPatch) drawItem(target, frame.theme, w, state, false)
        if (paintMusic) drawLegacyMusicOverlay(target, frame, state)
        if (!safetyOverlay) for (w in safetyPatch) drawItem(target, frame.theme, w, state, false)
        val result = video(target)
        if (safetyOverlay) for (w in safetyPatch) {
            drawItem(target, frame.theme, w, state, guides = false, lampsOnly = lampOnlySafety)
        }
        if (target === canvas) return result
        val scratch = checkNotNull(staging)
        for (i in 0 until damage.count * 4 step 4) {
            canvas.save()
            canvas.clipRect(a[i], a[i+1], a[i+2], a[i+3])
            canvas.drawBitmap(scratch, 0f, 0f, null)
            canvas.restore()
        }
        return result
    }

    private fun collect(
        frame: LiveScene,
        damage: DirtyRects,
        checkBounds: Boolean,
        lampOnlySafety: Boolean,
        exclude: ThemeWidget? = null,
    ): Boolean {
        normalPatch.clear()
        safetyPatch.clear()
        var fits = checkBounds
        val hits = frame.intersecting(damage)
        var i = hits.nextSetBit(0)
        while (i >= 0) {
            val w = frame.compiled.nodes[i].widget
            i = hits.nextSetBit(i + 1)
            if (w === exclude) continue
            if (lampOnlySafety && w.topSafety && !w.isSafetyLamp) continue
            if (w.effects != null) {
                val r = frame.effect(w.id)?.area ?: continue
                if (!damage.intersects(r.left-3, r.top-3, r.right+3, r.bottom+3)) continue
                if (fits && !damage.contains(r.left-3, r.top-3, r.right+3, r.bottom+3)) fits = false
            } else {
                val r = textRuns[w.id]?.ink ?: footprint(w)
                if (r.isEmpty || !damage.intersects(r.left-3, r.top-3, r.right+3, r.bottom+3)) continue
                if (fits && !damage.contains(r.left-3, r.top-3, r.right+3, r.bottom+3)) fits = false
            }
            if (w.topSafety) safetyPatch.add(w) else normalPatch.add(w)
        }
        return fits
    }

    private fun renderOverVideo(canvas: Canvas, frame: LiveScene, state: StandardVehicleState, safety: Boolean) {
        frame.activateBindings()
        for (w in if (safety) frame.safety else frame.normal) drawOverVideo(canvas, frame, state, w)
    }

    // Keep the same rasterization and tile coordinates for ticks and cached cards
    // in the direct path, full HUD rebuilds and partial updates.
    private fun drawOverVideo(canvas: Canvas, frame: LiveScene, state: StandardVehicleState, w: ThemeWidget) {
        val cached = when (w.type) {
            WidgetType.BACKGROUND -> !w.topSafety && videoDecor.draw(canvas, w) { layer ->
                drawItem(layer, frame.theme, w, state, guides = false)
            }
            WidgetType.INSTRUMENT -> videoDecor.drawCard(canvas, w, state) { layer ->
                drawItem(layer, frame.theme, w, state, guides = false)
            }
            else -> false
        }
        if (!cached) drawItem(canvas, frame.theme, w, state, guides = false)
    }

    fun renderLive(
        canvas: Canvas,
        frame: LiveScene,
        state: StandardVehicleState,
        safety: Boolean,
        lampOnlySafety: Boolean = false,
    ) {
        frame.activateBindings()
        if (!safety) drawBase(canvas, frame, state)
        val widgets =
            if (safety) {
                if (lampOnlySafety) frame.ultraSafety else frame.safety
            } else frame.normal
        for (w in widgets) drawItem(canvas, frame.theme, w, state, guides = false, lampsOnly = lampOnlySafety)
    }

    private fun arcOval(w: ThemeWidget): RectF {
        val pad = w.arcStroke()
        return RectF(w.x + pad, w.y + pad, w.x + w.width - pad, w.y + w.height - pad)
    }

    private fun drawTrack(c: Canvas, w: ThemeWidget, oval: RectF, dark: Boolean) {
        strokePaint.strokeWidth = w.arcStroke()
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.color = if (dark) 0xFF1E293B.toInt() else 0xFFCBD5E1.toInt()
        c.drawArc(oval, w.arcStart, w.arcSweep, false, strokePaint)
    }

    /**
     * 渲染主题图层。
     * @param safetyPassOnly false=渲染主题底图与普通组件；true=仅渲染 topSafety=true 安全置顶组件（叠加在外部视频之上）
     * @param showEditorSelection 若非空，高亮选中组件边框供可视化主题编辑器使用
     */
    fun render(
        canvas: Canvas,
        theme: ThemePackage,
        state: StandardVehicleState,
        safetyPassOnly: Boolean = false,
        showVideoSlotGuides: Boolean = false,
        selectedWidgetId: String? = null,
        frozen: Boolean = false,
        elapsedMs: Long = SystemClock.elapsedRealtime(),
        protectSpeedBackdrop: Boolean = false,
        navSnapshot: ClusterNavSnapshot? = null,
        nowElapsedMs: Long = 0L,
        navRoadAdvance: Boolean = false,
        navRoadFrozenPhase: Float? = null,
        navRoadResetToken: Long = 0L,
        fixedDateText: String? = null,
        allowNavRoadSimSpeed: Boolean = false,
        allowNavRoadOfflineFallback: Boolean = false,
        regions: Int = L31Regions.ALL,
    ) {
        val caps = resolveThemeCapabilities(theme.manifest.id)
        val navVector = caps.usesNavProtocol
        if (caps.usesL31SafetyTopBar) {
            if (!safetyPassOnly) {
                switchRenderKindIfNeeded(
                    nextKind = ActiveRenderKind.L31,
                    nextNavVector = navVector,
                )
                lastSafetyState = state
                lastSafetyElapsedMs = elapsedMs
                lastFixedDateText = fixedDateText
                val effectiveNowMs = if (nowElapsedMs > 0L) nowElapsedMs else elapsedMs
                l31Renderer.renderBody(
                    canvas = canvas,
                    state = state,
                    prefs = l31VisualPrefs,
                    elapsedMs = elapsedMs,
                    musicSource = l31MusicDataSource,
                    frozen = frozen,
                    navSnapshot = navSnapshot,
                    nowElapsedMs = effectiveNowMs,
                    isNavVectorMode = navVector,
                    navRoadAdvance = navRoadAdvance,
                    navRoadFrozenPhase = navRoadFrozenPhase,
                    navRoadResetToken = navRoadResetToken,
                    fixedDateText = fixedDateText,
                    allowNavRoadSimSpeed = allowNavRoadSimSpeed,
                    allowNavRoadOfflineFallback = allowNavRoadOfflineFallback,
                    regions = regions,
                )
                if (showVideoSlotGuides) {
                    for (w in theme.scene.ordered) {
                        if (w.type == WidgetType.VIDEO_SLOT && theme.scene.shown(w, state)) {
                            drawItem(canvas, theme, w, state, true)
                        }
                    }
                }
            } else if (protectSpeedBackdrop) {
                val sameFrameState = if (elapsedMs == lastSafetyElapsedMs) lastSafetyState ?: state else state
                l31Renderer.drawSpeedOverlay(canvas, sameFrameState, l31VisualPrefs, elapsedMs, isNavVectorMode = navVector)
            }
            return
        }

        if (!safetyPassOnly) {
            switchRenderKindIfNeeded(ActiveRenderKind.LEGACY, nextNavVector = false)
            lastSafetyState = null
            lastSafetyElapsedMs = Long.MIN_VALUE
        }

        if (isFullscreenPreviewTheme(theme)) {
            if (safetyPassOnly) {
                // 全图标预览主题在此绘制中央车速。顶栏会在 TOP 视频之前单独合成。
                F510sSafetyOverlayRenderer.drawFullscreenPreviewSpeedOverlay(
                    canvas = canvas,
                    state = state,
                    protectWithBackdrop = protectSpeedBackdrop,
                )
            } else {
                legacyFrameMs = Long.MIN_VALUE
                legacyNeedsMotion = false
                F510sSafetyOverlayRenderer.drawFullscreenPreviewBody(
                    canvas = canvas,
                    state = state,
                    activeLabels = F510sSafetyOverlayRenderer.activeLabels(state),
                    showAllIconsPreview = showAllIconsPreview,
                )
                if (showVideoSlotGuides) {
                    for (w in theme.scene.ordered) {
                        if (w.type == WidgetType.VIDEO_SLOT && theme.scene.shown(w, state)) {
                            drawItem(canvas, theme, w, state, true)
                        }
                    }
                }
            }
            return
        }

        val drawing = theme.renderLayout
        preparePreviewPlayers(drawing.scene, elapsedMs, frozen)
        BindingFrame.preview(drawing, navSnapshot, if (nowElapsedMs > 0L) nowElapsedMs else elapsedMs,
            if (drawing.usesMusicWidgets || drawing.usesMediaAmbient || drawing.usesMediaCover)
                l31MusicDataSource?.snapshotMusic() else null, state, l31VisualPrefs)
        // Advance once per frame. Safety overlays reuse the same gauge positions.
        if (!safetyPassOnly || frozen || legacyFrameMs == Long.MIN_VALUE) {
            val factor = if (frozen || legacyFrameMs == Long.MIN_VALUE) 1f
                else gaugeFactor(elapsedMs - legacyFrameMs, legacyNeedsMotion, .68f)
            smoothSpeed = approachGauge(smoothSpeed, state.speedKmh.toFloat(), factor)
            smoothPower = approachGauge(smoothPower, state.powerPct.toFloat(), factor)
            legacyFrameMs = elapsedMs
            legacyNeedsMotion = false
        }
        wallpapers.navigating = navSnapshot?.mode == NavMode.NAVIGATING
        wallpapers.cruising = navSnapshot?.mode == NavMode.CRUISE
        components.preview(elapsedMs, navSnapshot, l31MusicDataSource, fixedDateText)
        val scene = drawing.scene
        for (w in scene.ordered) {
            if (w.topSafety != safetyPassOnly || !scene.shown(w, state)) continue
            if (w.usesGaugeMotion && (
                    (w.binding == "speed_kmh" && smoothSpeed != state.speedKmh.toFloat()) ||
                    (w.binding == "power_pct" && smoothPower != state.powerPct.toFloat())
                )) legacyNeedsMotion = true
            drawItem(canvas, drawing, w, state, showVideoSlotGuides)
            if (selectedWidgetId != null && w.id == selectedWidgetId) {
                strokePaint.color = Color.parseColor("#38BDF8")
                strokePaint.strokeWidth = 3f
                canvas.drawRect(
                    w.x.toFloat(),
                    w.y.toFloat(),
                    (w.x + w.width).toFloat(),
                    (w.y + w.height).toFloat(),
                    strokePaint,
                )
            }
        }
        if (!safetyPassOnly && theme.manifest.id == NAV_WIDE_THEME_ID) {
            NavWideMusicCard.draw(
                canvas = canvas,
                music = l31MusicDataSource?.snapshotMusic(),
                dark = state.themeDark,
                nowElapsedMs = if (nowElapsedMs > 0L) nowElapsedMs else elapsedMs,
            )
        }
    }

    /** Editing aids stay out of render(), preview(), exports and the compositor. */
    fun renderEditor(
        canvas: Canvas, editor: EditorScene, showSlot: Boolean,
        navSnapshot: ClusterNavSnapshot? = null, elapsedMs: Long = SystemClock.elapsedRealtime(),
        effectTimeMs: Long = elapsedMs,
    ) {
        wallpapers.navigating = navSnapshot?.mode == NavMode.NAVIGATING
        components.preview(elapsedMs, navSnapshot, l31MusicDataSource, null)
        val theme = editor.scene.theme.renderLayout
        preparePreviewPlayers(theme.scene, effectTimeMs, false)
        wallpapers.cruising = navSnapshot?.mode == NavMode.CRUISE
        BindingFrame.preview(theme, navSnapshot, elapsedMs, l31MusicDataSource?.snapshotMusic(), editor.state, l31VisualPrefs)
        smoothSpeed = editor.state.speedKmh.toFloat()
        smoothPower = editor.state.powerPct.toFloat()
        for (pass in 0..1) {
            if (pass == 1 && showSlot) drawSlotSamples(canvas, theme, editor.state)
            for (item in editor.paintItems) {
                if (item.widget.type != WidgetType.VIDEO_SLOT && item.widget.topSafety == (pass == 1)) {
                    drawItem(canvas, theme, item.widget, item.sample, guides = false, editorItem = item)
                }
            }
        }
        for (slot in editor.slotGuides) {
            drawItem(canvas, theme, slot, editor.state, guides = true)
        }
    }

    private fun preparePreviewPlayers(scene: Scene, elapsedMs: Long, frozen: Boolean) {
        if (live != null) clearCache()
        if (scene !== previewScene || frozen || elapsedMs < previewTime) previewPlayers.clear()
        previewScene = scene
        previewTime = elapsedMs
    }

    private fun drawItem(
        canvas: Canvas,
        theme: ThemePackage,
        widget: ThemeWidget,
        state: StandardVehicleState,
        guides: Boolean,
        lampsOnly: Boolean = false,
        editorItem: EditorScene.Item? = null,
    ) {
        if (widget.effects != null) {
            val projection = live
            val pose = if (projection != null) projection.effect(widget.id)?.frame else {
                val player = previewPlayers.getOrPut(widget.id) { EffectPlayer() }
                player.resolve(widget, state, previewTime).also {
                    if (it != null && (player.needsMotion || widget.effects.timed)) legacyNeedsMotion = true
                }
            }
            editorItem?.pose = pose
            if (pose == null || pose.widget.opacity == 0) return
            val w = pose.widget
            val restore = canvas.save()
            try {
                canvas.translate(pose.tx, pose.ty)
                canvas.rotate(pose.degrees, pose.px, pose.py)
                canvas.scale(pose.scale, pose.scale, pose.px, pose.py)
                val fx = widget.effects
                if (fx.mirrorX || fx.mirrorY) {
                    // Reflect inside the box. A custom pivot still controls rotation and scaling.
                    canvas.scale(if (fx.mirrorX) -1f else 1f, if (fx.mirrorY) -1f else 1f,
                        w.x + w.width * .5f, w.y + w.height * .5f)
                }
                // Bound every transformed raster to its declared box, including strokes
                // and antialiasing. Only old unbounded text opts into whole-scene damage.
                if (w.type != WidgetType.TEXT || w.overflow != "legacy" || pose.scroll != null || fx.shadow != null) {
                    if (!canvas.clipRect(w.x, w.y, w.x + w.width, w.y + w.height)) return
                }
                if (w.opacity < 100) canvas.saveLayerAlpha(null, w.opacity * 255 / 100)
                if (fx.shadow != null && w.type != WidgetType.TEXT) {
                    val tint = shadowColor(fx.shadow, state.themeDark)
                    shadowPainter.draw(canvas, theme.rootDirPath, w, state.themeDark, fx.shadow, tint,
                        if (w.modeTint) accent(w, state) else 0) { maskCanvas ->
                        drawWidget(maskCanvas, theme, w, state, guides, lampsOnly, pose)
                    }
                }
                drawWidget(canvas, theme, w, state, guides, lampsOnly, pose)
            } finally {
                canvas.restoreToCount(restore)
            }
            return
        }
        if (widget.opacity < 100) {
            val alpha = widget.opacity * 255 / 100
            if (live == null || widget.type == WidgetType.TEXT && widget.overflow == "legacy") {
                canvas.saveLayerAlpha(null, alpha)
            } else {
                val r = footprint(widget)
                canvas.saveLayerAlpha(r.left - 3f, r.top - 3f, r.right + 3f, r.bottom + 3f, alpha)
            }
        }
        drawWidget(canvas, theme, widget, state, guides, lampsOnly)
        if (widget.opacity < 100) canvas.restore()
    }

    private fun accent(
        w: ThemeWidget, state: StandardVehicleState, fallback: Int = 0xFF2F7CF6.toInt(), colorActive: Boolean = false,
    ): Int {
        if (colorActive) return parseColorSafe(w.accentColor, fallback)
        if (w.binding == "fuel_bars" && state.powertrain == "PHEV" && FuelGauge.low(state.fuelBars)) {
            return 0xFFEF4444.toInt()
        }
        val base = parseColorSafe(w.accentColor, fallback)
        return if (w.modeTint) state.modeAccent(base) else base
    }

    private fun drawWidget(
        canvas: Canvas,
        theme: ThemePackage,
        w: ThemeWidget,
        state: StandardVehicleState,
        showVideoSlotGuides: Boolean,
        lampsOnly: Boolean,
        pose: EffectFrame? = null,
    ) {
        val colorActive = pose?.colorActive == true
        val scroll = pose?.scroll
        val dark = state.themeDark
        val dst = RectF(w.x.toFloat(), w.y.toFloat(), (w.x + w.width).toFloat(), (w.y + w.height).toFloat())

        if (w.visual.startsWith(BayAlertPaint.PREFIX) &&
            BayAlertPaint.draw(canvas, w, dst, state, l31VisualPrefs, colorActive)) return
        if (w.isFooterText && OfficialFooter.draw(canvas, w, dst, state, l31VisualPrefs, signStyle)) return
        if (w.visual.startsWith(OfficialDial.PREFIX) && l31Renderer.drawDialLeaf(
                canvas, w, state, l31VisualPrefs, accent(w, state, colorActive = colorActive))) return
        if (w.visual.startsWith(OfficialEnergy.PREFIX) && l31Renderer.drawEnergyLeaf(canvas, w, state, l31VisualPrefs)) return
        if (w.visual.startsWith(OfficialOdometer.PREFIX) && l31Renderer.drawOdometerLeaf(canvas, w, state, l31VisualPrefs)) return
        val asset = w.asset(dark)
        if (w.type == WidgetType.BACKGROUND && w.visual == OriginalCarParts.SHADOW) {
            val saved = canvas.save()
            try {
                if (canvas.clipRect(dst) && w.projectCarPart(canvas)) with(InstrumentCarPose) {
                    groundShadow.draw(canvas, 0f, -2f * bodyHeight / 49f,
                        31f * bodyWidth / 44f, 6f * bodyHeight / 49f)
                }
            } finally {
                canvas.restoreToCount(saved)
            }
            return
        }
        if (w.effects?.shape != null) {
            val fill = w.paintColor(dark, l31VisualPrefs, colorActive)
            if (w.visual.startsWith(OfficialBay.SHAPE) && OfficialBay.drawShape(canvas, w, dst, fill)) return
            val value = numeric(w, state)
            val bar = if (w.effects.shape.kind == EffectShape.SEGMENTS && value != null) w.barValue(state, value) else value
            shapes.draw(canvas, w, dst, dark, accent(w, state, colorActive = colorActive), bar, fill)
            return
        }
        if (w.wallpaper != null) {
            val style = if (live == null) w.wallpaper.resolve(state, dark, wallpapers.navigating, wallpapers.cruising)
                else live?.wallpapers?.get(w.id)
            if (style != null) {
                wallpapers.draw(canvas, theme, w, style, live) { loadThemeBitmap(theme, it) }
                if (w.type == WidgetType.BACKGROUND) {
                    drawGlassBorder(canvas, w, dst, dark)
                    return
                }
                if (!w.wallpaper.decorations) return
            }
        }
        when (w.type) {
            WidgetType.GROUP -> Unit
            WidgetType.INSTRUMENT -> if (w.carSkin?.custom == true) {
                drawCarSkin(canvas, theme, w, dst, state)
            } else components.draw(
                canvas, w, state, live, iconProvider, accent(w, state, colorActive = colorActive), numeric(w, state), l31VisualPrefs,
                lampsOnly = lampsOnly, colorActive = colorActive,
                roadCar = if (w.visual == RoadLayer.EGO.visual && asset.isNotBlank()) loadThemeBitmap(theme, asset) else null,
            )
            WidgetType.BACKGROUND -> {
                if (w.dynamic == DYNAMIC_COVER_AMBIENT) {
                    drawMediaAmbient(canvas, theme, w, dst, state)
                } else {
                    val bmp = loadThemeBitmap(theme, asset)
                    if (bmp != null) {
                        image(canvas, bmp, dst, w)
                    } else {
                        val base = parseColorSafe(if (dark) w.colorDark else w.colorLight, if (dark) 0xFF080D15.toInt() else 0xFFEEF2F7.toInt())
                        val topC = adjustBrightness(base, if (dark) 1.15f else 1.03f)
                        val botC = adjustBrightness(base, if (dark) 0.88f else 0.95f)
                        fillPaint.alpha = 255
                        fillPaint.shader = LinearGradient(0f, dst.top, 0f, dst.bottom, topC, botC, Shader.TileMode.CLAMP)
                        // 圆角玻璃卡片：与 preview.html / 主题 schema 的 cornerRadius 保持一致
                        if (w.cornerRadius > 0f) {
                            canvas.drawRoundRect(dst, w.cornerRadius, w.cornerRadius, fillPaint)
                        } else {
                            canvas.drawRect(dst, fillPaint)
                        }
                        fillPaint.shader = null
                    }
                }
                drawGlassBorder(canvas, w, dst, dark)
            }

            WidgetType.IMAGE -> {
                if (w.lampKey.isNotEmpty() && !state.hasLamp(w.lampKey)) return
                if (w.dynamic == DYNAMIC_COVER && drawDynamicCover(canvas, w, dst, dark)) return
                val bmp = loadThemeBitmap(theme, asset)
                if (bmp != null) {
                    image(canvas, bmp, dst, w)
                }
            }

            WidgetType.TEXT -> {
                if (w.visual == BasicTemplates.LIMIT_LABEL && w.binding == "nav.limitedSpeed" &&
                    w.fontPath.isEmpty() && w.bold && w.align == "center" && w.format == "%s" &&
                    w.precision == -1 && !w.modeTint && w.effects?.shadow == null && scroll == null) {
                    val speed = Signals.number(w.binding, state)?.toInt()?.takeIf { it > 0 } ?: return
                    val color = parseColorSafe(if (dark) w.colorDark else w.colorLight, F510sNavWidgetLayout.LIMIT_DIGITS)
                    val saved = canvas.save()
                    try {
                        val k = if (w.paramsValue.int("diameter", 56) == 40)
                            min(w.width, w.height) / F510sNavWidgetLayout.LIMIT_TEXT_WIDTH
                        else min(w.width, w.height) * 1.4f / 40f
                        canvas.translate(dst.centerX(), dst.centerY())
                        canvas.scale(k, k)
                        val paint = signStyle.text(w.fontSize / k, color, true, Paint.Align.LEFT, true)
                        drawLimitDigits(canvas, speed.coerceAtMost(999).toString(), paint, signBounds,
                            0f, 0f, F510sNavWidgetLayout.LIMIT_TEXT_WIDTH)
                    } finally {
                        canvas.restoreToCount(saved)
                    }
                    return
                }
                if (w.binding == "gear_strip") {
                    drawGearStrip(canvas, dst, state.gear, dark, accent(w, state, colorActive = colorActive), w.fontSize,
                        w.effects?.shadow)
                    return
                }
                val run = if (live == null) TextRun().also { layoutText(it, theme, w, state, colorActive = colorActive) }
                    else textRuns.getOrPut(w.id) { TextRun().also { layoutText(it, theme, w, state, colorActive = colorActive) } }
                var x = run.x
                if (scroll != null) {
                    val overflow = run.advance - w.width
                    live?.effect(w.id)?.scrolling = overflow > 0f
                    if (overflow > 0f) {
                        val origin = when (run.paint.textAlign) {
                            Paint.Align.LEFT -> 0f
                            Paint.Align.RIGHT -> run.advance
                            else -> run.advance / 2f
                        }
                        x = w.x + origin - overflow * ((scroll - .1f) / .8f).coerceIn(0f, 1f)
                    }
                }
                if (run.text.isEmpty()) return
                if (live == null) textPaint.set(run.paint)
                canvas.save()
                if (w.overflow != "legacy") canvas.clipRect(dst)
                if (w.protectText(state)) with(run.ink) {
                    PriorityRegions.mark(canvas, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
                }
                if (!drawTopLabel(canvas, w, dst, run)) {
                    canvas.drawText(run.text, x, run.y, textWithShadow(run.paint, w.effects?.shadow, dark))
                }
                canvas.restore()
            }

            WidgetType.ARC_GAUGE -> {
                val oval = arcOval(w)
                if (live?.tracks?.contains(w) != true) drawTrack(canvas, w, oval, dark)
                val raw = numeric(w, state) ?: return
                val pct = w.fraction(raw)
                val zero = w.fraction(0f)
                strokePaint.strokeWidth = w.arcStroke()
                strokePaint.strokeCap = Paint.Cap.ROUND
                strokePaint.color = if (colorActive) accent(w, state, colorActive = true) else when (w.powerBand(raw)) {
                    -1 -> 0xFF18A979.toInt()
                    1 -> 0xFFE67E22.toInt()
                    else -> accent(w, state)
                }
                canvas.drawArc(oval, w.arcStart + zero * w.arcSweep, (pct - zero) * w.arcSweep, false, strokePaint)
            }

            WidgetType.PROGRESS_BAR -> {
                val pct = w.fraction(w.barValue(state, numeric(w, state) ?: return))
                val r = min(w.cornerRadius, dst.height() / 2f)
                if (w.visual != BasicTemplates.PROGRESS_FILL) {
                    fillPaint.color = if (dark) 0xFF1E293B.toInt() else 0xFFCBD5E1.toInt()
                    canvas.drawRoundRect(dst, r, r, fillPaint)
                }
                fillPaint.color = if (!colorActive && w.binding == "soc" && state.lowBattery) 0xFFEF4444.toInt()
                else accent(w, state, 0xFF18A979.toInt(), colorActive)
                val bar = RectF(dst.left, dst.top, dst.left + dst.width() * pct, dst.bottom)
                canvas.drawRoundRect(bar, r, r, fillPaint)
            }

            WidgetType.LAMP -> {
                if (w.lampKey == "ALL_STRIP") {
                    drawLampStrip(canvas, w, state)
                    return
                }
                textPaint.typeface = lampTypeface(theme, w)
                // 转向灯与常驻灯 1:1 严格跟随 MCU 报文位，禁止本地墙钟二次闪烁
                val active = state.hasLamp(w.lampKey)
                val blinkOn = !w.blinksLocally ||
                    ((live?.frameTime ?: SystemClock.elapsedRealtime()) / w.blinkMs) % 2L == 0L
                if (active && blinkOn) PriorityRegions.mark(canvas, dst.left, dst.top, dst.right, dst.bottom)
                // 大灯（近光/远光）用内置矢量图标：熄灭态淡色轮廓，点亮态近光绿 / 远光蓝
                if (w.lampKey == "low_beam" || w.lampKey == "high_beam") {
                    drawBeamIcon(canvas, dst, w.lampKey == "high_beam", active && blinkOn, dark)
                    return
                }
                if (!active || !blinkOn) {
                    // 转向灯：熄灭态完全隐藏，不显示灰色占位
                    return
                }
                val bmp = loadThemeBitmap(theme, asset)
                if (bmp != null) {
                    image(canvas, bmp, dst, w)
                } else if (w.lampKey == "turn_left" || w.lampKey == "turn_right") {
                    drawTurnIndicator(canvas, dst, w.lampKey == "turn_left", dark)
                } else {
                    fillPaint.color = 0xFFEF4444.toInt()
                    canvas.drawRoundRect(dst, 6f, 6f, fillPaint)
                    textPaint.color = Color.WHITE
                    textPaint.textSize = 12f
                    textPaint.textAlign = Paint.Align.CENTER
                    canvas.drawText(w.label.take(4), dst.centerX(), dst.centerY() + 4f, textPaint)
                }
            }

            WidgetType.PAGE_CARD -> {
                drawCenterPageCard(canvas, dst, state, dark, w.cornerRadius)
            }

            WidgetType.VIDEO_SLOT -> {
                if (showVideoSlotGuides) {
                    strokePaint.color = 0xAA38BDF8.toInt()
                    strokePaint.strokeWidth = 2f
                    canvas.drawRoundRect(dst, w.cornerRadius, w.cornerRadius, strokePaint)
                    textPaint.color = 0xCC38BDF8.toInt()
                    textPaint.textSize = 14f
                    textPaint.textAlign = Paint.Align.LEFT
                    canvas.drawText(
                        "VIDEO SLOT [${w.slotName}] (${w.x},${w.y}) ${w.width}x${w.height}",
                        dst.left + 10f,
                        dst.top + 22f,
                        textPaint,
                    )
                }
            }
        }
    }

    // Some Android 9 fonts have taller line metrics than the manufacturer's
    // fixed clock box. Use the original paint on unmodified labels only.
    private fun drawTopLabel(canvas: Canvas, w: ThemeWidget, dst: RectF, run: TextRun): Boolean {
        if (w.visual.isEmpty() || w.fontPath.isNotEmpty() || w.format != "%s" || w.effects != null) return false
        when {
            w.visual == SpecialTemplates.TOP_CLOCK && w.binding == "clock" && !w.bold && w.align == "left" &&
                w.fontSize == 26f && w.width == 92 && w.height == 36 ->
                l31Renderer.drawTopClock(canvas, run.text, dst.left, dst.centerY(), run.paint.color)
            w.visual == SpecialTemplates.TOP_MODE && w.binding == "drive_mode" && !w.bold && w.align == "center" &&
                w.fontSize == 17f && w.width == 76 && w.height == 26 ->
                l31Renderer.drawTopMode(canvas, run.text, dst.centerX(), dst.centerY(), run.paint.color)
            w.visual == SpecialTemplates.SAFETY_CLOCK && w.binding == "clock" && w.bold && w.align == "center" &&
                w.fontSize == 28f && w.width == 98 && w.height == 40 ->
                F510sSafetyOverlayRenderer.drawClock(canvas, run.text, dst.centerX(), dst.centerY(), run.paint.color)
            else -> return false
        }
        return true
    }

    private fun layoutText(
        run: TextRun, theme: ThemePackage, w: ThemeWidget, state: StandardVehicleState,
        text: String = resolveBindingText(w, state), colorActive: Boolean = false,
    ) {
        run.sourceText = text
        run.text = text
        run.colorActive = colorActive
        run.style = w
        run.advance = 0f
        run.ink.setEmpty()
        if (text.isEmpty()) return
        val p = run.paint
        // Runs belong to one immutable theme and are cleared on day/night and page changes.
        if (!run.initialized || w.modeTint) {
            // A state can move the baseline or change its box without changing its font.
            if (!run.initialized) run.baselineSize = -1f
            p.color = if (w.modeTint || w.binding == "powertrain_mode" || w.binding == "gear") {
                accent(w, state, colorActive = colorActive)
            } else {
                SpecialTemplates.topLabelColor(w, state, l31VisualPrefs)
                    ?: parseColorSafe(w.paintColor(state.themeDark, l31VisualPrefs, colorActive),
                        if (state.themeDark) Color.WHITE else 0xFF080D11.toInt())
            }
            p.typeface = resolveTypeface(theme, w.fontPath, w.bold)
            p.letterSpacing = if (w.visual == SpecialTemplates.SAFETY_CLOCK) .04f else 0f
            p.textAlign = when (w.align.lowercase()) {
                "left" -> Paint.Align.LEFT
                "right" -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            run.x = when(p.textAlign) {
                Paint.Align.LEFT -> w.x.toFloat()
                Paint.Align.RIGHT -> (w.x+w.width).toFloat()
                else -> w.x+w.width/2f
            }
            run.initialized = true
        }
        p.textSize = w.fontSize
        val bay = OfficialBay.label(w)
        p.isSubpixelText = bay?.lyric == true
        if (bay != null) run.text = bay.fit(p, text, w.width)
        val scroll = w.effects?.motions?.any { it.kind == EffectKind.SCROLL } == true
        if (w.overflow == "ellipsis") {
            // Only fit the height. A scroll animation still needs the full text and advance.
            if (p.fontSpacing > w.height) p.textSize *= w.height / p.fontSpacing
            if (!scroll && p.measureText(text) > w.width) {
                run.text = if (p.measureText("…") > w.width) "" else
                    TextUtils.ellipsize(text, p, w.width.toFloat(), TextUtils.TruncateAt.END)
                        .toString().ifEmpty { "…" }
                if (run.text.isEmpty()) return
            }
        }
        var advance = if (scroll || p.textAlign != Paint.Align.LEFT || w.overflow == "fit")
            p.measureText(run.text) else 0f
        if (w.overflow == "fit" && bay == null) {
            val factor = min(if (scroll) 1f else w.width / advance.coerceAtLeast(1f), w.height / p.fontSpacing)
            if (factor < 1f) {
                p.textSize *= factor
                advance = p.measureText(run.text)
            }
        }
        run.advance = advance
        if (run.baselineSize != p.textSize) {
            // Top bar labels keep the original baseline offsets at their design size.
            // Resized or restyled labels follow the same editable text layout and clipping.
            val offset = when {
                bay != null -> bay.offset
                w.fontPath.isEmpty() && w.visual == SpecialTemplates.TOP_CLOCK -> p.textSize * (9f / 26f)
                w.fontPath.isEmpty() && w.visual == SpecialTemplates.TOP_MODE -> p.textSize * (5f / 17f)
                else -> p.fontMetrics.let { -(it.ascent + it.descent) / 2f }
            }
            if (bay != null && bay.unitSize > 0f) run.x = bay.right(w, p)
            run.y = w.y + w.height/2f + offset
            run.baselineSize = p.textSize
        }
        val left = when (p.textAlign) {
            Paint.Align.LEFT -> run.x
            Paint.Align.RIGHT -> run.x-advance
            else -> run.x-advance/2f
        }
        p.getTextBounds(run.text,0,run.text.length,run.ink)
        run.ink.offset(left.roundToInt(),run.y.roundToInt())
        if (w.overflow != "legacy" && !run.ink.intersect(w.x, w.y, w.x+w.width, w.y+w.height))
            run.ink.setEmpty()
    }

    /** All layers share the body's fitted destination, including its transparent margins. */
    private fun drawCarSkin(
        canvas: Canvas, theme: ThemePackage, widget: ThemeWidget, dst: RectF, state: StandardVehicleState,
    ) {
        val skin = widget.carSkin ?: return
        val word = state.validBodyWord()
        for (i in 0 until skin.layerCount) {
            val path = skin.imageAt(i, word) ?: continue
            val bitmap = loadThemeBitmap(theme, path, widget)
            if (i == 0) {
                if (bitmap == null) return
                val scale = min(dst.width() / bitmap.width, dst.height() / bitmap.height)
                dst.inset((dst.width() - bitmap.width * scale) / 2, (dst.height() - bitmap.height * scale) / 2)
            }
            if (bitmap != null) canvas.drawBitmap(bitmap, null, dst, imgPaint)
        }
    }

    private fun image(c: Canvas, bmp: Bitmap, dst: RectF, w: ThemeWidget) {
        c.save()
        c.clipRect(dst)
        val rect = RectF(dst)
        if (w.imageFit != "stretch") {
            val sx = dst.width() / bmp.width
            val sy = dst.height() / bmp.height
            val scale = if (w.imageFit == "crop") max(sx, sy) else min(sx, sy)
            rect.inset((dst.width() - bmp.width * scale) / 2, (dst.height() - bmp.height * scale) / 2)
        }
        if (w.effects?.clipCorners == true && w.cornerRadius > 0f) {
            val imageBounds = if (w.imageFit == "fit") rect else dst
            val radius = min(w.cornerRadius, min(imageBounds.width(), imageBounds.height()) * .5f)
            imageCorners.rewind()
            imageCorners.addRoundRect(imageBounds, radius, radius, Path.Direction.CW)
            c.clipPath(imageCorners)
        }
        if (w.visual == OriginalCarParts.PART && w.imageFit == "stretch") w.projectCarPart(c, rect)
        c.drawBitmap(bmp, null, rect, if (w.visual == OriginalCarParts.PART) partPaint else imgPaint)
        c.restore()
    }

    /** 玻璃卡片描边（BACKGROUND.border*）：线宽贴边居中，圆角随 cornerRadius 内收。 */
    private fun drawGlassBorder(canvas: Canvas, w: ThemeWidget, dst: RectF, dark: Boolean) {
        val bw = w.borderWidth
        if (bw <= 0f) return
        val base = parseColorSafe(
            if (dark) w.borderColorDark else w.borderColorLight,
            if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(),
        )
        strokePaint.color = base
        strokePaint.alpha = (w.borderOpacity.coerceIn(0, 100) * 255 + 50) / 100
        strokePaint.strokeWidth = bw
        val half = bw * 0.5f
        val r = (w.cornerRadius - half).coerceAtLeast(0f)
        scratchRect.set(dst.left + half, dst.top + half, dst.right - half, dst.bottom - half)
        canvas.drawRoundRect(scratchRect, r, r, strokePaint)
    }

    /**
     * `media.cover` 实时封面：取 [ThemeMediaState.coverBitmap] 按圆角裁切居中铺满；无曲目/无封面返回 false，
     * 由调用方回退主题内置静态素材。
     */
    private fun drawDynamicCover(canvas: Canvas, w: ThemeWidget, dst: RectF, dark: Boolean): Boolean {
        val original = ThemeMediaState.coverBitmap?.takeIf { !it.isRecycled && ThemeMediaState.hasTrack } ?: return false
        // The native artwork is square. An author changing its aspect ratio gets a
        // regular editable image with its original proportions and no extra crop pass.
        val bmp = if (w.visual == BasicTemplates.COVER_TONE && w.width == w.height)
            l31Renderer.processedAlbum(original, ThemeMediaState.coverRevision, !dark)
        else original
        val wpx = bmp.width.toFloat()
        val hpx = bmp.height.toFloat()
        if (wpx <= 0f || hpx <= 0f) return false
        canvas.save()
        if (w.cornerRadius > 0f) {
            val r = min(w.cornerRadius, min(dst.width(), dst.height()) * 0.5f)
            scratchRect.set(dst)
            canvas.clipPath(Path().apply { addRoundRect(scratchRect, r, r, Path.Direction.CW) })
        } else {
            canvas.clipRect(dst)
        }
        if (w.visual == SpecialTemplates.BAY_COVER && w.imageFit == "stretch") {
            scratchRect.set(dst)
        } else {
            val sc = max(dst.width() / wpx, dst.height() / hpx)
            val dw = wpx * sc
            val dh = hpx * sc
            val left = dst.left + (dst.width() - dw) * 0.5f
            val top = dst.top + (dst.height() - dh) * 0.5f
            scratchRect.set(left, top, left + dw, top + dh)
        }
        canvas.drawBitmap(bmp, null, scratchRect, imgPaint)
        canvas.restore()
        return true
    }

    /**
     * `media.cover_ambient` 实时氛围底图：当前曲目封面 -> 低分辨率模糊底（换封面即重算）-> 日夜遮罩 + 两团主色光晕
     * （播放时随 [LiveScene.ambientFrameTime] 缓慢漂移，暂停冻结）。无曲目/无封面时回退静态素材 `assets/stage_*.png`。
     */
    private fun drawMediaAmbient(canvas: Canvas, theme: ThemePackage, w: ThemeWidget, dst: RectF, state: StandardVehicleState) {
        val dark = state.themeDark
        val playing = ThemeMediaState.playing
        val cover =
            ThemeMediaState.coverBitmap?.takeIf { !it.isRecycled && ThemeMediaState.hasTrack }
        val now = live?.ambientFrameTime ?: SystemClock.elapsedRealtime()
        val t = mediaAnimationSeconds(now, playing && cover != null)
        val ambient = if (cover != null) ensureAmbientBitmap(cover) else null
        canvas.save()
        canvas.clipRect(dst)
        if (ambient == null) {
            val fallback = loadThemeBitmap(theme, w.asset(dark)) ?: loadThemeBitmap(theme, w.asset(!dark))
            if (fallback != null) {
                canvas.drawBitmap(fallback, null, dst, imgPaint)
            } else {
                canvas.drawColor(if (dark) 0xFF120C22.toInt() else 0xFFEFE9F6.toInt())
            }
            inAmbientSpace(canvas, dst) { drawAmbientGlows(canvas, dark, 0f, 0.35f) }
        } else {
            canvas.drawBitmap(ambient, null, dst, imgPaint)
            inAmbientSpace(canvas, dst) {
                drawAmbientVeil(canvas, dark)
                drawAmbientGlows(canvas, dark, t, if (playing) 1f else 0.35f)
            }
        }
        canvas.restore()
    }

    /** 遮罩/光晕按 1280×480 设计坐标绘制，随组件矩形等比映射。 */
    private inline fun inAmbientSpace(canvas: Canvas, dst: RectF, block: () -> Unit) {
        canvas.save()
        canvas.translate(dst.left, dst.top)
        canvas.scale(dst.width() / 1280f, dst.height() / 480f)
        block()
        canvas.restore()
    }

    /** 光晕时钟：只在播放且有封面时前进（暂停冻结在当前位置，恢复不跳变）。 */
    private fun mediaAnimationSeconds(nowMs: Long, running: Boolean): Float {
        if (running) {
            if (mediaAnimLastMs != 0L) mediaAnimClockMs += (nowMs - mediaAnimLastMs).coerceIn(0L, 500L)
            mediaAnimLastMs = nowMs
        } else {
            mediaAnimLastMs = 0L
        }
        return mediaAnimClockMs / 1000f
    }

    private fun glowArgb(alpha: Float, r: Int, g: Int, b: Int): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun drawAmbientVeil(canvas: Canvas, dark: Boolean) {
        fillPaint.alpha = 255
        if (dark) {
            // 必须显式 Int 字面量：长整型 color 重载是 API 29+，车机为 API 28。
            fillPaint.shader = LinearGradient(0f, 0f, 0f, 480f, 0x57080610.toInt(), 0x8F080610.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, 1280f, 480f, fillPaint)
            fillPaint.shader =
                RadialGradient(
                    640f, 240f, 760f,
                    intArrayOf(0x00000000, 0x00000000, 0x6B000000),
                    floatArrayOf(0f, 260f / 760f, 1f),
                    Shader.TileMode.CLAMP,
                )
            canvas.drawRect(0f, 0f, 1280f, 480f, fillPaint)
        } else {
            fillPaint.shader = null
            fillPaint.color = 0x94F7F6FB.toInt() // rgba(247,246,251,0.58)
            canvas.drawRect(0f, 0f, 1280f, 480f, fillPaint)
            fillPaint.shader = LinearGradient(0f, 0f, 0f, 480f, 0x47FFFFFF, 0x05FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, 1280f, 480f, fillPaint)
            fillPaint.shader =
                RadialGradient(
                    640f, 240f, 780f,
                    intArrayOf(0x00000000, 0x00000000, 0x29786E8C),
                    floatArrayOf(0f, 280f / 780f, 1f),
                    Shader.TileMode.CLAMP,
                )
            canvas.drawRect(0f, 0f, 1280f, 480f, fillPaint)
        }
        fillPaint.shader = null
        fillPaint.color = Color.BLACK
    }

    private fun drawAmbientGlows(canvas: Canvas, dark: Boolean, t: Float, amp: Float) {
        val x1 = 880f + 90f * kotlin.math.sin(t * 0.21f)
        val y1 = 150f + 70f * kotlin.math.cos(t * 0.17f)
        val x2 = 380f + 100f * kotlin.math.cos(t * 0.13f)
        val y2 = 360f + 60f * kotlin.math.sin(t * 0.19f)
        glowPaint.xfermode = if (dark) screenXfer else null
        glowPaint.shader =
            RadialGradient(
                0f, 0f, 380f,
                intArrayOf(glowArgb((if (dark) 0.085f else 0.13f) * amp, 255, 86, 140), 0x00FF568C),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        canvas.save()
        canvas.translate(x1, y1)
        canvas.scale(1.25f, 0.92f)
        canvas.drawCircle(0f, 0f, 380f, glowPaint)
        canvas.restore()
        glowPaint.shader =
            RadialGradient(
                0f, 0f, 410f,
                intArrayOf(glowArgb((if (dark) 0.07f else 0.10f) * amp, 96, 120, 255), 0x006078FF),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        canvas.save()
        canvas.translate(x2, y2)
        canvas.scale(1.2f, 0.9f)
        canvas.drawCircle(0f, 0f, 410f, glowPaint)
        canvas.restore()
        glowPaint.shader = null
        glowPaint.xfermode = null
    }

    private fun ensureAmbientBitmap(cover: Bitmap): Bitmap? {
        val rev = ThemeMediaState.coverRevision
        ambientBitmap?.takeIf { !it.isRecycled && ambientSource === cover && ambientRevision == rev }?.let { return it }
        ambientSource = cover
        ambientRevision = rev
        ambientBitmap?.takeIf { !it.isRecycled }?.recycle()
        ambientBitmap = buildAmbientBitmap(cover)
        return ambientBitmap
    }

    /** 封面中心裁带 -> 64×24（近似 preview 的 cover 1.22× 放大 + 54px 模糊）-> 盒式模糊。 */
    private fun buildAmbientBitmap(cover: Bitmap): Bitmap? {
        val w = 64
        val h = 24
        val cw = cover.width.toFloat()
        val ch = cover.height.toFloat()
        val out = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        if (cw > 0f && ch > 0f) {
            val canvas = Canvas(out)
            val scale = max(w / cw, h / ch) * 1.22f
            val sw = (w / scale).coerceAtMost(cw)
            val sh = (h / scale).coerceAtMost(ch)
            val sx = ((cw - sw) * 0.5f).toInt().coerceIn(0, cover.width - 1)
            val sy = ((ch - sh) * 0.5f).toInt().coerceIn(0, cover.height - 1)
            val src = Rect(sx, sy, (sx + sw.toInt()).coerceIn(sx + 1, cover.width), (sy + sh.toInt()).coerceIn(sy + 1, cover.height))
            canvas.drawBitmap(cover, src, scratchRect.apply { set(0f, 0f, w.toFloat(), h.toFloat()) }, imgPaint)
            canvas.setBitmap(null)
            boxBlur(out, 2)
        }
        return out
    }

    private fun boxBlur(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (radius <= 0 || w <= 0 || h <= 0) return
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(2) {
            blurPass(px, tmp, w, h, radius, horizontal = true)
            blurPass(tmp, px, w, h, radius, horizontal = false)
        }
        bitmap.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val outer = if (horizontal) h else w
        val inner = if (horizontal) w else h
        val span = r * 2 + 1
        for (o in 0 until outer) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val i = indexOf(o, k.coerceIn(0, inner - 1), w, horizontal)
                val p = src[i]
                sa += p ushr 24; sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (t in 0 until inner) {
                dst[indexOf(o, t, w, horizontal)] =
                    ((sa / span) shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
                val outIdx = t - r
                val inIdx = t + r + 1
                val po = src[indexOf(o, outIdx.coerceIn(0, inner - 1), w, horizontal)]
                val pi = src[indexOf(o, inIdx.coerceIn(0, inner - 1), w, horizontal)]
                sa += (pi ushr 24) - (po ushr 24)
                sr += ((pi shr 16) and 0xFF) - ((po shr 16) and 0xFF)
                sg += ((pi shr 8) and 0xFF) - ((po shr 8) and 0xFF)
                sb += (pi and 0xFF) - (po and 0xFF)
            }
        }
    }

    private fun indexOf(outer: Int, inner: Int, w: Int, horizontal: Boolean): Int =
        if (horizontal) outer * w + inner else inner * w + outer

    private fun shadowColor(shadow: WidgetShadow, dark: Boolean): Int =
        parseColorSafe(if (dark) shadow.colorDark else shadow.colorLight, Color.TRANSPARENT)

    private fun textWithShadow(paint: Paint, shadow: WidgetShadow?, dark: Boolean): Paint {
        if (shadow == null) return paint
        shadowTextPaint.set(paint)
        shadowTextPaint.setShadowLayer(shadow.blur, shadow.dx, shadow.dy, shadowColor(shadow, dark))
        return shadowTextPaint
    }

    private fun drawGearStrip(
        canvas: Canvas, dst: RectF, gear: String, dark: Boolean, accent: Int, fontSize: Float, shadow: WidgetShadow?,
    ) {
        val gears = arrayOf("P", "R", "N", "D")
        val step = dst.width() / gears.size
        textPaint.textAlign = Paint.Align.CENTER
        for (i in gears.indices) {
            val g = gears[i]
            val act = g.equals(gear, ignoreCase = true)
            textPaint.textSize = if (act) fontSize else fontSize * 0.78f
            textPaint.typeface = if (act) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            textPaint.color = when {
                act && g == "R" -> 0xFFEF4444.toInt()
                act -> accent
                dark -> 0xFF64748B.toInt()
                else -> 0xFF94A3B8.toInt()
            }
            val cx = dst.left + step * (i + 0.5f)
            canvas.drawText(g, cx, dst.centerY() + textPaint.textSize * 0.35f, textWithShadow(textPaint, shadow, dark))
        }
    }

    /** 转向灯矢量三角：圆角实心箭头，点亮为绿（昼 #248A3D / 夜 #30D158），不亮时不调用。 */
    private fun drawTurnIndicator(canvas: Canvas, dst: RectF, left: Boolean, dark: Boolean) {
        val color = if (dark) 0xFF30D158.toInt() else 0xFF248A3D.toInt()
        val w = dst.width()
        val h = dst.height()
        val inset = min(w, h) * 0.14f
        val l = dst.left
        val t = dst.top
        val path = Path()
        if (left) {
            path.moveTo(l + w - inset, t + inset)
            path.lineTo(l + inset, t + h / 2f)
            path.lineTo(l + w - inset, t + h - inset)
        } else {
            path.moveTo(l + inset, t + inset)
            path.lineTo(l + w - inset, t + h / 2f)
            path.lineTo(l + inset, t + h - inset)
        }
        path.close()
        fillPaint.color = color
        fillPaint.alpha = 255
        fillPaint.style = Paint.Style.FILL
        strokePaint.color = color
        strokePaint.strokeWidth = inset * 1.05f
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
    }

    /** 大灯图标：D 形灯罩 + 光线（近光斜向下、远光水平），与 preview.html 的 drawBeamIcon 同形。 */
    private fun drawBeamIcon(canvas: Canvas, dst: RectF, high: Boolean, active: Boolean, dark: Boolean) {
        val color =
            when {
                !active -> if (dark) 0xFF1F2A3A.toInt() else 0xFFCBD5E1.toInt()
                high -> if (dark) 0xFF38BDF8.toInt() else 0xFF0284C7.toInt()
                else -> if (dark) 0xFF34D399.toInt() else 0xFF059669.toInt()
            }
        val sx = dst.width() / 28f
        val sy = dst.height() / 22f
        fun px(x: Float) = dst.left + x * sx
        fun py(y: Float) = dst.top + y * sy
        val body = Path()
        body.moveTo(px(4f), py(5f))
        body.lineTo(px(9f), py(5f))
        body.cubicTo(px(13f), py(5f), px(16f), py(8f), px(16f), py(11f))
        body.cubicTo(px(16f), py(14f), px(13f), py(17f), px(9f), py(17f))
        body.lineTo(px(4f), py(17f))
        body.close()
        fillPaint.color = color
        fillPaint.alpha = 255
        canvas.drawPath(body, fillPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = max(1.6f, 2f * min(sx, sy))
        strokePaint.strokeCap = Paint.Cap.ROUND
        val rays =
            if (high) arrayOf(floatArrayOf(18f, 7f, 26f, 7f), floatArrayOf(19f, 11f, 27f, 11f), floatArrayOf(18f, 15f, 26f, 15f))
            else arrayOf(floatArrayOf(18f, 7f, 26f, 11f), floatArrayOf(18f, 11f, 27f, 15.5f), floatArrayOf(17.5f, 15f, 24.5f, 18.5f))
        for (r in rays) canvas.drawLine(px(r[0]), py(r[1]), px(r[2]), py(r[3]), strokePaint)
    }

    private fun drawLampStrip(canvas: Canvas, w: ThemeWidget, state: StandardVehicleState) {
        val items =
            layoutLampStripItems(
                w.x.toFloat(),
                w.y.toFloat(),
                (w.x + w.width).toFloat(),
                (w.y + w.height).toFloat(),
                state,
            )
        if (items.isEmpty()) return
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        for (item in items) {
            fillPaint.color = item.colorArgb
            val r = RectF(item.left, item.top, item.right, item.bottom)
            PriorityRegions.mark(canvas, r.left, r.top, r.right, r.bottom)
            val corner = min(4f, r.height() / 3f)
            canvas.drawRoundRect(r, corner, corner, fillPaint)
            textPaint.textSize = if (r.height() < 16f) 9.5f else 11.5f
            val maxW = (r.width() - 4f).coerceAtLeast(1f)
            val measured = textPaint.measureText(item.label).coerceAtLeast(1f)
            if (measured > maxW) textPaint.textSize *= maxW / measured
            val fm = textPaint.fontMetrics
            val ty = r.centerY() - (fm.ascent + fm.descent) / 2f
            textPaint.color = when (item.colorArgb) {
                F510sSafetyOverlayRenderer.COLOR_SEMANTIC_AMBER,
                F510sSafetyOverlayRenderer.COLOR_SEMANTIC_GREEN,
                F510sSafetyOverlayRenderer.COLOR_SEMANTIC_GRAY -> Color.BLACK
                else -> Color.WHITE
            }
            canvas.drawText(item.label, r.centerX(), ty, textPaint)
        }
    }

    internal data class LampStripItem(
        val key: String,
        val label: String,
        val colorArgb: Int,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    companion object {
        fun isL31Theme(theme: ThemePackage): Boolean =
            theme.manifest.id == L31Constants.THEME_ID

        fun isNavVectorTheme(theme: ThemePackage?): Boolean =
            resolveThemeCapabilities(theme?.manifest?.id).usesNavProtocol

        fun isL31TopBarTheme(theme: ThemePackage?): Boolean =
            resolveThemeCapabilities(theme?.manifest?.id).usesL31SafetyTopBar

        fun isNavRoadAnimationActive(
            theme: ThemePackage?,
            state: StandardVehicleState,
            navSnapshot: ClusterNavSnapshot,
            allowSimSpeed: Boolean = false,
            allowOfflineFallback: Boolean = false,
        ): Boolean {
            if (!isNavVectorTheme(theme) && theme?.usesRoadWidgets != true) return false
            return NavRoadMotionController.resolveAuthoritativeSpeedKmh(
                snap = navSnapshot,
                vehicleState = state,
                allowSimSpeed = allowSimSpeed,
                allowOfflineFallback = allowOfflineFallback,
            ) > 0f
        }

        internal inline fun resolveSmoothingActive(
            activeKind: ActiveRenderKind,
            legacySmoothing: () -> Boolean,
            l31Smoothing: () -> Boolean,
        ): Boolean = when (activeKind) {
            ActiveRenderKind.L31 -> l31Smoothing()
            ActiveRenderKind.LEGACY -> legacySmoothing()
        }

        /**
         * 为传统主题的 ALL_STRIP 计算所有活跃灯徽章的布局矩形（零 take(12) 静默截断，自动多行排布）。
         */
        internal fun layoutLampStripItems(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            state: StandardVehicleState,
        ): List<LampStripItem> {
            val show = state.activeLamps.filter {
                it != "turn_left" && it != "turn_right" && !(it == "hv" && state.hasLamp("hv_ready"))
            }.distinct()
            if (show.isEmpty()) return emptyList()
            val width = (right - left).coerceAtLeast(1f)
            val height = (bottom - top).coerceAtLeast(1f)
            val gapX = 4f
            val gapY = 2f
            val singleRowMax = ((width + gapX) / 56f).toInt().coerceAtLeast(1)
            val rows = if (show.size <= singleRowMax) 1 else 2
            val perRow = (show.size + rows - 1) / rows
            val cellW = ((width - gapX * (perRow - 1)) / perRow).coerceAtLeast(1f)
            val cellH = ((height - gapY * (rows - 1)) / rows).coerceAtLeast(1f)
            return show.mapIndexed { idx, key ->
                val row = idx / perRow
                val col = idx % perRow
                val x0 = left + col * (cellW + gapX)
                val y0 = top + row * (cellH + gapY)
                LampStripItem(
                    key = key,
                    label = shortLampLabel(key),
                    colorArgb = F510sSafetyOverlayRenderer.resolveSemanticColor(key, state)
                        ?: F510sSafetyOverlayRenderer.COLOR_M_RED,
                    left = x0,
                    top = y0,
                    right = x0 + cellW,
                    bottom = y0 + cellH,
                )
            }
        }

        private fun shortLampLabel(key: String): String = when (key) {
            "hv" -> "HV"
            "hv_ready" -> "READY"
            "low_beam" -> "近光"
            "high_beam" -> "远光"
            "side_marker" -> "示廓"
            "front_fog" -> "前雾"
            "rear_fog" -> "后雾"
            "lam_off" -> "车道"
            "door_open" -> "车门"
            "hood_open" -> "机盖"
            "trunk_open" -> "尾门"
            "antitheft" -> "防盗"
            "seat_belt" -> "主带"
            "seat_belt2" -> "副带"
            "airbag" -> "气囊"
            "epb_work" -> "P驻车"
            "epb_fault" -> "EPB"
            "avh_work" -> "AVH"
            "avh_fault" -> "AV!"
            "tire_pressure" -> "胎压"
            "eps_fault" -> "EPS"
            "esc_work" -> "ESC"
            "esc_off" -> "ESCF"
            "hdc" -> "HDC"
            "adas_collision" -> "FCW"
            "abs_fault" -> "ABS"
            "brake_system" -> "制动"
            "power_recycle" -> "回收"
            "charging_line" -> "枪连"
            "charging_status" -> "充电"
            "batt_heat" -> "加热"
            "soc_low" -> "低电"
            "batt_12v_fault" -> "12V"
            "thermal_runaway" -> "失控"
            "vehicle_fault" -> "整车"
            "insulated_fault" -> "绝缘"
            "power_limit" -> "限功"
            "motor_overheat" -> "电机"
            "evp_fault" -> "EVP"
            "water_overheat" -> "水温"
            "trans_mlf" -> "变速"
            "gpf_warn" -> "GPF"
            "engine_fault" -> "发故"
            "eng_oil_prs" -> "机油"
            else -> key.take(4).uppercase()
        }
    }

    private fun drawCenterPageCard(canvas: Canvas, dst: RectF, state: StandardVehicleState, dark: Boolean, radius: Float) {
        fillPaint.color = if (dark) 0xD0121B28.toInt() else 0xD8FFFFFF.toInt()
        canvas.drawRoundRect(dst, radius, radius, fillPaint)
        strokePaint.color = if (dark) 0x3338BDF8 else 0x220F172A
        strokePaint.strokeWidth = 1.5f
        canvas.drawRoundRect(dst, radius, radius, strokePaint)

        val fg = if (dark) 0xFFE8EDF4.toInt() else 0xFF0F172A.toInt()
        val sub = if (dark) 0xFF94A3B8.toInt() else 0xFF475569.toInt()
        val accent = 0xFF2F7CF6.toInt()
        val title = pageTitle(state.curPage)

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 16f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.color = accent
        canvas.drawText("● 分页 ${state.curPage} · $title", dst.left + 22f, dst.top + 32f, textPaint)

        val pages = ThemePages.CARD_PAGES
        for (i in pages.indices) {
            fillPaint.color = if (pages[i] == state.curPage) accent else (if (dark) 0xFF334155.toInt() else 0xFFCBD5E1.toInt())
            canvas.drawCircle(dst.right - 92f + i * 16f, dst.top + 26f, if (pages[i] == state.curPage) 5f else 3.5f, fillPaint)
        }

        val cx = dst.centerX()
        val cy = dst.centerY()
        textPaint.textAlign = Paint.Align.CENTER
        val footer = dst.bottom - if (state.faultPopupId > 0) 64f else 28f
        fun centered(value: String, baseline: Float, size: Float, width: Float = dst.width() - 32f) {
            if (width <= 0f) return
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = size
            val measured = textPaint.measureText(value)
            if (measured > width) textPaint.textSize *= width / measured
            canvas.drawText(value, cx, baseline, textPaint)
        }
        when (state.curPage) {
            0 -> {
                strokePaint.color = accent
                strokePaint.strokeWidth = 2f
                val car = RectF(cx - 56f, cy - 92f, cx + 56f, cy + 92f)
                canvas.drawRoundRect(car, 28f, 28f, strokePaint)
                textPaint.color = fg
                textPaint.textSize = 18f
                canvas.drawText(state.driveStatusText(), cx, cy + 6f, textPaint)
                val warning = state.pageDoorWarning()
                textPaint.color = if (warning != null) 0xFFEF4444.toInt() else sub
                if (warning != null || state.faultPopupId <= 0)
                    centered(warning ?: "暂无门盖告警", footer, 14f)
            }
            1 -> {
                textPaint.color = fg
                textPaint.textSize = 36f
                canvas.drawText("${state.evRangeKm} km", cx - dst.width() * 0.22f, cy - 6f, textPaint)
                canvas.drawText(if (state.powertrain == "PHEV") "${state.fuelRangeKm} km" else "--", cx + dst.width() * 0.22f, cy - 6f, textPaint)
                textPaint.color = sub
                textPaint.textSize = 15f
                canvas.drawText("纯电续航", cx - dst.width() * 0.22f, cy + 28f, textPaint)
                canvas.drawText("燃油续航", cx + dst.width() * 0.22f, cy + 28f, textPaint)
                centered("小计 ${"%.1f".format(state.tripKm)} km · 实时 ${state.powerKw} kW", footer, 15f)
            }
            2 -> {
                val labels = arrayOf("左前 LF", "右前 RF", "左后 LR", "右后 RR")
                val dx = dst.width() * 0.24f
                val dy = dst.height() * 0.19f
                val pts = arrayOf(cx - dx to cy - dy, cx + dx to cy - dy, cx - dx to cy + dy, cx + dx to cy + dy)
                for (i in 0..3) {
                    val warn = L31AuroraWingLogic.isTireAbnormal(state, i)
                    if (warn) PriorityRegions.mark(canvas, pts[i].first - 74f, pts[i].second - 29f,
                        pts[i].first + 74f, pts[i].second + 28f)
                    textPaint.color = when {
                        !warn -> fg
                        state.modelId == "F510S" || state.modelId == "F410S" -> F510sSafetyOverlayRenderer.COLOR_SEMANTIC_AMBER
                        else -> 0xFFEF4444.toInt()
                    }
                    textPaint.textSize = 26f
                    val pressure = state.tirePressureKpa(i)?.let { "$it kPa" } ?: "—"
                    canvas.drawText(pressure, pts[i].first, pts[i].second, textPaint)
                    textPaint.color = sub
                    textPaint.textSize = 14f
                    val temperature = state.tireTemperatureC(i)?.let { "$it°C" } ?: "—"
                    canvas.drawText("${labels[i]} · $temperature", pts[i].first, pts[i].second + 24f, textPaint)
                }
            }
            4 -> {
                val message = InstrumentSignals.text("adas_popup", state).orEmpty()
                if (state.adasPopupId > 0) PriorityRegions.mark(canvas, dst.left + 16f, cy - 20f, dst.right - 16f, cy + 12f)
                textPaint.color = if (message.isEmpty()) sub else fg
                centered(message.ifEmpty { "暂无驾驶辅助提示" }, cy + 6f, 20f)
            }
            else -> {
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = fg
                textPaint.textSize = 16f
                val x0 = dst.left + 32f
                canvas.drawText("车型标识: ${state.modelId} (${state.powertrain})", x0, dst.top + 96f, textPaint)
                canvas.drawText("总里程  : ${state.odoKm} km (HEV ${state.hevOdoKm} km)", x0, dst.top + 136f, textPaint)
                canvas.drawText("故障位图: W1=0x${state.lampWord1.toString(16)}  W2=0x${state.lampWord2.toString(16)}", x0, dst.top + 176f, textPaint)
                canvas.drawText("软件版本: ${state.swVersion.ifBlank { "—" }}", x0, dst.top + 216f, textPaint)
            }
        }

        if (state.faultPopupId > 0 && dst.width() > 48f) {
            fillPaint.color = 0xE6EF4444.toInt()
            val banner = RectF(dst.left + 16f, dst.bottom - 52f, dst.right - 16f, dst.bottom - 12f)
            PriorityRegions.mark(canvas, banner.left, banner.top, banner.right, banner.bottom)
            canvas.drawRoundRect(banner, 8f, 8f, fillPaint)
            textPaint.color = Color.WHITE
            centered(InstrumentSignals.text("fault_popup", state).orEmpty(), banner.centerY() + 6f, 16f, banner.width() - 16f)
        }
    }

    private fun numeric(w: ThemeWidget, s: StandardVehicleState) = when (w.binding) {
        "speed_kmh" -> smoothSpeed
        "power_pct" -> smoothPower
        else -> Signals.number(w.binding, s)
    }

    private fun loadThemeBitmap(theme: ThemePackage, relPath: String, car: ThemeWidget? = null): Bitmap? {
        if (relPath.isBlank() || theme.rootDirPath.isBlank()) return null
        val indexed = livePaths[relPath]
        val full = indexed ?: File(theme.rootDirPath).child(relPath)
        // In the editor, reuse the same decode while dragging between nearby sizes.
        val preview = if (indexed == null) car else null
        val width = if (preview != null) ((preview.width + 255) / 256) * 256 else 0
        val height = if (preview != null) ((preview.height + 255) / 256) * 256 else 0
        val key = if (indexed != null) relPath else "${full.absolutePath}@${full.lastModified()}:$width:$height"
        bitmapCache.get(key)?.let { return it }
        val target = if (preview != null) ImageTarget().apply { include(width, height, carLayer = true) }
            else targetSizes[relPath]
        val options = if (target != null && target.needsBounds) {
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                BitmapFactory.decodeFile(full.absolutePath, this)
                inSampleSize = target.sample(outWidth, outHeight)
                inJustDecodeBounds = false
            }
        } else null
        return BitmapFactory.decodeFile(full.absolutePath, options)?.also { bitmapCache.put(key, it) }
    }

    // Older layouts use the preceding label's font for fallback badges and arrows.
    // Resolve that style from the layout, independent of which nodes needed repainting.
    private fun lampTypeface(theme: ThemePackage, w: ThemeWidget): Typeface {
        if (live == null) return textPaint.typeface ?: Typeface.DEFAULT
        return lampFaces.getOrPut(w.id) {
            val ordered = theme.scene.ordered
            var i = ordered.indexOf(w)
            while (--i >= 0) {
                val label = ordered[i]
                if (label.topSafety != w.topSafety) break
                if (label.type == WidgetType.TEXT) {
                    if (label.binding == "gear_strip") break
                    return@getOrPut resolveTypeface(theme, label.fontPath, label.bold)
                }
                if (label.type == WidgetType.PAGE_CARD || label.lampKey == "ALL_STRIP")
                    return@getOrPut Typeface.DEFAULT_BOLD
            }
            Typeface.DEFAULT
        }
    }

    private fun resolveTypeface(theme: ThemePackage, fontPath: String, bold: Boolean): Typeface {
        if (fontPath.isNotBlank() && theme.rootDirPath.isNotBlank()) {
            val indexed = livePaths[fontPath]
            val full = indexed ?: File(theme.rootDirPath).child(fontPath)
            if (indexed != null || full.isFile) {
                return fontCache.computeIfAbsent(full.absolutePath + ":" + bold) {
                    val face = runCatching { Typeface.createFromFile(full) }.getOrDefault(Typeface.DEFAULT)
                    if (bold && !face.isBold && face.weight < 600) Typeface.create(face, Typeface.BOLD) else face
                }
            }
        }
        return if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int =
        colors[hex] ?: runCatching { Color.parseColor(hex).also { colors[hex] = it } }.getOrDefault(fallback)

    private fun adjustBrightness(color: Int, factor: Float): Int {
        val r = min(255, max(0, (Color.red(color) * factor).roundToInt()))
        val g = min(255, max(0, (Color.green(color) * factor).roundToInt()))
        val b = min(255, max(0, (Color.blue(color) * factor).roundToInt()))
        return Color.rgb(r, g, b)
    }
}

internal fun resolveBindingText(w: ThemeWidget, st: StandardVehicleState): String {
    if (w.binding == "clock" && (w.visual == SpecialTemplates.TOP_CLOCK || w.visual == SpecialTemplates.SAFETY_CLOCK) &&
        (st.clockText.isBlank() || st.vehicleFresh == false)) return w.format.replace("%s", "--:--").replace("%%", "%")
    if (Signals.unavailable(w.binding, st) && w.binding.isNotEmpty()) return "—"
    if (w.isDialPower) {
        val pct = st.powerPct.coerceIn(-100, 100)
        val value = when {
            w.visual == OfficialDial.KW && w.binding == "power_kw" -> {
                if (L31AuroraWingLogic.isPowerDirectionMismatch(st.powerKw, pct)) "—"
                else L31AuroraWingLogic.formatPowerKw(st.powerKw)
            }
            w.visual == OfficialDial.PERCENT && w.binding == "power_pct" ->
                OfficialDial.percentage(st.powerKw, pct)
            else -> null
        }
        if (value != null) return if (value.isEmpty()) "" else w.format.replace("%s", value).replace("%%", "%")
    }
    val raw: Any = when (w.binding) {
        "" -> return w.format
        "nav.routeRemainDis", "nav.sapaDist" -> if (w.visual == BasicTemplates.NAV_DISTANCE)
            BindingFrame.current.number(w.binding)?.let { F510sAmapNavVectorLogic.formatDistanceCompact(it.toInt()) } ?: "—"
        else BindingFrame.current.text(w.binding) ?: "—"
        "nav.etaText" -> if (w.visual == BasicTemplates.NAV_ETA)
            F510sNavWidgetLayout.compactEta(BindingFrame.current.text(w.binding).orEmpty())
        else BindingFrame.current.text(w.binding) ?: "—"
        "nav.diagnostics.connectionState" -> if (w.visual == NavigationPart.CONNECTION)
            NavigationPart.connectionHint(BindingFrame.current.nav)
        else BindingFrame.current.text(w.binding) ?: "—"
        "speed_kmh" -> st.speedKmh
        "power_pct" -> {
            val v = st.powerPct
            if (v > 0) "+$v" else "$v"
        }
        "power_kw" -> if (st.powerKw > 0) "+${st.powerKw}" else "${st.powerKw}"
        "soc" -> st.soc
        "soc_range" -> return "SOC ${st.soc}% · 纯电 ${st.evRangeKm} km"
        "ev_range" -> st.evRangeKm
        "fuel_bars" -> Signals.number(w.binding, st)?.toInt() ?: "--"
        "fuel_range" -> if (st.powertrain == "PHEV") st.fuelRangeKm else "--"
        "gear" -> if (st.gearValid) st.gear else "—"
        "gear_strip" -> st.gear
        "clock" -> st.clockText
        "odo_km" -> if (w.visual == OfficialOdometer.TOTAL && !OfficialOdometer.hasTotal(st)) return "—" else st.odoKm
        "odo_short" -> return "ODO ${st.odoKm} km"
        "trip_km" -> if (w.visual == OfficialOdometer.TRIP && !OfficialOdometer.hasTrip(st)) return "—"
            else "%.1f".format(st.tripKm)
        "odo_trip" -> return "ODO ${st.odoKm} km   TRIP ${"%.1f".format(st.tripKm)} km"
        "powertrain_mode" -> {
            val mode = st.driveModeDisplay
            val dm = if (mode == DriveModeDisplay.UNKNOWN) mode.label else "${mode.english} ${mode.label}"
            return "${st.powertrain}  ·  $dm"
        }
        "page_label" -> return "PAGE ${st.curPage} · ${pageTitle(st.curPage)}"
        "drive_mode" -> RuntimeSignals.driveModeText(st.driveMode, st.modelId)
        "lamp_primary" -> RuntimeSignals.primaryLamp(st)
        "fault_active" -> RuntimeSignals.faultActive(st).toInt()
        "fault_codes" -> RuntimeSignals.faultCodes(st)
        else -> when {
            w.binding.startsWith("media_") -> ThemeMediaState.text(w.binding) ?: ""
            w.binding.startsWith("lamp.") || w.binding.startsWith("tire_kpa_") || w.binding.startsWith("tire_temp_") ->
                Signals.number(w.binding, st)?.toInt() ?: "—"
            '.' in w.binding -> BindingFrame.current.text(w.binding) ?: "—"
            else -> InstrumentSignals.text(w.binding, st) ?: ""
        }
    }
    val value = if (w.precision < 0) raw.toString() else Signals.number(w.binding, st)?.let {
        String.format(java.util.Locale.ROOT, "%.${w.precision}f", it)
    } ?: raw.toString()
    return if (w.format == "%s") value else w.format.replace("%s", value).replace("%%", "%")
}

private fun pageTitle(p: Int): String = when (p) {
    0 -> "行车总览"
    1 -> "能耗续航"
    2 -> "胎压监测"
    4 -> "驾驶辅助"
    5 -> "车辆信息"
    else -> "分页 $p"
}
