package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.time.LocalDate
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** 流光翼境和矢量导航共享表盘，顶栏在 TOP 视频之前合成。 */
class L31AuroraWingRenderer private constructor(private val splitBackdrop: Boolean) {
    constructor() : this(false)

    private val renderLock = Any()
    private val dayNightDebouncer = L31DayNightDebouncer(debounceMs = 1500L)

    @Volatile private var paletteBundle: PaletteBundle? = null
    // 清理大位图后，本机全览仍按上一帧颜色重建，不推进实时昼夜状态。
    private var lastRenderedPalette: L31AuroraWingPalette? = null
    @Volatile private var coverCache: CoverCache? = null

    @Volatile private var musicVisible = false
    private val bayLyrics = NavBayLyricCanvas()
    @Volatile internal var navLyricsScrolling = false
        private set
    @Volatile private var lastBlinkDeadlineMs: Long? = null

    private val motion = WingMotionSmoother()
    private var navVectorRenderer: F510sAmapNavVectorRenderer? = null

    private var cachedEpochDay: Long = Long.MIN_VALUE
    private var cachedMonthDay = ""
    @Volatile private var lastFixedDateText: String? = null

    private val scratch = RenderScratch()
    // 续航、里程等低频读数只在数值变化时格式化，不随路面虚线逐帧创建字符串。
    private class Reading {
        private var last = Long.MIN_VALUE
        private var label = ""
        operator fun invoke(value: Long): String {
            if (value != last) {
                last = value
                label = value.toString()
            }
            return label
        }
    }

    private val speedLabel = Reading()
    private val cruiseSpeedLabel = Reading()
    private val takeoverIcon = NavTakeoverCanvas()
    private val evLabel = Reading()
    private val fuelLabel = Reading()
    private val combinedLabel = Reading()
    private val odoLabel = Reading()
    private val hevLabel = Reading()
    private var lastKw = 0
    private var kwLabel = "0"
    private var lastPowerText = ""
    private var powerTextWidth = 0f
    private var powerUnitWidth = 0f
    private var tripValue = Double.NaN
    private var tripLabel = ""

    internal fun isSmoothingActive(): Boolean = motion.isActive()

    internal fun motionRegion(): Int = motion.activeRegion()

    internal fun palettePending(): Boolean = dayNightDebouncer.hasPendingTransition()

    internal fun resetMotionState() {
        synchronized(renderLock) {
            motion.reset()
            navVectorRenderer?.resetMotionState()
        }
    }

    /** 供合成器判断 L3.1 是否需要持续按动态帧率刷新。 */
    fun isDynamicTickNeeded(
        nowElapsedMs: Long,
        musicSource: L31MusicDataSource?,
    ): Boolean {
        if (dayNightDebouncer.hasPendingTransition()) return true
        val blinkDue = lastBlinkDeadlineMs?.let { nowElapsedMs >= it } == true
        if (blinkDue) return true
        if (isSmoothingActive()) return true

        if (!musicVisible || musicSource == null) return false
        val snap = musicSource.snapshotMusic().snapshot
        return snap.hasTrack && snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING
    }

    /** 释放全部预烘焙与封面缓存位图（切换主题或销毁时调用）。 */
    fun clearCache() {
        synchronized(renderLock) {
            paletteBundle?.recycle()
            paletteBundle = null
            dialPalette = null
            leafColors.clear()
            coverCache?.recycle()
            coverCache = null
            bayProgressPaint = null
            navVectorRenderer?.clearCache()
            dayNightDebouncer.reset()
            resetMotionState()
            musicVisible = false
            navLyricsScrolling = false
            bayLyrics.reset()
            lastBlinkDeadlineMs = null
            lastFixedDateText = null
        }
    }

    /** 局部帧沿用上次完整画布。顶栏由 drawTopBar 在视频合成时单独恢复和绘制。 */
    fun renderBody(
        canvas: Canvas,
        state: StandardVehicleState,
        prefs: L31VisualPrefs,
        elapsedMs: Long,
        musicSource: L31MusicDataSource?,
        frozen: Boolean = false,
        navSnapshot: ClusterNavSnapshot? = null,
        nowElapsedMs: Long = elapsedMs,
        isNavVectorMode: Boolean = false,
        navRoadAdvance: Boolean = false,
        navRoadFrozenPhase: Float? = null,
        navRoadResetToken: Long = 0L,
        fixedDateText: String? = null,
        allowNavRoadSimSpeed: Boolean = false,
        allowNavRoadOfflineFallback: Boolean = false,
        regions: Int = L31Regions.ALL,
        // 编辑器组件已持有合成器在帧起点选中的音乐，不再读取第二次媒体快照。
        frameMusic: L31MusicRenderState? = null,
    ) {
        val panels = regions and (L31Regions.CENTER or L31Regions.BAY) != 0
        val musicState = if (panels) frameMusic ?: musicSource?.snapshotMusic() else null
        synchronized(renderLock) {
            lastFixedDateText = fixedDateText
            // 每个合成时刻只推进一次插值和昼夜防抖，避免多区重绘加速动画。
            motion.update(state.speedKmh.toFloat(), state.powerPct.toFloat(), frozen, elapsedMs)
            val targetPalette = resolvePaletteLocked(prefs, state, elapsedMs)
            val modeKey = state.driveModeDisplay.paletteKey
            val bundle = ensurePaletteBundleLocked(targetPalette, modeKey)
            val p = bundle.palette

            if (regions and (L31Regions.LEFT or L31Regions.POWER) != 0) {
                updateDialLocked(bundle, state.speedKmh >= 0)
            }
            if (regions == L31Regions.ALL) {
                canvas.drawBitmap(bundle.background, 0f, 0f, scratch.bmpPaint)
            }
            if (regions and L31Regions.LEFT != 0) {
                canvas.bodyRegion(regions, L31Regions.leftWing, bundle) {
                    drawSpeedNumbersLocked(canvas, bundle, state.speedKmh)
                    drawPowerRail(canvas, state, bundle)
                    if (isNavVectorMode) drawNavDriverAssist(canvas, state, p.m5, elapsedMs)
                }
            } else {
                canvas.bodyRegion(regions, L31Regions.power, bundle) {
                    drawPowerRail(canvas, state, bundle)
                }
            }
            canvas.bodyRegion(regions, L31Regions.energy, bundle) {
                drawEnergyAreaLocked(canvas, state, bundle)
            }
            canvas.bodyRegion(regions, L31Regions.odometer, bundle) {
                drawOdometerLocked(canvas, state, p.m5, isNavVectorMode)
            }
            // 仅在面板可能变化时读取媒体并计算告警优先级，其他局部帧沿用当前可见性。
            if (!panels) return

            // 矢量导航占用中央区域，媒体和胎压告警使用副区。
            val stageMode = L31AuroraWingLogic.resolveStageMode(
                state = state,
                prefs = prefs,
                hasNavigation = isNavVectorMode,
                music = musicState,
            )
            val bayMode = L31AuroraWingLogic.displayedBay(state, stageMode, prefs, musicState, isNavVectorMode)

            musicVisible = stageMode == L31StageMode.S2 || bayMode == L31RightBayMode.MUSIC
            canvas.bodyRegion(regions, L31Regions.centerFor(isNavVectorMode), bundle) {
                drawCenterStageLocked(
                    canvas = canvas,
                    state = state,
                    bundle = bundle,
                    stageMode = stageMode,
                    musicState = musicState,
                    elapsedMs = elapsedMs,
                    modeKey = modeKey,
                    navSnapshot = navSnapshot,
                    nowElapsedMs = nowElapsedMs,
                    isNavVectorMode = isNavVectorMode,
                    navRoadAdvance = navRoadAdvance,
                    navRoadFrozenPhase = navRoadFrozenPhase,
                    navRoadResetToken = navRoadResetToken,
                    allowNavRoadSimSpeed = allowNavRoadSimSpeed,
                    allowNavRoadOfflineFallback = allowNavRoadOfflineFallback,
                )
            }
            canvas.bodyRegion(regions, L31Regions.bay, bundle) {
                val navMusic = isNavVectorMode && bayMode == L31RightBayMode.MUSIC && musicState != null
                if (!navMusic) bayLyrics.reset()
                when (bayMode) {
                    L31RightBayMode.MUSIC -> drawMusicBayLocked(canvas, musicState, elapsedMs, frozen, bundle, navMusic)
                    L31RightBayMode.TRIP -> drawTripBayLocked(canvas, state, bundle)
                    L31RightBayMode.ALERT_S5, L31RightBayMode.TPMS -> Unit
                }
                drawBaySafety(canvas, state, p.m5, bayMode)
                navLyricsScrolling = navMusic && bayLyrics.isScrolling
            }

            if (regions == L31Regions.ALL && stageMode == L31StageMode.S6) {
                drawInspectFooterPillLocked(canvas, p.m5)
            }
        }
    }

    private inline fun Canvas.bodyRegion(
        mask: Int, area: L31Regions.Bounds, bundle: PaletteBundle, draw: () -> Unit,
    ) {
        if (mask and area.bit == 0) return
        val saved = save()
        try {
            // 用内容的实际边界擦除。NV21 对齐后的矩形可能侵入另一个未变更区域。
            clipRect(area.left, area.top, area.right, area.bottom)
            if (mask != L31Regions.ALL) {
                // 组件只贡献自己的前景，允许其他节点从透明处透出。原生局部帧仍恢复整块底色。
                val dial = bundle.isolatedDial
                when {
                    dial == null -> drawBitmap(bundle.background, 0f, 0f, scratch.bmpPaint)
                    area.bit == L31Regions.LEFT -> drawBitmap(dial, 0f, area.top.toFloat(), scratch.bmpPaint)
                    area.bit == L31Regions.ENERGY -> {
                        glow(1074f, 151f, 166f, 86f, bundle.electric.glow, if (bundle.palette.m5.day) .03f else .06f)
                        shade(920f, 219f, 1256f, 1f, bundle.energyRule)
                    }
                }
            }
            draw()
        } finally {
            restoreToCount(saved)
        }
    }

    private fun drawCenterStageLocked(
        canvas: Canvas,
        state: StandardVehicleState,
        bundle: PaletteBundle,
        stageMode: L31StageMode,
        musicState: L31MusicRenderState?,
        elapsedMs: Long,
        modeKey: String,
        navSnapshot: ClusterNavSnapshot?,
        nowElapsedMs: Long,
        isNavVectorMode: Boolean,
        navRoadAdvance: Boolean,
        navRoadFrozenPhase: Float?,
        navRoadResetToken: Long,
        allowNavRoadSimSpeed: Boolean = false,
        allowNavRoadOfflineFallback: Boolean = false,
    ) {
        val dispatch = resolveCenterDispatch(
            isNavVectorMode = isNavVectorMode,
            stageMode = stageMode,
        )
        when (dispatch) {
            CenterDispatch.NAV_VECTOR -> {
                val renderer = navVectorRenderer ?: F510sAmapNavVectorRenderer(showRoadMessages = true).also { navVectorRenderer = it }
                renderer.render(
                    canvas = canvas,
                    snapshot = navSnapshot,
                    palette = bundle.palette,
                    driveMode = modeKey,
                    nowElapsedMs = nowElapsedMs,
                    vehicleState = state,
                    navRoadAdvance = navRoadAdvance,
                    navRoadFrozenPhase = navRoadFrozenPhase,
                    navRoadResetToken = navRoadResetToken,
                    allowNavRoadSimSpeed = allowNavRoadSimSpeed,
                    allowNavRoadOfflineFallback = allowNavRoadOfflineFallback,
                )
            }
            CenterDispatch.S2_MUSIC -> drawS2CenterLocked(canvas, musicState, elapsedMs, bundle.palette)
            CenterDispatch.S1_CAR -> drawS1CenterLocked(canvas, state, bundle)
        }
    }

    /** 普通视频层覆盖时按同一帧重绘主车速和官方导航的巡航信息。 */
    fun drawSpeedOverlay(
        canvas: Canvas,
        state: StandardVehicleState,
        prefs: L31VisualPrefs,
        elapsedMs: Long,
        isNavVectorMode: Boolean = false,
    ) {
        synchronized(renderLock) {
            val palette = resolvePaletteLocked(prefs, state, elapsedMs)
            val bundle = ensurePaletteBundleLocked(palette, state.driveModeDisplay.paletteKey)
            canvas.clipped(0f, 104f, 380f, 480f) {
                drawSpeedNumbersLocked(canvas, bundle, state.speedKmh)
                if (isNavVectorMode) drawNavDriverAssist(canvas, state, palette.m5, elapsedMs)
            }
        }
    }

