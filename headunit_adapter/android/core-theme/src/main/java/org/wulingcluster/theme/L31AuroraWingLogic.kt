package org.wulingcluster.theme

import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import kotlin.math.max
import kotlin.math.min

/** L3.1 舞台仲裁状态。优先级：S6 > S5 > S3/S4 > S2 > S1。 */
enum class L31StageMode {
    S1,
    S2,
    S3,
    S4,
    S5_NAV,
    S5_FULL,
    S6,
}

/** L3.1 右翼下半区（936,230,304,220）展示内容。 */
enum class L31RightBayMode {
    ALERT_S5,
    MUSIC,
    TPMS,
    TRIP,
}

/** L3.1 顶栏三态模式。 */
enum class L31TopBarMode(val heightPx: Int) {
    NORMAL_56(56),
    EXPANDED_104(104),
    INSPECT_45(102),
}

/** L3.1 封面 4 档防眩分级。 */
enum class L31CoverTier(
    val label: String,
    val nightMask: Float,
    val nightSat: Float,
    val dayMask: Float,
    val daySat: Float,
) {
    EXTREME_WHITE("极白", 0.48f, 0.65f, 0.10f, 0.92f),
    BRIGHT("高亮", 0.38f, 0.72f, 0.05f, 0.96f),
    NORMAL("普通", 0.24f, 0.78f, 0.00f, 0.96f),
    DARK("深色", 0.12f, 0.85f, 0.00f, 0.96f),
}

/** S5 次级告警 / 致命告警仲裁快照（仅用于 L3.1 UI 仲裁，不改写 F510sAdapter 六态）。 */
data class L31AlertState(
    val criticalFault: Boolean,
    val tireAlerts: BooleanArray,
    val hasTirePressureLamp: Boolean,
) {
    val hasAnyTireAlert: Boolean
        get() = tireAlerts.any { it } || hasTirePressureLamp

    val isPreempted: Boolean
        get() = criticalFault || hasAnyTireAlert
}

/** 歌词三行窗口。 */
data class L31LyricWindow(
    val prev: String = "",
    val current: String = "",
    val next: String = "",
    val activeIndex: Int = -1,
)

/** 光纤消退环几何片段结果（fraction 区间 [startFrac, endFrac]）。 */
data class L31FiberArcState(
    val isFull: Boolean,
    val isEmpty: Boolean,
    val startFrac: Float,
    val endFrac: Float,
)

/** 日期 4 级动态避让布局结果。 */
data class L31DatePlacement(
    val level: Int,
    val text: String,
    val x: Float,
    val align: String, // "right" | "center"
)

/**
 * 昼夜位 1500ms 防抖器：
 * - 自动跟随车机昼夜位时，持续稳定 >= debounceMs 才切换，防止过隧道/树影瞬切闪烁；
 * - 手动指定昼/夜模式时立即生效。
 */
class L31DayNightDebouncer(
    val debounceMs: Long = 1500L,
) {
    private var initialized = false
    private var currentIsDay = false
    private var pendingIsDay: Boolean? = null
    private var pendingSinceMs = 0L

    @Synchronized
    fun update(
        prefs: L31VisualPrefs,
        vehicleThemeDark: Boolean,
        nowElapsedMs: Long,
    ): Boolean {
        if (!prefs.followVehicleDayNight) {
            val manualDay = prefs.manualDayMode
            initialized = true
            currentIsDay = manualDay
            pendingIsDay = null
            return currentIsDay
        }
        val targetDay = !vehicleThemeDark
        if (!initialized) {
            initialized = true
            currentIsDay = targetDay
            pendingIsDay = null
            return currentIsDay
        }
        if (targetDay == currentIsDay) {
            pendingIsDay = null
            return currentIsDay
        }
        val pending = pendingIsDay
        if (pending == null || pending != targetDay) {
            pendingIsDay = targetDay
            pendingSinceMs = nowElapsedMs
            return currentIsDay
        }
        if (nowElapsedMs - pendingSinceMs >= debounceMs) {
            currentIsDay = targetDay
            pendingIsDay = null
        }
        return currentIsDay
    }

    @Synchronized
    fun hasPendingTransition(): Boolean = pendingIsDay != null

    @Synchronized
    fun nextTransitionDeadlineMs(): Long? =
        if (pendingIsDay != null) pendingSinceMs + debounceMs else null

    @Synchronized
    fun currentDayMode(): Boolean = currentIsDay

    @Synchronized
    fun reset() {
        initialized = false
        currentIsDay = false
        pendingIsDay = null
        pendingSinceMs = 0L
    }
}

