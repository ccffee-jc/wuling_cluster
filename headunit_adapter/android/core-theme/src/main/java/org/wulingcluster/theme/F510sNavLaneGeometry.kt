package org.wulingcluster.theme

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavMode

private fun NavLaneData.isActiveAt(time: Long) =
    enabled && items.isNotEmpty() && (expiresAtElapsedMs <= 0L || time < expiresAtElapsedMs)

/** 高德巡航与导航均可独立下发车道，待机不沿用旧路口的数据。 */
internal fun ClusterNavSnapshot.activeLanes(time: Long) =
    lanes?.takeIf { mode != NavMode.STANDBY && it.isActiveAt(time) }

/** 仅协议已定义的高德方向车道图标（0..14、16..20）返回 true；15、21..25 及未知图标绝不伪造直行箭头。 */
internal fun isKnownLaneIcon(icon: Int): Boolean = icon in 0..14 || icon in 16..20

/** M5 地面透视车道箭头的五级有效净宽细节档位。 */
internal enum class LaneArrowDetail {
    FULL,
    MEDIUM,
    COMPACT,
    MICRO,
    HIDDEN,
}

/**
 * 动态车道布局单一真源（纯 Kotlin，零运行时分配）：
 * - 彻底移除旧 5 道窗口与 10 道岛截断逻辑，直接承载 1..16 全量协议车道落地路面；
 * - 严格保持协议原始数组顺序（不按 laneNo 翻转）；
 * - 统一采用 `now >= expiresAt` 过期边界，无数据/禁用/过期时回退 3 条中性示意车道。
 */
class NavLaneLayout {
    var hasProtocolData: Boolean = false
        private set
    var totalCount: Int = 0
        private set
    var roadCount: Int = DEFAULT_FALLBACK_LANES
        private set
    val roadStart: Int = 0

    val icons = IntArray(MAX_SLOTS)
    val types = IntArray(MAX_SLOTS)
    val advised = BooleanArray(MAX_SLOTS)

    fun reset() {
        hasProtocolData = false
        totalCount = 0
        roadCount = DEFAULT_FALLBACK_LANES
        icons.fill(0)
        types.fill(0)
        advised.fill(false)
    }

    fun update(
        lanes: NavLaneData?,
        nowElapsedMs: Long = Long.MIN_VALUE,
    ) = applyLanes(lanes?.takeIf { it.isActiveAt(nowElapsedMs) })

    internal fun updateFrom(snapshot: ClusterNavSnapshot, nowElapsedMs: Long) =
        applyLanes(snapshot.activeLanes(nowElapsedMs))

    private fun applyLanes(lanes: NavLaneData?) {
        if (lanes == null) {
            reset()
            return
        }

        val count = min(lanes.items.size, MAX_SLOTS)
        for (i in 0 until count) {
            val item = lanes.items[i]
            icons[i] = item.icon
            types[i] = item.laneType
            advised[i] = item.advised
        }
        for (i in count until MAX_SLOTS) {
            icons[i] = 0
            types[i] = 0
            advised[i] = false
        }

        hasProtocolData = true
        totalCount = count
        roadCount = count
    }

    companion object {
        const val MAX_SLOTS: Int = 16
        const val MAX_ROAD_LANES: Int = 16
        const val DEFAULT_FALLBACK_LANES: Int = 3

        fun isKnownLaneIcon(icon: Int): Boolean = org.wulingcluster.theme.isKnownLaneIcon(icon)
    }
}

/** 鸟瞰坐标 x 相对车道中心、y=0..32。几何缓冲归渲染器独占，只有路况变化才重投影。 */
internal class NavLaneGeometry {
    private val templates = arrayOfNulls<ArrowTemplate>(4 * ICON_COUNT)
    private val source = FloatArray(8)
    private val target = FloatArray(8)
    private val points = FloatArray(MAX_TEMPLATE_VERTICES * 2)
    private val sizes = IntArray(MAX_TEMPLATE_CONTOURS)
    private val tips = IntArray(MAX_TEMPLATE_VERTICES)
    private var vertices = 0
    private var ratio = 1f
    private var topCenter = 0f
    private var bottomCenter = 0f
    private var span = 0f
    private var far = 0f