    /**
     * 强制绘制 L3.1 56/104/102 三态 45 灯安全顶栏。
     * 三大红队 P0 不变量：
     * ① 104px 展开严格跟随第二排逻辑灯态（闪烁灭相绝不缩回 56px）；
     * ② normal(56px) 显式重绘 y=56..104 静态底图彻底擦除第二排旧图标残影；
     * ③ 关键灯图标缺失或绘制异常返回 SafetyRenderResult(ok = false, ...)。
     */
    fun drawTopBar(
        canvas: Canvas,
        state: StandardVehicleState,
        prefs: L31VisualPrefs,
        iconProvider: ClusterIconProvider?,
        elapsedMs: Long,
        drawOpaqueBackground: Boolean = true,
        fixedDateText: String? = null,
        lampsOnly: Boolean = false,
        detachedLabels: Boolean = false,
        detachedClock: Boolean = detachedLabels,
    ): SafetyRenderResult {
        val topBarMode = L31AuroraWingLogic.resolveTopBarMode(state, prefs)
        val missingIcons = ArrayList<String>(4)
        var renderEx: String? = null

        lastBlinkDeadlineMs = F510sSafetyOverlayRenderer.nextBlinkDeadlineMs(state, elapsedMs)

        synchronized(renderLock) {
            val targetPalette = resolvePaletteLocked(prefs, state, elapsedMs)
            val modeKey = state.driveModeDisplay.paletteKey
            val bundle = ensurePaletteBundleLocked(targetPalette, modeKey)
            val p = bundle.palette
            val t = p.m5
            canvas.save()
            try {
                val top = L31Regions.topBar
                canvas.clipRect(top.left, top.top, top.right, top.bottom)
                // 全屏外部视频（如 CarPlay Ultra 主题或 altScreen 全屏）已自带车速/挡位，
                // lampsOnly 只保留法规安全灯，不再铺主题顶栏底图、时钟、挡位、模式与日期。
                if (!lampsOnly) {
                    // 三态都从同一张 1280×480 底图取样。展开/检修也不允许在 104 上方铺平色。
                    if (drawOpaqueBackground) {
                        canvas.drawBitmap(bundle.background, 0f, 0f, scratch.bmpPaint)
                    }
                    if (!detachedClock) drawTopClock(canvas, state.clockText.ifBlank { "--:--" }, 24f, 28f, t.ink)
                    drawGearStripLocked(canvas, state, bundle)
                    if (!detachedLabels) drawTopMode(canvas, state.driveModeDisplay.label, 770f, 30f, t.ink)
                    if (topBarMode != L31TopBarMode.INSPECT_45) {
                        val date = fixedDateText ?: lastFixedDateText ?: run {
                            ensureDateStringsLocked()
                            cachedMonthDay
                        }
                        setTextStyle(scratch.text, 15f, t.sub, false, Paint.Align.RIGHT)
                        val dp = L31AuroraWingLogic.resolveDatePlacement(state, topBarMode, "", "", date) {
                            scratch.text.measureText(it)
                        }
                        if (dp.text.isNotEmpty()) {
                            scratch.text.textAlign = if (dp.align == "center") Paint.Align.CENTER else Paint.Align.RIGHT
                            canvas.drawText(dp.text, dp.x, 35f, scratch.text)
                        }
                    }
                    val ruleY = when (topBarMode) {
                        L31TopBarMode.NORMAL_56 -> 56f
                        L31TopBarMode.EXPANDED_104 -> 103f
                        L31TopBarMode.INSPECT_45 -> 101f
                    }
                    canvas.shade(12f, ruleY, 1256f, 1f, bundle.topRule)
                }
                // 复用 45 个灯位及其图标完整性检查，lampsOnly 时只画活跃灯图标。
                drawSafetySlotsLocked(
                    canvas = canvas,
                    state = state,
                    topBarMode = topBarMode,
                    iconProvider = iconProvider,
                    elapsedMs = elapsedMs,
                    isDay = p.isDay,
                    missingIcons = missingIcons,
                    lampsOnly = lampsOnly,
                )
            } catch (e: Exception) {
                renderEx = e.message ?: e.javaClass.simpleName
            } finally {
                canvas.restore()
            }
        }

        return L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
            state = state,
            topBarMode = topBarMode,
            providerAvailable = iconProvider != null,
            missingIconFiles = missingIcons,
            renderException = renderEx,
        )
    }

    /** 在本机输出副本绘制全彩图例，不改亮灯列表、配色防抖、检修设置或闪烁期限。 */
    internal fun drawLocalLampPreview(
        canvas: Canvas,
        state: StandardVehicleState,
        iconProvider: ClusterIconProvider?,
        elapsedMs: Long,
        useL31: Boolean,
        navVector: Boolean,
    ) {
        synchronized(renderLock) {
            val bundle = if (useL31) {
                paletteBundle ?: lastRenderedPalette?.let { ensurePaletteBundleLocked(it, state.driveModeDisplay.paletteKey) }
            } else null
            val p = bundle?.palette?.m5
            canvas.clipped(0f, 0f, 1280f, 104f) {
                if (bundle != null && p != null) {
                    canvas.drawBitmap(bundle.background, 0f, 0f, scratch.bmpPaint)
                    drawGearStripLocked(canvas, state, bundle)
                    canvas.label(state.driveModeDisplay.label, 770f, 35f, 17f, p.ink,
                        align = Paint.Align.CENTER, maxWidth = 76f)
                } else {
                    canvas.drawColor(F510sSafetyOverlayRenderer.COLOR_BAR_BG)
                    F510sSafetyOverlayRenderer.drawPreviewGearStrip(canvas, state)
                }
                val ink = p?.ink ?: Color.WHITE
                val divider = alpha(ink, .22f)
                canvas.box(16f, 10f, 94f, 32f, alpha(ink, .08f), 6f)
                canvas.label("图标示例", 63f, 33f, 19f, ink, true, Paint.Align.CENTER, 84f)
                canvas.box(16f, 49f, 1248f, 1f, divider)
                canvas.box(16f, 100f, 1248f, 1f, divider)
                canvas.box(386f, 10f, 1f, 32f, divider)
                canvas.box(864f, 10f, 1f, 32f, divider)
                for (x in F510sSafetyOverlayRenderer.ROW2_GROUP_DIVIDERS_X) {
                    canvas.box(x.toFloat(), 58f, 1f, 30f, divider)
                }
                drawSafetySlotsLocked(canvas, state, L31TopBarMode.INSPECT_45, iconProvider,
                    elapsedMs, p?.day == true, missingIcons = null, localExample = true)
            }
            if (navVector && p != null && NavDriverAssist.canShowLocalExample(state)) {
                canvas.clipped(NavDriverAssist.LEFT, 180f, NavDriverAssist.RIGHT, 338f) {
                    drawAssistBitmap(canvas, AssistArtwork.CRUISE, NavDriverAssist.INDICATOR_Y, p.day)
                    drawAssistBitmap(canvas, AssistArtwork.SET_BLUE, NavDriverAssist.SPEED_Y, p.day)
                    canvas.label("--", NavDriverAssist.CX, NavDriverAssist.SPEED_Y + 6f, 23f, p.ink,
                        true, Paint.Align.CENTER)
                    canvas.label("示例", NavDriverAssist.CX, NavDriverAssist.LABEL_BASELINE,
                        15f, p.sub, align = Paint.Align.CENTER)
                }
            }
        }
    }

    private fun drawSafetySlotsLocked(
        canvas: Canvas,
        state: StandardVehicleState,
        topBarMode: L31TopBarMode,
        iconProvider: ClusterIconProvider?,
        elapsedMs: Long,
        isDay: Boolean,
        missingIcons: MutableList<String>?,
        localExample: Boolean = false,
        lampsOnly: Boolean = false,
    ) {
        val bar = F510sSafetyOverlayRenderer
        val slots = if (localExample) bar.localExampleSlots else bar.F510S_SAFETY_SLOTS
        for (baseSlot in slots) {
            val slot = if (localExample) baseSlot else bar.displaySlot(baseSlot, state)
            val separateReady = localExample && slot.key == "hv_ready"
            val logicalActive = if (separateReady) state.hasLamp(slot.key) else bar.isSlotActive(slot.key, state)
            val shouldDrawSlot = if (lampsOnly) {
                // 全屏视频层上只显示当前真正点亮的灯（两排都算），检修/展开态也不铺全量槽位。
                logicalActive
            } else when (topBarMode) {
                L31TopBarMode.INSPECT_45 -> true
                L31TopBarMode.EXPANDED_104 -> logicalActive
                L31TopBarMode.NORMAL_56 -> slot.row == 1 && logicalActive
            }
            if (!shouldDrawSlot) continue

            val halfPeriod = if (logicalActive) {
                F510sSafetyOverlayRenderer.blinkHalfPeriodMs(slot.key, state)
            } else {
                null
            }
            val blinkOn = if (halfPeriod != null) {
                F510sSafetyOverlayRenderer.isBlinkVisible(halfPeriod, elapsedMs)
            } else {
                true
            }
            val visibleActive = logicalActive && blinkOn

            val fileName = if (separateReady) slot.defaultIconFile else bar.resolveIconFileName(slot, state)
            val accent = F510sSafetyOverlayRenderer.resolveSemanticColor(slot, state)
            val bmp = runCatching { iconProvider?.loadIcon(fileName) }.getOrNull()

            // 关键灯缺图检查：活跃灯（哪怕此刻处于闪烁灭相）或检修态全量槽位均必须具备合法图标
            if (!isBitmapUsable(bmp)) {
                missingIcons?.add(fileName)
            }

            // 闪烁灭相不画点亮图标（检修态灭相回退冷灰蚀刻）
            if (logicalActive && !blinkOn && topBarMode != L31TopBarMode.INSPECT_45) {
                continue
            }

            drawSafetySlotLocked(
                canvas = canvas,
                slot = slot,
                bmp = bmp,
                active = visibleActive || localExample,
                factoryPalette = iconProvider?.factoryPalette == true,
                accent = accent,
                isDay = isDay,
            )
        }
    }

    private fun drawGearStripLocked(canvas: Canvas, state: StandardVehicleState, bundle: PaletteBundle) {
        val p = bundle.palette.m5
        val selected = GEARS.indexOfFirst { it.equals(state.gear, ignoreCase = true) }
        if (!state.gearValid || selected < 0) {
            canvas.label("?", 646f, 39f, 31f, p.red, true, Paint.Align.CENTER)
            return
        }
        for (i in GEARS.indices) {
            val x = 580f + i * 44f
            if (i == selected) {
                canvas.label(GEARS[i], x, 39f, 31f, p.ink, true, Paint.Align.CENTER)
                canvas.box(x - 10f, 46f, 20f, 2f, bundle.modeColor)
                canvas.glow(x, 47f, 20f, 4f, bundle.modeGlow, .13f)
            } else {
                canvas.label(GEARS[i], x, 36f, 18f, p.mute, align = Paint.Align.CENTER)
            }
        }
    }

    private fun drawSafetySlotLocked(
        canvas: Canvas,
        slot: SafetyIconSlot,
        bmp: Bitmap?,
        active: Boolean,
        factoryPalette: Boolean,
        accent: Int,
        isDay: Boolean,
    ) {
        val x = slot.x.toFloat()
        val y = slot.y.toFloat()
        val w = slot.width.toFloat()
        val h = slot.height.toFloat()

        if (isBitmapUsable(bmp)) {
            val dim = when {
                active -> null
                isDay -> scratch.dimImgDayPaint
                else -> scratch.dimImgNightPaint
            }
            scratch.icons.lamp(canvas, bmp!!, slot.x, slot.y, slot.width, slot.height,
                if (factoryPalette) accent else null, isDay, dim)
        } else {
            // 视觉兜底徽章（调用方仍会收到 ok=false 并触发安全让位）
            PriorityRegions.mark(canvas, x, y, x + w, y + h)
            val r = min(5f, h * 0.22f)
            scratch.rectF.set(x + 1f, y + 2f, x + w - 1f, y + h - 2f)
            scratch.fill.shader = null
            scratch.fill.color = if (active) {
                L31AuroraWingPalette.withAlpha(accent, if (isDay) 0.16f else 0.22f)
            } else {
                0x148A929E
            }
            canvas.drawRoundRect(scratch.rectF, r, r, scratch.fill)
            scratch.stroke.shader = null
            scratch.stroke.color = if (active) accent else 0x5E8A929E
            scratch.stroke.strokeWidth = if (active) 1.2f else 0.8f
            canvas.drawRoundRect(scratch.rectF, r, r, scratch.stroke)

            val fg = if (active) {
                when {
                    (slot.key == "hv_ready" || slot.key == "hv") && isDay -> 0xFF0D9648.toInt()
                    accent == F510sSafetyOverlayRenderer.COLOR_M_RED -> if (isDay) 0xFFC81E1E.toInt() else 0xFFFF6B63.toInt()
                    else -> accent
                }
            } else {
                0x708A929E
            }
            val size = when {
                w >= 60f -> 11f
                slot.shortBadge.length >= 4 -> 8.5f
                else -> 10f
            }
            setTextStyle(scratch.text, size, fg, bold = true, align = Paint.Align.CENTER)
            val fm = scratch.metrics
            scratch.text.getFontMetrics(fm)
            canvas.drawText(slot.shortBadge, x + w / 2f, y + h / 2f - (fm.ascent + fm.descent) / 2f, scratch.text)
        }
    }

    private inline fun Canvas.clipped(left: Float, top: Float, right: Float, bottom: Float, draw: () -> Unit) {
        val saved = save()
        try {
            clipRect(left, top, right, bottom)
            draw()
        } finally {
            restoreToCount(saved)
        }
    }

    private fun Canvas.box(x: Float, y: Float, w: Float, h: Float, color: Int, r: Float = 0f) {
        if (w <= 0f || h <= 0f) return
        scratch.fill.color = color
        if (r == 0f) drawRect(x, y, x + w, y + h, scratch.fill)
        else drawRoundRect(x, y, x + w, y + h, r, r, scratch.fill)
    }

    private fun Canvas.edge(x: Float, y: Float, w: Float, h: Float, r: Float, color: Int, line: Float = 1f) {
        scratch.stroke.color = color
        scratch.stroke.strokeWidth = line
        drawRoundRect(x, y, x + w, y + h, r, r, scratch.stroke)
    }

    // 只变换画布，避免每帧改变渐变局部矩阵。负宽度从零点向左绘制回收轨。
    private fun Canvas.shade(a: Float, y: Float, b: Float, h: Float, shader: Shader, r: Float = 0f) {
        val width = b - a
        if (width == 0f) return
        val paint = scratch.gradient
        val saved = save()
        try {
            translate(a, y)
            scale(width, 1f)
            paint.shader = shader
            if (r == 0f) drawRect(0f, 0f, 1f, h, paint)
            else drawRoundRect(0f, 0f, 1f, h, r / abs(width), r, paint)
        } finally {
            paint.shader = null
            restoreToCount(saved)
        }
    }

    private fun Canvas.glow(x: Float, y: Float, rx: Float, ry: Float, shader: Shader, opacity: Float) {
        val saved = save()
        translate(x, y)
        scale(rx, ry)
        scratch.halo.shader = shader
        scratch.halo.alpha = (opacity * 255f).roundToInt()
        drawRect(-1f, -1f, 1f, 1f, scratch.halo)
        scratch.halo.shader = null
        restoreToCount(saved)
    }

    internal fun drawTopClock(canvas: Canvas, text: String, x: Float, cy: Float, color: Int) {
        canvas.label(text, x, cy + 9f, 26f, color, maxWidth = 92f)
    }

    internal fun drawTopMode(canvas: Canvas, text: String, cx: Float, cy: Float, color: Int) {
        canvas.label(text, cx, cy + 5f, 17f, color, align = Paint.Align.CENTER)
    }

    /** 数字只压缩宽度，不截断有效位；歌曲等自由文本使用 drawFittedText。 */
    private fun Canvas.label(
        value: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false,
        align: Paint.Align = Paint.Align.LEFT, maxWidth: Float = Float.POSITIVE_INFINITY,
    ): Float {
        val text = scratch.text
        setTextStyle(text, size, color, bold, align)
        val w = text.measureText(value)
        if (w > maxWidth) text.textScaleX = maxWidth / w
        drawText(value, x, y, text)
        text.textScaleX = 1f
        return min(w, maxWidth)
    }

    private fun Canvas.unitRight(
        value: String, y: Float, size: Float, p: M5Tokens, unitSize: Float = 14f, color: Int = p.sub, width: Float = 88f,
    ) {
        val unit = label("km", 1240f, y, unitSize, p.sub, align = Paint.Align.RIGHT)
        val available = width - unit - 4f
        setTextStyle(scratch.text, size, color, true, Paint.Align.RIGHT)
        val adjusted = if (scratch.text.measureText(value) > available) size - 3f else size
        label(value, 1236f - unit, y, adjusted, color, true, Paint.Align.RIGHT, available)
    }

    private fun Canvas.arc(r: Float, start: Float, sweep: Float, color: Int, line: Float) {
        scratch.stroke.color = color
        scratch.stroke.strokeWidth = line
        drawArc(196f - r, 278f - r, 196f + r, 278f + r, start, sweep, false, scratch.stroke)
    }

    private fun Canvas.spoke(dx: Float, dy: Float, a: Float, b: Float, color: Int, line: Float) {
        scratch.stroke.color = color
        scratch.stroke.strokeWidth = line
        drawLine(196f + a * dx, 278f + a * dy, 196f + b * dx, 278f + b * dy, scratch.stroke)
    }

    // 低速时表针光晕和拖尾伸入功率区。把它们合到不透明底图，局部擦除自然还原重叠像素。
    // 缓存只依赖色板、驾驶模式和取整后的指针位置，不包含实时车速、功率数字或巡航灯。
    private fun updateDialLocked(bundle: PaletteBundle, speedValid: Boolean) {
        val v = if (speedValid) motion.smoothSpeed.roundToInt().coerceIn(0, 180) else -1
        if (bundle.dialSpeed == v) return
        val canvas = bundle.dialCanvas
        if (bundle.dialSpeed >= 0) {
            // 透明表盘不能靠叠画底图擦除指针。此画布已单独裁剪到指针运动范围。
            if (bundle.isolatedDial != null) canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.drawBitmap(bundle.cleanDial, DIAL_X.toFloat(), DIAL_Y.toFloat(), null)
        }
        bundle.dialSpeed = -1
        if (!speedValid) return
        val a = L31AuroraWingLogic.speedAngle(v)
        if (v > 0) drawTrail(canvas, bundle, a, 128f, L31AuroraWingLogic.SPEED_ARC_WIDTH)
        drawNeedle(canvas, bundle, a, 2.6f)
        bundle.dialSpeed = v
    }

    private fun drawTrail(
        canvas: Canvas, bundle: DialPalette, a: Float, startAngle: Float, width: Float, tint: Rail? = null,
    ) {
        val p = bundle.palette.m5
        val sweep = a - startAngle
        canvas.arc(151f, startAngle, sweep, alpha(tint?.color ?: p.ice, .75f), width)
        canvas.arc(148f, startAngle, sweep, tinted(bundle.modeTrail, tint), 3f)
        val start = a - sweep.coerceIn(-28f, 28f)
        val step = (a - start) / 28f
        for (i in 1 until 28) {
            val angle = start + step * i
            canvas.arc(134.5f, angle, step + .04f, tinted(bundle.outerTrail[i], tint), 33f)
            canvas.arc(149f, angle, step + .04f, tinted(bundle.innerTrail[i], tint), 11f)
            canvas.arc(151f, angle, step + .04f, tinted(bundle.edgeTrail[i], tint), 2f)
        }
    }

    private fun tinted(color: Int, tint: Rail?) =
        if (tint == null) color else (color and -0x1000000) or (tint.color and 0xffffff)

    private fun drawNeedle(canvas: Canvas, bundle: DialPalette, a: Float, width: Float, tint: Rail? = null) {
        val p = bundle.palette.m5
        val dx = cos(a * DEG_TO_RAD).toFloat()
        val dy = sin(a * DEG_TO_RAD).toFloat()
        canvas.glow(196f + 146f * dx, 278f + 146f * dy, 26f, 26f, tint?.glow ?: bundle.iceGlow, if (p.day) .10f else .26f)
        canvas.spoke(dx, dy, 126f, 157f, alpha(tint?.color ?: p.ice, .10f), 9f)
        canvas.spoke(dx, dy, 127f, 156f, alpha(tint?.color ?: p.ice, .28f), 5f)
        canvas.spoke(dx, dy, 128f, 155f, tint?.color ?: p.needle, width)
        canvas.spoke(dx, dy, 150f, 157f, tint?.tip ?: p.tip, 1.5f)
    }

    // The converted dashboard has no dependency on the backing store of the full theme.
    private var dialPalette: DialPalette? = null

    private fun leafPalette(state: StandardVehicleState, prefs: L31VisualPrefs): DialPalette {
        val palette = L31AuroraWingPalette.resolve(
            prefs.colorTone, if (prefs.followVehicleDayNight) !state.themeDark else prefs.manualDayMode,
        )
        val mode = state.driveModeDisplay.paletteKey
        return dialPalette?.takeIf { it.palette.id == palette.id && it.modeKey == mode }
            ?: DialPalette(palette, mode).also { dialPalette = it }
    }

    private val leafColors = mutableMapOf<Int, Rail>()

    /** Keep the original optical treatment on individual leaves. A node with an edited
     * typeface, colour, format or data source uses the ordinary theme painter instead. */
    internal fun drawDialLeaf(
        canvas: Canvas, w: ThemeWidget, state: StandardVehicleState, prefs: L31VisualPrefs,
        accent: Int,
    ): Boolean {
        val source = OfficialDial.originalStyle(w) ?: return false
        val b = leafPalette(state, prefs)
        val p = b.palette.m5
        // A colour change must never turn a small halo into an opaque ellipse or
        // route the independent needle to the generic full arc renderer.
        val tint = if (w.modeTint == source.modeTint && w.accentColor == source.accentColor &&
            w.colorDark == source.colorDark && w.colorLight == source.colorLight) null else {
            val color = if (w.type == WidgetType.BACKGROUND && !w.modeTint)
                runCatching { Color.parseColor(if (state.themeDark) w.colorDark else w.colorLight) }
                    .getOrDefault(accent) else accent
            if (leafColors.size >= 64) leafColors.clear()
            leafColors.getOrPut(color) { Rail(color, color, power = true) }
        }
        val sx = w.width.toFloat() / source.width
        val sy = w.height.toFloat() / source.height
        val weight = w.stroke / min(sx, sy)
        val saved = canvas.save()
        try {
            if (!canvas.clipRect(w.x, w.y, w.x + w.width, w.y + w.height)) return true
            canvas.translate(w.x.toFloat(), w.y.toFloat())
            canvas.scale(sx, sy)
            if (w.visual == OfficialDial.CRUISE_VALUE || w.visual == OfficialDial.CRUISE_LABEL) {
                val speed = NavDriverAssist.forVehicle(state)?.setSpeedKmh ?: return true
                val cx = source.width * .5f
                if (w.visual == OfficialDial.CRUISE_VALUE) {
                    val number = cruiseSpeedLabel(speed.toLong())
                    setTextStyle(scratch.text, 23f, p.ink, true, Paint.Align.CENTER)
                    scratch.text.getTextBounds(number, 0, number.length, scratch.srcRect)
                    canvas.label(number, cx, 17f - scratch.srcRect.exactCenterY(), 23f, p.ink, true, Paint.Align.CENTER, 39f)
                } else canvas.label("设定", cx, 15f, 15f, p.sub, align = Paint.Align.CENTER)
                PriorityRegions.mark(canvas, 0f, 0f, source.width.toFloat(), source.height.toFloat())
                return true
            }
            canvas.translate(-source.x.toFloat(), -source.y.toFloat() - OfficialDial.TOP)
            when (w.visual) {
                OfficialDial.HALO -> canvas.glow(116f, 286f, 172f, 150f, tint?.glow ?: b.iceGlow, if (p.day) .04f else .079f)
                OfficialDial.MODE_HALO -> canvas.glow(194f, 298f, 181f, 160f, tint?.glow ?: b.modeGlow, if (p.day) .012f else .027f)
                OfficialDial.BASE_HALO -> canvas.glow(196f, 438f, 118f, 18f, tint?.glow ?: b.iceGlow, if (p.day) .04f else .12f)
                OfficialDial.BASE_LINE -> canvas.shade(92f, 447f, 300f, 1f, tint?.gradient ?: b.dialLine)
                OfficialDial.TICKS -> drawTicks(canvas, p, includeText = false)
                OfficialDial.SPEED -> drawSpeedDigits(canvas, b, if (state.vehicleFresh == false) -1 else state.speedKmh, 118f)
                OfficialDial.UNIT -> canvas.label(w.format, 196f, 327f, 19f, p.sub, align = Paint.Align.CENTER)
                OfficialDial.TRAIL_KEY, OfficialDial.NEEDLE -> {
                    val value = Signals.number(w.binding, state) ?: return true
                    if (w.binding == "speed_kmh" && value < 0f) return true
                    val fraction = w.fraction(value)
                    val angle = w.arcStart + w.arcSweep * fraction
                    if (w.visual == OfficialDial.NEEDLE) drawNeedle(canvas, b, angle, weight, tint)
                    else if (fraction != w.fraction(0f))
                        drawTrail(canvas, b, angle, w.arcStart + w.arcSweep * w.fraction(0f), weight, tint)
                }
                OfficialDial.KW, OfficialDial.KW_UNIT, OfficialDial.PERCENT, OfficialDial.RAIL -> {
                    if (state.vehicleFresh == false) return w.visual != OfficialDial.KW
                    drawPowerRail(canvas, state, b, w.visual, tint)
                }
                else -> {
                    val arc = OfficialDial.arcByVisual[w.visual]
                    if (arc != null) {
                        val color = if (arc.alpha == 1f) p.track else alpha(p.tick, arc.alpha)
                        canvas.arc(arc.radius.toFloat(), w.arcStart, w.arcSweep, color, weight)
                    } else {
                        val mark = OfficialDial.markByVisual[w.visual] ?: return false
                        setTextStyle(scratch.text, 13f, p.sub, false, Paint.Align.CENTER)
                        scratch.text.getTextBounds(w.format, 0, w.format.length, scratch.srcRect)
                        canvas.drawText(w.format, mark.x, mark.y - scratch.srcRect.exactCenterY(), scratch.text)
                    }
                }
            }
        } finally {
            canvas.restoreToCount(saved)
        }
        return true
    }

    private fun drawSpeedNumbersLocked(canvas: Canvas, bundle: PaletteBundle, speedKmh: Int) {
        drawSpeedDigits(canvas, bundle, speedKmh, 118f)
        canvas.label("km/h", 196f, 327f, 19f, bundle.palette.m5.sub, align = Paint.Align.CENTER)
    }

    private fun drawSpeedDigits(canvas: Canvas, bundle: DialPalette, speedKmh: Int, size: Float) {
        val p = bundle.palette.m5
        // The arc ends at 180. Its tick-label table is not a limit on the numeric readout.
        val value = if (speedKmh >= 0) speedLabel(speedKmh.toLong()) else "—"
        val paint = scratch.speed
        paint.textSize = if (speedKmh >= 100) size * (108f / 118f) else size
        val saved = canvas.save()
        try {
            canvas.translate(192f, 294f)
            canvas.skew(-.10f, 0f)
            canvas.scale(min(1f, 202f / paint.measureText(value)), 1f)
            paint.color = p.ink
            paint.style = Paint.Style.STROKE
            canvas.drawText(value, 0f, 0f, paint)
            paint.style = Paint.Style.FILL
            paint.shader = bundle.speedDigits
            canvas.drawText(value, 0f, 0f, paint)
        } finally {
            paint.shader = null
            canvas.restoreToCount(saved)
        }
    }

    private fun drawNavDriverAssist(canvas: Canvas, state: StandardVehicleState, p: M5Tokens, elapsedMs: Long) {
        // 原车有时仅发接管弹窗。即使没有工作灯或设定速度，也要单独绘制。
        val takeover = NavAssistDisplay.takeoverFor(state)
        if (takeover != 0) takeoverIcon.draw(canvas, p, takeover, elapsedMs)
        val assist = NavDriverAssist.forVehicle(state) ?: return
        val indicator = NavDriverAssist.indicatorArtwork(assist, elapsedMs)
        val ring = NavDriverAssist.speedArtwork(assist)
        if (indicator == null && ring == null) return
        val cx = NavDriverAssist.CX
        canvas.clipped(NavDriverAssist.LEFT, 180f, NavDriverAssist.RIGHT, 338f) {
            if (indicator != null) drawAssistBitmap(canvas, indicator, NavDriverAssist.INDICATOR_Y, p.day)
            if (ring != null) {
                drawAssistBitmap(canvas, ring, NavDriverAssist.SPEED_Y, p.day)
                // “设定”与数字同时出现，避免将其与实速或地图限速混淆。
                val speed = assist.setSpeedKmh ?: return@clipped
                val value = cruiseSpeedLabel(speed.toLong())
                setTextStyle(scratch.text, 23f, p.ink, true, Paint.Align.CENTER)
                scratch.text.getTextBounds(value, 0, value.length, scratch.srcRect)
                val baseline = NavDriverAssist.SPEED_Y - scratch.srcRect.exactCenterY() - 1f
                PriorityRegions.mark(canvas, cx - 20f, baseline + scratch.srcRect.top,
                    cx + 20f, baseline + scratch.srcRect.bottom)
                PriorityRegions.mark(canvas, cx - 16f, NavDriverAssist.LABEL_BASELINE - 16f,
                    cx + 16f, NavDriverAssist.LABEL_BASELINE + 5f)
                canvas.label(value, cx, baseline, 23f, p.ink, true, Paint.Align.CENTER, 39f)
                canvas.label("设定", cx, NavDriverAssist.LABEL_BASELINE, 15f, p.sub, align = Paint.Align.CENTER)
            }
        }
    }

    private fun drawAssistBitmap(canvas: Canvas, art: AssistArtwork, cy: Float, day: Boolean) {
        scratch.icons.assist(canvas, art, NavDriverAssist.CX.toInt(), cy.toInt(), day)
    }

    private fun drawPowerRail(
        canvas: Canvas, state: StandardVehicleState, bundle: DialPalette,
        part: String? = null, overrideRail: Rail? = null,
    ) {
        val p = bundle.palette.m5
        val kw = state.powerKw
        val target = state.powerPct.coerceIn(-100, 100)
        val conflict = L31AuroraWingLogic.isPowerDirectionMismatch(kw, target)
        val smooth = if (part == null) motion.smoothPower.roundToInt().coerceIn(-100, 100) else target
        // 切换回收/输出时，不把平滑过程残留的旧方向与新 kW 混排。
        val v = if (conflict || target == 0) 0 else if (smooth * target < 0) target else smooth
        val rail = when {
            overrideRail != null -> overrideRail
            v < 0 -> bundle.regen
            v >= 70 -> bundle.hot
            else -> bundle.drive
        }
        if (kw != lastKw) {
            kwLabel = L31AuroraWingLogic.formatPowerKw(kw)
            lastKw = kw
        }
        val value = if (conflict) "—" else kwLabel
        val color = if (conflict) p.mute else if (kw == 0) p.ice else rail.color
        setTextStyle(scratch.text, 29f, color, true, Paint.Align.LEFT)
        if (lastPowerText != value) {
            powerTextWidth = scratch.text.measureText(value)
            lastPowerText = value
        }
        val w = powerTextWidth
        if (powerUnitWidth == 0f) {
            setTextStyle(scratch.text, 17f, p.sub, false, Paint.Align.LEFT)
            powerUnitWidth = scratch.text.measureText(" kW")
            setTextStyle(scratch.text, 29f, color, true, Paint.Align.LEFT)
        }
        val x = 196f - (w + powerUnitWidth) * .5f
        if (part == null || part == OfficialDial.KW) canvas.drawText(value, x, 382f, scratch.text)
        if (part == null || part == OfficialDial.KW_UNIT) {
            setTextStyle(scratch.text, 17f, p.sub, false, Paint.Align.LEFT)
            canvas.drawText(" kW", x + w, 382f, scratch.text)
        }
        if ((part == null || part == OfficialDial.PERCENT) && !conflict && target != 0) {
            canvas.label(POWER_TEXT[target + 100], 196f, 412f, 16f,
                if (target in 1..69) p.sub else rail.color, align = Paint.Align.CENTER)
        }
        if (part != null && part != OfficialDial.RAIL) return
        val tint = if (p.day) .19f else .25f
        canvas.box(124f, 425f, 70f, 5f, p.slot, 2.5f)
        canvas.box(124f, 425f, 70f, 5f, alpha(p.ice, tint), 2.5f)
        canvas.box(198f, 425f, 70f, 5f, p.slot, 2.5f)
        canvas.box(198f, 425f, 70f, 5f, alpha(p.drive, tint), 2.5f)
        if (v != 0) {
            val a = if (v < 0) 194f else 198f
            val b = a + v * .7f
            canvas.glow(b, 427.5f, 8f, 6f, rail.glow, .25f)
            canvas.shade(a, 425f, b, 5f, rail.gradient, 2.5f)
        }
        canvas.box(195.5f, 423f, 1f, 9f, p.sub)
    }

    /**
     * Draw exactly one independently movable energy label, icon detail or gradient. The
     * source rectangle includes its optical margins, so clipping and invalidation agree.
     */
    internal fun drawEnergyLeaf(
        canvas: Canvas, w: ThemeWidget, state: StandardVehicleState, prefs: L31VisualPrefs,
    ): Boolean {
        val source = OfficialEnergy.originalStyle(w) ?: return false
        if (state.vehicleFresh == false && w.binding.isNotEmpty()) return false
        val b = leafPalette(state, prefs)
        val p = b.palette.m5
        val soc = state.soc
        val low = soc in 0..20
        val rail = if (low) b.lowBattery else b.electric
        val valueColor = if (low) rail.color else p.ink
        val unitColor = if (low) rail.color else p.sub
        val saved = canvas.save()
        try {
            if (!canvas.clipRect(w.x, w.y, w.x + w.width, w.y + w.height)) return true
            canvas.translate(w.x.toFloat(), w.y.toFloat())
            canvas.scale(w.width.toFloat() / source.width, w.height.toFloat() / source.height)
            canvas.translate(-source.x.toFloat() - L31Regions.energy.left, -source.y.toFloat() - L31Regions.energy.top)
            when (w.visual) {
                OfficialEnergy.GLOW -> canvas.glow(1074f, 151f, 166f, 86f, b.electric.glow, if (p.day) .03f else .06f)
                OfficialEnergy.RULE -> canvas.shade(920f, 219f, 1256f, 1f, b.energyRule)
                OfficialEnergy.EV_SOC -> {
                    if (soc !in 0..100) return false
                    val width = canvas.label(SPEED_TEXT[soc], 936f, 156f, 48f, valueColor, true)
                    canvas.label("%", 939f + width, 154f, 23f, unitColor)
                }
                OfficialEnergy.EV_RANGE -> canvas.unitRight(evLabel(state.evRangeKm.toLong()), 154f, 32f, p, 18f, width = 160f)
                OfficialEnergy.EV_RAIL -> canvas.energyBar(936f, 170f, 304f, 7f, soc / 100f, rail, p)
                OfficialEnergy.EV_CAPTION -> canvas.label(w.format, 936f, 201f, 16f, p.sub)
                OfficialEnergy.EV_LABEL -> canvas.label(w.format, 1240f, 201f, 16f, p.sub, align = Paint.Align.RIGHT)
                OfficialEnergy.BATTERY -> canvas.edge(936f, 120f, 20f, 14f, 2f, if (soc in 0..100) rail.color else p.sub, 2f)
                OfficialEnergy.POST -> canvas.box(957f, 124f, 3f, 6f, if (soc in 0..100) rail.color else p.sub, 1f)
                OfficialEnergy.CELL -> canvas.box(939f, 123f, soc * .14f, 8f, rail.color, 1f)
                OfficialEnergy.SOC -> {
                    if (soc !in 0..100) return false
                    val width = canvas.label(SPEED_TEXT[soc], 966f, 137f, if (soc == 100) 25f else 28f, valueColor, true, maxWidth = 49f)
                    canvas.label("%", 969f + width, 136f, 15f, unitColor)
                }
                OfficialEnergy.RAIL -> canvas.energyBar(1032f, 126f, 112f, 6f, soc / 100f, rail, p)
                OfficialEnergy.RANGE -> canvas.unitRight(evLabel(state.evRangeKm.toLong()), 137f, 23f, p)
                OfficialEnergy.FUEL -> canvas.label(w.format, 966f, 169f, 17f, if (FuelGauge.low(state.fuelBars)) p.red else p.sub)
                OfficialEnergy.FUEL_RAIL -> if (FuelGauge.valid(state.fuelBars)) {
                    canvas.energyBar(1032f, 159f, 112f, 6f, FuelGauge.fraction(state.fuelBars),
                        if (FuelGauge.low(state.fuelBars)) b.lowFuel else b.fuel, p)
                }
                OfficialEnergy.NO_FUEL -> canvas.label(w.format, 1088f, 169f, 17f, p.sub, align = Paint.Align.CENTER)
                OfficialEnergy.FUEL_RANGE -> canvas.unitRight(fuelLabel(state.fuelRangeKm.toLong()), 170f, 23f, p)
                OfficialEnergy.COMBINED_CAPTION -> canvas.label(w.format, 936f, 205f, 16f, p.sub)
                OfficialEnergy.EV_MODE, OfficialEnergy.HEV_MODE -> {
                    val color = HybridIndicator.resolve(state.hybridMode)?.color(p.day) ?: return false
                    canvas.label(w.format, 1088f, 205f, 18f, color, true, Paint.Align.RIGHT, 66f)
                }
                OfficialEnergy.COMBINED -> canvas.unitRight(
                    combinedLabel(state.evRangeKm.toLong() + state.fuelRangeKm), 205f, 24f, p, color = p.ink, width = 125f,
                )
                else -> return false
            }
        } finally {
            canvas.restoreToCount(saved)
        }
        return true
    }

    private fun drawEnergyAreaLocked(canvas: Canvas, state: StandardVehicleState, bundle: PaletteBundle) {
        val p = bundle.palette.m5
        val soc = state.soc.coerceIn(0, 100)
        val low = soc <= 20
        val rail = if (low) bundle.lowBattery else bundle.electric
        val c = rail.color
        val valueColor = if (low) c else p.ink
        val unitColor = if (low) c else p.sub
        val ev = state.evRangeKm.coerceAtLeast(0)
        if (!state.powertrain.equals("PHEV", ignoreCase = true)) {
            val w = canvas.label(SPEED_TEXT[soc], 936f, 156f, 48f, valueColor, true)
            canvas.label("%", 939f + w, 154f, 23f, unitColor)
            canvas.unitRight(evLabel(ev.toLong()), 154f, 32f, p, 18f, width = 160f)
            canvas.energyBar(936f, 170f, 304f, 7f, soc / 100f, rail, p)
            canvas.label("电量", 936f, 201f, 16f, p.sub)
            canvas.label("纯电续航", 1240f, 201f, 16f, p.sub, align = Paint.Align.RIGHT)
            return
        }
        canvas.edge(936f, 120f, 20f, 14f, 2f, c, 2f)
        canvas.box(957f, 124f, 3f, 6f, c, 1f)
        canvas.box(939f, 123f, soc * .14f, 8f, c, 1f)
        val w = canvas.label(SPEED_TEXT[soc], 966f, 137f, if (soc == 100) 25f else 28f, valueColor, true, maxWidth = 49f)
        canvas.label("%", 969f + w, 136f, 15f, unitColor)
        canvas.energyBar(1032f, 126f, 112f, 6f, soc / 100f, rail, p)
        canvas.unitRight(evLabel(ev.toLong()), 137f, 23f, p)

        val fuel = state.fuelRangeKm.coerceAtLeast(0)
        val indicator = state.fuelIndicator
        FuelArtwork.resolve(indicator, p.day)?.bitmap?.let { image ->
            scratch.icons.fit(canvas, image, 931, 149, 32, 25, protect = indicator == 2)
        }
        val lowFuel = FuelGauge.low(state.fuelBars)
        canvas.label("燃油", 966f, 169f, 17f, if (lowFuel) p.red else p.sub)
        if (FuelGauge.valid(state.fuelBars)) {
            canvas.energyBar(1032f, 159f, 112f, 6f, FuelGauge.fraction(state.fuelBars),
                if (lowFuel) bundle.lowFuel else bundle.fuel, p)
        } else {
            canvas.label("—", 1088f, 169f, 17f, p.sub, align = Paint.Align.CENTER)
        }
        canvas.unitRight(fuelLabel(fuel.toLong()), 170f, 23f, p)
        canvas.label("综合续航", 936f, 205f, 16f, p.sub)
        HybridIndicator.resolve(state.hybridMode)?.let { mode ->
            canvas.label(mode.label, 1088f, 205f, 18f, mode.color(p.day), true, Paint.Align.RIGHT, 66f)
        }
        canvas.unitRight(combinedLabel(ev.toLong() + fuel), 205f, 24f, p, color = p.ink, width = 125f)
    }

    private fun Canvas.energyBar(x: Float, y: Float, w: Float, h: Float, fraction: Float, rail: Rail, p: M5Tokens) {
        box(x, y, w, h, p.empty, h / 2f)
        box(x + 1f, y + 1f, w - 2f, 1f, alpha(p.sub, .13f))
        val n = w * fraction.coerceIn(0f, 1f)
        if (n <= 0f) return
        val b = x + n
        val u = y + h / 2f
        glow(x + n * .59f, u, n * .62f, 8f, rail.glow, if (p.day) .06f else .15f)
        shade(x, y + 1f, b, h - 2f, rail.gradient, 2f)
        box(x, y + 1f, n, 1f, alpha(if (p.day) rail.color else Color.WHITE, .23f))
        glow(b - 2f, u, 9f, 7f, rail.tipGlow, if (p.day) .11f else .45f)
        val cap = min(4f, n)
        box(b - cap, y, cap, h, if (p.day) rail.tip else 0xFFE8F9F1.toInt(), 2f)
        if (!p.day) box(b - cap, y, cap, h, alpha(rail.tip, .53f), 2f)
    }

    private fun drawS2CenterLocked(
        canvas: Canvas,
        music: L31MusicRenderState?,
        elapsedMs: Long,
        p: L31AuroraWingPalette,
    ) {
        val snap = music?.snapshot ?: L31MusicSnapshot()
        val paused = snap.playbackState == L31MusicSnapshot.PLAYBACK_PAUSED
        val title = snap.title.ifBlank { "未知曲目" }
        val artist = snap.artist.ifBlank { "未知歌手" }
        val frac = L31AuroraWingLogic.computeProgressFraction(snap, elapsedMs)
        val posMs = if (snap.hasTrack && snap.durationMs > 0L) snap.estimatePositionMs(elapsedMs) else null
        val lyricWin = L31AuroraWingLogic.resolveLyricWindow(music?.lyrics.orEmpty(), posMs ?: 0L)

        drawCoverLocked(canvas, music, 404f, 126f, 152, 10f, p)
        drawFittedText(
            canvas,
            title,
            576f,
            176f,
            300f,
            Paint.Align.LEFT,
            26f,
            if (paused) L31AuroraWingPalette.withAlpha(p.textPrimary, 0.76f) else p.textPrimary,
            bold = true,
        )
        drawFittedText(
            canvas,
            artist,
            576f,
            210f,
            300f,
            Paint.Align.LEFT,
            18f,
            if (paused) L31AuroraWingPalette.withAlpha(p.textMuted, 0.72f) else p.textMuted,
            bold = false,
        )
        drawProgressBarLocked(canvas, 576f, 241f, 300f, 3f, frac, posMs, snap.durationMs.takeIf { it > 0L }, 266f, paused, p)

        if (lyricWin.current.isEmpty()) {
            drawFittedText(canvas, "暂无歌词", 640f, 348f, 488f, Paint.Align.CENTER, 18f, p.textMuted, bold = false)
        } else {
            if (lyricWin.prev.isNotEmpty()) {
                drawFittedText(
                    canvas,
                    lyricWin.prev,
                    640f,
                    L31AuroraWingLogic.S2_LYRIC_BASELINES_Y[0],
                    488f,
                    Paint.Align.CENTER,
                    18f,
                    if (paused) L31AuroraWingPalette.withAlpha(p.lyricPrev, 0.55f) else p.lyricPrev,
                    bold = false,
                )
            }
            drawFittedText(
                canvas,
                lyricWin.current,
                640f,
                L31AuroraWingLogic.S2_LYRIC_BASELINES_Y[1],
                488f,
                Paint.Align.CENTER,
                25f,
                if (paused) L31AuroraWingPalette.withAlpha(p.lyricCurrent, 0.58f) else p.lyricCurrent,
                bold = true,
            )
            if (lyricWin.next.isNotEmpty()) {
                drawFittedText(
                    canvas,
                    lyricWin.next,
                    640f,
                    L31AuroraWingLogic.S2_LYRIC_BASELINES_Y[2],
                    488f,
                    Paint.Align.CENTER,
                    18f,
                    if (paused) L31AuroraWingPalette.withAlpha(p.lyricNext, 0.55f) else p.lyricNext,
                    bold = false,
                )
            }
        }
    }

    private fun drawProgressBarLocked(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        frac: Float?,
        posMs: Long?,
        durationMs: Long?,
        timeY: Float,
        paused: Boolean,
        p: L31AuroraWingPalette,
    ) {
        val r = h / 2f
        scratch.rectF.set(x, y, x + w, y + h)
        scratch.fill.shader = null
        scratch.fill.color = p.progTrack
        canvas.drawRoundRect(scratch.rectF, r, r, scratch.fill)

        if (frac != null) {
            val fw = w * frac.coerceIn(0f, 1f)
            if (fw > 0f) {
                scratch.fillRectF.set(x, y, x + fw, y + h)
                scratch.fill.color = if (paused) L31AuroraWingPalette.withAlpha(p.progActive, 0.50f) else p.progActive
                canvas.drawRoundRect(scratch.fillRectF, r, r, scratch.fill)
                if (!paused && fw >= 2f) {
                    scratch.fill.color = p.progTip
                    canvas.drawRect(x + fw - 1f, y - 1f, x + fw + 1f, y + h + 1f, scratch.fill)
                }
            }
            setTextStyle(
                scratch.text,
                15f,
                if (paused) L31AuroraWingPalette.withAlpha(p.timeCurrent, 0.55f) else p.timeCurrent,
                bold = false,
                align = Paint.Align.LEFT,
                tabular = true,
            )
            canvas.drawText(L31AuroraWingLogic.formatMmSs(posMs), x, timeY, scratch.text)
            setTextStyle(
                scratch.text,
                15f,
                if (paused) L31AuroraWingPalette.withAlpha(p.timeTotal, 0.55f) else p.timeTotal,
                bold = false,
                align = Paint.Align.RIGHT,
                tabular = true,
            )
            canvas.drawText(L31AuroraWingLogic.formatMmSs(durationMs), x + w, timeY, scratch.text)
            scratch.text.fontFeatureSettings = null
        }
    }

    private fun drawS1CenterLocked(
        canvas: Canvas,
        state: StandardVehicleState,
        bundle: PaletteBundle,
    ) {
        val p = bundle.palette

        // 独立设置透明度，避免继承上一笔能源条或告警色块的透明度。
        canvas.glow(640f, 373f, 202f, 17f, bundle.platformGlowShader, 1f)

        val x = 578f
        val y = 138f
        val w = 124f
        val h = 226f
        val cx = x + w / 2f

        // 4 个车轮
        for (i in 0..3) {
            val left = if (i % 2 == 0) x + 4f else x + w - 13f
            val top = if (i < 2) y + 34f else y + 158f
            val al = L31AuroraWingLogic.isTireAbnormal(state, i)
            if (al) PriorityRegions.mark(canvas, left - 1f, top - 1f, left + 10f, top + 35f)
            scratch.rectF.set(left, top, left + 9f, top + 34f)
            scratch.fill.shader = null
            scratch.fill.color = if (al) L31AuroraWingPalette.withAlpha(p.warning, 0.48f) else p.carWheel
            canvas.drawRoundRect(scratch.rectF, 3.5f, 3.5f, scratch.fill)
            scratch.stroke.shader = null
            scratch.stroke.color = if (al) p.warning else p.carWheelEdge
            scratch.stroke.strokeWidth = if (al) 1.5f else 1f
            canvas.drawRoundRect(scratch.rectF, 3.5f, 3.5f, scratch.stroke)
        }

        // 车身矢量轮廓
        scratch.miscPath.reset()
        scratch.miscPath.moveTo(cx, y + 2f)
        scratch.miscPath.cubicTo(x + w - 24f, y + 2f, x + w - 13f, y + 18f, x + w - 12f, y + 48f)
        scratch.miscPath.lineTo(x + w - 11f, y + 178f)
        scratch.miscPath.cubicTo(x + w - 11f, y + h - 16f, x + w - 24f, y + h - 2f, cx, y + h - 2f)
        scratch.miscPath.cubicTo(x + 24f, y + h - 2f, x + 11f, y + h - 16f, x + 11f, y + 178f)
        scratch.miscPath.lineTo(x + 12f, y + 48f)
        scratch.miscPath.cubicTo(x + 13f, y + 18f, x + 24f, y + 2f, cx, y + 2f)
        scratch.miscPath.close()
        scratch.fill.shader = bundle.carBodyShader
        canvas.drawPath(scratch.miscPath, scratch.fill)
        scratch.fill.shader = null
        scratch.stroke.shader = bundle.carRimShader
        scratch.stroke.strokeWidth = 1.4f
        canvas.drawPath(scratch.miscPath, scratch.stroke)
        scratch.stroke.shader = null

        // 前风挡
        scratch.miscPath.reset()
        scratch.miscPath.moveTo(x + 23f, y + 69f)
        scratch.miscPath.quadTo(cx, y + 54f, x + w - 23f, y + 69f)
        scratch.miscPath.lineTo(x + w - 26f, y + 95f)
        scratch.miscPath.quadTo(cx, y + 88f, x + 26f, y + 95f)
        scratch.miscPath.close()
        scratch.fill.color = p.carGlass
        canvas.drawPath(scratch.miscPath, scratch.fill)
        scratch.stroke.color = L31AuroraWingPalette.withAlpha(p.textSecondary, 0.16f)
        scratch.stroke.strokeWidth = 0.8f
        canvas.drawPath(scratch.miscPath, scratch.stroke)

        // 天幕
        scratch.rectF.set(x + 26f, y + 98f, x + w - 26f, y + 174f)
        scratch.fill.color = p.carRoof
        canvas.drawRoundRect(scratch.rectF, 8f, 8f, scratch.fill)
        scratch.stroke.color = L31AuroraWingPalette.withAlpha(p.textSecondary, 0.14f)
        canvas.drawRoundRect(scratch.rectF, 8f, 8f, scratch.stroke)

        // 后风挡
        scratch.miscPath.reset()
        scratch.miscPath.moveTo(x + 27f, y + 178f)
        scratch.miscPath.quadTo(cx, y + 183f, x + w - 27f, y + 178f)
        scratch.miscPath.lineTo(x + w - 25f, y + 199f)
        scratch.miscPath.quadTo(cx, y + 207f, x + 25f, y + 199f)
        scratch.miscPath.close()
        scratch.fill.color = p.carBot
        canvas.drawPath(scratch.miscPath, scratch.fill)
        scratch.stroke.color = L31AuroraWingPalette.withAlpha(p.textSecondary, 0.12f)
        canvas.drawPath(scratch.miscPath, scratch.stroke)

        // 四轮胎压与胎温引线读数
        for (i in 0..3) {
            val al = L31AuroraWingLogic.isTireAbnormal(state, i)
            val rightAlign = i % 2 == 0
            val edgeX = if (rightAlign) 548f else 732f
            val top = if (i < 2) 152f else 294f
            val lineX = if (rightAlign) 556f else 700f
            val lineY = if (i < 2) 189f else 313f
            if (al) {
                val left = if (rightAlign) edgeX - 88f else lineX
                val right = if (rightAlign) lineX + 24f else edgeX + 88f
                PriorityRegions.mark(canvas, left, top, right, top + 73f)
            }
            scratch.stroke.color = if (al) L31AuroraWingPalette.withAlpha(p.warning, 0.72f) else p.divider
            scratch.stroke.strokeWidth = if (al) 1.2f else 1f
            canvas.drawLine(lineX, lineY, lineX + 24f, lineY, scratch.stroke)

            setTextStyle(
                scratch.text,
                14f,
                if (al) p.warning else p.textMuted,
                bold = al,
                align = if (rightAlign) Paint.Align.RIGHT else Paint.Align.LEFT,
            )
            canvas.drawText(if (al) "${WHEEL_NAMES[i]} 异常" else WHEEL_NAMES[i], edgeX, top + 18f, scratch.text)

            val kpaStr = state.tirePressureKpa(i)?.toString() ?: "—"
            val kpaColor = if (al) p.warning else p.textPrimary
            if (rightAlign) {
                drawRightValUnit(canvas, kpaStr, " kPa", edgeX, top + 47f, 26f, true, kpaColor, 14f, p.textMuted)
            } else {
                setTextStyle(scratch.text, 26f, kpaColor, bold = true, align = Paint.Align.LEFT, tabular = true)
                val vw = scratch.text.measureText(kpaStr)
                canvas.drawText(kpaStr, edgeX, top + 47f, scratch.text)
                setTextStyle(scratch.text, 14f, p.textMuted, bold = false, align = Paint.Align.LEFT)
                canvas.drawText(" kPa", edgeX + vw, top + 47f, scratch.text)
            }

            val temp = state.tireTemperatureC(i)?.let { "$it°C" } ?: "—"
            setTextStyle(
                scratch.text,
                16f,
                if (al) L31AuroraWingPalette.withAlpha(p.warning, 0.85f) else p.textMuted,
                bold = false,
                align = if (rightAlign) Paint.Align.RIGHT else Paint.Align.LEFT,
                tabular = true,
            )
            canvas.drawText(temp, edgeX, top + 68f, scratch.text)
        }
        scratch.text.fontFeatureSettings = null
    }

    private fun tripText(state: StandardVehicleState): String {
        val value = state.tripKm.coerceAtLeast(0.0)
        if (tripValue != value) {
            tripValue = value
            tripLabel = String.format(Locale.ROOT, "%.1f", value)
        }
        return tripLabel
    }

    /** Match the original baseline and measured neighbours without painting another leaf. */
    internal fun drawOdometerLeaf(
        canvas: Canvas, w: ThemeWidget, state: StandardVehicleState, prefs: L31VisualPrefs,
    ): Boolean {
        val source = OfficialOdometer.originalStyle(w) ?: return false
        val color = leafPalette(state, prefs).palette.m5.sub
        val y = L31AuroraWingLogic.NAV_ODO_BASELINE_Y
        fun advance(value: String, size: Float, bold: Boolean = false): Float {
            setTextStyle(scratch.text, size, color, bold, Paint.Align.LEFT)
            return scratch.text.measureText(value)
        }
        val saved = canvas.save()
        try {
            if (!canvas.clipRect(w.x, w.y, w.x + w.width, w.y + w.height)) return true
            canvas.translate(w.x.toFloat(), w.y.toFloat())
            canvas.scale(w.width.toFloat() / source.width, w.height.toFloat() / source.height)
            canvas.translate(-source.x.toFloat() - L31Regions.odometer.left, -source.y.toFloat() - L31Regions.odometer.top)
            when (w.visual) {
                OfficialOdometer.TOTAL_CAPTION -> canvas.label(w.format, 392f, y, 18f, color)
                OfficialOdometer.TOTAL, OfficialOdometer.TOTAL_UNIT -> {
                    val number = if (OfficialOdometer.hasTotal(state)) odoLabel(state.odoKm) else "—"
                    val x = 406f + advance("总里程", 18f)
                    if (w.visual == OfficialOdometer.TOTAL) {
                        canvas.label(number, x, y, 23f, color, true, maxWidth = 114f)
                    } else {
                        canvas.label(w.format, x + min(advance(number, 23f, true), 114f) + 5f, y, 16f, color)
                    }
                }
                OfficialOdometer.TRIP_UNIT -> canvas.label(w.format, 888f, y, 16f, color, align = Paint.Align.RIGHT)
                OfficialOdometer.TRIP, OfficialOdometer.TRIP_CAPTION -> {
                    val number = if (OfficialOdometer.hasTrip(state)) tripText(state) else "—"
                    val unitWidth = advance("km", 16f)
                    if (w.visual == OfficialOdometer.TRIP) {
                        canvas.label(number, 883f - unitWidth, y, 23f, color, true, Paint.Align.RIGHT, 115f)
                    } else {
                        val x = 871f - unitWidth - min(advance(number, 23f, true), 115f)
                        canvas.label(w.format, x, y, 18f, color, align = Paint.Align.RIGHT)
                    }
                }
                else -> return false
            }
        } finally {
            canvas.restoreToCount(saved)
        }
        return true
    }

    private fun drawOdometerLocked(canvas: Canvas, state: StandardVehicleState, p: M5Tokens, officialNavigation: Boolean) {
        val y = if (officialNavigation) L31AuroraWingLogic.NAV_ODO_BASELINE_Y else L31AuroraWingLogic.ODO_BASELINE_Y
        val labelSize = if (officialNavigation) 18f else 16f
        val numberSize = if (officialNavigation) 23f else 19f
        val unitSize = if (officialNavigation) 16f else 14f
        val label = canvas.label("总里程", 392f, y, labelSize, p.sub)
        val x = 406f + label
        val odo = canvas.label(odoLabel(state.odoKm.coerceAtLeast(0L)), x, y, numberSize, p.sub, true, maxWidth = 114f)
        canvas.label("km", x + odo + 5f, y, unitSize, p.sub)
        val u = canvas.label("km", 888f, y, unitSize, p.sub, align = Paint.Align.RIGHT)
        val trip = canvas.label(tripText(state), 883f - u, y, numberSize, p.sub, true, Paint.Align.RIGHT, 115f)
        canvas.label("小计", 871f - u - trip, y, labelSize, p.sub, align = Paint.Align.RIGHT)
    }

    private fun drawMusicBayLocked(
        canvas: Canvas, music: L31MusicRenderState?, elapsedMs: Long, frozen: Boolean, bundle: PaletteBundle,
        navMusic: Boolean,
    ) {
        val p = bundle.palette.m5
        val snap = music?.snapshot ?: return
        val playing = snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING
        drawCoverLocked(canvas, music, L31AuroraWingLogic.BAY_COVER_X, L31AuroraWingLogic.BAY_COVER_Y,
            L31AuroraWingLogic.BAY_COVER_SIZE.toInt(), L31AuroraWingLogic.BAY_COVER_RADIUS, bundle.palette)
        drawFittedText(canvas, snap.title.ifBlank { "未知曲目" }, 1020f, 281f, 156f, Paint.Align.LEFT,
            21f, if (playing) p.ink else p.sub, true)
        drawFittedText(canvas, snap.artist.ifBlank { "未知歌手" }, 1020f, 309f, 220f, Paint.Align.LEFT, 16f, p.sub, false)
        drawBaySpectrum(canvas, p, elapsedMs, frozen, playing)
        val position = snap.estimatePositionMs(elapsedMs)
        drawBayProgress(canvas, p, position, snap.durationMs)
        if (navMusic) {
            bayLyrics.draw(canvas, music, elapsedMs, frozen, p)
            return
        }
        val lyrics = L31AuroraWingLogic.resolveLyricWindow(music.lyrics, position)
        val active = lyrics.current.isNotEmpty()
        val baselines = L31AuroraWingLogic.BAY_LYRIC_BASELINES_Y
        drawFittedText(canvas, lyrics.current.ifEmpty { "暂无歌词" }, 936f, baselines[0], 304f, Paint.Align.LEFT,
            if (active) 21f else 17f, if (playing) p.lyric else p.sub, active)
        drawFittedText(canvas, lyrics.next, 936f, baselines[1], 304f, Paint.Align.LEFT, 17f, p.sub, false)
    }

    /** Isolated playback leaves reuse the original phase and paint, without allocating a full dial. */
    internal fun drawComponentBayMusicPart(
        canvas: Canvas, state: StandardVehicleState, prefs: L31VisualPrefs, elapsedMs: Long,
        music: L31MusicRenderState?, visual: String,
    ) {
        val snap = music?.snapshot ?: return
        synchronized(renderLock) {
            val p = resolvePaletteLocked(prefs, state, elapsedMs).m5
            when (visual) {
                SpecialTemplates.BAY_SPECTRUM -> drawBaySpectrum(
                    canvas, p, elapsedMs, false, snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING,
                )
                SpecialTemplates.BAY_PROGRESS -> drawBayProgress(canvas, p, snap.estimatePositionMs(elapsedMs), snap.durationMs)
            }
        }
    }

    private fun drawBaySpectrum(canvas: Canvas, p: M5Tokens, elapsedMs: Long, frozen: Boolean, playing: Boolean) {
        val beat = if (frozen) 0L else elapsedMs / L31AuroraWingLogic.SPECTRUM_PERIOD_MS
        for (i in 0 until L31AuroraWingLogic.SPECTRUM_BARS) {
            val h = if (playing) {
                4f + (16 * abs(sin(.71 * i + beat * .55) * cos(.28 * i - beat * .46))).roundToInt()
            } else 3f
            canvas.box(1189f + 4f * i, 277f - h * .5f, 2f, h, alpha(p.bars, if (playing) 1f - .033f * i else .56f), 1f)
        }
    }

    private class BayProgressPaint(val color: Int) {
        val fill = horizontal(intArrayOf(alpha(color, .69f), color))
        val glow = radial(color)
    }
    private var bayProgressPaint: BayProgressPaint? = null

    private fun drawBayProgress(canvas: Canvas, p: M5Tokens, position: Long, duration: Long) {
        if (duration > 0L) {
            val brush = bayProgressPaint?.takeIf { it.color == p.progress }
                ?: BayProgressPaint(p.progress).also { bayProgressPaint = it }
            canvas.box(1020f, 324f, 220f, 4f, p.empty, 2f)
            if (position > 0L) {
                val b = 1020f + 220f * (position.toFloat() / duration).coerceIn(0f, 1f)
                canvas.shade(1020f, 324f, b, 4f, brush.fill, 2f)
                canvas.glow(b, 326f, 7f, 4f, brush.glow, .24f)
            }
        }
    }

    /** 与 S2 大封面共用防眩分级、位图缓存和无封面时的唱片图案。 */
    internal fun drawAlbumArt(canvas: Canvas, music: L31MusicRenderState?, palette: L31AuroraWingPalette) {
        synchronized(renderLock) {
            drawCoverLocked(canvas, music, 0f, 0f, 152, 10f, palette)
        }
    }

    private fun drawCoverLocked(
        canvas: Canvas, music: L31MusicRenderState?, x: Float, y: Float, size: Int, radius: Float, p: L31AuroraWingPalette,
    ) {
        val src = music?.coverBitmap?.takeIf { isBitmapUsable(it) }
        val thumb = size == L31AuroraWingLogic.BAY_COVER_SIZE.toInt()
        // M5 小封面直接按原图采样，非导航 S2 大封面仍走原来的分级防眩缓存。
        val image = if (thumb || src == null) src else getOrBuildProcessedCoverLocked(src, music.coverRevision, size, p.isDay)
        scratch.rectF.set(x, y, x + size, y + size)
        val saved = canvas.save()
        try {
            scratch.clipPath.rewind()
            scratch.clipPath.addRoundRect(scratch.rectF, radius, radius, Path.Direction.CW)
            canvas.clipPath(scratch.clipPath)
            if (image != null) {
                canvas.drawBitmap(image, null, scratch.rectF, scratch.bmpPaint)
            } else {
                val cx = x + size * .5f
                val cy = y + size * .5f
                val scale = size / 66f
                canvas.box(x, y, size.toFloat(), size.toFloat(), p.m5.slot)
                scratch.stroke.color = alpha(p.m5.sub, .62f)
                scratch.stroke.strokeWidth = maxOf(1.5f, 1.6f * scale)
                for (r in 26 downTo 8 step 6) canvas.drawCircle(cx, cy, r * scale, scratch.stroke)
                scratch.fill.color = p.m5.turn
                canvas.drawCircle(cx, cy, 5f * scale, scratch.fill)
            }
        } finally {
            canvas.restoreToCount(saved)
        }
        canvas.edge(x - .5f, y - .5f, size + 1f, size + 1f, radius + .5f, alpha(p.m5.sub, .41f))
    }

    /** Same antiglare tier, night mask and bitmap cache as the native music card. */
    internal fun processedAlbum(src: Bitmap, revision: Long, day: Boolean): Bitmap =
        synchronized(renderLock) { getOrBuildProcessedCoverLocked(src, revision, 152, day) }

    private fun getOrBuildProcessedCoverLocked(
        src: Bitmap,
        coverRevision: Long,
        size: Int,
        isDay: Boolean,
    ): Bitmap {
        val existing = coverCache
        // 桥接服务重启后版本号可能重复，必须同时校验源位图身份。
        if (existing != null && existing.sourceBitmap === src &&
            existing.revision == coverRevision && existing.isDay == isDay
        ) {
            existing.bySize[size]?.takeIf { isBitmapUsable(it) }?.let { return it }
        } else {
            existing?.recycle()
            coverCache = CoverCache(src, coverRevision, isDay)
        }
        val cache = coverCache!!
        val tier = computeCoverTier(src)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)

        val sat = if (isDay) tier.daySat else tier.nightSat
        val mask = if (isDay) tier.dayMask else tier.nightMask
        val cm = ColorMatrix().apply { setSaturation(sat) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        val dst = RectF(0f, 0f, size.toFloat(), size.toFloat())
        c.drawBitmap(src, null, dst, p)

        if (mask > 0.001f) {
            val mp = Paint().apply { color = L31AuroraWingPalette.withAlpha(0xFF000000.toInt(), mask) }
            c.drawRect(dst, mp)
        }
        if (!isDay) {
            val vg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    size / 2f,
                    size / 2f,
                    size * 0.72f,
                    intArrayOf(0x00000000, 0x00000000, 0x14000000),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            c.drawRect(dst, vg)
        }

        // 仅保留最新 2 个尺寸（152 与 64）防止内存膨胀
        if (cache.bySize.size >= 2) {
            val iter = cache.bySize.entries.iterator()
            if (iter.hasNext()) {
                val oldest = iter.next()
                if (!oldest.value.isRecycled) oldest.value.recycle()
                iter.remove()
            }
        }
        cache.bySize[size] = out
        return out
    }

    private fun computeCoverTier(src: Bitmap): L31CoverTier {
        val sample = Bitmap.createScaledBitmap(src, 32, 32, true)
        return try {
            val pixels = IntArray(32 * 32)
            sample.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            var sumLuma = 0.0
            var hiCount = 0
            for (px in pixels) {
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val luma = 0.299 * r + 0.587 * g + 0.114 * b
                sumLuma += luma
                if (luma >= 210.0) hiCount++
            }
            val avg = (sumLuma / pixels.size).toFloat()
            val ratio = hiCount.toFloat() / pixels.size.toFloat()
            L31AuroraWingLogic.classifyCoverTier(avg, ratio)
        } finally {
            if (sample !== src && !sample.isRecycled) sample.recycle()
        }
    }

    private fun drawTripBayLocked(canvas: Canvas, state: StandardVehicleState, bundle: PaletteBundle) {
        val p = bundle.palette.m5
        canvas.label("行程信息", 936f, 253f, 18f, p.ink, true)
        canvas.label("小计里程", 936f, 289f, 15f, p.sub)
        canvas.unitRight(tripText(state), 326f, 32f, p, 16f, p.ink, 304f)
        canvas.shade(936f, 343f, 1240f, 1f, bundle.tripRule)
        canvas.label("总里程", 936f, 373f, 15f, p.sub)
        canvas.unitRight(odoLabel(state.odoKm.coerceAtLeast(0L)), 399f, 24f, p, 15f, p.ink, 304f)
        if (state.powertrain.equals("PHEV", ignoreCase = true)) {
            canvas.label("混动累计里程", 936f, 434f, 14f, p.sub)
            canvas.unitRight(hevLabel(state.hevOdoKm.coerceAtLeast(0L)), 434f, 18f, p, 14f, p.fuel, 180f)
        }
    }

    /** 可编辑副舱中的原生安全层。普通页由场景节点绘制，抢占和手动翻页提醒仍由原来的策略决定。 */
    internal fun drawComponentBayAlerts(
        canvas: Canvas, state: StandardVehicleState, prefs: L31VisualPrefs, elapsedMs: Long,
        music: L31MusicRenderState?,
    ) {
        synchronized(renderLock) {
            val mode = L31AuroraWingLogic.selectedBay(state, prefs, music)
            val p = resolvePaletteLocked(prefs, state, elapsedMs).m5
            drawBaySafety(canvas, state, p, mode)
            navLyricsScrolling = false
        }
    }

    private fun drawBaySafety(canvas: Canvas, state: StandardVehicleState, p: M5Tokens, mode: L31RightBayMode) {
        val critical = VehicleAlerts.criticalMask(state)
        val tires = VehicleAlerts.tireWarning(state)
        when (mode) {
            L31RightBayMode.ALERT_S5 -> if (critical != 0L) {
                drawFaultDetails(canvas, state, p, critical, tires)
            } else drawTires(canvas, state, p, alert = tires)
            L31RightBayMode.TPMS -> drawTires(canvas, state, p, alert = tires, critical = critical)
            L31RightBayMode.MUSIC, L31RightBayMode.TRIP ->
                if (critical != 0L || tires) drawBayReminder(canvas, p, critical)
        }
    }

    /** 只列出现有灯位能确认的名称。最多九项关键灯和一项胎压告警。 */
    private fun drawFaultDetails(canvas: Canvas, state: StandardVehicleState, p: M5Tokens, mask: Long, tires: Boolean) {
        val names = VehicleAlerts.criticalNames(mask)
        val count = names.size + if (tires) 1 else 0
        PriorityRegions.mark(canvas, 936f, 230f, 1240f, 450f)
        canvas.box(936f, 230f, 304f, 220f, alpha(p.red, .075f), 6f)
        canvas.warning(952f, 251f, p.red, p.day)
        canvas.label("车辆警报", 974f, 258f, 22f, p.red, true)
        canvas.label("${count} 项", 1228f, 257f, 16f, p.sub, align = Paint.Align.RIGHT)
        canvas.box(946f, 270f, 284f, 1f, alpha(p.red, .34f))
        val twoColumns = count > 4
        val rows = if (twoColumns) (count + 1) / 2 else count
        val height = 140f / rows
        val size = if (twoColumns) 18f else if (rows == 1) 32f else 24f
        for (i in 0 until count) {
            val tireRow = i == names.size
            val text = if (!tireRow) names[i] else {
                val wheels = (0..3).filter { state.isTireAbnormal(it) }
                if (wheels.isEmpty() || twoColumns && wheels.size > 1) "胎压异常"
                else "胎压异常 " + wheels.joinToString(" ") { WHEEL_NAMES[it] }
            }
            val row = if (twoColumns) i / 2 else i
            val x = if (!twoColumns) 1088f else if (i % 2 == 0) 1014f else 1162f
            canvas.label(text, x, 271f + (row + .5f) * height + size * .34f, size,
                if (tireRow) p.amber else p.ink, true, Paint.Align.CENTER, if (twoColumns) 138f else 280f)
        }
        canvas.label("请安全停车，留意原车提示", 1088f, 437f, 17f, p.red, true, Paint.Align.CENTER)
    }

    /** 只占标题右侧，手动翻页不清除仍在生效的告警。 */
    private fun drawBayReminder(canvas: Canvas, p: M5Tokens, mask: Long) {
        val color = if (mask != 0L) p.red else p.amber
        val x = if (mask != 0L) 1044f else 1144f
        PriorityRegions.mark(canvas, x - 13f, 231f, 1240f, 258f)
        canvas.warning(x, 245f, color, p.day)
        canvas.label(VehicleAlerts.summary(mask), x + 18f, 252f, 18f, color, true, maxWidth = 1239f - x - 18f)
    }

    private fun Canvas.warning(x: Float, y: Float, color: Int, day: Boolean) {
        scratch.fill.shader = null
        scratch.miscPath.rewind()
        scratch.miscPath.moveTo(x, y - 12f)
        scratch.miscPath.lineTo(x + 12f, y + 10f)
        scratch.miscPath.lineTo(x - 12f, y + 10f)
        scratch.miscPath.close()
        scratch.fill.color = color
        drawPath(scratch.miscPath, scratch.fill)
        // 感叹号分两笔画，避免小字号字体的点与竖线糊成一条。
        scratch.fill.color = if (day) Color.WHITE else 0xFF17191C.toInt()
        drawRoundRect(x - 1.5f, y - 5f, x + 1.5f, y + 2f, 1f, 1f, scratch.fill)
        drawCircle(x, y + 6f, 1.8f, scratch.fill)
    }

    private fun drawTires(canvas: Canvas, state: StandardVehicleState, p: M5Tokens, alert: Boolean, critical: Long = 0L) {
        if (alert) {
            PriorityRegions.mark(canvas, 936f, 230f, 1030f, 263f)
            PriorityRegions.mark(canvas, 936f, 418f, 1160f, 440f)
            canvas.box(936f, 230f, 304f, 220f, alpha(p.amber, .075f), 6f)
            canvas.box(936f, 270f, 304f, 1f, alpha(p.amber, .34f))
            canvas.label("请检查轮胎压力 · kPa", 936f, 435f, 16f, p.amber)
        }
        canvas.label(if (alert) "胎压异常" else "轮胎状态", 936f, 253f, 18f, if (alert) p.amber else p.ink, true)
        if (critical != 0L) {
            drawBayReminder(canvas, p, critical)
            if (!alert) canvas.label("kPa", 1240f, 444f, 14f, p.sub, align = Paint.Align.RIGHT)
        } else if (!alert) canvas.label("kPa", 1240f, 253f, 14f, p.sub, align = Paint.Align.RIGHT)
        val pad = if (alert) 10f else 0f
        for (i in 0..3) {
            val x = if (i % 2 == 0) 936f else 1098f
            val y = if (alert) 284f + (i / 2) * 66f else 274f + (i / 2) * 88f
            val bad = L31AuroraWingLogic.isTireAbnormal(state, i)
            if (bad) PriorityRegions.mark(canvas, x, y, x + 142f, y + 60f)
            if (alert) {
                val fill = if (bad) alpha(p.amber, .14f) else alpha(p.mute, .06f)
                canvas.box(x + .5f, y + .5f, 141f, 57f, fill, 5f)
                if (bad) canvas.edge(x + .5f, y + .5f, 141f, 57f, 5f, alpha(p.amber, .65f))
            }
            canvas.label(WHEEL_NAMES[i], x + pad, y + (if (alert) 20f else 18f), 14f, if (bad) p.amber else p.sub)
            if (bad) canvas.warning(x + pad + 46f, y + 14f, p.amber, p.day)
            val kpa = state.tirePressureKpa(i)?.toString() ?: "—"
            canvas.label(kpa, x + pad, y + (if (alert) 47f else 53f),
                if (alert) 22f else 28f, if (bad) p.amber else p.ink, true, maxWidth = 72f)
            val temp = state.tireTemperatureC(i)?.let { "$it°C" } ?: "—"
            canvas.label(temp, x + 142f - pad, y + (if (alert) 46f else 52f),
                if (alert) 13f else 15f, p.sub, align = Paint.Align.RIGHT, maxWidth = if (alert) 48f else 68f)
        }
    }

    private fun drawInspectFooterPillLocked(canvas: Canvas, p: M5Tokens) {
        canvas.box(496f, 456f, 288f, 20f, p.body, 4f)
        canvas.edge(496f, 456f, 288f, 20f, 4f, p.hair)
        canvas.label("检修预览 · 45 槽全检 · 日期已隐藏", 640f, 470f, 12f, p.sub, align = Paint.Align.CENTER)
    }

    private fun drawRightValUnit(
        canvas: Canvas,
        value: String,
        unit: String,
        rightX: Float,
        baseY: Float,
        valSize: Float,
        valBold: Boolean,
        valColor: Int,
        unitSize: Float,
        unitColor: Int,
    ) {
        setTextStyle(scratch.text, unitSize, unitColor, bold = false, align = Paint.Align.RIGHT)
        val uw = scratch.text.measureText(unit)
        canvas.drawText(unit, rightX, baseY, scratch.text)
        setTextStyle(scratch.text, valSize, valColor, bold = valBold, align = Paint.Align.RIGHT, tabular = true)
        canvas.drawText(value, rightX - uw, baseY, scratch.text)
        scratch.text.fontFeatureSettings = null
    }

    private fun drawFittedText(
        canvas: Canvas,
        rawText: String,
        x: Float,
        y: Float,
        maxW: Float,
        align: Paint.Align,
        size: Float,
        color: Int,
        bold: Boolean,
    ) {
        setTextStyle(scratch.text, size, color, bold = bold, align = align)
        val fitted = fitEllipsis(rawText, scratch.text, maxW)
        if (fitted.isNotEmpty()) canvas.drawText(fitted, x, y, scratch.text)
    }

    private fun fitEllipsis(rawText: String, paint: Paint, maxW: Float): String {
        val clean = rawText.trim()
        if (clean.isEmpty() || paint.measureText(clean) <= maxW) return clean
        val available = maxW - paint.measureText("…")
        if (available <= 0f) return ""
        var count = paint.breakText(clean, true, available, null)
        if (count > 0 && clean[count - 1].isHighSurrogate()) count--
        return if (count == 0) "" else clean.substring(0, count).trimEnd() + "…"
    }

    private fun setTextStyle(
        paint: Paint,
        size: Float,
        color: Int,
        bold: Boolean,
        align: Paint.Align,
        tabular: Boolean = false,
    ) {
        paint.textSize = size
        paint.color = color
        paint.typeface = if (bold) scratch.boldTypeface else scratch.normalTypeface
        paint.textAlign = align
        paint.fontFeatureSettings = if (tabular) "tnum" else null
    }

    private fun ensureDateStringsLocked() {
        val today = LocalDate.now()
        val epochDay = today.toEpochDay()
        if (epochDay == cachedEpochDay) return
        cachedEpochDay = epochDay
        cachedMonthDay = String.format(Locale.ROOT, "%02d/%02d", today.monthValue, today.dayOfMonth)
    }

    private fun resolvePaletteLocked(
        prefs: L31VisualPrefs,
        state: StandardVehicleState,
        elapsedMs: Long,
    ): L31AuroraWingPalette {
        // 自制主题按变化局部重绘，不能等待另一个定时帧才切换到正确的昼夜色板。
        if (splitBackdrop) return L31AuroraWingPalette.resolve(
            prefs.colorTone, if (prefs.followVehicleDayNight) !state.themeDark else prefs.manualDayMode,
        )
        // LIVE 期间仍推进原生昼夜防抖，断流时立即恢复真实设置。
        val isDay = dayNightDebouncer.update(prefs, state.themeDark, elapsedMs)
        return L31AuroraWingPalette.resolve(prefs.colorTone, isDay)
    }

    /** 可独立摆放的底图只保留环境光和舞台分隔，不包含表盘、车速、功率或状态图标。 */
    internal fun drawComponentBackdrop(
        canvas: Canvas, state: StandardVehicleState, prefs: L31VisualPrefs, elapsedMs: Long,
        decorationsOnly: Boolean = false,
    ) {
        synchronized(renderLock) {
            val palette = resolvePaletteLocked(prefs, state, elapsedMs)
            val bundle = ensurePaletteBundleLocked(palette, state.driveModeDisplay.paletteKey)
            if (decorationsOnly) {
                // Keep the official center/bay lines and light, omitting the opaque gradient.
                // The left dial has a separate transparent surface and is never redrawn here.
                drawBackdropDetails(canvas, bundle, null)
            } else canvas.drawBitmap(bundle.background, 0f, 0f, scratch.bmpPaint)
        }
    }

    /** 帧边界原子构建/替换单套色板缓存，确保仅驻留 1 套色板并回收旧位图。 */
    private fun ensurePaletteBundleLocked(palette: L31AuroraWingPalette, modeKey: String): PaletteBundle {
        val cur = paletteBundle
        if (cur != null && cur.paletteId == palette.id && cur.modeKey == modeKey) {
            return cur
        }
        val next = PaletteBundle(palette, modeKey, splitBackdrop)
        bakeBackground(next)
        paletteBundle = next
        lastRenderedPalette = palette
        cur?.recycle()
        return next
    }

    private fun isBitmapUsable(bmp: Bitmap?): Boolean =
        bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0

    private class CoverCache(
        val sourceBitmap: Bitmap, // 仅用于身份比较，回收时只释放 bySize 中的派生位图。
        val revision: Long,
        val isDay: Boolean,
        val bySize: LinkedHashMap<Int, Bitmap> = LinkedHashMap(2),
    ) {
        fun recycle() {
            for (b in bySize.values) {
                if (!b.isRecycled) b.recycle()
            }
            bySize.clear()
        }
    }

    private class RenderScratch {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        val metrics = Paint.FontMetrics()
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val icons = DashboardIcons()
        val dimImgNightPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(0xFF8A929E.toInt(), PorterDuff.Mode.SRC_IN)
            alpha = 115
        }
        val dimImgDayPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(0xFF8A929E.toInt(), PorterDuff.Mode.SRC_IN)
            alpha = 92
        }
        val boldTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val normalTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)

        val rectF = RectF()
        val fillRectF = RectF()
        val srcRect = Rect()

        val clipPath = Path()
        val miscPath = Path()
        val gradient = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val halo = Paint(Paint.DITHER_FLAG)
        val speed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            strokeWidth = 1.6f
            strokeJoin = Paint.Join.ROUND
        }
    }

    private class Rail(val color: Int, val tip: Int, power: Boolean = false) {
        val glow = radial(color)
        val tipGlow = if (color == tip) glow else radial(tip)
        val gradient = if (power) {
            horizontal(intArrayOf(alpha(color, .68f), color, tip))
        } else {
            horizontal(intArrayOf(alpha(color, .52f), alpha(color, .93f), tip), floatArrayOf(0f, .65f, 1f))
        }
    }

    /** Shared shader resources for native and independently editable dial parts. */
    private open class DialPalette(
        val palette: L31AuroraWingPalette,
        val modeKey: String,
    ) {
        protected val t = palette.m5
        val modeColor = t.mode(modeKey)
        val dialLine = rule(t.ice, .52f)
        val modeGlow = radial(modeColor)
        val modeTrail = alpha(modeColor, when (modeKey) {
            "E" -> .12f
            "S" -> .22f
            else -> .16f
        })
        val outerTrail = IntArray(28) { alpha(t.ice, (if (t.day) .07f else .13f) * it / 28f) }
        val innerTrail = IntArray(28) { alpha(t.ice, .095f * it / 28f) }
        val edgeTrail = IntArray(28) { alpha(t.needle, .65f * it / 28f) }
        val speedDigits = LinearGradient(0f, -88f, 0f, 4f,
            intArrayOf(if (t.day) t.ink else Color.WHITE, t.ink, if (t.day) 0xFF263D4C.toInt() else 0xFFDCE8F1.toInt()),
            null, Shader.TileMode.CLAMP)
        val regen = Rail(t.ice, if (t.day) t.ice else t.tip, power = true)
        val drive = Rail(t.drive, if (t.day) t.drive else 0xFFFFF1C9.toInt(), power = true)
        val hot = Rail(t.hot, if (t.day) t.hot else 0xFFFFF1C9.toInt(), power = true)
        val iceGlow = regen.glow
        val electric = Rail(t.electric, t.eTip)
        val lowBattery = Rail(t.amber, t.amber)
        val fuel = Rail(t.ice, if (t.day) t.ice else t.tip)
        val lowFuel = Rail(t.red, t.red)
        val energyRule = rule(t.div, .88f)
    }

    /** 仅在色板、驾驶模式或 LIVE 状态切换时构造，普通帧只消费位图和着色器。 */
    private class PaletteBundle(
        palette: L31AuroraWingPalette,
        modeKey: String,
        splitBackdrop: Boolean,
    ) : DialPalette(palette, modeKey) {
        val paletteId = palette.id
        val background = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888).apply { density = Bitmap.DENSITY_NONE }
        // 整屏主题复用背景；自制主题另存左翼的透明图层，坐标仍使用原生 1280×480。
        val isolatedDial = if (splitBackdrop) L31Regions.leftWing.let {
            Bitmap.createBitmap(it.right - it.left, it.bottom - it.top, Bitmap.Config.ARGB_8888)
                .apply { density = Bitmap.DENSITY_NONE }
        } else null
        val dialCanvas = Canvas(isolatedDial ?: background).apply {
            if (isolatedDial != null) translate(0f, -L31Regions.leftWing.top.toFloat())
        }
        lateinit var cleanDial: Bitmap
        var dialSpeed = -1

        val topRule = rule(t.div, .92f)
        val tripRule = rule(t.div, 1f)

        // 流光翼境的车身材质。
        private val p = palette
        private val m = p.modeAccent(modeKey)
        val platformGlowShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(p.platformGlow0, p.platformGlow1, 0x00000000),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        val carBodyShader = LinearGradient(
            0f, 138f, 0f, 364f,
            intArrayOf(p.carTop, p.carMid, p.carBot),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        val carRimShader = LinearGradient(
            0f, 138f, 0f, 364f,
            intArrayOf(
                L31AuroraWingPalette.withAlpha(m.speedAccent, 0.48f),
                L31AuroraWingPalette.withAlpha(p.textMuted, 0.28f),
                L31AuroraWingPalette.withAlpha(p.coverBorder, 0.36f),
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP,
        )

        fun recycle() {
            dialCanvas.setBitmap(null)
            cleanDial.recycle()
            isolatedDial?.recycle()
            background.recycle()
        }
    }

    private fun bakeBackground(bundle: PaletteBundle) {
        val dial = bundle.dialCanvas
        val canvas = if (bundle.isolatedDial == null) dial else Canvas(bundle.background)
        val p = bundle.palette.m5
        // 环境光先覆盖整个 1280×480；顶端的柔和收光跨过 Y104，一直到 Y150。
        val paint = scratch.gradient
        paint.shader = LinearGradient(0f, 0f, 0f, 480f,
            intArrayOf(p.top, p.top, p.body, p.body, p.base), floatArrayOf(0f, .19f, .56f, .83f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 1280f, 480f, paint)
        drawBackdropDetails(canvas, bundle, dial)
        bakeDial(bundle, dial)
    }

    private fun drawBackdropDetails(canvas: Canvas, bundle: PaletteBundle, dial: Canvas?) {
        val p = bundle.palette.m5
        val paint = scratch.gradient
        dial?.glow(116f, 286f, 172f, 150f, bundle.iceGlow, if (p.day) .04f else .079f)
        dial?.glow(194f, 298f, 181f, 160f, bundle.modeGlow, if (p.day) .012f else .027f)
        canvas.glow(640f, 221f, 454f, 167f, radial(p.peak), if (dial == null) .18f else .97f)
        canvas.glow(640f, 232f, 316f, 95f, radial(if (p.day) 0xFFA8C1D7.toInt() else 0xFF6F8CB1.toInt()), if (p.day) .08f else .18f)
        canvas.glow(640f, 231f, 304f, 25f, radial(if (p.day) 0xFFB6C7D7.toInt() else 0xFFB6C9E6.toInt()), if (p.day) .14f else .09f)
        if (!splitBackdrop) canvas.glow(1074f, 151f, 166f, 86f, bundle.electric.glow, if (p.day) .03f else .06f)
        dial?.glow(196f, 438f, 118f, 18f, bundle.iceGlow, if (p.day) .04f else .12f)
        paint.shader = LinearGradient(0f, 0f, 0f, 150f,
            intArrayOf(p.top, p.top, alpha(p.top, .84f), alpha(p.top, .46f), alpha(p.top, .10f), alpha(p.top, 0f)),
            floatArrayOf(0f, .28f, .46f, .65f, .84f, 1f), Shader.TileMode.CLAMP)
        if (dial != null) canvas.drawRect(0f, 0f, 1280f, 150f, paint)
        paint.shader = null
        canvas.clipRect(0f, 104f, 1280f, 480f)
        dial?.shade(92f, 447f, 300f, 1f, rule(p.ice, .52f))
        canvas.shade(370f, 233f, 902f, 1f, rule(p.div, .32f))
        scratch.gradient.shader = LinearGradient(910f, 104f, 910f, 450f,
            intArrayOf(alpha(p.hair, 0f), alpha(p.hair, .52f), alpha(p.hair, 0f)), null, Shader.TileMode.CLAMP)
        canvas.drawRect(910f, 104f, 911f, 450f, scratch.gradient)
        scratch.gradient.shader = null
        if (!splitBackdrop) canvas.shade(920f, 219f, 1256f, 1f, bundle.energyRule)
    }

    private fun bakeDial(bundle: PaletteBundle, canvas: Canvas) {
        val p = bundle.palette.m5
        for (arc in OfficialDial.arcs) {
            val color = if (arc.alpha == 1f) p.track else alpha(p.tick, arc.alpha)
            canvas.arc(arc.radius.toFloat(), 128f, 168f, color, arc.width)
        }
        setTextStyle(scratch.text, 13f, p.sub, false, Paint.Align.CENTER)
        drawTicks(canvas, p, includeText = true)
        setTextStyle(scratch.text, 17f, p.sub, false, Paint.Align.LEFT)
        powerUnitWidth = scratch.text.measureText(" kW")
        val source = bundle.isolatedDial ?: bundle.background
        val y = if (bundle.isolatedDial == null) DIAL_Y else DIAL_Y - L31Regions.leftWing.top
        bundle.cleanDial = Bitmap.createBitmap(source, DIAL_X, y, DIAL_W, DIAL_H)
        canvas.clipRect(DIAL_X, DIAL_Y, DIAL_X + DIAL_W, DIAL_Y + DIAL_H)
    }

    private fun drawTicks(canvas: Canvas, p: M5Tokens, includeText: Boolean) {
        for (speed in 0..180 step 5) {
            val angle = L31AuroraWingLogic.speedAngle(speed) * DEG_TO_RAD
            val dx = cos(angle).toFloat()
            val dy = sin(angle).toFloat()
            when {
                speed in SPEED_MARK_VALUES -> {
                    canvas.spoke(dx, dy, 140f, 151f, p.sub, 1.8f)
                    if (!includeText) continue
                    val text = SPEED_TEXT[speed]
                    scratch.text.getTextBounds(text, 0, text.length, scratch.srcRect)
                    canvas.drawText(text, 196f + 165f * dx, 278f + 165f * dy - scratch.srcRect.exactCenterY(), scratch.text)
                }
                speed % 20 == 0 -> canvas.spoke(dx, dy, 144f, 151f, alpha(p.tick, .97f), 1.2f)
                else -> canvas.spoke(dx, dy, 147f, 151f, alpha(p.tick, .83f), .8f)
            }
        }
    }

    internal enum class CenterDispatch {
        NAV_VECTOR,
        S2_MUSIC,
        S1_CAR,
    }

    internal companion object {
        fun forComponents() = L31AuroraWingRenderer(splitBackdrop = true)

        // 128°..296°，指针光晕的最大半径为 146 + 26，左右端点及所有弧线均在该框内。
        internal const val DIAL_X = 16
        internal const val DIAL_Y = 104
        internal const val DIAL_W = 288
        internal const val DIAL_H = 328
        val DEG_TO_RAD = PI / 180.0
        val SPEED_MARK_VALUES = intArrayOf(0, 40, 80, 120, 160, 180)
        private val SPEED_TEXT = Array(181) { it.toString() }
        private val POWER_TEXT = Array(201) { if (it < 100) "回收 ${100 - it}%" else "输出 ${it - 100}%" }
        private val WHEEL_NAMES = arrayOf("左前", "右前", "左后", "右后")
        private val GEARS = arrayOf("P", "R", "N", "D")

        private fun alpha(color: Int, opacity: Float) = L31AuroraWingPalette.withAlpha(color, opacity)

        private fun radial(color: Int) = RadialGradient(0f, 0f, 1f,
            intArrayOf(color, alpha(color, .48f), alpha(color, 0f)), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)

        private fun horizontal(colors: IntArray, stops: FloatArray? = null) =
            LinearGradient(0f, 0f, 1f, 0f, colors, stops, Shader.TileMode.CLAMP)

        private fun rule(color: Int, opacity: Float) =
            horizontal(intArrayOf(alpha(color, 0f), alpha(color, opacity), alpha(color, 0f)))

        val ENERGY_TICKS = floatArrayOf(0.25f, 0.50f, 0.75f)

        internal const val LIVE_TEXT_SHADOW_RADIUS: Float = 2.75f
        internal const val LIVE_TEXT_SHADOW_DX: Float = 0f
        internal const val LIVE_TEXT_SHADOW_DY: Float = 1f
        internal const val LIVE_TEXT_SHADOW_COLOR: Int = 0xD9000000.toInt()

        fun resolveCenterDispatch(
            isNavVectorMode: Boolean,
            stageMode: L31StageMode,
        ): CenterDispatch = when {
            isNavVectorMode -> CenterDispatch.NAV_VECTOR
            stageMode == L31StageMode.S2 -> CenterDispatch.S2_MUSIC
            else -> CenterDispatch.S1_CAR
        }
    }
}

internal class WingMotionSmoother(
    private val factor: Float = 0.34f,
    private val snapEps: Float = 0.25f,
) {
    @Volatile var smoothSpeed: Float = 0f
        private set
    @Volatile var smoothPower: Float = 0f
        private set
    @Volatile private var lastTargetSpeed: Float = 0f
    @Volatile private var lastTargetPower: Float = 0f
    @Volatile private var initialized: Boolean = false

    private var lastFrameMs = Long.MIN_VALUE

    @Synchronized
    fun update(targetSpeed: Float, targetPower: Float, frozen: Boolean, elapsedMs: Long = Long.MIN_VALUE) {
        val previous = lastFrameMs
        lastFrameMs = elapsedMs
        val clampedSpeed = targetSpeed.coerceIn(0f, 180f)
        val clampedPower = targetPower.coerceIn(-100f, 100f)
        lastTargetSpeed = clampedSpeed
        lastTargetPower = clampedPower
        if (frozen || !initialized || (elapsedMs != Long.MIN_VALUE && elapsedMs < previous)) {
            smoothSpeed = clampedSpeed
            smoothPower = clampedPower
            initialized = true
            return
        }
        // Match the original 30 Hz response using elapsed time, independent of skipped frames.
        if (clampedSpeed == smoothSpeed && clampedPower == smoothPower) return
        val alpha = if (previous == Long.MIN_VALUE || elapsedMs == Long.MIN_VALUE) factor
            else 1f - (1f - factor).pow((elapsedMs - previous).coerceAtMost(250L) * .03f)
        smoothSpeed += (clampedSpeed - smoothSpeed) * alpha
        smoothPower += (clampedPower - smoothPower) * alpha
        if (abs(clampedSpeed - smoothSpeed) < snapEps) smoothSpeed = clampedSpeed
        if (abs(clampedPower - smoothPower) < snapEps) smoothPower = clampedPower
    }

    fun isActive(): Boolean = activeRegion() != 0

    @Synchronized
    fun activeRegion(): Int = when {
        !initialized -> 0
        smoothSpeed != lastTargetSpeed -> L31Regions.LEFT
        smoothPower != lastTargetPower -> L31Regions.POWER
        else -> 0
    }

    @Synchronized
    fun reset() {
        initialized = false
        lastFrameMs = Long.MIN_VALUE
        smoothSpeed = 0f
        smoothPower = 0f
        lastTargetSpeed = 0f
        lastTargetPower = 0f
    }
}