/**
 * L3.1 纯 Kotlin 业务逻辑（无 Android 运行时依赖，供 JVM 单测直接覆盖）。
 */
object L31AuroraWingLogic {
    const val CANVAS_W = 1280
    const val CANVAS_H = 480
    const val BODY_LOCKED_TOP_Y = 104

    const val WING_CX = 196f
    const val WING_CY = 278f
    const val WING_RADIUS = 151f
    const val SPEED_ARC_START_DEG = 128f
    const val SPEED_ARC_SWEEP_DEG = 168f
    const val SPEED_ARC_WIDTH = 2.5f
    const val CENTER_LEFT = 380f
    const val CENTER_RIGHT = 900f
    const val CENTER_CONTENT_BOTTOM = 406f
    internal const val NAV_CENTER_CONTENT_BOTTOM = 412f
    const val ODO_CLIP_TOP = 418f
    const val SPECTRUM_PERIOD_MS = 240L
    const val SPECTRUM_BARS = 13

    internal fun speedAngle(speed: Int): Float =
        SPEED_ARC_START_DEG + SPEED_ARC_SWEEP_DEG * speed.coerceIn(0, 180) / 180f

    // 历史弧轨参数保留给旧调用方；M5 使用以 196 为中心的水平双向功率轨。
    const val POWER_TOP_DEG = 314f
    const val POWER_BOT_DEG = 422f
    const val POWER_ZERO_DEG = 384f
    const val POWER_DRIVE_SWEEP_DEG = 70f
    const val POWER_REGEN_SWEEP_DEG = 38f
    const val POWER_ARC_WIDTH = 10f

    const val MAP_STAGE_X = 382f
    const val MAP_STAGE_Y = 104f
    const val MAP_STAGE_W = 516f
    const val MAP_STAGE_H = 310f

    const val ENERGY_X = 936f
    const val ENERGY_Y = 108f
    const val ENERGY_W = 304f
    const val ENERGY_H = 104f

    const val SUB_BAY_X = 936f
    const val SUB_BAY_Y = 230f
    const val SUB_BAY_W = 304f
    const val SUB_BAY_H = 220f

    const val ODO_BASELINE_Y = 435f
    internal const val NAV_ODO_BASELINE_Y = 443f
    const val FIBER_RING_X = 936f
    const val FIBER_RING_Y = 230f
    const val FIBER_RING_SIZE = 72f
    const val FIBER_RING_RADIUS = 13f
    const val BAY_COVER_X = 938f
    const val BAY_COVER_Y = 258f
    const val BAY_COVER_SIZE = 66f
    const val BAY_COVER_RADIUS = 9f

    val BAY_LYRIC_BASELINES_Y = floatArrayOf(383f, 426f)
    val S2_LYRIC_BASELINES_Y = floatArrayOf(313f, 348f, 381f)

    /** 判定次级/致命告警。 */
    fun evaluateAlertState(state: StandardVehicleState): L31AlertState {
        val crit = isCritical(state)
        val tires = BooleanArray(4) { i -> isTireAbnormal(state, i) }
        val tireLamp = state.hasLamp("tire_pressure")
        return L31AlertState(
            criticalFault = crit,
            tireAlerts = tires,
            hasTirePressureLamp = tireLamp,
        )
    }

    internal fun isCritical(state: StandardVehicleState): Boolean =
        VehicleAlerts.criticalMask(state) != 0L

    internal fun isTireAbnormal(state: StandardVehicleState, index: Int): Boolean =
        state.isTireAbnormal(index)

    fun hasAlert(state: StandardVehicleState): Boolean =
        isCritical(state) || VehicleAlerts.tireWarning(state)

    /** 低位为红制动、胎压总灯及各关键灯；从第 16 位开始每轮 9 位。仅用于识别新增告警。 */
    fun panelAlerts(state: StandardVehicleState): Long {
        if (state.vehicleFresh == false) return 0L
        var flags = VehicleAlerts.criticalMask(state)
        if (state.hasLamp("tire_pressure")) flags = flags or 2L
        for (wheel in 0..3) {
            flags = flags or (state.tireWarningFlags(wheel).toLong() shl (16 + 9 * wheel))
        }
        return flags
    }

    /** 渲染与车况可能跨帧。即使仍拿到上帧的手动选页，也不能略过刚出现的故障。 */
    private fun showAlertDetails(state: StandardVehicleState, prefs: L31VisualPrefs): Boolean =
        if (prefs.manualPanelAlerts == 0L) hasAlert(state)
        else (panelAlerts(state) and prefs.manualPanelAlerts.inv()) != 0L