    private class Drawing {
        val matrix = Matrix()
        val projected = Path()
        val border = Path()
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
        }
    }

    private val drawing by lazy(LazyThreadSafetyMode.NONE) { Drawing() }

    fun prepareDrawing() {
        drawing
    }

    fun isKnownLaneIcon(icon: Int): Boolean = org.wulingcluster.theme.isKnownLaneIcon(icon)

    fun detailForLaneWidthPx(effectiveWidthPx: Float): LaneArrowDetail = when {
        !effectiveWidthPx.isFinite() || effectiveWidthPx < F510sNavRoadCanvas.MIN_ARROW_EFFECTIVE_WIDTH_PX -> LaneArrowDetail.HIDDEN
        effectiveWidthPx >= 44f -> LaneArrowDetail.FULL
        effectiveWidthPx >= 36f -> LaneArrowDetail.MEDIUM
        effectiveWidthPx >= 30f -> LaneArrowDetail.COMPACT
        else -> LaneArrowDetail.MICRO
    }

    /** 兼容原有合批入口；描边在屏幕坐标生成，非推荐道不描边。 */
    fun buildProjectedArrowPath(
        road: NavRoadGeometry,
        laneIndex: Int,
        laneCount: Int,
        iconId: Int,
        topY: Float,
        bottomY: Float,
        effectiveWidthPx: Float,
        outPath: Path,
        outlineOut: Path,
        advised: Boolean,
    ): Boolean {
        val detail = detailForLaneWidthPx(effectiveWidthPx)
        if (detail == LaneArrowDetail.HIDDEN || !isKnownLaneIcon(iconId)) return false
        val contours = prepare(road, laneIndex, laneCount, iconId, topY, bottomY, detail, false)
        if (contours == 0) return false
        val d = drawing
        d.projected.rewind()
        if (!appendPreparedLaneArrow(contours, d.projected)) return false
        outPath.addPath(d.projected)
        if (advised) {
            d.stroke.strokeWidth = outlineWidth(detail)
            d.stroke.getFillPath(d.projected, d.border)
            outlineOut.addPath(d.border)
        }
        return true
    }

    internal fun appendLaneArrow(
        road: NavRoadGeometry,
        laneIndex: Int,
        laneCount: Int,
        iconId: Int,
        topY: Float,
        bottomY: Float,
        detail: LaneArrowDetail,
        special: Boolean,
        out: Path,
    ): Boolean {
        val contours = prepare(road, laneIndex, laneCount, iconId, topY, bottomY, detail, special)
        if (contours == 0) return false
        return appendPreparedLaneArrow(contours, out)
    }

    private fun appendPreparedLaneArrow(contours: Int, out: Path): Boolean {
        val matrix = drawing.matrix
        if (!matrix.setPolyToPoly(source, 0, target, 0, 4)) return false
        matrix.mapPoints(points, 0, points, 0, vertices)
        var k = 0
        for (part in 0 until contours) {
            val end = k + 2 * sizes[part]
            out.moveTo(points[k], points[k + 1])
            k += 2
            while (k < end) {
                out.lineTo(points[k], points[k + 1])
                k += 2
            }
            out.close()
        }
        return true
    }

    /** 同一四点单应的解析式，保留不依赖 Android Matrix 的几何采样入口。 */
    fun projectArrowVertices(
        road: NavRoadGeometry,
        laneIndex: Int,
        laneCount: Int,
        iconId: Int,
        topY: Float,
        bottomY: Float,
        effectiveWidthPx: Float,
        outXY: FloatArray,
        outContourSizes: IntArray,
    ): Int {
        val detail = detailForLaneWidthPx(effectiveWidthPx)
        val contours = prepare(road, laneIndex, laneCount, iconId, topY, bottomY, detail, false)
        if (contours == 0 || outContourSizes.size < contours || outXY.size < 2 * vertices) return 0
        sizes.copyInto(outContourSizes, endIndex = contours)
        for (i in 0 until vertices) {
            val v = points[2 * i + 1] / HEIGHT
            val t = ratio * v / (1f - v + ratio * v)
            outXY[2 * i] = projectedX(i, 1f)
            outXY[2 * i + 1] = topY + (bottomY - topY) * t
        }
        return contours
    }

    private fun prepare(
        road: NavRoadGeometry,
        laneIndex: Int,
        laneCount: Int,
        iconId: Int,
        topY: Float,
        bottomY: Float,
        detail: LaneArrowDetail,
        special: Boolean,
    ): Int {
        if (detail == LaneArrowDetail.HIDDEN || !isKnownLaneIcon(iconId)) return 0
        if (laneCount !in 1..NavLaneLayout.MAX_SLOTS || laneIndex !in 0 until laneCount) return 0
        if (!topY.isFinite() || !bottomY.isFinite() || topY < road.top || bottomY > road.bottom || bottomY <= topY) return 0
        val left = 2f * laneIndex / laneCount - 1f
        val right = 2f * (laneIndex + 1) / laneCount - 1f
        val tl = road.projectXAtY(left, topY)
        val tr = road.projectXAtY(right, topY)
        val bl = road.projectXAtY(left, bottomY)
        val br = road.projectXAtY(right, bottomY)
        val height = bottomY - topY
        val slope = maxOf(abs(bl - tl), abs(br - tr)) / height
        val guard = (if (special) 3f else 1.1f) + 1.6f * sqrt(1f + slope * slope)
        far = tr - tl - 2f * guard
        if (far <= 0f || br <= bl) return 0
        ratio = (tr - tl) / (br - bl)
        span = 2f * far / (1f + ratio)
        topCenter = (tl + tr) * 0.5f
        bottomCenter = (bl + br) * 0.5f
        val fall = (bottomCenter - topCenter) / height
        // 近端同比内收，透视消失点与路面完全相同。四角顺序：左上、右上、右下、左下。
        quad(source, 0f, 0f, span, 0f, HEIGHT, span)
        quad(target, topCenter, topY, far, bottomCenter, bottomY, far / ratio)
        val contours = F510sNavVectorAssets.buildLaneVertices(iconId, detail.ordinal, span, fall, points, sizes, tips)
        vertices = 0
        for (i in 0 until contours) vertices += sizes[i]
        if (vertices == 0) return 0

        // 外道的杆底或组合分支不能反超横向箭尖。只收缩母版纵深，不改矩阵和杆轴。
        var depth = 1f
        while (depth > 0.01f && !tipsClear(depth)) depth *= 0.96f
        if (depth < 1f) {
            for (k in 1 until vertices * 2 step 2) points[k] = 16f + (points[k] - 16f) * depth
        }
        return contours
    }

    private fun quad(out: FloatArray, cx0: Float, y0: Float, w0: Float, cx1: Float, y1: Float, w1: Float) {
        out[0] = cx0 - w0 * 0.5f
        out[1] = y0
        out[2] = cx0 + w0 * 0.5f
        out[3] = y0
        out[4] = cx1 + w1 * 0.5f
        out[5] = y1
        out[6] = cx1 - w1 * 0.5f
        out[7] = y1
    }

    private fun projectedX(index: Int, depth: Float): Float {
        val v = 0.5f + (points[2 * index + 1] / HEIGHT - 0.5f) * depth
        val d = 1f - v + ratio * v
        return topCenter + ((bottomCenter - topCenter) * ratio * v + points[2 * index] * far / span) / d
    }

    private fun tipsClear(depth: Float): Boolean {
        for (i in 0 until vertices) {
            val dir = tips[i]
            if (dir == 0) continue
            val x = projectedX(i, depth)
            for (j in 0 until vertices) {
                if (j != i && dir * (x - projectedX(j, depth)) <= 0.55f) return false
            }
        }
        return true
    }

    /** 兼容母版检查入口；只在显式索取时生成标准 span=36 的线段，不参与画布渲染。 */
    internal fun templateFor(icon: Int, detail: LaneArrowDetail): ArrowTemplate {
        if (!isKnownLaneIcon(icon) || detail == LaneArrowDetail.HIDDEN) return emptyTemplate
        val index = detail.ordinal * ICON_COUNT + icon
        val cached = templates[index]
        if (cached != null) return cached
        val contours = F510sNavVectorAssets.buildLaneVertices(icon, detail.ordinal, 36f, 0f, points, sizes, tips)
        var count = 0
        for (i in 0 until contours) count += sizes[i]
        var start = 0
        var part = 0
        val segments = Array(count) { i ->
            val last = i + 1 == start + sizes[part]
            val next = if (last) start else i + 1
            if (last) {
                part++
                start = i + 1
            }
            floatArrayOf(points[2 * i], points[2 * i + 1], points[2 * next], points[2 * next + 1])
        }
        return ArrowTemplate(index, segments).also { templates[index] = it }
    }

    internal class ArrowTemplate(val index: Int, val segments: Array<FloatArray>) {
        val totalVertices = segments.size
        val xy = FloatArray(2 * totalVertices) { segments[it / 2][it % 2] }
        val envelope = FloatArray(xy.size) { abs(xy[it]) + ADVISED_STROKE * 0.5f }
    }

    companion object {
        const val DEFAULT_ARROW_TOP_Y = 280f
        // 给车头和打开的前门留出间距，保持上方特殊车道标签的位置。
        const val DEFAULT_ARROW_BOTTOM_Y = NavCarPose.NOSE_Y - 4f
        const val DEFAULT_ARROW_CENTER_Y = (DEFAULT_ARROW_TOP_Y + DEFAULT_ARROW_BOTTOM_Y) * 0.5f
        const val NORMAL_STROKE = 0f
        const val ADVISED_STROKE = 1.45f
        private const val HEIGHT = 32f
        private const val ICON_COUNT = 26
        private val emptyTemplate = ArrowTemplate(-1, emptyArray())
        internal const val MAX_TEMPLATE_VERTICES = 128
        internal const val MAX_TEMPLATE_CONTOURS = 4

        fun isKnownLaneIcon(icon: Int): Boolean = org.wulingcluster.theme.isKnownLaneIcon(icon)
        fun maxWidthPxFor(detail: LaneArrowDetail) = if (detail == LaneArrowDetail.HIDDEN) 0f else 49f
        fun maxHeightPxFor(detail: LaneArrowDetail) = if (detail == LaneArrowDetail.HIDDEN) 0f else HEIGHT
        fun outlineWidth(detail: LaneArrowDetail) = if (detail.ordinal > 1) 1.8f else ADVISED_STROKE
    }
}
