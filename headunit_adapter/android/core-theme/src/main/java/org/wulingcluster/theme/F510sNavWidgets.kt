package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.roundToInt
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.theme.L31AuroraWingPalette.Companion.withAlpha
import org.wulingcluster.theme.F510sAmapNavVectorLogic as Logic
import org.wulingcluster.theme.F510sNavWidgetLayout as Layout

/** 感知带右侧统一事件槽裁决结果（安全设施 > 区间测速 > 普通电子眼）。 */
internal enum class NavEventSlotType {
    NONE,
    SAFETY,
    INTERVAL_CAMERA,
    CAMERA,
}

/** M5 头部信号区、感知带和底栏的几何及显示裁决（零 Android 依赖）。 */
internal object F510sNavWidgetLayout {
    const val PERCEPTION_TOP = Logic.PERCEPTION_TOP
    const val PERCEPTION_BOTTOM = Logic.PERCEPTION_BOTTOM
    const val PERCEPTION_CY = Logic.PERCEPTION_CY

    // 限速与事件独立占位；任一缺失均不移动另一项。
    const val LIMIT_LEFT = 620f
    const val LIMIT_TOP = 212f
    const val LIMIT_RIGHT = 660f
    const val LIMIT_BOTTOM = 252f
    const val LIMIT_CX = 640f
    const val LIMIT_CY = PERCEPTION_CY
    const val LIMIT_DIAMETER = 40f
    const val LIMIT_RADIUS = 20f
    const val LIMIT_TEXT_WIDTH = 28f
    const val LIMIT_RING = 0xFFDF2536.toInt()
    const val LIMIT_DIGITS = 0xFF151D26.toInt()

    // 头部右侧：上方留演示标识，秒数与下排方向、轮次不互相挤占。
    const val SIGNAL_LEFT = 736f
    const val SIGNAL_TOP = 108f
    const val SIGNAL_RIGHT = 888f
    const val SIGNAL_BOTTOM = 204f
    const val SIGNAL_CY = 160f
    const val SIGNAL_PILLAR_WIDTH = 28f
    const val SIGNAL_PILLAR_HEIGHT = 68f
    const val SIGNAL_PILLAR_CX = 752f
    const val SIGNAL_INNER_WIDTH = 24f
    const val SIGNAL_INNER_HEIGHT = 64f
    const val SIGNAL_LAMP_RADIUS = 7.5f
    const val SIGNAL_HIGHLIGHT_RADIUS = 6f
    const val SIGNAL_ARROW_CX = 788f
    const val SIGNAL_ARROW_CY = 190f
    const val SIGNAL_ARROW_SIZE = 24f
    const val SIGNAL_NUM_X = 776f
    const val SIGNAL_NUM_WIDTH = 91f
    const val SIGNAL_UNIT_GAP = 5f
    const val SIGNAL_NUM_BASELINE = 165f
    const val SIGNAL_ROUND_X = 808f
    const val SIGNAL_ROUND_BASELINE = 196f
    const val SIGNAL_TEXT_RIGHT = 884f
    const val MIN_VISIBLE_WAIT_ROUND = 2

    // 事件外界含 1px 描边，圆角矩形路径向内缩 0.5px。
    const val EVENT_LEFT = 672f
    const val EVENT_TOP = 214f
    const val EVENT_RIGHT = 888f
    const val EVENT_BOTTOM = 250f
    const val EVENT_CY = PERCEPTION_CY
    const val EVENT_RADIUS = 7f
    const val EVENT_PADDING_X = 8f
    const val EVENT_ICON_CX = 692f
    const val EVENT_TEXT_X = 710f
    const val EVENT_LABEL_GAP = 8f
    const val EVENT_FIXED_WIDTH = EVENT_TEXT_X - EVENT_LEFT + EVENT_PADDING_X
    const val EVENT_TEXT_BUDGET = EVENT_RIGHT - EVENT_LEFT - EVENT_FIXED_WIDTH
    const val EVENT_SAFETY_ICON = 24f
    const val EVENT_CAMERA_ICON = 24f
    const val EVENT_TEXT_BASELINE = 238f

    const val EXIT_GREEN = 0xFF006E50.toInt()
    const val EXIT_LEFT = 392f
    const val EXIT_TOP = 182f
    const val EXIT_RIGHT = 888f
    const val EXIT_RIGHT_WITH_LIGHT = 720f
    const val EXIT_BOTTOM = 204f
    const val EXIT_RADIUS = 2f
    const val EXIT_ICON_SIZE = 16f
    const val EXIT_ICON_CX = 406f
    const val EXIT_ICON_CY = 193f
    const val EXIT_TEXT_X = 420f
    const val EXIT_TEXT_X_NO_ICON = 400f
    const val EXIT_TEXT_BASELINE = 199f

    // 单行底栏 [392, 384, 888, 406)，基线 y=400，硬保所有像素 y < 406（留 12px 呼吸带）
    const val FOOTER_TOP = Logic.FOOTER_TOP                  // 384f
    const val FOOTER_BOTTOM = Logic.FOOTER_BOTTOM            // 406f
    const val FOOTER_BASELINE = Logic.FOOTER_BASELINE        // 400f
    const val FOOTER_DIST_LEFT = 396f
    const val FOOTER_DIST_RIGHT = 472f
    const val FOOTER_TIME_LEFT = 480f
    const val FOOTER_TIME_RIGHT = 546f
    const val FOOTER_ETA_LEFT = 554f
    const val FOOTER_ETA_RIGHT = 616f