    /** 判定媒体快照是否处于有效可呈现态（播放中或暂停中）。 */
    fun hasValidMedia(music: L31MusicRenderState?): Boolean {
        val snap = music?.snapshot ?: return false
        return snap.hasTrack && (
            snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING ||
                snap.playbackState == L31MusicSnapshot.PLAYBACK_PAUSED
            )
    }

    /** 判定第二排是否有任意**逻辑点亮**安全灯（不随闪烁灭相抖动，保证 104px 不抽搐）。 */
    fun hasActiveRow2(state: StandardVehicleState): Boolean =
        F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS.any { slot ->
            slot.row == 2 && F510sSafetyOverlayRenderer.isSlotActive(slot.key, state)
        }

    /** 计算顶栏三态模式（检修态 > 逻辑二排 104px > 常态 56px）。 */
    fun resolveTopBarMode(state: StandardVehicleState, prefs: L31VisualPrefs): L31TopBarMode = when {
        prefs.inspectAll45Lamps -> L31TopBarMode.INSPECT_45
        hasActiveRow2(state) -> L31TopBarMode.EXPANDED_104
        else -> L31TopBarMode.NORMAL_56
    }

    /** 仅在全屏主题借到有效 LIVE 帧时，替换原生底图并使用同色调夜间前景。 */
    /** 计算舞台优先级状态（严格执行 S6 > S5 > S3/S4 > S2 > S1）。 */
    fun resolveStageMode(
        state: StandardVehicleState,
        prefs: L31VisualPrefs,
        hasNavigation: Boolean,
        music: L31MusicRenderState?,
    ): L31StageMode {
        if (prefs.inspectAll45Lamps) return L31StageMode.S6
        if (showAlertDetails(state, prefs)) {
            return if (hasNavigation) L31StageMode.S5_NAV else L31StageMode.S5_FULL
        }
        val mediaValid = hasValidMedia(music)
        if (hasNavigation) {
            val panel = prefs.navPanels.resolve(prefs.subPanelMode, mediaValid)
            return if (panel == L31SubPanelMode.MUSIC) L31StageMode.S3 else L31StageMode.S4
        }
        val wantMedia = mediaValid &&
            (prefs.subPanelMode == L31SubPanelMode.AUTO || prefs.subPanelMode == L31SubPanelMode.MUSIC)
        return if (wantMedia) L31StageMode.S2 else L31StageMode.S1
    }

    private fun navigationBay(prefs: L31VisualPrefs, music: L31MusicRenderState?): L31RightBayMode =
        when (prefs.navPanels.resolve(prefs.subPanelMode, hasValidMedia(music))) {
            L31SubPanelMode.MUSIC -> L31RightBayMode.MUSIC
            L31SubPanelMode.TRIP -> L31RightBayMode.TRIP
            L31SubPanelMode.AUTO, L31SubPanelMode.TPMS -> L31RightBayMode.TPMS
        }

    /** 检修只改变顶栏，副舱仍按同一规则处理真实告警与手动选页。 */
    internal fun displayedBay(
        state: StandardVehicleState, stage: L31StageMode, prefs: L31VisualPrefs,
        music: L31MusicRenderState?, hasNavigation: Boolean,
    ): L31RightBayMode =
        if (stage == L31StageMode.S6 && showAlertDetails(state, prefs)) L31RightBayMode.ALERT_S5
        else resolveRightBayMode(stage, prefs, music, hasNavigation)

    /** 同一份实时快照与翻页偏好同时决定模板子节点和原生告警层的显示。 */
    internal fun selectedBay(
        state: StandardVehicleState, prefs: L31VisualPrefs, music: L31MusicRenderState?,
    ): L31RightBayMode = displayedBay(state, resolveStageMode(state, prefs, true, music), prefs, music, true)

