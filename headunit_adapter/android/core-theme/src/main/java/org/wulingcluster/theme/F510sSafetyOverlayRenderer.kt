// Design System Reference: bmw-m
package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import org.wulingcluster.sdk.StandardVehicleState

/**
 * 安全顶栏与预览座舱图标加载器（由 app 层注入 AssetClusterIconProvider 实现）。
 */
interface ClusterIconProvider {
    /** 只有内置单色图按昼夜重新配色，外部图标保留提供方原色。 */
    val factoryPalette: Boolean get() = false
    fun loadIcon(fileName: String): Bitmap?
}

/**
 * 安全顶栏单次强制绘制回执。
 * 绘制异常仅供诊断，投屏生命周期由车辆适配器管理。
 */
data class SafetyRenderResult(
    val ok: Boolean,
    val activeCount: Int,
    val activeLabels: List<String>,
    val errorReason: String? = null,
)

/**
 * 单个安全顶栏槽位的静态几何与语义定义（纯整数 ARGB，确保无 Robolectric JVM 单测可直接校验）。
 */
data class SafetyIconSlot(
    val key: String,
    val label: String,
    val shortBadge: String,
    val defaultIconFile: String,
    val accentColor: Int,
    val row: Int, // 1 or 2
    val group: Int, // Row 1: 0=左灯光, 1=中轴, 2=右核心安全; Row 2: 1=A门盖, 2=B底盘智驾, 3=C三电热安全, 4=D电驱混动
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

/**
 * F510S  45 盏安全顶栏 + bmw-m 精密深黑全屏预览座舱渲染器。
 * 约束：
 * - 严禁使用 System.currentTimeMillis() 墙钟闪烁，所有闪烁一律基于传入单调时钟 elapsedMs；
 * - 转向灯与常驻灯 1:1 严格跟随 MCU 报文位，严禁本地二次闪烁；
 * - 仅 hdcState==2 (500ms/1Hz) 与 adasCollisionState==2/3/4/6 (125/250/500/125ms) 允许本地单调时钟闪烁。
 */
object F510sSafetyOverlayRenderer {
    const val CANVAS_WIDTH = 1280
    const val CANVAS_HEIGHT = 480
    const val SAFETY_BAR_HEIGHT = 102
    const val BODY_TOP = 104

    // bmw-m 精密座舱配色（纯 Int 字面量，避免 JVM 单测触发 Android Color 桩）
    const val COLOR_BG_PURE = 0xFF000000.toInt()
    const val COLOR_BAR_BG = 0xFF0A0A0C.toInt()
    const val COLOR_CARD_BG = 0xFF0D0D0D.toInt()
    const val COLOR_ELEVATED = 0xFF1A1A1A.toInt()
    const val COLOR_BORDER = 0xFF3C3C3C.toInt()
    const val COLOR_DIVIDER_DIM = 0xFF262626.toInt()
    const val COLOR_M_LIGHT_BLUE = 0xFF0066B1.toInt()
    const val COLOR_M_BLUE = 0xFF1C69D4.toInt()
    const val COLOR_M_RED = 0xFFE22718.toInt()
    const val COLOR_SEMANTIC_GREEN = 0xFF22C55E.toInt()
    const val COLOR_SEMANTIC_AMBER = 0xFFF59E0B.toInt()
    const val COLOR_SEMANTIC_GRAY = 0xFF8E8E93.toInt()
    const val COLOR_TEXT_PRIMARY = 0xFFFFFFFF.toInt()
    const val COLOR_TEXT_SECONDARY = 0xFF8E8E93.toInt()
    const val COLOR_TEXT_MUTED = 0xFF5C5C66.toInt()

    // Row 2 语义组竖细线 X 坐标
    val ROW2_GROUP_DIVIDERS_X = intArrayOf(202, 486, 946)

    // 完整 45 盏逻辑活跃顶灯静态表（Row 1 共 18 槽 + Row 2 共 27 槽，零重复零截断）
    val F510S_SAFETY_SLOTS: List<SafetyIconSlot> = listOf(
        // ==================== Row 1: 18 槽 (y = 6..46) ====================
        // 左灯光组（6 槽，40x40，x=120..370，步距 42）
        SafetyIconSlot("side_marker", "示廓灯", "POS", "ICON_SideMarker.png", COLOR_SEMANTIC_GREEN, 1, 0, 120, 6, 40, 40),
        SafetyIconSlot("low_beam", "近光灯", "LOW", "ICON_LowBeam.png", COLOR_SEMANTIC_GREEN, 1, 0, 162, 6, 40, 40),
        SafetyIconSlot("high_beam", "远光灯", "HI", "ICON_HighBeam.png", COLOR_M_BLUE, 1, 0, 204, 6, 40, 40),
        SafetyIconSlot("front_fog", "前雾灯", "FFG", "ICON_FrontFog.png", COLOR_SEMANTIC_GREEN, 1, 0, 246, 6, 40, 40),
        SafetyIconSlot("rear_fog", "后雾灯", "RFG", "ICON_RearFog.png", COLOR_SEMANTIC_AMBER, 1, 0, 288, 6, 40, 40),
        SafetyIconSlot("lam_off", "车道辅助关", "LDW", "ICON_LAMOff.png", COLOR_SEMANTIC_AMBER, 1, 0, 330, 6, 40, 40),

        // 中轴核心区（3 槽：左转向 / READY / 右转向，精密挡位栏在 x=562..792）
        SafetyIconSlot("turn_left", "左转向灯", "◄", "ICON_TrunLeft.png", COLOR_SEMANTIC_GREEN, 1, 1, 405, 6, 40, 40),
        SafetyIconSlot("hv_ready", "READY就绪", "READY", "ICON_READY.png", COLOR_SEMANTIC_GREEN, 1, 1, 458, 17, 88, 18),
        SafetyIconSlot("turn_right", "右转向灯", "►", "ICON_TrunRight.png", COLOR_SEMANTIC_GREEN, 1, 1, 815, 6, 40, 40),

        // 右核心安全与制动组（9 槽，40x40，x=872..1256，步距 43）
        SafetyIconSlot("seat_belt", "主驾安全带", "SB1", "ICON_SeatBelt.png", COLOR_M_RED, 1, 2, 872, 6, 40, 40),
        SafetyIconSlot("seat_belt2", "副驾安全带", "SB2", "ICON_SeatBelt2.png", COLOR_M_RED, 1, 2, 915, 6, 40, 40),
        SafetyIconSlot("epb_work", "电子驻车", "(P)", "ICON_EPBWork.png", COLOR_M_RED, 1, 2, 958, 6, 40, 40),
        SafetyIconSlot("epb_fault", "EPB故障", "EPB", "ICON_EPBFault.png", COLOR_SEMANTIC_AMBER, 1, 2, 1001, 6, 40, 40),
        SafetyIconSlot("avh_work", "自动驻车", "AVH", "ICON_AVHWork.png", COLOR_SEMANTIC_GREEN, 1, 2, 1044, 6, 40, 40),
        SafetyIconSlot("avh_fault", "AVH故障", "AV!", "ICON_AVHFault.png", COLOR_M_RED, 1, 2, 1087, 6, 40, 40),
        SafetyIconSlot("brake_system", "制动系统", "BRK", "ICON_BrakeSystemY.png", COLOR_SEMANTIC_AMBER, 1, 2, 1130, 6, 40, 40),
        SafetyIconSlot("abs_fault", "ABS故障", "ABS", "ICON_ABS.png", COLOR_SEMANTIC_AMBER, 1, 2, 1173, 6, 40, 40),
        SafetyIconSlot("airbag", "安全气囊", "ABG", "ICON_AirBag.png", COLOR_M_RED, 1, 2, 1216, 6, 40, 40),

        // ==================== Row 2: 27 槽 (y = 56..96, 40x40) ====================
        // 组 A: 车身门盖防盗（4 槽，x=18..190）
        SafetyIconSlot("door_open", "车门未关", "DOOR", "ICON_DoorOpen.png", COLOR_M_RED, 2, 1, 18, 56, 40, 40),
        SafetyIconSlot("hood_open", "前机盖未关", "HOOD", "ICON_HoodOpen.png", COLOR_M_RED, 2, 1, 62, 56, 40, 40),
        SafetyIconSlot("trunk_open", "尾门未关", "TRNK", "ICON_TrailDoorOpen.png", COLOR_M_RED, 2, 1, 106, 56, 40, 40),
        SafetyIconSlot("antitheft", "防盗认证", "LOCK", "ICON_Antitheft.png", COLOR_M_RED, 2, 1, 150, 56, 40, 40),

        // 组 B: 底盘胎压智驾（6 槽，x=214..474）
        SafetyIconSlot("tire_pressure", "胎压异常", "TPMS", "ICON_TirePressure.png", COLOR_SEMANTIC_AMBER, 2, 2, 214, 56, 40, 40),
        SafetyIconSlot("eps_fault", "转向助力故障", "EPS", "ICON_EPSFault.png", COLOR_SEMANTIC_AMBER, 2, 2, 258, 56, 40, 40),
        SafetyIconSlot("esc_work", "ESC介入", "ESC", "ICON_ESCWork.png", COLOR_SEMANTIC_AMBER, 2, 2, 302, 56, 40, 40),
        SafetyIconSlot("esc_off", "ESC关闭", "ESCF", "ICON_ESCOff.png", COLOR_SEMANTIC_AMBER, 2, 2, 346, 56, 40, 40),
        SafetyIconSlot("hdc", "陡坡缓降", "HDC", "ICON_HDC_G.png", COLOR_SEMANTIC_GREEN, 2, 2, 390, 56, 40, 40),
        SafetyIconSlot("adas_collision", "前碰撞预警", "FCW", "ADAS_Collision.png", COLOR_SEMANTIC_AMBER, 2, 2, 434, 56, 40, 40),

        // 组 C: 三电充放电与热安全（10 槽，x=498..934）
        SafetyIconSlot("power_recycle", "能量回收", "REG", "ICON_PowerRecycle.png", COLOR_SEMANTIC_GREEN, 2, 3, 498, 56, 40, 40),
        SafetyIconSlot("charging_line", "充电枪已连", "GUN", "ICON_ChargingLine.png", COLOR_M_RED, 2, 3, 542, 56, 40, 40),
        SafetyIconSlot("charging_status", "充电中", "CHG", "ICON_ChargingStatus.png", COLOR_SEMANTIC_AMBER, 2, 3, 586, 56, 40, 40),
        SafetyIconSlot("batt_heat", "电池加热", "HEAT", "ICON_BatteryHeat.png", COLOR_SEMANTIC_AMBER, 2, 3, 630, 56, 40, 40),
        SafetyIconSlot("soc_low", "低电量告警", "LOWB", "ICON_BatteryIsLow.png", COLOR_SEMANTIC_AMBER, 2, 3, 674, 56, 40, 40),
        SafetyIconSlot("batt_12v_fault", "12V蓄电池故障", "12V", "ICON_Battery12VFault.png", COLOR_M_RED, 2, 3, 718, 56, 40, 40),
        SafetyIconSlot("thermal_runaway", "电池热失控", "RUNA", "ICON_BatteryThermalRunaway.png", COLOR_M_RED, 2, 3, 762, 56, 40, 40),
        SafetyIconSlot("vehicle_fault", "整车故障", "SYS", "ICON_VehicleFault.png", COLOR_M_RED, 2, 3, 806, 56, 40, 40),
        // 原厂固件拼写确为 ICON_VehicleInsulatedFalut.png，严禁修改
        SafetyIconSlot("insulated_fault", "整车绝缘故障", "INS", "ICON_VehicleInsulatedFalut.png", COLOR_M_RED, 2, 3, 850, 56, 40, 40),
        SafetyIconSlot("power_limit", "动力受限", "LIM", "ICON_DrivingPowerLimit.png", COLOR_SEMANTIC_AMBER, 2, 3, 894, 56, 40, 40),

        // 组 D: 电驱真空与混动引擎（7 槽，x=958..1262）
        SafetyIconSlot("motor_overheat", "电机过热", "MOT", "ICON_MotorOverHeat.png", COLOR_M_RED, 2, 4, 958, 56, 40, 40),
        SafetyIconSlot("evp_fault", "电子真空泵", "EVP", "ICON_EVP.png", COLOR_M_RED, 2, 4, 1002, 56, 40, 40),
        SafetyIconSlot("water_overheat", "冷却液过热", "TEMP", "ICON_WaterTemp.png", COLOR_M_RED, 2, 4, 1046, 56, 40, 40),
        SafetyIconSlot("trans_mlf", "变速器故障", "TRN", "ICON_ActuatingSystem.png", COLOR_M_RED, 2, 4, 1090, 56, 40, 40),
        SafetyIconSlot("gpf_warn", "颗粒捕捉器", "GPF", "ICON_GPF.png", COLOR_SEMANTIC_AMBER, 2, 4, 1134, 56, 40, 40),
        SafetyIconSlot("engine_fault", "发动机故障", "ENG", "ICON_EngineFault.png", COLOR_SEMANTIC_AMBER, 2, 4, 1178, 56, 40, 40),
        SafetyIconSlot("eng_oil_prs", "机油压力异常", "OIL", "ICON_LubeOilPress.png", COLOR_M_RED, 2, 4, 1222, 56, 40, 40),
    )

    private val slotByKey: Map<String, SafetyIconSlot> = F510S_SAFETY_SLOTS.associateBy { it.key }
    // 原车高压上电和行驶就绪共用一个位置。HV 不能作为 READY 的同义词。
    private val hvSlot = slotByKey.getValue("hv_ready").copy(
        key = "hv", label = "HV高压上电", shortBadge = "HV", defaultIconFile = "ICON_HV.png",
    )

    /** 仅本机图例在同一个位置上下展示两个原图。实车继续使用 45 个主槽。 */
    internal val localExampleSlots = F510S_SAFETY_SLOTS.flatMap { slot ->
        if (slot.key == "hv_ready") listOf(
            slot.copy(y = 6),
            hvSlot.copy(y = 29),
        ) else listOf(slot)
    }

    internal fun displaySlot(slot: SafetyIconSlot, state: StandardVehicleState): SafetyIconSlot =
        if (slot.key == "hv_ready" && state.hasLamp("hv") && !state.hasLamp("hv_ready")) hvSlot else slot

    private fun lookupSlot(key: String): SafetyIconSlot? = if (key == "hv") hvSlot else slotByKey[key]

    /** 独立灯只显示所绑信号。顶栏的 READY/HV 共位策略不能用于两个分开摆放的灯。 */
    internal fun standaloneSlot(key: String, state: StandardVehicleState, elapsedMs: Long): SafetyIconSlot? {
        val slot = lookupSlot(key) ?: return null
        val on = if (key == "hv_ready") state.hasLamp(key) else isSlotActive(key, state)
        if (!on) return null
        val half = blinkHalfPeriodMs(key, state)
        return slot.takeIf { half == null || isBlinkVisible(half, elapsedMs) }
    }

    internal fun drawStandalone(
        canvas: Canvas,
        slot: SafetyIconSlot,
        state: StandardVehicleState,
        provider: ClusterIconProvider?,
        width: Int,
        height: Int,
    ) {
        val bitmap = runCatching { provider?.loadIcon(resolveIconFileName(slot, state)) }.getOrNull()
        val scratch = scratchLocal.get() ?: RenderScratch()
        val accent = resolveSemanticColor(slot, state)
        if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            // 独立组件可任意调整大小。直接从原图适配，避免先缩进内框再放大。
            scratch.icons.lamp(canvas, bitmap, 0, 0, width, height,
                if (provider?.factoryPalette == true) accent else null, !state.themeDark)
            return
        }
        val scale = min(width.toFloat() / slot.width, height.toFloat() / slot.height)
        val saved = canvas.save()
        try {
            canvas.translate((width - slot.width * scale) / 2f, (height - slot.height * scale) / 2f)
            canvas.scale(scale, scale)
            canvas.translate(-slot.x.toFloat(), -slot.y.toFloat())
            drawSlot(canvas, slot, null, true, accent, scratch, factoryPalette = false)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private class RenderScratch {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        val icons = DashboardIcons()
        val dimImg = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            // 统一冷灰蚀刻轮廓（RGB 138,146,158 = 0xFF8A929E）：按 PNG 自身 Alpha 渲染，消除蓝/红通道灰度权重过暗不均
            colorFilter = PorterDuffColorFilter(0xFF8A929E.toInt(), PorterDuff.Mode.SRC_IN)
            alpha = 115
        }
        val rect = RectF()
        val boldTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val normalTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }

    private val scratchLocal: ThreadLocal<RenderScratch> = ThreadLocal.withInitial { RenderScratch() }

    /**
     * 判断槽位在当前车况下是否处于逻辑点亮态（包含多态字段兜底判定）。
     */
    fun isSlotActive(key: String, state: StandardVehicleState): Boolean = when (key) {
        "hv_ready" -> state.hasLamp("hv_ready") || state.hasLamp("hv")
        "brake_system" -> state.hasLamp("brake_system") || state.brakeRedActive || state.brakeYellowActive
        "hdc" -> state.hasLamp("hdc") || state.hdcState in 1..3
        "adas_collision" -> state.hasLamp("adas_collision") || state.adasCollisionState in 1..6
        else -> state.hasLamp(key)
    }

    /**
     * 按静态 45 槽顺序返回所有当前逻辑点亮的中文标签（无截断）。
     */
    fun activeLabels(state: StandardVehicleState): List<String> = buildList {
        for (slot in F510S_SAFETY_SLOTS) {
            if (isSlotActive(slot.key, state)) add(displaySlot(slot, state).label)
        }
    }

    /**
     * 格式化中栏底部的实时点亮图标中文摘要（如 "点亮 2 项: 主驾安全带 · 电子驻车"）。
     */
    fun formatActiveSummary(activeLabels: List<String>): String =
        if (activeLabels.isEmpty()) "当前无点亮指示灯"
        else "点亮 ${activeLabels.size} 项: ${activeLabels.joinToString(" · ")}"

    /**
     * 根据多态车况解析最终要加载的 PNG 文件名。
     */
    fun resolveIconFileName(slot: SafetyIconSlot, state: StandardVehicleState): String =
        when (slot.key) {
            "hv_ready" -> displaySlot(slot, state).defaultIconFile
            "high_beam" -> if (state.autoHighBeamMode == 2) "ADAS_AutoHighLowBeamB.png" else "ICON_HighBeam.png"
            "brake_system" -> if (state.brakeRedActive) "ICON_BrakeSystem.png" else "ICON_BrakeSystemY.png"
            "hdc" -> if (state.hdcState == 3) "ICON_HDC_R.png" else "ICON_HDC_G.png"
            "adas_collision" -> when (state.adasCollisionState) {
                6 -> "ADAS_CollisionRed.png"
                5 -> "ADAS_CollisionOFF.png"
                else -> "ADAS_Collision.png"
            }
            else -> slot.defaultIconFile
        }

    fun resolveIconFileName(key: String, state: StandardVehicleState): String? =
        lookupSlot(key)?.let { resolveIconFileName(it, state) }

    fun resolveSemanticColor(key: String, state: StandardVehicleState): Int? =
        lookupSlot(key)?.let { resolveSemanticColor(it, state) }

    /**
     * 解析原厂单色灯及缺图徽章使用的状态颜色。
     */
    fun resolveSemanticColor(slot: SafetyIconSlot, state: StandardVehicleState): Int =
        when (slot.key) {
            "high_beam" -> COLOR_M_BLUE
            "brake_system" -> if (state.brakeRedActive) COLOR_M_RED else COLOR_SEMANTIC_AMBER
            "hdc" -> if (state.hdcState == 3) COLOR_M_RED else COLOR_SEMANTIC_GREEN
            "adas_collision" -> when (state.adasCollisionState) {
                6 -> COLOR_M_RED
                5 -> COLOR_SEMANTIC_GRAY
                else -> COLOR_SEMANTIC_AMBER
            }
            else -> slot.accentColor
        }

    /**
     * 仅允许 MCU 未提供物理位翻转的本地闪烁语义返回半周期（ms）。
     * 转向灯与常驻灯一律返回 null。
     */
    fun blinkHalfPeriodMs(key: String, state: StandardVehicleState): Long? = when (key) {
        "hdc" -> if (state.hdcState == 2) 500L else null
        "adas_collision" -> when (state.adasCollisionState) {
            2, 6 -> 125L
            3 -> 250L
            4 -> 500L
            else -> null
        }
        else -> null
    }

    /**
     * 基于单调时钟 elapsedMs 计算闪烁灯当前半周期是否可见（严禁墙钟）。
     */
    fun isBlinkVisible(halfPeriodMs: Long, elapsedMs: Long): Boolean {
        if (halfPeriodMs <= 0L) return true
        val safe = elapsedMs.coerceAtLeast(0L)
        return ((safe / halfPeriodMs) % 2L) == 0L
    }

    /**
     * 返回当前所有活跃本地闪烁灯中最早的下一次翻转时刻（单调时钟 ms），无闪烁灯时返回 null。
     */
    fun nextBlinkDeadlineMs(state: StandardVehicleState, elapsedMs: Long): Long? {
        val safe = elapsedMs.coerceAtLeast(0L)
        var earliest: Long? = null
        val keys = arrayOf("hdc", "adas_collision")
        for (k in keys) {
            val half = blinkHalfPeriodMs(k, state) ?: continue
            if (!isSlotActive(k, state)) continue
            val next = ((safe / half) + 1L) * half
            if (earliest == null || next < earliest) earliest = next
        }
        return earliest
    }

    /**
     * 强制绘制的 45 盏安全顶栏（y=0..102）。
     */
    fun drawSafetyOverlay(
        canvas: Canvas,
        state: StandardVehicleState,
        iconProvider: ClusterIconProvider?,
        elapsedMs: Long,
        showAllIconsPreview: Boolean = true,
        showClock: Boolean = true,
    ): SafetyRenderResult {
        val active = ArrayList<String>(8)
        var failReason: String? = null
        val s = scratchLocal.get() ?: RenderScratch()
        canvas.save()
        try {
            canvas.clipRect(0f, 0f, CANVAS_WIDTH.toFloat(), SAFETY_BAR_HEIGHT.toFloat())

            // 顶栏纯黑精密底色
            s.fill.shader = null
            s.fill.color = COLOR_BAR_BG
            canvas.drawRect(0f, 0f, CANVAS_WIDTH.toFloat(), SAFETY_BAR_HEIGHT.toFloat(), s.fill)

            // Row 1 / Row 2 细分隔线
            s.fill.color = 0xFF1C1C21.toInt()
            canvas.drawRect(14f, 49f, (CANVAS_WIDTH - 14).toFloat(), 50f, s.fill)

            // Row 1 时钟 (x=16..114)
            if (showClock) drawClock(canvas, state.clockText.ifBlank { "--:--" }, 65f, 26f, COLOR_TEXT_PRIMARY)

            // Row 1 垂直分组细线
            s.fill.color = COLOR_BORDER
            canvas.drawRect(382f, 11f, 383f, 41f, s.fill)
            canvas.drawRect(864f, 11f, 865f, 41f, s.fill)

            // Row 1 精密挡位栏 (x=562..792)
            drawGearStrip(canvas, state, s)

            // Row 2 语义组竖细线
            s.fill.color = COLOR_BORDER
            for (dx in ROW2_GROUP_DIVIDERS_X) {
                canvas.drawRect(dx.toFloat(), 59f, (dx + 1).toFloat(), 87f, s.fill)
            }

            // 绘制全部 45 个安全槽位（严禁截断）
            for (baseSlot in F510S_SAFETY_SLOTS) {
                val slot = displaySlot(baseSlot, state)
                val isActive = isSlotActive(slot.key, state)
                if (isActive) active.add(slot.label)

                val halfPeriod = if (isActive) blinkHalfPeriodMs(slot.key, state) else null
                val blinkOn = if (halfPeriod != null) isBlinkVisible(halfPeriod, elapsedMs) else true
                val visibleActive = isActive && blinkOn

                if (!visibleActive && !showAllIconsPreview) continue

                val fileName = resolveIconFileName(slot, state)
                val accent = resolveSemanticColor(slot, state)
                val bmp = runCatching { iconProvider?.loadIcon(fileName) }.getOrNull()
                drawSlot(canvas, slot, bmp, visibleActive, accent, s, iconProvider?.factoryPalette == true)
            }

            // 底部 3px BMW M 三色精密分隔线 (y=98..101) + 1px #262626 细线 (y=101..102)
            s.fill.shader = null
            s.fill.color = COLOR_M_LIGHT_BLUE
            canvas.drawRect(0f, 98f, 427f, 101f, s.fill)
            s.fill.color = COLOR_M_BLUE
            canvas.drawRect(427f, 98f, 853f, 101f, s.fill)
            s.fill.color = COLOR_M_RED
            canvas.drawRect(853f, 98f, CANVAS_WIDTH.toFloat(), 101f, s.fill)
            s.fill.color = COLOR_DIVIDER_DIM
            canvas.drawRect(0f, 101f, CANVAS_WIDTH.toFloat(), SAFETY_BAR_HEIGHT.toFloat(), s.fill)

            if (!state.gearValid) {
                failReason = "INVALID_GEAR"
            } else if (state.unknownLampState) {
                failReason = "UNKNOWN_LAMP_STATE"
            }
        } catch (e: Exception) {
            failReason = "SAFETY_RENDER_EX:${e.message ?: e.javaClass.simpleName}"
        } finally {
            canvas.restore()
        }

        return SafetyRenderResult(
            ok = failReason == null,
            activeCount = active.size,
            activeLabels = active,
            errorReason = failReason,
        )
    }

    internal fun drawPreviewGearStrip(canvas: Canvas, state: StandardVehicleState) {
        drawGearStrip(canvas, state, scratchLocal.get() ?: RenderScratch())
    }

    private fun drawGearStrip(canvas: Canvas, state: StandardVehicleState, s: RenderScratch) {
        val left = 562f
        val top = 9f
        val height = 34f
        if (!state.gearValid) {
            // 非法挡位：红框居中显示 '?' 并报告绘制状态
            s.rect.set(left, top, 792f, top + height)
            s.fill.color = 0x33E22718
            canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
            s.stroke.color = COLOR_M_RED
            s.stroke.strokeWidth = 2f
            canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)
            s.text.typeface = s.boldTypeface
            s.text.textSize = 24f
            s.text.textAlign = Paint.Align.CENTER
            s.text.color = COLOR_M_RED
            drawCenteredText(canvas, "?", s.rect.centerX(), s.rect.centerY(), s.text)
            return
        }

        val gears = arrayOf("P", "R", "N", "D")
        val cellW = 54f
        val gap = 4.5f
        for (i in gears.indices) {
            val g = gears[i]
            val active = g.equals(state.gear, ignoreCase = true)
            val x0 = left + i * (cellW + gap)
            s.rect.set(x0, top, x0 + cellW, top + height)
            if (active) {
                val isReverse = g == "R"
                s.fill.color = if (isReverse) 0x33E22718 else COLOR_ELEVATED
                canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
                s.stroke.color = if (isReverse) COLOR_M_RED else COLOR_TEXT_PRIMARY
                s.stroke.strokeWidth = 1.6f
                canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)
                s.text.color = COLOR_TEXT_PRIMARY
                s.text.typeface = s.boldTypeface
                s.text.textSize = 22f
            } else {
                s.fill.color = 0xFF101014.toInt()
                canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
                s.stroke.color = COLOR_DIVIDER_DIM
                s.stroke.strokeWidth = 1f
                canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)
                s.text.color = COLOR_TEXT_MUTED
                s.text.typeface = s.normalTypeface
                s.text.textSize = 18f
            }
            s.text.textAlign = Paint.Align.CENTER
            drawCenteredText(canvas, g, s.rect.centerX(), s.rect.centerY(), s.text)
        }
    }

    private fun drawSlot(
        canvas: Canvas,
        slot: SafetyIconSlot,
        bmp: Bitmap?,
        active: Boolean,
        accent: Int,
        s: RenderScratch,
        factoryPalette: Boolean,
    ) {
        val x = slot.x.toFloat()
        val y = slot.y.toFloat()
        val w = slot.width.toFloat()
        val h = slot.height.toFloat()
        s.rect.set(x, y, x + w, y + h)

        // READY / HV 仅有 18px 高，原图需占满槽位，不能在字形上叠边框。
        val framed = slot.key != "hv_ready" && slot.key != "hv"
        // 图像本身由 DashboardIcons 标注。旧灯带的外框和缺图徽章另计。
        if (framed) {
            PriorityRegions.mark(canvas, x - 1f, y - 1f, x + w + 1f, y + h + 1f)
        }
        if (active && framed) {
            s.fill.color = COLOR_ELEVATED
            canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
            s.stroke.color = 0x55FFFFFF
            s.stroke.strokeWidth = 1f
            canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)
        } else if (framed) {
            // 暗底预览态：克制微框，不喧宾夺主
            s.fill.color = 0xFF0E0E12.toInt()
            canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
            s.stroke.color = 0xFF1D1D23.toInt()
            s.stroke.strokeWidth = 0.8f
            canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)
        }

        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            s.icons.lamp(canvas, bmp, slot.x, slot.y, slot.width, slot.height,
                if (factoryPalette) accent else null, day = false, dim = if (active) null else s.dimImg)
        } else {
            // PNG 缺失或纯 JVM 兜底：紧凑缩写徽章
            if (!framed) PriorityRegions.mark(canvas, x, y, x + w, y + h)
            s.text.typeface = s.boldTypeface
            s.text.textAlign = Paint.Align.CENTER
            val baseSize = when {
                slot.shortBadge.length <= 2 -> 12f
                slot.shortBadge.length == 3 -> 10.5f
                slot.key == "hv_ready" -> 11f
                else -> 8.5f
            }
            s.text.textSize = baseSize
            s.text.color = if (active) accent else COLOR_TEXT_MUTED
            val maxW = (w - 4f).coerceAtLeast(1f)
            val measured = s.text.measureText(slot.shortBadge).coerceAtLeast(1f)
            if (measured > maxW) s.text.textSize *= maxW / measured
            drawCenteredText(canvas, slot.shortBadge, s.rect.centerX(), s.rect.centerY() + if (active) 1f else 0f, s.text)
        }
    }

    /** 全屏预览主题的车速读数固定在安全叠加 pass（外部视频之后）绘制。 */
    const val FULLSCREEN_SPEED_IN_SAFETY_PASS: Boolean = true

    /**
     * 按 bmw-m 深黑精密座舱风格绘制全屏预览仪表主体（y=104..480，不含中央车速读数）。
     */
    fun drawFullscreenPreviewBody(
        canvas: Canvas,
        state: StandardVehicleState,
        activeLabels: List<String>,
        showAllIconsPreview: Boolean = true,
    ) {
        val s = scratchLocal.get() ?: RenderScratch()
        canvas.save()
        try {
            canvas.clipRect(0f, SAFETY_BAR_HEIGHT.toFloat(), CANVAS_WIDTH.toFloat(), CANVAS_HEIGHT.toFloat())

            // 纯黑精密座舱背景
            s.fill.shader = null
            s.fill.color = COLOR_BG_PURE
            canvas.drawRect(0f, SAFETY_BAR_HEIGHT.toFloat(), CANVAS_WIDTH.toFloat(), CANVAS_HEIGHT.toFloat(), s.fill)

            // 极细工程暗纹格线（低对比度，不干扰阅读）
            s.fill.color = 0xFF0E0E12.toInt()
            canvas.drawRect(0f, 104f, CANVAS_WIDTH.toFloat(), 105f, s.fill)

            drawPowerColumn(canvas, state, s)
            drawSpeedColumnFrame(canvas, state, activeLabels, showAllIconsPreview, s)
            drawBatteryColumn(canvas, state, s)
        } finally {
            canvas.restore()
        }
    }

    /**
     * 在安全叠加 pass（外部视频合成之后）绘制全屏预览主题的中央车速读数（VELOCITY + 152px 数字 + KM/H）。
     * 当下方存在外部视频时自动叠加极简半透明暗底板保护可读性；无视频时保持与底图 100% 一致的通透外观。
     */
    fun drawFullscreenPreviewSpeedOverlay(
        canvas: Canvas,
        state: StandardVehicleState,
        protectWithBackdrop: Boolean = false,
    ) {
        val s = scratchLocal.get() ?: RenderScratch()
        val left = 384f
        val right = 896f
        val top = 118f
        val cx = (left + right) / 2f
        val speedVal = state.speedKmh.coerceIn(0, 299)

        canvas.save()
        try {
            canvas.clipRect(left, top, right, 336f)
            if (protectWithBackdrop) {
                s.rect.set(cx - 168f, top + 8f, cx + 168f, top + 212f)
                s.fill.shader = null
                s.fill.color = 0xB8060609.toInt()
                canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
                s.stroke.color = 0x44FFFFFF
                s.stroke.strokeWidth = 1f
                canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)
                // 顶部极细 M 三色标条，维持 bmw-m 座舱一致感
                s.fill.color = COLOR_M_LIGHT_BLUE
                canvas.drawRect(cx - 48f, top + 8f, cx - 16f, top + 10.5f, s.fill)
                s.fill.color = COLOR_M_BLUE
                canvas.drawRect(cx - 16f, top + 8f, cx + 16f, top + 10.5f, s.fill)
                s.fill.color = COLOR_M_RED
                canvas.drawRect(cx + 16f, top + 8f, cx + 48f, top + 10.5f, s.fill)
            }

            // VELOCITY 微标签
            s.text.letterSpacing = 0.24f
            s.text.typeface = s.boldTypeface
            s.text.textSize = 12f
            s.text.textAlign = Paint.Align.CENTER
            s.text.color = COLOR_TEXT_SECONDARY
            canvas.drawText("VELOCITY", cx, top + 28f, s.text)

            // 152px 超大车速数字
            s.text.letterSpacing = -0.02f
            s.text.typeface = s.boldTypeface
            s.text.textSize = 152f
            s.text.color = COLOR_TEXT_PRIMARY
            drawCenteredText(canvas, speedVal.toString(), cx, top + 124f, s.text)

            // KM/H 单位标签
            s.text.letterSpacing = 0.28f
            s.text.typeface = s.boldTypeface
            s.text.textSize = 17f
            s.text.color = 0xFFA1A1AA.toInt()
            drawCenteredText(canvas, "KM/H", cx, top + 194f, s.text)
            s.text.letterSpacing = 0f
        } finally {
            canvas.restore()
        }
    }

    private fun drawPowerColumn(canvas: Canvas, state: StandardVehicleState, s: RenderScratch) {
        val left = 20f
        val right = 364f
        val top = 118f
        val bottom = 462f

        s.rect.set(left, top, right, bottom)
        s.fill.color = COLOR_CARD_BG
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_BORDER
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        // 顶部左侧 M 蓝精密标条
        s.fill.color = COLOR_M_BLUE
        canvas.drawRect(left, top, left + 48f, top + 2.5f, s.fill)

        val powerPct = state.powerPct.coerceIn(-100, 100)
        val statusTag = when {
            powerPct < -2 -> "REGEN"
            powerPct > 70 -> "BOOST"
            powerPct > 2 -> "DRIVE"
            else -> "IDLE"
        }
        val statusColor = when {
            powerPct < -2 -> COLOR_SEMANTIC_GREEN
            powerPct > 70 -> COLOR_M_RED
            powerPct > 2 -> COLOR_M_BLUE
            else -> COLOR_TEXT_SECONDARY
        }

        // 标签行
        s.text.letterSpacing = 0.18f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 13f
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("POWER", left + 18f, top + 30f, s.text)

        s.text.textAlign = Paint.Align.RIGHT
        s.text.textSize = 12f
        s.text.color = statusColor
        canvas.drawText(statusTag, right - 18f, top + 30f, s.text)
        s.text.letterSpacing = 0f

        // 实时功率 kW 大字
        val kwText = if (state.powerKw > 0) "+${state.powerKw}" else "${state.powerKw}"
        s.text.textAlign = Paint.Align.LEFT
        s.text.typeface = s.boldTypeface
        s.text.textSize = 68f
        s.text.color = COLOR_TEXT_PRIMARY
        canvas.drawText(kwText, left + 18f, top + 104f, s.text)

        val kwW = s.text.measureText(kwText)
        s.text.textSize = 18f
        s.text.typeface = s.normalTypeface
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("kW", (left + 26f + kwW).coerceAtMost(right - 90f), top + 104f, s.text)

        // 右上角百分比读数
        val pctText = if (powerPct > 0) "+$powerPct%" else "$powerPct%"
        s.text.textAlign = Paint.Align.RIGHT
        s.text.typeface = s.boldTypeface
        s.text.textSize = 18f
        s.text.color = statusColor
        canvas.drawText(pctText, right - 18f, top + 102f, s.text)

        // 双向能量条 (-100..0..+100)
        val barL = left + 18f
        val barR = right - 18f
        val barT = top + 132f
        val barB = top + 158f
        val center = (barL + barR) / 2f
        val halfSpan = (barR - barL) / 2f

        s.rect.set(barL, barT, barR, barB)
        s.fill.color = COLOR_ELEVATED
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_BORDER
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        if (powerPct < 0) {
            val fillW = halfSpan * (-powerPct / 100f)
            s.fill.color = COLOR_SEMANTIC_GREEN
            canvas.drawRect(center - fillW, barT + 2f, center - 1f, barB - 2f, s.fill)
        } else if (powerPct > 0) {
            val fillW = halfSpan * (powerPct / 100f)
            val gradEnd = if (powerPct > 70) COLOR_M_RED else COLOR_M_BLUE
            s.fill.shader = LinearGradient(
                center,
                0f,
                center + fillW,
                0f,
                COLOR_M_LIGHT_BLUE,
                gradEnd,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(center + 1f, barT + 2f, center + fillW, barB - 2f, s.fill)
            s.fill.shader = null
        }

        // 零点基准刻度
        s.fill.color = COLOR_TEXT_PRIMARY
        canvas.drawRect(center - 1f, barT - 4f, center + 1f, barB + 4f, s.fill)

        // 条下标签
        s.text.letterSpacing = 0.12f
        s.text.typeface = s.normalTypeface
        s.text.textSize = 11f
        s.text.color = COLOR_TEXT_MUTED
        s.text.textAlign = Paint.Align.LEFT
        canvas.drawText("REGEN", barL, barB + 18f, s.text)
        s.text.textAlign = Paint.Align.CENTER
        canvas.drawText("0", center, barB + 18f, s.text)
        s.text.textAlign = Paint.Align.RIGHT
        canvas.drawText("OUTPUT", barR, barB + 18f, s.text)
        s.text.letterSpacing = 0f

        // 底部分隔线
        s.fill.color = COLOR_DIVIDER_DIM
        canvas.drawRect(left + 18f, top + 198f, right - 18f, top + 199f, s.fill)

        // ODO / TRIP spec-cell 双卡片
        drawSpecCell(
            canvas = canvas,
            left = left + 18f,
            top = top + 218f,
            right = left + 166f,
            bottom = bottom - 20f,
            label = "ODO",
            value = state.odoKm.toString(),
            unit = "KM",
            s = s,
        )
        drawSpecCell(
            canvas = canvas,
            left = left + 178f,
            top = top + 218f,
            right = right - 18f,
            bottom = bottom - 20f,
            label = "TRIP",
            value = String.format(Locale.ROOT, "%.1f", state.tripKm),
            unit = "KM",
            s = s,
        )
    }

    private fun drawSpecCell(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        label: String,
        value: String,
        unit: String,
        s: RenderScratch,
    ) {
        s.rect.set(left, top, right, bottom)
        s.fill.color = 0xFF131317.toInt()
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_BORDER
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        s.text.letterSpacing = 0.16f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 11f
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText(label, left + 12f, top + 24f, s.text)
        s.text.letterSpacing = 0f

        s.text.typeface = s.boldTypeface
        s.text.textSize = 26f
        s.text.color = COLOR_TEXT_PRIMARY
        val maxValW = (right - left - 24f).coerceAtLeast(1f)
        val measured = s.text.measureText(value).coerceAtLeast(1f)
        if (measured > maxValW) s.text.textSize *= maxValW / measured
        canvas.drawText(value, left + 12f, top + 64f, s.text)

        s.text.typeface = s.normalTypeface
        s.text.textSize = 11f
        s.text.color = COLOR_TEXT_MUTED
        canvas.drawText(unit, left + 12f, bottom - 14f, s.text)
    }

    private fun drawSpeedColumnFrame(
        canvas: Canvas,
        state: StandardVehicleState,
        activeLabels: List<String>,
        showAllIconsPreview: Boolean,
        s: RenderScratch,
    ) {
        val left = 384f
        val right = 896f
        val top = 118f
        val bottom = 462f
        val cx = (left + right) / 2f

        s.rect.set(left, top, right, bottom)
        s.fill.color = 0xFF060609.toInt()
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_DIVIDER_DIM
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        // 中栏顶部居中 M 三色微标
        s.fill.color = COLOR_M_LIGHT_BLUE
        canvas.drawRect(cx - 48f, top, cx - 16f, top + 2.5f, s.fill)
        s.fill.color = COLOR_M_BLUE
        canvas.drawRect(cx - 16f, top, cx + 16f, top + 2.5f, s.fill)
        s.fill.color = COLOR_M_RED
        canvas.drawRect(cx + 16f, top, cx + 48f, top + 2.5f, s.fill)

        // 车速读数（VELOCITY / 152px / KM/H）已移至 drawFullscreenPreviewSpeedOverlay 安全置顶通道
        val speedVal = state.speedKmh.coerceIn(0, 299)

        // 精密刻度尺 (0..180 km/h)
        val railL = left + 40f
        val railR = right - 40f
        val railW = railR - railL
        val railY = top + 224f
        s.fill.color = 0xFF1A1A20.toInt()
        canvas.drawRect(railL, railY, railR, railY + 6f, s.fill)

        val frac = (speedVal / 180f).coerceIn(0f, 1f)
        val fillEnd = railL + railW * frac
        if (frac > 0f) {
            s.fill.shader = LinearGradient(
                railL,
                0f,
                fillEnd.coerceAtLeast(railL + 1f),
                0f,
                COLOR_M_LIGHT_BLUE,
                if (speedVal >= 120) COLOR_M_RED else COLOR_M_BLUE,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(railL, railY, fillEnd, railY + 6f, s.fill)
            s.fill.shader = null
        }

        // 刻度线（每 10 km/h 小格，每 30 km/h 大格带数字）
        s.text.typeface = s.normalTypeface
        s.text.textSize = 11f
        s.text.textAlign = Paint.Align.CENTER
        for (km in 0..180 step 10) {
            val tx = railL + railW * (km / 180f)
            val isMajor = km % 30 == 0
            val tickH = if (isMajor) 12f else 6f
            s.fill.color = when {
                km <= speedVal && km >= 120 -> COLOR_M_RED
                km <= speedVal -> COLOR_M_BLUE
                isMajor -> COLOR_BORDER
                else -> COLOR_DIVIDER_DIM
            }
            canvas.drawRect(tx - 0.75f, railY + 8f, tx + 0.75f, railY + 8f + tickH, s.fill)
            if (isMajor) {
                s.text.color = if (km <= speedVal) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED
                canvas.drawText(km.toString(), tx, railY + 33f, s.text)
            }
        }
        // 指针光标
        s.fill.color = COLOR_TEXT_PRIMARY
        canvas.drawRect(fillEnd - 1.5f, railY - 5f, fillEnd + 1.5f, railY + 11f, s.fill)

        // 底部状态条（动力类型 · 驾驶模式 · 实时点亮图标中文摘要）
        val stripL = left + 16f
        val stripR = right - 16f
        val stripT = top + 274f
        val stripB = bottom - 14f
        s.rect.set(stripL, stripT, stripR, stripB)
        s.fill.color = COLOR_CARD_BG
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_BORDER
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        s.fill.color = if (activeLabels.isNotEmpty()) COLOR_M_RED else COLOR_M_BLUE
        canvas.drawRect(stripL, stripT, stripL + 3f, stripB, s.fill)

        val driveModeName = state.driveModeDisplay.english
        s.text.letterSpacing = 0.14f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 11f
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("${state.powertrain} · $driveModeName · PAGE ${state.curPage}", stripL + 12f, stripT + 19f, s.text)

        if (showAllIconsPreview) {
            s.text.textAlign = Paint.Align.RIGHT
            s.text.color = COLOR_M_BLUE
            canvas.drawText("PREVIEW ALL 45", stripR - 12f, stripT + 19f, s.text)
        }
        s.text.letterSpacing = 0f

        // 实时点亮灯中文摘要（过长时智能收敛为 "+N 项" 防溢出）
        val maxSummaryW = (stripR - stripL - 24f).coerceAtLeast(1f)
        s.text.textAlign = Paint.Align.LEFT
        s.text.typeface = s.boldTypeface
        s.text.textSize = 14f
        s.text.color = if (activeLabels.isNotEmpty()) COLOR_TEXT_PRIMARY else COLOR_SEMANTIC_GREEN
        val summary = buildFittedSummary(activeLabels, s.text, maxSummaryW)
        if (activeLabels.isNotEmpty()) {
            PriorityRegions.mark(canvas, stripL + 12f, stripB - 29f, stripL + 12f + s.text.measureText(summary), stripB - 9f)
        }
        canvas.drawText(summary, stripL + 12f, stripB - 13f, s.text)
    }

    private fun buildFittedSummary(activeLabels: List<String>, paint: Paint, maxWidth: Float): String {
        val full = formatActiveSummary(activeLabels)
        if (paint.measureText(full) <= maxWidth) return full
        var shown = activeLabels.size - 1
        while (shown >= 1) {
            val rest = activeLabels.size - shown
            val candidate = "点亮 ${activeLabels.size} 项: ${activeLabels.take(shown).joinToString(" · ")} 等+$rest"
            if (paint.measureText(candidate) <= maxWidth) return candidate
            shown--
        }
        return "点亮 ${activeLabels.size} 项"
    }

    private fun drawBatteryColumn(canvas: Canvas, state: StandardVehicleState, s: RenderScratch) {
        val left = 916f
        val right = 1260f
        val top = 118f
        val bottom = 462f

        s.rect.set(left, top, right, bottom)
        s.fill.color = COLOR_CARD_BG
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_BORDER
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        val soc = state.soc.coerceIn(0, 100)
        val socColor = when {
            soc <= 15 -> COLOR_M_RED
            soc <= 25 -> COLOR_SEMANTIC_AMBER
            else -> COLOR_SEMANTIC_GREEN
        }

        // 顶部右侧语义标条
        s.fill.color = socColor
        canvas.drawRect(right - 48f, top, right, top + 2.5f, s.fill)

        // 标签行
        s.text.letterSpacing = 0.18f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 13f
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("BATTERY", left + 18f, top + 30f, s.text)

        s.text.textAlign = Paint.Align.RIGHT
        s.text.textSize = 12f
        s.text.color = COLOR_M_BLUE
        canvas.drawText(state.powertrain, right - 18f, top + 30f, s.text)
        s.text.letterSpacing = 0f

        // SOC 百分比 + 纯电续航
        s.text.textAlign = Paint.Align.LEFT
        s.text.typeface = s.boldTypeface
        s.text.textSize = 54f
        s.text.color = if (soc <= 15) COLOR_M_RED else COLOR_TEXT_PRIMARY
        canvas.drawText("$soc", left + 18f, top + 92f, s.text)
        val socNumW = s.text.measureText("$soc")
        s.text.textSize = 20f
        s.text.typeface = s.normalTypeface
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("%", left + 22f + socNumW, top + 92f, s.text)

        s.text.textAlign = Paint.Align.RIGHT
        s.text.letterSpacing = 0.14f
        s.text.typeface = s.normalTypeface
        s.text.textSize = 11f
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("EV RANGE", right - 18f, top + 60f, s.text)
        s.text.letterSpacing = 0f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 26f
        s.text.color = COLOR_TEXT_PRIMARY
        canvas.drawText("${state.evRangeKm} km", right - 18f, top + 92f, s.text)

        // 20 格分段电量条
        val barL = left + 18f
        val barR = right - 18f
        val barT = top + 112f
        val barB = top + 132f
        val segments = 20
        val segGap = 3f
        val segW = (barR - barL - segGap * (segments - 1)) / segments
        val litCount = ((soc / 100f) * segments).toInt().coerceIn(0, segments)
        for (i in 0 until segments) {
            val sx = barL + i * (segW + segGap)
            s.fill.color = if (i < litCount) socColor else 0xFF1C1C22.toInt()
            canvas.drawRect(sx, barT, sx + segW, barB, s.fill)
        }

        // 下半区分隔线
        s.fill.color = COLOR_DIVIDER_DIM
        canvas.drawRect(left + 18f, top + 154f, right - 18f, top + 155f, s.fill)

        if (state.powertrain.equals("PHEV", ignoreCase = true)) {
            drawPhevFuelPanel(canvas, left + 18f, top + 170f, right - 18f, bottom - 18f, state, s)
        } else {
            drawEvTpmsPanel(canvas, left + 18f, top + 170f, right - 18f, bottom - 18f, state, s)
        }
    }

    private fun drawPhevFuelPanel(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        state: StandardVehicleState,
        s: RenderScratch,
    ) {
        s.text.letterSpacing = 0.18f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 12f
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = if (FuelGauge.low(state.fuelBars)) COLOR_M_RED else COLOR_TEXT_SECONDARY
        canvas.drawText("FUEL RANGE", left, top + 14f, s.text)
        s.text.letterSpacing = 0f

        s.text.textAlign = Paint.Align.LEFT
        s.text.typeface = s.boldTypeface
        s.text.textSize = 44f
        s.text.color = COLOR_TEXT_PRIMARY
        val fuelStr = "${state.fuelRangeKm.coerceAtLeast(0)}"
        canvas.drawText(fuelStr, left, top + 60f, s.text)
        val fuelW = s.text.measureText(fuelStr)
        s.text.textSize = 17f
        s.text.typeface = s.normalTypeface
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("km", left + fuelW + 8f, top + 60f, s.text)

        val barT = top + 74f
        val barB = top + 90f
        if (FuelGauge.valid(state.fuelBars)) {
            val level = FuelGauge.fraction(state.fuelBars)
            s.fill.color = 0xFF1C1C22.toInt()
            canvas.drawRect(left, barT, right, barB, s.fill)
            s.fill.color = if (FuelGauge.low(state.fuelBars)) COLOR_M_RED else COLOR_M_BLUE
            canvas.drawRect(left, barT, left + (right - left) * level, barB, s.fill)
        } else {
            drawCenteredText(canvas, "—", (left + right) / 2f, (barT + barB) / 2f, s.text)
        }

        // 综合续航
        val totalRange = state.evRangeKm.coerceAtLeast(0) + state.fuelRangeKm.coerceAtLeast(0)
        s.rect.set(left, bottom - 46f, right, bottom)
        s.fill.color = 0xFF131317.toInt()
        canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
        s.stroke.color = COLOR_BORDER
        s.stroke.strokeWidth = 1f
        canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

        s.text.letterSpacing = 0.14f
        s.text.textSize = 11f
        s.text.typeface = s.boldTypeface
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = COLOR_TEXT_SECONDARY
        drawCenteredText(canvas, "TOTAL RANGE", left + 56f, s.rect.centerY(), s.text)
        s.text.letterSpacing = 0f

        s.text.textAlign = Paint.Align.RIGHT
        s.text.textSize = 20f
        s.text.color = COLOR_TEXT_PRIMARY
        drawCenteredText(canvas, "$totalRange km", right - 14f, s.rect.centerY(), s.text)
    }

    private fun drawEvTpmsPanel(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        state: StandardVehicleState,
        s: RenderScratch,
    ) {
        s.text.letterSpacing = 0.18f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 12f
        s.text.textAlign = Paint.Align.LEFT
        s.text.color = COLOR_TEXT_SECONDARY
        canvas.drawText("TPMS · TIRE PRESSURE", left, top + 16f, s.text)
        s.text.letterSpacing = 0f

        val labels = arrayOf("LF", "RF", "LR", "RR")
        val gridT = top + 28f
        val gap = 10f
        val cellW = (right - left - gap) / 2f
        val cellH = (bottom - gridT - gap) / 2f

        for (i in 0..3) {
            val col = i % 2
            val row = i / 2
            val x0 = left + col * (cellW + gap)
            val y0 = gridT + row * (cellH + gap)
            val kpa = state.tirePressureKpa(i)
            val tempC = state.tireTemperatureC(i)?.let { "$it°C" } ?: "—"
            // F510 仪表按单轮状态着色。其他车型保留原先的分级提示。
            val isSevere = if (state.usesOemTireAlerts) {
                state.modelId == "F510C" && state.isTireAbnormal(i)
            } else state.isTireCodeAlert(i) || (kpa != null && kpa < 200)
            val isWarn = !isSevere && (state.isTireAbnormal(i) ||
                (!state.usesOemTireAlerts && kpa != null && kpa in 200..214))
            if (isSevere || isWarn) PriorityRegions.mark(canvas, x0 - 1f, y0 - 1f, x0 + cellW + 1f, y0 + cellH + 1f)
            val accentColor = when {
                isSevere -> COLOR_M_RED
                isWarn -> COLOR_SEMANTIC_AMBER
                else -> COLOR_TEXT_PRIMARY
            }

            s.rect.set(x0, y0, x0 + cellW, y0 + cellH)
            s.fill.color = if (isSevere) 0x22E22718 else 0xFF131317.toInt()
            canvas.drawRoundRect(s.rect, 2f, 2f, s.fill)
            s.stroke.color = when {
                isSevere -> COLOR_M_RED
                isWarn -> COLOR_SEMANTIC_AMBER
                else -> COLOR_BORDER
            }
            s.stroke.strokeWidth = if (isSevere || isWarn) 1.5f else 1f
            canvas.drawRoundRect(s.rect, 2f, 2f, s.stroke)

            s.text.letterSpacing = 0.14f
            s.text.typeface = s.boldTypeface
            s.text.textSize = 11f
            s.text.textAlign = Paint.Align.LEFT
            s.text.color = if (isSevere) COLOR_M_RED else COLOR_TEXT_SECONDARY
            canvas.drawText(labels[i], x0 + 10f, y0 + 18f, s.text)
            s.text.letterSpacing = 0f

            s.text.textAlign = Paint.Align.RIGHT
            s.text.typeface = s.normalTypeface
            s.text.textSize = 11f
            s.text.color = COLOR_TEXT_MUTED
            canvas.drawText(tempC, x0 + cellW - 10f, y0 + 18f, s.text)

            s.text.textAlign = Paint.Align.LEFT
            s.text.typeface = s.boldTypeface
            s.text.textSize = 24f
            s.text.color = accentColor
            val kpaStr = kpa?.toString() ?: "—"
            canvas.drawText(kpaStr, x0 + 10f, y0 + cellH - 12f, s.text)
            val kw = s.text.measureText(kpaStr)
            s.text.textSize = 11f
            s.text.typeface = s.normalTypeface
            s.text.color = COLOR_TEXT_MUTED
            if (kpa != null) canvas.drawText("kPa", x0 + 14f + kw, y0 + cellH - 12f, s.text)
        }
    }

    internal fun drawClock(canvas: Canvas, text: String, cx: Float, cy: Float, color: Int) {
        val s = scratchLocal.get() ?: RenderScratch()
        s.text.letterSpacing = .04f
        s.text.typeface = s.boldTypeface
        s.text.textSize = 28f
        s.text.textAlign = Paint.Align.CENTER
        s.text.color = color
        drawCenteredText(canvas, text, cx, cy, s.text)
        s.text.letterSpacing = 0f
    }

    private fun drawCenteredText(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        val fm = paint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, cx, baseline, paint)
    }

    // 工具方法留存，供内部比例调试与扩展复用
    internal fun absDiff(a: Float, b: Float): Float = abs(a - b)
}