    // 水平分段 TMC [632, 392, 708, 396)（76×4px + 2×8px 进度刻度）
    const val TMC_BAR_LEFT = 632f
    const val TMC_BAR_TOP = 392f
    const val TMC_BAR_RIGHT = 708f
    const val TMC_BAR_BOTTOM = 396f
    const val TMC_BAR_WIDTH = 76
    const val TMC_TICK_WIDTH = 2f
    const val TMC_TICK_TOP = 390f
    const val TMC_TICK_BOTTOM = 398f

    // 临近设施位 [724, 384, 884, 406)（sapaDist in 1..10000）
    const val SERVICE_LEFT = 724f
    const val SERVICE_RIGHT = 884f
    const val SERVICE_ICON_SIZE = 20f
    const val SERVICE_ICON_CX = 734f
    const val SERVICE_ICON_CY = 395f
    const val SERVICE_NAME_LEFT = 750f
    const val SERVICE_MAX_DIST_METERS = 10_000

    /** 统一感知带右侧事件优先级裁决：活跃 safetyAlert > 区间测速 > 普通电子眼。 */
    fun resolveEventSlot(
        safety: NavSafetyAlertData?,
        camera: NavCameraAlertData?,
        nowElapsedMs: Long,
    ): NavEventSlotType = when {
        safety != null && safety.isValidAt(nowElapsedMs) -> NavEventSlotType.SAFETY
        camera != null && camera.isValidAt(nowElapsedMs) && camera.isIntervalSpeedCamera() ->
            NavEventSlotType.INTERVAL_CAMERA
        camera != null && camera.isValidAt(nowElapsedMs) -> NavEventSlotType.CAMERA
        else -> NavEventSlotType.NONE
    }

    /** 仅红灯且等待轮次 >= 2 时显示轮次；1 轮及黄/绿灯一律省略。 */
    fun shouldShowWaitRound(phase: NavSignalPhase, waitRound: Int): Boolean =
        phase == NavSignalPhase.RED && waitRound >= MIN_VISIBLE_WAIT_ROUND

    // 兼容既有测量入口；M5 两行的右界与起点均固定。
    @Suppress("UNUSED_PARAMETER")
    fun signalRoundX(hasArrow: Boolean): Float = SIGNAL_ROUND_X

    @Suppress("UNUSED_PARAMETER")
    fun signalCountdownRight(hasArrow: Boolean, hasRound: Boolean): Float = SIGNAL_TEXT_RIGHT

    fun eventChipWidth(distanceWidth: Float, labelWidth: Float): Float {
        val gap = if (distanceWidth > 0f && labelWidth > 0f) EVENT_LABEL_GAP else 0f
        return EVENT_FIXED_WIDTH + min(EVENT_TEXT_BUDGET, distanceWidth + gap + labelWidth)
    }

    fun eventLabelX(distanceWidth: Float): Float =
        if (distanceWidth > 0f) EVENT_TEXT_X + distanceWidth + EVENT_LABEL_GAP else EVENT_TEXT_X

    // 仅在原始 ETA 改变时解析。不能从 119:30、24:30 或 12:345 中截出伪时间。
    private val etaClock = Regex("""(?<![0-9:：])([01]?[0-9]|2[0-3])[:：]([0-5][0-9])(?![0-9])""")

    private val etaDayOffset = Regex("""\+([1-9][0-9]?)(?![0-9:：])|(?<![0-9])([1-9][0-9]?)天后""")

    fun compactEta(raw: String): String {
        val clock = etaClock.find(raw) ?: return ""
        val day = when {
            raw.contains("大后天") -> "+3 "
            raw.contains("后天") || raw.contains("后日") -> "+2 "
            raw.contains("明天") || raw.contains("明日") || raw.contains("次日") || raw.contains("翌日") -> "+1 "
            else -> {
                val offset = etaDayOffset.find(raw)
                if (offset == null) "" else "+${offset.groupValues[1]}${offset.groupValues[2]} "
            }
        }
        val (hour, minute) = clock.destructured
        return day + hour.padStart(2, '0') + ":" + minute
    }

    /** 优先保留站点类型；由调用方提供与底栏一致的测宽、代理对安全省略逻辑。 */
    inline fun compactServiceName(
        raw: String,
        maxWidth: Float,
        measure: (String) -> Float,
        fit: (String, Float) -> String,
    ): String {
        val name = raw.trim()
        if (measure(name) <= maxWidth) return name
        val suffix = when {
            name.endsWith("服务区") -> "服务区"
            name.endsWith("停车区") -> "停车区"
            name.endsWith("停车场") -> "停车场"
            name.endsWith("收费站") -> "收费站"
            name.endsWith("加油站") -> "加油站"
            name.endsWith("充电站") -> "充电站"
            else -> return fit(name, maxWidth)
        }
        val prefixWidth = maxWidth - measure(suffix)
        if (prefixWidth < 0f) return fit(name, maxWidth)
        return fit(name, prefixWidth) + suffix
    }