    /** 根据舞台态与用户副舱偏好解析右翼下半区内容。 */
    fun resolveRightBayMode(
        stageMode: L31StageMode,
        prefs: L31VisualPrefs,
        music: L31MusicRenderState?,
        hasNavigation: Boolean = false,
    ): L31RightBayMode = when (stageMode) {
        L31StageMode.S5_NAV, L31StageMode.S5_FULL -> L31RightBayMode.ALERT_S5
        L31StageMode.S3, L31StageMode.S4 -> navigationBay(prefs, music)
        L31StageMode.S2 -> L31RightBayMode.TPMS
        L31StageMode.S1 -> when (prefs.subPanelMode) {
            L31SubPanelMode.TPMS -> L31RightBayMode.TPMS
            L31SubPanelMode.TRIP, L31SubPanelMode.AUTO, L31SubPanelMode.MUSIC -> L31RightBayMode.TRIP
        }
        L31StageMode.S6 -> if (hasNavigation) navigationBay(prefs, music) else {
            val wantMedia = hasValidMedia(music) &&
                (prefs.subPanelMode == L31SubPanelMode.AUTO || prefs.subPanelMode == L31SubPanelMode.MUSIC)
            when {
                wantMedia -> L31RightBayMode.MUSIC
                prefs.subPanelMode == L31SubPanelMode.TPMS -> L31RightBayMode.TPMS
                else -> L31RightBayMode.TRIP
            }
        }
    }

    fun driveLabel(state: StandardVehicleState): String = state.driveModeDisplay.label

    /** Keep AUTO transitions responsive without invalidating hidden music on every position update. */
    fun visibleMusicVersion(
        state: StandardVehicleState, prefs: L31VisualPrefs, nav: Boolean, music: L31MusicRenderState?,
    ): Long {
        if (music == null || !hasValidMedia(music)) return Long.MIN_VALUE
        val stage = resolveStageMode(state, prefs, nav, music)
        return if (stage == L31StageMode.S2 || displayedBay(state, stage, prefs, music, nav) == L31RightBayMode.MUSIC)
            music.stateVersion else Long.MIN_VALUE
    }

    /** 校验安全顶栏完整性；任一待绘关键灯缺图或非法挡位/未知灯态均返回 ok=false 触发立即让位。 */
    fun evaluateSafetyOverlayIntegrity(
        state: StandardVehicleState,
        topBarMode: L31TopBarMode,
        providerAvailable: Boolean,
        missingIconFiles: List<String>,
        renderException: String? = null,
    ): SafetyRenderResult {
        val activeLabels = F510sSafetyOverlayRenderer.activeLabels(state)
        val reason = when {
            renderException != null -> "SAFETY_RENDER_EX:$renderException"
            !state.gearValid -> "INVALID_GEAR"
            state.unknownLampState -> "UNKNOWN_LAMP_STATE"
            !providerAvailable && (activeLabels.isNotEmpty() || topBarMode == L31TopBarMode.INSPECT_45) ->
                "ICON_PROVIDER_MISSING"
            missingIconFiles.isNotEmpty() ->
                "MISSING_ICON:${missingIconFiles.joinToString(",")}"
            else -> null
        }
        return SafetyRenderResult(
            ok = reason == null,
            activeCount = activeLabels.size,
            activeLabels = activeLabels,
            errorReason = reason,
        )
    }

    /** 计算歌词三行窗口（过滤纯空行，稳定处理未按时间升序输入与首句前区间）。 */
    fun resolveLyricWindow(lyrics: List<L31LyricLine>, positionMs: Long): L31LyricWindow {
        val nonBlank = if (lyrics.any { it.text.isBlank() }) lyrics.filter { it.text.isNotBlank() } else lyrics
        if (nonBlank.isEmpty()) return L31LyricWindow()
        val ordered = if (isSortedByTime(nonBlank)) nonBlank else nonBlank.sortedBy { it.timeMs }
        val safePos = positionMs.coerceAtLeast(0L)
        var idx = -1
        for (i in ordered.indices) {
            if (ordered[i].timeMs <= safePos) idx = i else break
        }
        val activeIdx = if (idx < 0) 0 else idx
        return L31LyricWindow(
            prev = ordered.getOrNull(activeIdx - 1)?.text?.trim().orEmpty(),
            current = ordered[activeIdx].text.trim(),
            next = ordered.getOrNull(activeIdx + 1)?.text?.trim().orEmpty(),
            activeIndex = activeIdx,
        )
    }

    private fun isSortedByTime(list: List<L31LyricLine>): Boolean {
        for (i in 1 until list.size) {
            if (list[i].timeMs < list[i - 1].timeMs) return false
        }
        return true
    }

    /** 计算播放进度百分比 [0f, 1f]；无有效轨道或总时长 <= 0 时返回 null。 */
    fun computeProgressFraction(snapshot: L31MusicSnapshot?, nowElapsedMs: Long): Float? {
        if (snapshot == null || !snapshot.hasTrack || snapshot.durationMs <= 0L) return null
        val pos = snapshot.estimatePositionMs(nowElapsedMs)
        return (pos.toFloat() / snapshot.durationMs.toFloat()).coerceIn(0f, 1f)
    }