    /** 以整数像素对齐游标中心，首尾均保留完整的两列。 */
    fun tmcTickLeft(progress: Float): Float =
        (TMC_BAR_LEFT + (progress * TMC_BAR_WIDTH).roundToInt() - TMC_TICK_WIDTH * 0.5f)
            .coerceIn(TMC_BAR_LEFT, TMC_BAR_RIGHT - TMC_TICK_WIDTH)

    /** 临近设施仅在有名称且距离落于 1..10000m 内时显示。 */
    fun hasVisibleService(guide: NavGuideData?): Boolean =
        guide != null && guide.sapaName.isNotBlank() && guide.sapaDist in 1..SERVICE_MAX_DIST_METERS

    /** roadType=0 也可能是缺省值；不根据出口方向文案、限速或配色推断高速。 */
    fun greenExit(guide: NavGuideData): Boolean =
        expressway(guide.curRoadName) || expressway(guide.nextRoadName)

    private fun expressway(road: String): Boolean = road.endsWith("高速") ||
        road.contains("高速公路") || road.contains("高速(") || road.contains("高速（") ||
        road.endsWith("快速路") || road.endsWith("快速通道")

    /** 30425 国标安全设施短标（复用 resolveSafetyKind 保持图文 100% 统一，未知一律中性“前方风险”）。 */
    fun resolveSafetyLabel(facilityType: Int): String = when (resolveSafetyKind(facilityType)) {
        NavSafetyKind.BEND -> "前方急弯"
        NavSafetyKind.SERIES_BEND -> "连续弯路"
        NavSafetyKind.STEEP_SLOPE -> "前方陡坡"
        NavSafetyKind.ROCKFALL -> "注意落石"
        NavSafetyKind.SCHOOL -> "前方学校"
        NavSafetyKind.GENERIC -> "前方风险"
    }

    /**
     * 区间测速进行中的剩余距离（"结束距离"）。
     * 优先 cameraDist（distanceMeters，每秒递减）：引导包把区间起终点放在 camera 字段时，
     * intervalDistance 是区间总长（区间属性，不随行驶递减），用它会造成"结束距离不变"；
     * 80105 独立包路径下 intervalDistance 与 cameraDist 同为 endDistance（剩余，递减），两者同值。
     * 仅在 cameraDist 缺失时回退 intervalDistance。
     */
    fun intervalRemaining(camera: NavCameraAlertData): Int =
        if (camera.distanceMeters > 0) camera.distanceMeters else camera.intervalDistance

    /** 区间测速进行中主文案（`均速X · 余Y`）；未上报有效均速时返回空串，走常规 `距离 区间测速`。 */
    fun formatIntervalProgressText(camera: NavCameraAlertData): String {
        if (camera.averageSpeed <= 0) return ""
        val remain = intervalRemaining(camera)
        return if (remain > 0) {
            "均速${camera.averageSpeed} · 余${Logic.formatDistanceCompact(remain)}"
        } else {
            "均速${camera.averageSpeed}"
        }
    }

    fun resolveCameraShortLabel(camera: NavCameraAlertData): String = NavCameraNotice.text(camera, short = true)

    fun resolveCameraFullLabel(camera: NavCameraAlertData): String = NavCameraNotice.text(camera, short = false)

    /** 提取电子眼展示距离（优先 distanceMeters，缺省回退 intervalDistance）。 */
    fun cameraDisplayDistance(camera: NavCameraAlertData): Int =
        if (camera.distanceMeters > 0) camera.distanceMeters else camera.intervalDistance

    /**
     * 水平分段 TMC 栅格化（默认 76 像素列，左起右终）。
     * 累计边界只舍入一次；极短缓行/拥堵至少占 1px，冲突严重者优先，不平移后续路段。
     */
    fun rasterTmc(tmc: NavTmcData?, cols: IntArray, width: Int = TMC_BAR_WIDTH) {
        val safeWidth = min(width, cols.size).coerceAtLeast(0)
        cols.fill(0, 0, safeWidth)
        if (safeWidth == 0 || tmc == null || !tmc.enabled || tmc.items.isEmpty()) return
        val count = min(tmc.items.size, Logic.MAX_TMC_SEGMENTS)
        var percent = 0.0
        var distance = 0.0
        for (i in 0 until count) {
            val item = tmc.items[i]
            if (item.percent.isFinite() && item.percent > 0f) percent += item.percent
            if (item.distance > 0) distance += item.distance
        }
        val byPercent = percent > 0.001
        val total = if (byPercent) percent else distance
        if (total <= 0.0) return
        var sum = 0.0
        var start = 0
        for (i in 0 until count) {
            val item = tmc.items[i]
            val weight = if (byPercent) item.percent.toDouble() else item.distance.toDouble()
            if (!weight.isFinite() || weight <= 0.0) continue
            sum += weight
            val end = (safeWidth * sum / total).roundToInt().coerceAtMost(safeWidth)
            val level = if (item.status in 1..4) item.status else 0
            if (start == end && level >= 2) {
                val col = min(start, safeWidth - 1)
                cols[col] = maxOf(cols[col], level)
            } else {
                for (col in start until end) cols[col] = maxOf(cols[col], level)
            }
            start = end
        }
    }
}

/** 外圈与读秒共用亮色，灯芯保留同色的暗部，白箭头不受日夜主题影响。 */
internal enum class CruiseSignalColor(val ring: Int, val core: Int) {
    RED(0xFFFF5059.toInt(), 0xFF941E2B.toInt()),
    YELLOW(0xFFFFCA36.toInt(), 0xFF996600.toInt()),
    GREEN(0xFF33E683.toInt(), 0xFF07743C.toInt());