    /** 计算「满圈起播→顺时针消退」光纤环状态。 */
    fun computeFiberArcState(fraction: Float?): L31FiberArcState {
        val p = if (fraction == null || !fraction.isFinite()) 1f else fraction.coerceIn(0f, 1f)
        return when {
            p >= 0.999f -> L31FiberArcState(isFull = false, isEmpty = true, startFrac = 1f, endFrac = 1f)
            p <= 0.001f -> L31FiberArcState(isFull = true, isEmpty = false, startFrac = 0f, endFrac = 1f)
            else -> L31FiberArcState(isFull = false, isEmpty = false, startFrac = p, endFrac = 1f)
        }
    }

    /** 根据采样平均亮度与高亮像素占比计算封面 4 档防眩等级。 */
    fun classifyCoverTier(luma: Float, hiRatio: Float): L31CoverTier = when {
        luma >= 190f || hiRatio >= 0.55f -> L31CoverTier.EXTREME_WHITE
        luma >= 130f || hiRatio >= 0.25f -> L31CoverTier.BRIGHT
        luma >= 65f || hiRatio >= 0.08f -> L31CoverTier.NORMAL
        else -> L31CoverTier.DARK
    }

    /** 计算顶栏日期 4 级动态避让位置（与 Row1 group=2 活跃安全灯零重叠）。 */
    fun resolveDatePlacement(
        state: StandardVehicleState,
        topBarMode: L31TopBarMode,
        fullDateText: String,
        shortDateText: String,
        monthDayText: String,
        measureWidth: (String) -> Float = { it.length * 10f },
    ): L31DatePlacement {
        if (topBarMode == L31TopBarMode.INSPECT_45) {
            return L31DatePlacement(level = 4, text = "", x = 1254f, align = "right")
        }
        val leftBound = 874
        val rightBound = 1254
        val pad = 6
        val occupied = mutableListOf<IntArray>()
        for (slot in F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS) {
            if (slot.row == 1 && slot.group == 2 && F510sSafetyOverlayRenderer.isSlotActive(slot.key, state)) {
                occupied.add(intArrayOf(max(leftBound, slot.x - pad), min(rightBound, slot.x + slot.width + pad)))
            }
        }
        occupied.sortBy { it[0] }
        val merged = mutableListOf<IntArray>()
        for (iv in occupied) {
            if (merged.isEmpty() || iv[0] > merged.last()[1]) {
                merged.add(iv)
            } else {
                merged.last()[1] = max(merged.last()[1], iv[1])
            }
        }
        val gaps = mutableListOf<IntArray>()
        var cursor = leftBound
        for (iv in merged) {
            if (iv[0] > cursor) gaps.add(intArrayOf(cursor, iv[0], iv[0] - cursor))
            cursor = iv[1]
        }
        if (cursor < rightBound) gaps.add(intArrayOf(cursor, rightBound, rightBound - cursor))

        val candidates = listOf(
            Triple(1, fullDateText, 148f),
            Triple(2, shortDateText, 100f),
            Triple(3, monthDayText, 56f),
        )
        for ((level, text, minW) in candidates) {
            if (text.isBlank()) continue
            val reqW = max(minW, measureWidth(text))
            val best = gaps.lastOrNull { it[2] >= reqW }
            if (best != null) {
                val sandwiched = best[0] > leftBound && best[1] < rightBound
                val tx = if (sandwiched) ((best[0] + best[1]) / 2f) else best[1].toFloat()
                return L31DatePlacement(
                    level = level,
                    text = text,
                    x = tx,
                    align = if (sandwiched) "center" else "right",
                )
            }
        }
        return L31DatePlacement(level = 4, text = "", x = 1254f, align = "right")
    }

    /** 格式化播放时间 mm:ss。 */
    fun formatMmSs(ms: Long?): String {
        if (ms == null || ms < 0L) return "--:--"
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return "%02d:%02d".format(m, s)
    }

    /** 与顶栏、检修页和传统主题共用同一套驾驶模式名称。 */
    @JvmOverloads
    fun formatDriveMode(driveMode: String, modelId: String? = null): String =
        DriveModeDisplay.resolve(driveMode, modelId).label

    /** 格式化功率数值（负号用真实减号 −）。 */
    fun formatPowerKw(kw: Int): String = if (kw < 0) "−${-kw.toLong()}" else kw.toString()

    /** 检测功率 kW 与百分比方向冲突。 */
    fun isPowerDirectionMismatch(kw: Int, pct: Int): Boolean =
        kw != 0 && pct != 0 && ((kw > 0) != (pct > 0))
}