    companion object {
        fun forPhase(phase: NavSignalPhase): CruiseSignalColor? = when (phase) {
            NavSignalPhase.RED -> RED
            NavSignalPhase.YELLOW -> YELLOW
            NavSignalPhase.GREEN -> GREEN
            NavSignalPhase.NONE -> null
        }
    }
}

/** 坐标相对于每格中心。灯靠左、读秒靠右，数字位数变化时两者都不移动。 */
enum class CruiseSignalLayout(
    val width: Float, val height: Float, val inset: Float, val ringWidth: Float, val border: Float,
) {
    NORMAL(114f, 54f, 4f, 4f, 2f),
    NARROW(72f, 34f, 3f, 2.5f, 1.5f),
    FULL_BLEED(94f, 42f, 3.5f, 3f, 1.5f);

    val lampX = (height - width) * 0.5f
    val radius = height * 0.5f - inset
    val numberX = height * 0.5f - inset
    val numberWidth = width - height - 2f * inset
    // 双行的数字更靠近圆角，三位秒数要避开右上方的描边。
    val stackedWidth = numberWidth - 2f * inset

    companion object {
        internal fun select(count: Int, compact: Boolean) =
            if (compact && count > 1) NARROW else NORMAL

        internal fun cellWidth(count: Int, compact: Boolean): Float = if (compact) {
            (Layout.SIGNAL_RIGHT - Layout.SIGNAL_LEFT) / min(count, 2)
        } else min(136f, (Logic.CONTENT_RIGHT - Logic.CONTENT_LEFT) / count)
    }
}

/** 官方导航单独下移整行，编辑器各组件沿用原有裁剪区和字号。横向分栏始终保留路况和设施的位置。 */
internal enum class NavFooterLayout(
    val baseline: Float,
    val bottom: Float,
    val distanceSize: Float,
    val metaSize: Float,
    val serviceSize: Float,
    val tmcHeight: Float,
) {
    STANDARD(Layout.FOOTER_BASELINE, Layout.FOOTER_BOTTOM, NavMaterial.BOTTOM_DIST, NavMaterial.BOTTOM_META,
        14f, Layout.TMC_BAR_BOTTOM - Layout.TMC_BAR_TOP),
    OFFICIAL(406f, L31AuroraWingLogic.NAV_CENTER_CONTENT_BOTTOM, 21f, 18f, 16f, 5f);

    private val shift = baseline - Layout.FOOTER_BASELINE
    val tmcTop = Layout.TMC_BAR_TOP + shift
    val tmcBottom = tmcTop + tmcHeight
    val tickTop = tmcTop - (Layout.TMC_BAR_TOP - Layout.TMC_TICK_TOP)
    val tickBottom = tmcBottom + (Layout.TMC_TICK_BOTTOM - Layout.TMC_BAR_BOTTOM)
    val serviceIconY = Layout.SERVICE_ICON_CY + shift
}

internal class F510sNavWidgets(
    private val style: F510sNavVisualStyle,
    private val assets: F510sNavVectorAssets,
    private val footer: NavFooterLayout = NavFooterLayout.STANDARD,
) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    // 固定光学材料随组件创建。绘制时只缩放单位圆，日夜切换也不重建渐变。
    private val shell = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            738f, 0f, 766f, 0f,
            intArrayOf(0xFF324454.toInt(), 0xFF657381.toInt(), 0xFF202F3B.toInt()),
            null, Shader.TileMode.CLAMP,
        )
    }
    private val lamps = intArrayOf(0xFFFF404D.toInt(), 0xFFFFC45A.toInt(), 0xFF36E792.toInt())
    private val lampGlow = Array(lamps.size) { glowPaint(lamps[it], 0.32f) }
    private val highlight = glowPaint(0xFFFFFFFF.toInt(), 0.16f)
    private val dayTmcGlow = glowPaint(0xFF128458.toInt(), 0.15f)
    private val nightTmcGlow = glowPaint(0xFF38BB8C.toInt(), 0.15f)
    private val limitBounds = Rect()
    private val tmcCols = IntArray(Layout.TMC_BAR_WIDTH)
    private var tmcSource: NavTmcData? = null
    private var tmcHasData = false
    private var tickLeft = -1f
    private var etaSource = ""
    private var etaText = ""
    private var serviceSource = ""
    private var serviceWidth = -1f
    private var serviceText = ""

    private var exitName = ""
    private var exitDirection = ""
    private var exitText = ""

    private val averageSpeed = NumberLabel("") { "均速$it" }
    private val remainingInterval = NumberLabel("") { "· 余${Logic.formatDistanceCompact(it)}" }
    private val secondDigits = NumberLabel("")
    private val rounds = NumberLabel("轮")
    private val cruiseRounds = Array(4) { NumberLabel("轮") }
    private val speedLabel = NumberLabel("")
    private val eventDistance = NumberLabel("") { Logic.formatDistanceCompact(it) }
    private val serviceDistance = NumberLabel("") { Logic.formatDistanceCompact(it) }
    private val remainDistance = NumberLabel("") { Logic.formatDistanceCompact(it) }
    private val remainMinutes = NumberLabel("") { minutes ->
        when {
            minutes <= 0 -> "--"
            minutes < 60 -> "${minutes}分"
            minutes % 60 == 0 -> "${minutes / 60}时"
            else -> "${minutes / 60}时${minutes % 60}分"
        }
    }

    private class NumberLabel(private val suffix: String, private val format: ((Int) -> String)? = null) {
        private var last = Int.MIN_VALUE
        private var label = ""
        operator fun invoke(value: Int): String {
            if (last != value) {
                label = format?.invoke(value) ?: "$value$suffix"
                last = value
            }
            return label
        }
    }

    fun clearCache() {
        tmcSource = null
        tmcHasData = false
        tmcCols.fill(0)
        tickLeft = -1f
        etaSource = ""
        etaText = ""
        serviceSource = ""
        serviceWidth = -1f
        serviceText = ""
        exitName = ""
        exitDirection = ""
        exitText = ""
    }

    private fun glowPaint(color: Int, opacity: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(withAlpha(color, opacity), withAlpha(color, opacity * 0.48f), withAlpha(color, 0f)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
    }

    private fun glow(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float, paint: Paint) {
        val saved = canvas.save()
        try {
            canvas.translate(x, y)
            canvas.scale(rx, ry)
            canvas.drawCircle(0f, 0f, 1f, paint)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun ink(color: Int): Paint {
        fill.color = color
        return fill
    }

    /** 感知带中锚点：40px 直径国标限速牌（默认中心 (640, 232)）。 */
    fun drawLimit(
        canvas: Canvas,
        speed: Int,
        cx: Float = Layout.LIMIT_CX,
        cy: Float = Layout.LIMIT_CY,
        r: Float = Layout.LIMIT_RADIUS,
    ) {
        if (speed <= 0 || r <= 0f) return
        canvas.drawCircle(cx, cy, r, ink(0xFFFFFFFF.toInt()))
        canvas.drawCircle(cx, cy, r * 0.95f, ink(Layout.LIMIT_RING))
        canvas.drawCircle(cx, cy, r * 0.775f, ink(0xFFFFFFFF.toInt()))

        val digits = speedLabel(speed.coerceAtMost(999))
        val scale = r / Layout.LIMIT_RADIUS
        val size = if (speed >= 100) 16f else 19f
        val paint = style.text(size * scale, Layout.LIMIT_DIGITS, true, Paint.Align.LEFT, true)
        drawLimitDigits(canvas, digits, paint, limitBounds, cx, cy, Layout.LIMIT_TEXT_WIDTH * scale)
    }

    /** 每个方向只画一个带箭头的圆灯，读秒紧邻灯的右侧，黄灯不借用其他相位的秒数。 */
    fun drawCruiseSignals(
        canvas: Canvas, lights: NavCruiseLights, count: Int,
        compact: Boolean = false, hasRoad: Boolean = true,
    ) {
        if (count !in 1..4) return
        val layout = CruiseSignalLayout.select(count, compact)
        val columns = if (compact) min(count, 2) else count
        val width = CruiseSignalLayout.cellWidth(count, compact)
        val center = if (compact) (Layout.SIGNAL_LEFT + Layout.SIGNAL_RIGHT) * 0.5f else Logic.STAGE_CX
        val middleY = (Layout.SIGNAL_TOP + Layout.SIGNAL_BOTTOM) * 0.5f
        for (i in 0 until count) {
            val row = i / columns
            val inRow = min(columns, count - row * columns)
            val cx = center + (i % columns - (inRow - 1) * 0.5f) * width
            val cy = when {
                count > columns -> middleY + if (row == 0) -23f else 23f
                compact || !hasRoad -> middleY
                else -> 175f
            }
            val light = lights[i]
            val showRound = layout != CruiseSignalLayout.NARROW && Layout.shouldShowWaitRound(light.phase, light.waitRound)
            val roundLabel = if (showRound) cruiseRounds[i](light.waitRound) else null
            assets.drawCruiseSignal(canvas, light, cx, cy, layout, roundLabel)
        }
    }

    /** 仅展示 Renderer 已裁决的 80189 灯项。黄灯不借用残留秒数或轮次。 */
    fun drawSignal(canvas: Canvas, light: NavDisplayLight) {
        val phase = light.phase
        val active = when (phase) {
            NavSignalPhase.NONE -> return
            NavSignalPhase.RED -> 0
            NavSignalPhase.YELLOW -> 1
            NavSignalPhase.GREEN -> 2
        }
        if (phase != NavSignalPhase.YELLOW && !light.isUntimedGreen && light.remainingSec <= 0) return

        val p = style.p.m5
        val x = Layout.SIGNAL_PILLAR_CX
        val y = Layout.SIGNAL_CY
        val w = Layout.SIGNAL_PILLAR_WIDTH * 0.5f
        val h = Layout.SIGNAL_PILLAR_HEIGHT * 0.5f
        canvas.drawRoundRect(x - w, y - h, x + w, y + h, w, w, shell)
        val iw = Layout.SIGNAL_INNER_WIDTH * 0.5f
        val ih = Layout.SIGNAL_INNER_HEIGHT * 0.5f
        canvas.drawRoundRect(x - iw, y - ih, x + iw, y + ih, iw, iw, ink(0xFF081019.toInt()))
        edge.color = 0xFF0C1217.toInt()
        for (i in lamps.indices) {
            val cy = y + (i - 1) * 21f
            canvas.drawCircle(x, cy, Layout.SIGNAL_LAMP_RADIUS, ink(0xFF26323F.toInt()))
            canvas.drawCircle(x, cy, Layout.SIGNAL_LAMP_RADIUS, edge)
            if (i == active) {
                // 灯芯覆盖到 1px 灯圈内缘，外晕不跨出灯柱内框。
                glow(canvas, x, cy, 10f, 10f, lampGlow[i])
                canvas.drawCircle(x, cy, Layout.SIGNAL_LAMP_RADIUS - 0.5f, ink(lamps[i]))
                glow(canvas, x - 1f, cy - 2f, Layout.SIGNAL_HIGHLIGHT_RADIUS, 5f, highlight)
            }
        }

        if (phase != NavSignalPhase.YELLOW && !light.isUntimedGreen) {
            val color = if (phase == NavSignalPhase.RED) p.red else p.green
            val size = if (light.remainingSec >= 100) 42f else NavMaterial.SIGNAL_SEC
            val digits = style.distanceText(size)
            digits.color = color
            val width = drawWithin(
                canvas, secondDigits(light.remainingSec), Layout.SIGNAL_NUM_X, Layout.SIGNAL_NUM_BASELINE,
                Layout.SIGNAL_NUM_WIDTH, digits,
            )
            canvas.drawText(
                "s", Layout.SIGNAL_NUM_X + width + Layout.SIGNAL_UNIT_GAP, Layout.SIGNAL_NUM_BASELINE - 1f,
                style.text(18f, p.sub),
            )
        }
        if (light.showDirection && light.dir in 1..4) {
            assets.drawDirectionArrow(
                canvas, light.dir, Layout.SIGNAL_ARROW_CX, Layout.SIGNAL_ARROW_CY, Layout.SIGNAL_ARROW_SIZE, style.route,
            )
        }
        if (Layout.shouldShowWaitRound(phase, light.waitRound)) {
            drawWithin(
                canvas, rounds(light.waitRound), Layout.SIGNAL_ROUND_X, Layout.SIGNAL_ROUND_BASELINE,
                Layout.SIGNAL_TEXT_RIGHT - Layout.SIGNAL_ROUND_X, style.text(15f, p.sub, tabular = true),
            )
        }
    }

    /** 感知带右锚点 [672,214,888,250)：安全设施优先，其次区间测速、普通电子眼。 */
    fun drawEvent(
        canvas: Canvas,
        safety: NavSafetyAlertData?,
        camera: NavCameraAlertData?,
        nowElapsedMs: Long,
    ) {
        val slot = Layout.resolveEventSlot(safety, camera, nowElapsedMs)
        if (slot == NavEventSlotType.NONE) return
        val p = style.p.m5
        val progress = slot == NavEventSlotType.INTERVAL_CAMERA && camera != null && camera.averageSpeed > 0
        val over = progress && camera != null && camera.limitSpeed > 0 && camera.averageSpeed > camera.limitSpeed
        val accent = if (over) p.red else p.amber
        val color = if (over) p.red else p.ink
        val value: String
        val label: String
        if (slot == NavEventSlotType.SAFETY) {
            safety ?: return
            value = if (safety.distanceMeters > 0) eventDistance(safety.distanceMeters) else ""
            label = Layout.resolveSafetyLabel(safety.facilityType)
        } else {
            camera ?: return
            if (progress) {
                val remain = Layout.intervalRemaining(camera)
                value = averageSpeed(camera.averageSpeed)
                label = if (remain > 0) remainingInterval(remain) else ""
            } else {
                val distance = Layout.cameraDisplayDistance(camera)
                value = if (distance > 0) eventDistance(distance) else ""
                label = Layout.resolveCameraFullLabel(camera)
            }
        }

        val valueSize = if (progress) 15f else NavMaterial.EVENT_DIST
        val valueWidth = style.text(valueSize, color, true, tabular = true).measureText(value)
        val room = min(valueWidth, if (progress) 78f else 82f)
        val labelX = Layout.eventLabelX(room)
        val available = Layout.EVENT_TEXT_X + Layout.EVENT_TEXT_BUDGET - labelX
        var labelSize = NavMaterial.EVENT_LABEL
        var labelWidth = style.text(labelSize, color, progress, tabular = progress).measureText(label)
        if (valueWidth + Layout.EVENT_LABEL_GAP + labelWidth > Layout.EVENT_TEXT_BUDGET) {
            labelSize = 14f
            labelWidth = style.text(labelSize, color, progress, tabular = progress).measureText(label)
        }

        val left = Layout.EVENT_LEFT + 0.5f
        val right = Layout.EVENT_LEFT + Layout.eventChipWidth(valueWidth, labelWidth) - 0.5f
        val top = Layout.EVENT_TOP + 0.5f
        val bottom = Layout.EVENT_BOTTOM - 0.5f
        val radius = Layout.EVENT_RADIUS
        val chip = NavMaterial.eventChipFill(style.p, accent)
        edge.color = withAlpha(if (over) p.red else p.border, if (p.day) 0.45f else 0.38f)
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, ink(chip))
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, edge)
        if (slot == NavEventSlotType.SAFETY && safety != null) {
            assets.drawSafetyIcon(
                canvas, safety.facilityType, Layout.EVENT_ICON_CX, Layout.EVENT_CY, Layout.EVENT_SAFETY_ICON, accent,
            )
        } else if (camera != null) {
            assets.drawCameraIcon(
                canvas, Logic.resolveCameraKind(camera), Layout.EVENT_ICON_CX, Layout.EVENT_CY, Layout.EVENT_CAMERA_ICON, accent,
            )
        }

        // 共享文字画笔须即取即画；均速和剩余距离分别限宽，绝不省略有效数值。
        val baseline = Layout.EVENT_TEXT_BASELINE
        if (value.isNotEmpty()) {
            drawWithin(canvas, value, Layout.EVENT_TEXT_X, baseline, room, style.text(valueSize, color, true, tabular = true))
        }
        if (label.isNotEmpty()) {
            val paint = style.text(labelSize, color, progress, tabular = progress)
            if (progress) {
                drawWithin(canvas, label, labelX, baseline, available, paint)
            } else {
                val text = if (labelWidth > available && slot != NavEventSlotType.SAFETY && camera != null) {
                    Layout.resolveCameraShortLabel(camera)
                } else label
                canvas.drawText(style.fit(text, available), labelX, baseline, paint)
            }
        }
    }

    /** 出口牌左端固定在 x=392，有灯时在 x=720 截止。 */
    @JvmOverloads
    fun drawExitSign(canvas: Canvas, guide: NavGuideData, turn: Float, hasLight: Boolean = false) {
        val name = guide.exitNameInfo
        val direction = guide.exitDirectionInfo
        if (name.isBlank() && direction.isBlank()) return
        if (exitName != name || exitDirection != direction) {
            exitName = name
            exitDirection = direction
            exitText = when {
                name.isBlank() -> direction
                direction.isBlank() || direction == name -> name
                else -> "$name · $direction"
            }
        }
        val left = Layout.EXIT_LEFT
        val top = Layout.EXIT_TOP
        val bottom = Layout.EXIT_BOTTOM
        val textX = if (turn == 0f) Layout.EXIT_TEXT_X_NO_ICON else Layout.EXIT_TEXT_X
        val paint = style.text(14f, 0xFFFFFFFF.toInt(), true, Paint.Align.LEFT, false)
        val end = if (hasLight) Layout.EXIT_RIGHT_WITH_LIGHT else Layout.EXIT_RIGHT
        val maxTextW = end - textX - 8f
        val text = style.fit(exitText, maxTextW)
        val right = min(end, textX + paint.measureText(text) + 8f)
        val color = if (Layout.greenExit(guide)) Layout.EXIT_GREEN else 0xFF1055A3.toInt()
        canvas.drawRoundRect(left, top, right, bottom, Layout.EXIT_RADIUS, Layout.EXIT_RADIUS, ink(color))
        canvas.drawText(text, textX, Layout.EXIT_TEXT_BASELINE, paint)
        if (turn != 0f) {
            val saved = canvas.save()
            try {
                if (turn < 0f) canvas.scale(-1f, 1f, Layout.EXIT_ICON_CX, Layout.EXIT_ICON_CY)
                assets.drawExit(canvas, Layout.EXIT_ICON_CX, Layout.EXIT_ICON_CY, Layout.EXIT_ICON_SIZE, 0xFFFFFFFF.toInt())
            } finally {
                canvas.restoreToCount(saved)
            }
        }
    }

    /** 余程、余时、ETA、分段路况和临近设施同时显示。所有文字共用基线。 */
    fun drawFooter(canvas: Canvas, snap: ClusterNavSnapshot, nowElapsedMs: Long) {
        val saved = canvas.save()
        try {
            canvas.clipRect(Logic.CONTENT_LEFT, Layout.FOOTER_TOP, Logic.CONTENT_RIGHT, footer.bottom)
            drawTrip(canvas, snap.guide)
            drawHorizontalTmc(canvas, snap.tmc, nowElapsedMs)
            drawService(canvas, snap.guide)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    fun drawTrip(canvas: Canvas, guide: NavGuideData?) {
        val p = style.p.m5
        val y = footer.baseline
        drawWithin(
            canvas, remainDistance(guide?.routeRemainDis ?: 0), Layout.FOOTER_DIST_LEFT, y,
            Layout.FOOTER_DIST_RIGHT - Layout.FOOTER_DIST_LEFT,
            style.text(footer.distanceSize, p.ink, true, tabular = true),
        )
        val seconds = guide?.routeRemainTime ?: 0
        val minutes = if (seconds > 0) (seconds - 1) / 60 + 1 else 0
        val metaPaint = style.text(footer.metaSize, p.sub, tabular = true)
        drawWithin(
            canvas, remainMinutes(minutes), Layout.FOOTER_TIME_LEFT, y,
            Layout.FOOTER_TIME_RIGHT - Layout.FOOTER_TIME_LEFT, metaPaint,
        )

        // ETA 只在来源变化时提取，超宽时保留跨日提示和完整分钟。
        val rawEta = guide?.etaText.orEmpty()
        if (etaSource != rawEta) {
            etaSource = rawEta
            etaText = Layout.compactEta(rawEta)
        }
        if (etaText.isNotEmpty()) {
            drawWithin(canvas, etaText, Layout.FOOTER_ETA_LEFT, y, Layout.FOOTER_ETA_RIGHT - Layout.FOOTER_ETA_LEFT, metaPaint)
        }
    }

    fun drawHorizontalTmc(canvas: Canvas, tmc: NavTmcData?, nowElapsedMs: Long) {
        if (tmc == null || !tmc.enabled || tmc.items.isEmpty()) return
        if (tmc.expiresAtElapsedMs > 0L && nowElapsedMs >= tmc.expiresAtElapsedMs) return
        if (tmc !== tmcSource) {
            Layout.rasterTmc(tmc, tmcCols, Layout.TMC_BAR_WIDTH)
            tmcSource = tmc
            var any = false
            for (i in 0 until Layout.TMC_BAR_WIDTH) {
                if (tmcCols[i] > 0) {
                    any = true
                    break
                }
            }
            tmcHasData = any
            // 可空进度会装箱，随路况快照一起缓存，不在每帧重复计算。
            val progress = Logic.computeTmcProgressFrac(tmc)
            tickLeft = if (progress == null) -1f else Layout.tmcTickLeft(progress)
        }
        if (!tmcHasData) return

        val p = style.p.m5
        val left = Layout.TMC_BAR_LEFT
        val top = footer.tmcTop
        val bottom = footer.tmcBottom
        glow(canvas, 670f, (top + bottom) * .5f, 40f, footer.tmcHeight, if (p.day) dayTmcGlow else nightTmcGlow)
        // 包含首尾在内全部用整数像素矩形，相邻色段共用同一个边界。
        var start = 0
        while (start < Layout.TMC_BAR_WIDTH) {
            var end = start + 1
            while (end < Layout.TMC_BAR_WIDTH && tmcCols[end] == tmcCols[start]) end++
            // 原型首尾均为畅通路段。真实数据按状态而非段序取色，严重拥堵沿用协议深红。
            val status = tmcCols[start]
            val color = if (status == 1 && start > 0) {
                if (p.day) 0xFF13815C.toInt() else 0xFF37BB8C.toInt()
            } else Logic.resolveTmcColor(status, p.day, p.div)
            canvas.drawRect(left + start, top, left + end, bottom, ink(color))
            start = end
        }
        if (tickLeft >= 0f) {
            canvas.drawRect(tickLeft, footer.tickTop, tickLeft + Layout.TMC_TICK_WIDTH, footer.tickBottom, ink(p.ink))
        }
    }

    fun drawService(canvas: Canvas, guide: NavGuideData?) {
        if (guide == null || !Layout.hasVisibleService(guide)) return
        val p = style.p
        val serviceColor = NavMaterial.serviceAccent(p)
        assets.drawServiceIcon(
            canvas,
            guide.sapaType,
            Layout.SERVICE_ICON_CX,
            footer.serviceIconY,
            Layout.SERVICE_ICON_SIZE,
            serviceColor,
        )
        val distText = serviceDistance(guide.sapaDist)
        val distPaint = style.text(footer.serviceSize, serviceColor, true, Paint.Align.RIGHT, true)
        val distWidth = distPaint.measureText(distText)
        canvas.drawText(distText, Layout.SERVICE_RIGHT, footer.baseline, distPaint)

        val nameMaxWidth = (Layout.SERVICE_RIGHT - distWidth - 6f - Layout.SERVICE_NAME_LEFT).coerceAtLeast(0f)
        if (nameMaxWidth > 0f) {
            val namePaint = style.text(footer.serviceSize, p.m5.sub)
            if (serviceSource != guide.sapaName || serviceWidth != nameMaxWidth) {
                serviceSource = guide.sapaName
                serviceWidth = nameMaxWidth
                serviceText = Layout.compactServiceName(serviceSource, nameMaxWidth, namePaint::measureText, style::fit)
            }
            canvas.drawText(serviceText, Layout.SERVICE_NAME_LEFT, footer.baseline, namePaint)
        }
    }
}


/** Both standalone text and the complete sign centre on the glyph ink, including tabular digits. */
internal fun drawLimitDigits(canvas: Canvas, digits: String, paint: Paint, limitBounds: Rect,
                             cx: Float, cy: Float, maxWidth: Float) {
    paint.getTextBounds(digits, 0, digits.length, limitBounds)
    val saved = canvas.save()
    try {
        // 以真实字形墨迹而非 advance 或整套字体的升降部居中。
        if (limitBounds.width() > maxWidth) canvas.scale(maxWidth / limitBounds.width(), 1f, cx, cy)
        // 40px 小牌的数字按整像素落笔，避免笔画边缘多一次亚像素混色。
        val x = (cx - limitBounds.exactCenterX()).roundToInt().toFloat()
        val baseline = (cy - limitBounds.exactCenterY()).roundToInt().toFloat()
        canvas.drawText(digits, x, baseline, paint)
    } finally {
        canvas.restoreToCount(saved)
    }
}

/** 秒数、轮次和 ETA 必须完整，超宽只压缩横向，不修改共享画笔。返回实际占宽。 */
internal fun drawWithin(canvas: Canvas, text: String, x: Float, y: Float, width: Float, paint: Paint): Float {
    val measured = paint.measureText(text)
    if (measured <= width) {
        canvas.drawText(text, x, y, paint)
        return measured
    }
    val saved = canvas.save()
    try {
        canvas.scale(width / measured, 1f, x, y)
        canvas.drawText(text, x, y, paint)
    } finally {
        canvas.restoreToCount(saved)
    }
    return width
}
