package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverRoad
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.sdk.StandardVehicleState

/** 渲染层信号灯四态裁决结果。 */
enum class NavSignalPhase {
    NONE,
    RED,
    YELLOW,
    GREEN,
}

/** 标准转向与国内设施转向语义（冻结 22 值：前 14 值顺序与名称不变，尾部追加 8 项扩展语义）。 */
enum class NavTurnGlyph {
    STRAIGHT,
    LEFT,
    RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    U_TURN_LEFT,
    U_TURN_RIGHT,
    ROUNDABOUT,
    KEEP_LEFT,
    KEEP_RIGHT,
    EXIT_RIGHT,
    DESTINATION,
    TOLL_STATION,
    TUNNEL,
    MAIN_ROAD,
    SIDE_ROAD,
    EXIT_LEFT,
    MERGE,
    WAYPOINT,
    PARKING,
}

/** 单个方向的展示数据，由渲染器持有并复用。 */
class NavDisplayLight {
    var phase: NavSignalPhase = NavSignalPhase.NONE
    var remainingSec: Int = 0
    var waitRound: Int = 0
    var dir: Int = 0
    var showDirection: Boolean = false
    var directionTrusted: Boolean = false
    val isUntimedGreen: Boolean get() = phase == NavSignalPhase.GREEN && remainingSec == 0
    internal val isUndirectedYellow: Boolean get() = dir == 0 && phase == NavSignalPhase.YELLOW

    fun reset() {
        phase = NavSignalPhase.NONE
        remainingSec = 0
        waitRound = 0
        dir = 0
        showDirection = false
        directionTrusted = false
    }
}

/**
 * 同一份路口快照中的有效方向，按掉头、左、直、右排列。每帧重算，绝不跨包拼接旧路口的灯。
 * 仅 [resolve] 返回的数量以内有效，容器与结果对象由各画布独享并复用。
 */
class NavCruiseLights {
    private val directions = intArrayOf(4, 1, 2, 3)
    private val slots = Array(directions.size) { NavDisplayLight() }

    operator fun get(index: Int): NavDisplayLight = slots[index]

    fun resolve(light: NavTrafficLightData?, nowElapsedMs: Long, mode: NavMode = NavMode.CRUISE): Int {
        if (mode == NavMode.STANDBY || light == null || light.isExpiredAt(nowElapsedMs)) return 0
        val logic = F510sAmapNavVectorLogic
        if (light.items.isEmpty()) {
            val out = slots[0]
            if (!logic.resolveDisplayTrafficLight(light, null, mode, nowElapsedMs, out)) return 0
            return if (out.dir in 1..4 || out.isUndirectedYellow) 1 else 0
        }
        var count = 0
        var conflict = false
        for (dir in directions) {
            val out = slots[count]
            val result = logic.pickDirWithoutConflict(light, light.items, dir, nowElapsedMs, out, mode)
            if (result < 0) conflict = true
            if (result <= 0) continue
            out.directionTrusted = false
            out.showDirection = true
            count++
        }
        if (count > 0 || conflict) return count
        // 高德过渡黄灯可能没有方向。只在没有其他有效或冲突方向时，单独展示无箭头的黄灯。
        val out = slots[0]
        out.reset()
        val unknown = logic.pickDirWithoutConflict(light, light.items, 0, nowElapsedMs, out, mode)
        return if (unknown > 0 && out.isUndirectedYellow) 1 else 0
    }
}

/** 规范化后的单条矢量路口折线（坐标已缩放至 [0, 1]，点数 <= 64）。 */
class NormalizedManeuverRoad(
    val isMain: Boolean,
    val pointCount: Int,
    val coords: FloatArray,
)

/** 规范化后的 30426 矢量路口拓扑缓存数据。 */
class NormalizedManeuverSet(
    val contentHash: Int,
    val routeEpoch: Long,
    val roadCount: Int,
    val roads: List<NormalizedManeuverRoad>,
)

/** TMC 单段比例（起点 0f → 终点 1f）。 */
internal class TmcSegmentSpan(
    val status: Int,
    val startFrac: Float,
    val endFrac: Float,
)

/** 车道图标复合箭头标记。 */
data class LaneArrowMask(
    val straight: Boolean = false,
    val left: Boolean = false,
    val right: Boolean = false,
    val uTurnLeft: Boolean = false,
    val uTurnRight: Boolean = false,
)

/** 航向尾迹车头朝上局部投影结果（归一化坐标，自车位于 (0f, 0f)，前向为 -y）。 */
internal class TrailProjection(
    val pointCount: Int,
    val xs: FloatArray,
    val ys: FloatArray,
)

/** M5 固定舞台垂直布局几何（无顶部车道横幅、无右侧四行节点、硬留 [406, 418) 12px 呼吸带）。 */
internal data class NavStageLayout(
    val tbtTop: Float = F510sAmapNavVectorLogic.TBT_TOP,
    val tbtBottom: Float = F510sAmapNavVectorLogic.TBT_BOTTOM,
    val perceptionTop: Float = F510sAmapNavVectorLogic.PERCEPTION_TOP,
    val perceptionBottom: Float = F510sAmapNavVectorLogic.PERCEPTION_BOTTOM,
    val roadTop: Float = F510sAmapNavVectorLogic.ROAD_TOP,
    val roadBottom: Float = F510sAmapNavVectorLogic.ROAD_BOTTOM,
    val footerTop: Float = F510sAmapNavVectorLogic.FOOTER_TOP,
    val footerBottom: Float = F510sAmapNavVectorLogic.FOOTER_BOTTOM,
    val hasLaneBanner: Boolean = false,
    val maxStreetLines: Int = 0,
)

/** 唯一转向 ID 解析薄委托（供同包内非限定调用）。 */
internal fun resolveKnownTurnGlyphById(iconId: Int): NavTurnGlyph? =
    F510sAmapNavVectorLogic.resolveKnownTurnGlyphById(iconId)

internal fun resolveTurnGlyphById(iconId: Int): NavTurnGlyph =
    F510sAmapNavVectorLogic.resolveTurnGlyphById(iconId)

fun resolveCameraKind(camera: NavCameraAlertData): NavCameraKind =
    F510sAmapNavVectorLogic.resolveCameraKind(camera)

internal fun resolveDisplayTrafficLight(
    light: NavTrafficLightData?,
    guidance: NavVisualGuidance?,
    mode: NavMode,
    nowElapsedMs: Long,
    out: NavDisplayLight,
): Boolean = F510sAmapNavVectorLogic.resolveDisplayTrafficLight(light, guidance, mode, nowElapsedMs, out)

/**
 * 自绘官方导航矢量渲染器的纯 Kotlin 业务与几何逻辑（零 Android 运行时依赖，供 JVM 单测直接覆盖）。
 */
object F510sAmapNavVectorLogic {
    // ---- 自绘视觉模块（独立 Gradle 模块）用到的紧凑转发，内部布局细节仍封装在 core-theme ----
    fun formatIntervalProgressText(camera: NavCameraAlertData): String =
        F510sNavWidgetLayout.formatIntervalProgressText(camera)

    fun cameraDisplayDistance(camera: NavCameraAlertData): Int =
        F510sNavWidgetLayout.cameraDisplayDistance(camera)

    fun resolveCameraFullLabel(camera: NavCameraAlertData): String =
        F510sNavWidgetLayout.resolveCameraFullLabel(camera)

    fun resolveSafetyLabel(facilityType: Int): String =
        F510sNavWidgetLayout.resolveSafetyLabel(facilityType)

    // 舞台硬裁剪 [380, 104, 900, 418)
    const val STAGE_LEFT = L31Constants.NAV_STAGE_LEFT.toFloat()       // 380f
    const val STAGE_TOP = L31Constants.NAV_STAGE_TOP.toFloat()         // 104f
    const val STAGE_WIDTH = L31Constants.NAV_STAGE_WIDTH.toFloat()     // 520f
    const val STAGE_HEIGHT = L31Constants.NAV_STAGE_HEIGHT.toFloat()   // 314f
    const val STAGE_RIGHT = STAGE_LEFT + STAGE_WIDTH                   // 900f
    const val STAGE_BOTTOM = STAGE_TOP + STAGE_HEIGHT                  // 418f
    const val STAGE_CX = STAGE_LEFT + STAGE_WIDTH / 2f                 // 640f

    // 内部安全绘制区 [392, 108, 888, 406)，硬留 [380, 406, 900, 418) 12px 底部绝对呼吸带 0 侵入
    const val CONTENT_LEFT = 392f
    const val CONTENT_RIGHT = 888f
    const val SAFE_BOTTOM = 406f
    const val BOTTOM_BREATHING_HEIGHT = STAGE_BOTTOM - SAFE_BOTTOM     // 12f

    // M5 固定纵坐标分区
    const val TBT_TOP = 108f
    const val TBT_BOTTOM = 204f
    const val PERCEPTION_TOP = 210f
    const val PERCEPTION_BOTTOM = 254f
    const val PERCEPTION_CY = 232f
    const val ROAD_LEFT = 392f
    const val ROAD_TOP = 256f
    const val ROAD_RIGHT = 888f
    const val ROAD_BOTTOM = 376f
    const val SITUATION_BOTTOM = ROAD_BOTTOM                           // 兼容旧测试常量引用
    const val FOOTER_TOP = 384f
    const val FOOTER_BOTTOM = 406f
    const val FOOTER_BASELINE = 400f

    // TBT 顶区精确坐标
    const val TURN_ICON_LEFT = 392f
    const val TURN_ICON_TOP = 130f
    const val TURN_ICON_SIZE = 72f
    const val TURN_ICON_CX = 428f
    const val TURN_ICON_CY = 166f
    const val TBT_TEXT_X = 476f
    const val TBT_TEXT_RIGHT = 884f
    const val TBT_TEXT_MAX_WIDTH = TBT_TEXT_RIGHT - TBT_TEXT_X
    const val TBT_DIST_BASELINE = 166f
    const val TBT_DIST_COMPACT_BASELINE = 144f
    const val TBT_ROAD_BASELINE = 198f
    const val TBT_ROAD_COMPACT_BASELINE = 173f
    const val MODE_LABEL_RIGHT = 884f
    const val MODE_LABEL_BASELINE = 121f
    const val NEXT_TURN_LABEL_X = 396f
    const val NEXT_TURN_LABEL_BASELINE = 238f
    const val NEXT_TURN_ICON_CX = 452f
    const val NEXT_TURN_ICON_CY = 232f
    const val NEXT_TURN_ICON_SIZE = 32f
    const val NEXT_TURN_MAX_SEG_REMAIN_M = 500
    const val NEXT_TURN_MAX_NEXT_SEG_REMAIN_M = 300

    // 巡航/待机顶区固定坐标
    const val CRUISE_ROAD_BASELINE = 179f
    const val CRUISE_ROAD_MAX_WIDTH = 480f
    const val CRUISE_ROAD_TEXT_SIZE = 28f

    const val MAX_MANEUVER_POINTS_PER_ROAD = 64
    const val MAX_MANEUVER_ROADS = 24
    const val MAX_TRAIL_POINTS = 24
    const val MAX_TMC_SEGMENTS = 64

    private const val METERS_PER_DEG_LAT = 111_320.0
    private const val MAX_TRAIL_RANGE_METERS = 300.0
    private const val DEG_TO_RAD = Math.PI / 180.0

    /** 无快照时恒回退 STANDBY。 */
    fun effectiveMode(snapshot: ClusterNavSnapshot?): NavMode = snapshot?.mode ?: NavMode.STANDBY

    /** M5 始终采用固定全宽舞台布局，与车道条数无关。 */
    internal fun resolveNavLayout(@Suppress("UNUSED_PARAMETER") lanes: NavLaneData? = null): NavStageLayout =
        NavStageLayout()

    /** 演示 / 模拟角标文案（非演示/模拟返回空串）。 */
    fun resolveModeChipText(snapshot: ClusterNavSnapshot?): String = when {
        snapshot == null -> ""
        snapshot.isDemo -> "本地演示"
        snapshot.isSimulation -> "模拟导航"
        else -> ""
    }

    /** 连接态徽章短文案（正常 READY 不常驻显示，仅异常/连接中按需使用）。 */
    fun resolveConnectionBadgeText(state: NavConnectionState): String = when (state) {
        NavConnectionState.READY -> "READY"
        NavConnectionState.BINDING -> "BINDING"
        NavConnectionState.REGISTERING -> "REGISTER"
        NavConnectionState.BACKOFF -> "BACKOFF"
        NavConnectionState.STOPPED -> "STOPPED"
    }

    /** 格式化距离为 (数值, 单位)。 */
    fun formatDistance(meters: Int): Pair<String, String> {
        if (meters <= 0) return "--" to ""
        return when {
            meters < 1000 -> meters.toString() to "m"
            meters < 10_000 -> String.format(Locale.ROOT, "%.1f", meters / 1000.0) to "km"
            else -> (meters / 1000).toString() to "km"
        }
    }

    /** 格式化距离紧凑单串（如 "350m" / "2.4km"）。 */
    fun formatDistanceCompact(meters: Int): String {
        val (v, u) = formatDistance(meters)
        return if (u.isEmpty()) v else "$v$u"
    }

    /** 格式化剩余时间。 */
    fun formatRemainTime(seconds: Int): String {
        if (seconds <= 0) return "--"
        val totalMin = (seconds - 1) / 60 + 1
        val hours = totalMin / 60
        val mins = totalMin % 60
        return when {
            hours <= 0 -> "${mins}分"
            mins == 0 -> "${hours}时"
            else -> "${hours}时${mins}分"
        }
    }

    /** 格式化方位角为中文方向短标（无效角度返回空串）。 */
    fun formatCardinal(bearingDeg: Float): String {
        if (!bearingDeg.isFinite()) return ""
        val norm = ((bearingDeg % 360f) + 360f) % 360f
        return when (((norm + 22.5f) / 45f).toInt() % 8) {
            0 -> "北"
            1 -> "东北"
            2 -> "东"
            3 -> "东南"
            4 -> "南"
            5 -> "西南"
            6 -> "西"
            else -> "西北"
        }
    }

    /**
     * 全仓唯一高德 9.5 转向 iconId 白名单解析真源（`F510sNavVisualGeometry.knownGlyph` 直接复用）。
     * 仅映射已证实及 `asset-sources-and-gaps.md` 明确列出的图标 ID，任何未知 ID 一律返回 `null` 绝不伪造直行。
     */
    internal fun resolveKnownTurnGlyphById(iconId: Int): NavTurnGlyph? = when (iconId) {
        2 -> NavTurnGlyph.LEFT
        3 -> NavTurnGlyph.RIGHT
        4 -> NavTurnGlyph.SLIGHT_LEFT
        5 -> NavTurnGlyph.SLIGHT_RIGHT
        6 -> NavTurnGlyph.SHARP_LEFT
        7 -> NavTurnGlyph.SHARP_RIGHT
        8 -> NavTurnGlyph.U_TURN_LEFT
        9, 20 -> NavTurnGlyph.STRAIGHT
        10 -> NavTurnGlyph.WAYPOINT
        11, 12, 17, 18 -> NavTurnGlyph.ROUNDABOUT
        14 -> NavTurnGlyph.TOLL_STATION
        15 -> NavTurnGlyph.DESTINATION
        16 -> NavTurnGlyph.TUNNEL
        19 -> NavTurnGlyph.U_TURN_RIGHT
        65 -> NavTurnGlyph.KEEP_LEFT
        66 -> NavTurnGlyph.KEEP_RIGHT
        else -> null
    }

    /** 映射高德转向图标 ID 到标准自绘矢量语义（未命中白名单时按默认兜底策略回退）。 */
    internal fun resolveTurnGlyphById(
        iconId: Int,
        roundAboutNum: Int = 0,
        exitNameInfo: String = "",
    ): NavTurnGlyph = resolveKnownTurnGlyphById(iconId) ?: when {
        roundAboutNum > 0 -> NavTurnGlyph.ROUNDABOUT
        exitNameInfo.isNotBlank() -> NavTurnGlyph.EXIT_RIGHT
        else -> NavTurnGlyph.STRAIGHT
    }

    /** 映射高德引导数据到标准自绘矢量语义。 */
    internal fun resolveTurnGlyph(guide: NavGuideData?): NavTurnGlyph {
        if (guide == null) return NavTurnGlyph.STRAIGHT
        val iconId = if (guide.newTurnIcon > 0) guide.newTurnIcon else guide.turnIcon
        return resolveTurnGlyphById(iconId, guide.roundAboutNum, guide.exitNameInfo)
    }

    /**
     * “随后”转向出现门控：仅当当前剩余距离在 1..500m、下一路段距离在 1..300m、
     * 且 `nextNextTurnIcon` 命中可信转向白名单时返回下一转向图标，否则隐藏。
     */
    internal fun resolveNextTurnGlyph(guide: NavGuideData?): NavTurnGlyph? {
        if (guide == null) return null
        if (guide.segRemainDis !in 1..NEXT_TURN_MAX_SEG_REMAIN_M) return null
        if (guide.nextSegRemainDis !in 1..NEXT_TURN_MAX_NEXT_SEG_REMAIN_M) return null
        return resolveKnownTurnGlyphById(guide.nextNextTurnIcon)
    }

    fun resolveCameraLabel(cameraType: Int): String = NavCameraNotice.byType(cameraType).label

    fun resolveCameraKind(camera: NavCameraAlertData): NavCameraKind = NavCameraNotice.resolve(camera).kind

    /** 映射 TMC 实时路况状态色（克制工业语义色）。 */
    fun resolveTmcColor(status: Int, isDay: Boolean, fallbackColor: Int): Int = when (status) {
        1 -> if (isDay) 0xFF128458.toInt() else 0xFF38BB8C.toInt()
        2 -> if (isDay) 0xFFAD7400.toInt() else 0xFFE5B044.toInt()
        3 -> if (isDay) 0xFFCF2936.toInt() else 0xFFEF5362.toInt()
        4 -> if (isDay) 0xFF881820.toInt() else 0xFF9E252D.toInt()
        else -> fallbackColor
    }

    /** 映射高德 0..25 协议车道图标到多箭头组合掩码；15、21..25 及未知图标返回全 false，绝不回退为直行。 */
    fun resolveLaneArrowMask(icon: Int): LaneArrowMask {
        if (!isKnownLaneIcon(icon)) return LaneArrowMask()
        return when (icon) {
            0, 13 -> LaneArrowMask(straight = true)
            1 -> LaneArrowMask(left = true)
            2 -> LaneArrowMask(straight = true, left = true)
            3 -> LaneArrowMask(right = true)
            4 -> LaneArrowMask(straight = true, right = true)
            5 -> LaneArrowMask(uTurnLeft = true)
            6 -> LaneArrowMask(left = true, right = true)
            7 -> LaneArrowMask(straight = true, left = true, right = true)
            8 -> LaneArrowMask(uTurnRight = true)
            9 -> LaneArrowMask(straight = true, uTurnLeft = true)
            10 -> LaneArrowMask(straight = true, uTurnRight = true)
            11, 14 -> LaneArrowMask(left = true, uTurnLeft = true)
            12 -> LaneArrowMask(right = true, uTurnRight = true)
            16 -> LaneArrowMask(straight = true, left = true, uTurnLeft = true)
            17 -> LaneArrowMask(right = true, uTurnLeft = true)
            18 -> LaneArrowMask(left = true, right = true, uTurnLeft = true)
            19 -> LaneArrowMask(straight = true, right = true, uTurnLeft = true)
            20 -> LaneArrowMask(left = true, uTurnRight = true)
            else -> LaneArrowMask()
        }
    }

    /** 车道特殊类型短徽标（无特殊类型返回空串）。 */
    fun resolveLaneTypeTag(laneType: Int): String = when (laneType) {
        1 -> "公交"
        2 -> "潮汐"
        3 -> "可变"
        4 -> "多乘"
        5 -> "专用"
        6 -> "ETC"
        else -> ""
    }

    /**
     * 规范化 30426 `maneuverVector` 道路坐标至 [0, 1]（等比居中）。
     * - 严格限制道路数量 <= MAX_MANEUVER_ROADS、每条道路点数 <= MAX_MANEUVER_POINTS_PER_ROAD (64)；
     * - 过滤点数 < 2 或退化包围盒，失败返回 null 触发标准矢量图标降级。
     */
    internal fun normalizeManeuverVector(data: NavManeuverVectorData?): NormalizedManeuverSet? {
        if (data == null || data.roads.isEmpty()) return null
        val roadLimit = min(data.roads.size, MAX_MANEUVER_ROADS)
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var validRoadCount = 0

        for (i in 0 until roadLimit) {
            val pts = data.roads[i].vectorPoints
            val pairCount = min(pts.size / 2, MAX_MANEUVER_POINTS_PER_ROAD)
            if (pairCount < 2) continue
            validRoadCount++
            for (p in 0 until pairCount) {
                val vx = pts[p * 2].toFloat()
                val vy = pts[p * 2 + 1].toFloat()
                if (!vx.isFinite() || !vy.isFinite()) return null
                if (vx < minX) minX = vx
                if (vx > maxX) maxX = vx
                if (vy < minY) minY = vy
                if (vy > maxY) maxY = vy
            }
        }
        if (validRoadCount == 0) return null
        val spanX = maxX - minX
        val spanY = maxY - minY
        val span = max(spanX, spanY)
        if (!span.isFinite() || span < 1e-3f) return null

        val offsetX = (span - spanX) * 0.5f
        val offsetY = (span - spanY) * 0.5f
        val normalized = ArrayList<NormalizedManeuverRoad>(validRoadCount)
        for (i in 0 until roadLimit) {
            val road: NavManeuverRoad = data.roads[i]
            val pts = road.vectorPoints
            val pairCount = min(pts.size / 2, MAX_MANEUVER_POINTS_PER_ROAD)
            if (pairCount < 2) continue
            val coords = FloatArray(pairCount * 2)
            for (p in 0 until pairCount) {
                coords[p * 2] = ((pts[p * 2].toFloat() - minX + offsetX) / span).coerceIn(0f, 1f)
                coords[p * 2 + 1] = ((pts[p * 2 + 1].toFloat() - minY + offsetY) / span).coerceIn(0f, 1f)
            }
            normalized.add(
                NormalizedManeuverRoad(
                    // 未标主路时，不能把所有支路都当作与当前转向相冲突的主路。
                    isMain = road.roadUsage != 0,
                    pointCount = pairCount,
                    coords = coords,
                ),
            )
        }
        if (normalized.isEmpty()) return null
        return NormalizedManeuverSet(
            contentHash = data.contentHash,
            routeEpoch = data.routeEpoch,
            roadCount = data.roads.size,
            roads = normalized,
        )
    }

    /**
     * 计算 TMC 路况分段比例（0f=起点 → 1f=终点）。
     * 优先使用 item.percent；若全无效则按 item.distance 归一化。
     */
    internal fun computeTmcSegments(tmc: NavTmcData?): List<TmcSegmentSpan> {
        if (tmc == null || !tmc.enabled || tmc.items.isEmpty()) return emptyList()
        val count = min(tmc.items.size, MAX_TMC_SEGMENTS)
        var pctSum = 0f
        var distSum = 0L
        for (i in 0 until count) {
            val item = tmc.items[i]
            if (item.percent.isFinite() && item.percent > 0f) pctSum += item.percent
            if (item.distance > 0) distSum += item.distance.toLong()
        }
        val usePercent = pctSum > 0.001f
        val denom = when {
            usePercent -> pctSum
            distSum > 0L -> distSum.toFloat()
            else -> return emptyList()
        }
        val result = ArrayList<TmcSegmentSpan>(count)
        var cursor = 0f
        for (i in 0 until count) {
            val item = tmc.items[i]
            val weight = if (usePercent) {
                if (item.percent.isFinite() && item.percent > 0f) item.percent else 0f
            } else {
                item.distance.coerceAtLeast(0).toFloat()
            }
            if (weight <= 0f) continue
            val next = if (i == count - 1) 1f else (cursor + weight / denom).coerceIn(cursor, 1f)
            if (next - cursor > 0.0005f) {
                result.add(TmcSegmentSpan(item.status, cursor, next))
                cursor = next
            }
            if (cursor >= 1f) break
        }
        return result
    }

    /** 计算 TMC 当前已行驶比例游标 [0f, 1f]；无总距离时返回 null。 */
    fun computeTmcProgressFrac(tmc: NavTmcData?): Float? {
        if (tmc == null || !tmc.enabled || tmc.totalDistance <= 0) return null
        val passed = (tmc.totalDistance - tmc.remainDistance.coerceAtLeast(0)).coerceIn(0, tmc.totalDistance)
        return (passed.toFloat() / tmc.totalDistance.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 将 GPS 历史尾迹投影至自车为原点、车头朝上 (-y) 的局部坐标系，写入预分配数组以保证单帧零 GC。
     * @return 有效投影点数（0..MAX_TRAIL_POINTS）；过滤 NaN/Inf 和超范围跳点。
     */
    fun projectTrailHeadUp(
        location: NavLocationData?,
        outXs: FloatArray,
        outYs: FloatArray,
        maxPoints: Int = MAX_TRAIL_POINTS,
    ): Int {
        if (location == null || !location.valid || location.trail.isEmpty()) return 0
        val lat0 = location.lat
        val lon0 = location.lon
        val bearing = location.bearingDeg
        if (!lat0.isFinite() || !lon0.isFinite() || !bearing.isFinite()) return 0
        val cap = min(min(maxPoints, outXs.size), outYs.size)
        if (cap <= 0) return 0

        val cosLat = cos(lat0 * DEG_TO_RAD)
        val metersPerDegLon = METERS_PER_DEG_LAT * if (abs(cosLat) < 0.05) 0.05 else cosLat
        val rad = bearing * DEG_TO_RAD
        val sinB = sin(rad)
        val cosB = cos(rad)

        val trail = location.trail
        val startIdx = (trail.size - cap).coerceAtLeast(0)
        var written = 0
        for (i in startIdx until trail.size) {
            val pt = trail[i]
            if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
            val eastM = (pt.lon - lon0) * metersPerDegLon
            val northM = (pt.lat - lat0) * METERS_PER_DEG_LAT
            if (eastM * eastM + northM * northM > MAX_TRAIL_RANGE_METERS * MAX_TRAIL_RANGE_METERS) continue
            val rightM = eastM * cosB - northM * sinB
            val forwardM = eastM * sinB + northM * cosB
            outXs[written] = (rightM / MAX_TRAIL_RANGE_METERS).toFloat().coerceIn(-1f, 1f)
            outYs[written] = (-forwardM / MAX_TRAIL_RANGE_METERS).toFloat().coerceIn(-1f, 1f)
            written++
        }
        return written
    }

    /** 校验红绿灯秒数是否应展示（严格依赖 effectiveLightRemainingSec > 0，归零隐藏不猜灯色）。 */
    fun resolveVisibleTrafficLightSec(snapshot: ClusterNavSnapshot?, nowElapsedMs: Long): Int {
        if (snapshot == null) return 0
        return snapshot.effectiveLightRemainingSec(nowElapsedMs).coerceAtLeast(0)
    }

    /** 判断红绿灯当前是否为红灯语义（仅在 redCountDownSec > 0 时判定红，否则绿，不猜测切换）。 */
    fun isTrafficLightRed(snapshot: ClusterNavSnapshot?): Boolean {
        val light = snapshot?.trafficLight ?: return false
        return light.redCountDownSec > 0
    }

    /**
     * 渲染层单灯信号四态裁决（统一使用 `light.isExpiredAt(nowElapsedMs)`，即 `expiresAt <= 0 || now >= expiresAt` 过期）：
     * - status == 0 返回 NONE；
     * - status == 3（黄灯）明确返回 YELLOW，绝不借用残留红/绿倒计时误判为 RED/GREEN；
     * - status == 1/4 仅在红灯有效秒数 > 0 时返回 RED；status == 2 仅在绿灯有效秒数 > 0 时返回 GREEN；
     * - 未知 status 仅单侧唯一正倒计时兼容。
     */
    internal fun resolveTrafficLightPhase(light: NavTrafficLightData?, nowElapsedMs: Long): NavSignalPhase {
        if (light == null || light.isExpiredAt(nowElapsedMs)) return NavSignalPhase.NONE
        return resolvePhaseForFields(
            status = light.status,
            redSec = remainingTrafficLightSec(light.redCountDownSec, light.anchorElapsedMs, nowElapsedMs),
            greenSec = remainingTrafficLightSec(light.greenLastSec, light.anchorElapsedMs, nowElapsedMs),
        )
    }

    /** 按已裁决灯色解析可展示倒计时秒数；黄灯无独立可信倒计时字段时返回 0，绝不借用红/绿残留值。 */
    internal fun resolveTrafficLightDisplaySec(
        light: NavTrafficLightData?,
        phase: NavSignalPhase,
        nowElapsedMs: Long,
    ): Int {
        if (light == null || light.isExpiredAt(nowElapsedMs)) return 0
        return when (phase) {
            NavSignalPhase.RED -> remainingTrafficLightSec(light.redCountDownSec, light.anchorElapsedMs, nowElapsedMs)
            NavSignalPhase.GREEN -> remainingTrafficLightSec(light.greenLastSec, light.anchorElapsedMs, nowElapsedMs)
            NavSignalPhase.YELLOW, NavSignalPhase.NONE -> 0
        }
    }

    /**
     * 80189 多灯逐项独立计时，按可信方向选出唯一展示项：
     * - 过期返回 false；
     * - 导航态且 `guidance.trusted` 且非掉头时推导期望方向（1=左 / 2=直行 / 3=右），同向无冲突匹配则 `directionTrusted=true, showDirection=false`；
     * - 不可信/掉头/无本向匹配：仅接受唯一有效方向并附带箭头。巡航灯组由 [NavCruiseLights] 逐向裁决。
     * - 同向灯色冲突或多异向活跃灯无法唯一裁决时返回 false，绝不按首项误导放行；
     * - 黄灯 `status == 3` 放行展示（`phase=YELLOW, remainingSec=0, waitRound=0`）。
     */
    fun resolveDisplayTrafficLight(
        light: NavTrafficLightData?,
        guidance: NavVisualGuidance?,
        mode: NavMode,
        nowElapsedMs: Long,
        out: NavDisplayLight,
    ): Boolean {
        out.reset()
        if (light == null || light.isExpiredAt(nowElapsedMs)) return false
        if (mode == NavMode.STANDBY) return false

        val expectedDir = resolveExpectedLightDir(mode, guidance)
        val items = light.items
        if (items.isNotEmpty()) {
            // 1. 导航态可信方向：优先精准匹配 expectedDir，同向灯色冲突直接拒绝
            if (expectedDir in 1..4) {
                val matched = pickDirWithoutConflict(light, items, expectedDir, nowElapsedMs, out, mode)
                if (matched < 0) return false
                if (matched > 0) {
                    out.directionTrusted = true
                    out.showDirection = false
                    return true
                }
            }

            // 2. 单灯显示区域无法表达多个异向灯：改为「本向优先唯一裁决 + 明确显示转向箭头」，
            //    替代原整组 return false（原逻辑在导航态 expectedDir 不可信且多向活跃时造成仪表黑窗/丢灯）。
            //    优先级：直行(2) > 左转(1) > 右转(3) > 其它(4)；同向灯色冲突时顺延下一方向。
            val activeDirs = LinkedHashSet<Int>()
            for (i in 0 until items.size) {
                val item = items[i]
                if (item.dir !in 1..4) continue
                if (resolveItemPhase(light, item, nowElapsedMs, mode) != NavSignalPhase.NONE) {
                    activeDirs.add(item.dir)
                }
            }
            if (activeDirs.isEmpty()) return false
            val orderedDirs = activeDirs.sortedWith(compareBy<Int> { dir ->
                when (dir) { 2 -> 0; 1 -> 1; 3 -> 2; else -> 3 }
            })
            for (dir in orderedDirs) {
                if (pickDirWithoutConflict(light, items, dir, nowElapsedMs, out, mode) > 0) {
                    out.directionTrusted = false
                    out.showDirection = true
                    return true
                }
            }
            return false
        }

        // 单灯兼容路径（items 为空）
        val untimed = mode == NavMode.CRUISE && light.dir in 1..4 && light.isUntimedGreenActive(nowElapsedMs)
        val phase = if (untimed) NavSignalPhase.GREEN else resolveTrafficLightPhase(light, nowElapsedMs)
        if (phase == NavSignalPhase.NONE) return false
        val sec = resolveTrafficLightDisplaySec(light, phase, nowElapsedMs)
        if (!untimed && phase != NavSignalPhase.YELLOW && sec <= 0) return false

        out.phase = phase
        out.remainingSec = sec
        out.waitRound = if (phase == NavSignalPhase.RED) light.waitRound.coerceAtLeast(0) else 0
        out.dir = light.dir
        if (light.dir in 1..4) {
            if (expectedDir in 1..4 && light.dir == expectedDir) {
                out.directionTrusted = true
                out.showDirection = false
            } else {
                out.directionTrusted = false
                out.showDirection = true
            }
        } else {
            out.directionTrusted = false
            out.showDirection = false
        }
        return true
    }

    /**
     * 在多灯组中查找指定 [targetDir] 的活跃项并校验同向灯色一致性。
     * @return `1` 找到且无冲突（已写入 [out]）；`0` 该方向无活跃项；`-1` 同向存在灯色冲突（已重置 [out]）。
     */
    internal fun pickDirWithoutConflict(
        light: NavTrafficLightData,
        items: List<NavTrafficLightItem>,
        targetDir: Int,
        nowElapsedMs: Long,
        out: NavDisplayLight,
        mode: NavMode,
    ): Int {
        var foundPhase = NavSignalPhase.NONE
        var chosenSec = 0
        var chosenWaitRound = 0
        for (i in 0 until items.size) {
            val item = items[i]
            if (item.dir != targetDir) continue
            val phase = resolveItemPhase(light, item, nowElapsedMs, mode)
            if (phase == NavSignalPhase.NONE) continue
            val sec = if (phase == NavSignalPhase.YELLOW) 0 else light.itemRemainingSec(item, nowElapsedMs)
            if (foundPhase == NavSignalPhase.NONE) {
                foundPhase = phase
                chosenSec = sec
                chosenWaitRound = if (phase == NavSignalPhase.RED) item.waitRound.coerceAtLeast(0) else 0
            } else if (foundPhase != phase) {
                out.reset()
                return -1
            } else if (phase == NavSignalPhase.GREEN && chosenSec == 0) {
                // 同向同色优先保留真实读秒。
                chosenSec = sec
            }
        }
        if (foundPhase == NavSignalPhase.NONE) return 0
        out.phase = foundPhase
        out.remainingSec = chosenSec
        out.waitRound = chosenWaitRound
        out.dir = targetDir
        return 1
    }

    private fun resolveExpectedLightDir(mode: NavMode, guidance: NavVisualGuidance?): Int {
        if (mode != NavMode.NAVIGATING || guidance == null || !guidance.trusted) return 0
        return when (guidance.glyph) {
            NavTurnGlyph.STRAIGHT, NavTurnGlyph.KEEP_LEFT, NavTurnGlyph.KEEP_RIGHT -> 2
            NavTurnGlyph.LEFT, NavTurnGlyph.SLIGHT_LEFT, NavTurnGlyph.SHARP_LEFT, NavTurnGlyph.EXIT_LEFT -> 1
            NavTurnGlyph.RIGHT, NavTurnGlyph.SLIGHT_RIGHT, NavTurnGlyph.SHARP_RIGHT, NavTurnGlyph.EXIT_RIGHT -> 3
            // 掉头、环岛、到达、设施等绝不借用左/右转灯冒充本向放行
            else -> 0
        }
    }

    private fun resolveItemPhase(
        light: NavTrafficLightData,
        item: NavTrafficLightItem,
        nowElapsedMs: Long,
        mode: NavMode,
    ): NavSignalPhase {
        if (mode == NavMode.CRUISE && item.dir in 1..4 && light.isUntimedGreenActive(nowElapsedMs, item)) {
            return NavSignalPhase.GREEN
        }
        if (item.status == 0) return NavSignalPhase.NONE
        if (item.status == 3) return NavSignalPhase.YELLOW
        val sec = light.itemRemainingSec(item, nowElapsedMs)
        if (sec <= 0) return NavSignalPhase.NONE
        return when (item.status) {
            1, 4 -> NavSignalPhase.RED
            2 -> NavSignalPhase.GREEN
            else -> when {
                item.redCountDownSec > 0 && item.greenLastSec <= 0 -> NavSignalPhase.RED
                item.greenLastSec > 0 && item.redCountDownSec <= 0 -> NavSignalPhase.GREEN
                else -> NavSignalPhase.NONE
            }
        }
    }

    private fun resolvePhaseForFields(status: Int, redSec: Int, greenSec: Int): NavSignalPhase = when (status) {
        0 -> NavSignalPhase.NONE
        1, 4 -> if (redSec > 0) NavSignalPhase.RED else NavSignalPhase.NONE
        2 -> if (greenSec > 0) NavSignalPhase.GREEN else NavSignalPhase.NONE
        3 -> NavSignalPhase.YELLOW
        else -> when {
            redSec > 0 && greenSec == 0 -> NavSignalPhase.RED
            greenSec > 0 && redSec == 0 -> NavSignalPhase.GREEN
            else -> NavSignalPhase.NONE
        }
    }

    private fun remainingTrafficLightSec(baseSec: Int, anchorElapsedMs: Long, nowElapsedMs: Long): Int {
        if (baseSec <= 0) return 0
        val elapsedSec = (nowElapsedMs - anchorElapsedMs).coerceAtLeast(0L) / 1000L
        return (baseSec.toLong() - elapsedSec).coerceAtLeast(0L).toInt()
    }
}

/**
 * 2.5D 路面运动状态机的帧级重置与推进控制器（纯 Kotlin、零 Android 依赖，由 F510sAmapNavVectorRenderer 独占持有）。
 */
internal class NavRoadMotionController {
    val motion: NavRoadMotion = NavRoadMotion()

    private var initialized: Boolean = false
    private var lastSourceEpoch: Long = 0L
    private var lastRouteEpoch: Long = 0L
    private var lastIsSimulation: Boolean = false
    private var lastMode: NavMode = NavMode.STANDBY
    private var lastResetToken: Long = 0L

    fun reset(nowMs: Long = -1L) {
        initialized = false
        lastSourceEpoch = 0L
        lastRouteEpoch = 0L
        lastIsSimulation = false
        lastMode = NavMode.STANDBY
        lastResetToken = 0L
        motion.reset(nowMs)
    }

    fun update(
        snap: ClusterNavSnapshot,
        mode: NavMode,
        @Suppress("UNUSED_PARAMETER") guidance: NavVisualGuidance?,
        nowElapsedMs: Long,
        vehicleState: StandardVehicleState?,
        navRoadAdvance: Boolean,
        navRoadFrozenPhase: Float?,
        navRoadResetToken: Long,
        allowNavRoadSimSpeed: Boolean = false,
        allowNavRoadOfflineFallback: Boolean = false,
    ): NavRoadMotion {
        if (!initialized) {
            initialized = true
            lastSourceEpoch = snap.sourceEpoch
            lastRouteEpoch = snap.routeEpoch
            lastIsSimulation = snap.isSimulation
            lastMode = mode
            lastResetToken = navRoadResetToken
            motion.reset(nowElapsedMs)
        } else if (
            snap.sourceEpoch != lastSourceEpoch ||
            snap.routeEpoch != lastRouteEpoch ||
            snap.isSimulation != lastIsSimulation ||
            mode != lastMode ||
            navRoadResetToken != lastResetToken
        ) {
            lastSourceEpoch = snap.sourceEpoch
            lastRouteEpoch = snap.routeEpoch
            lastIsSimulation = snap.isSimulation
            lastMode = mode
            lastResetToken = navRoadResetToken
            motion.reset(nowElapsedMs)
        }

        if (mode == NavMode.STANDBY) {
            return motion
        }

        // 冻结、实时与停车都只有虚线相位，没有路形过渡或掉头支路。
        if (navRoadFrozenPhase != null) {
            motion.setFrozen(phase = navRoadFrozenPhase, bend = 0f, uTurnSide = 0)
            return motion
        }
        val speedKmh = resolveAuthoritativeSpeedKmh(
            snap = snap,
            vehicleState = vehicleState,
            allowSimSpeed = allowNavRoadSimSpeed,
            allowOfflineFallback = allowNavRoadOfflineFallback,
        )
        if (navRoadAdvance || (speedKmh <= 0f && motion.mode == NavRoadMotionMode.RUNNING)) {
            motion.advance(
                nowMs = nowElapsedMs,
                speedKmh = speedKmh,
                targetBend = 0f,
                targetUTurnSide = 0,
                rolling = speedKmh > 0f,
            )
        }
        return motion
    }

    companion object {
        internal const val OFFLINE_NAV_FALLBACK_SPEED_KMH = 36f

        internal fun resolveAuthoritativeSpeedKmh(
            snap: ClusterNavSnapshot,
            vehicleState: StandardVehicleState?,
            allowSimSpeed: Boolean = false,
            allowOfflineFallback: Boolean = false,
        ): Float {
            if (snap.mode == NavMode.STANDBY) return 0f
            val locSpeed = snap.location?.speedKmh?.takeIf { it.isFinite() && it > 0f } ?: 0f
            val gearUpper = vehicleState?.gear?.uppercase(Locale.ROOT)
            val gearValid = vehicleState?.gearValid == true
            if (allowOfflineFallback) {
                if (vehicleState != null && gearValid && gearUpper == "D" && vehicleState.speedKmh > 0) {
                    return vehicleState.speedKmh.toFloat()
                }
                if (locSpeed > 0f) return locSpeed
                if (snap.mode == NavMode.NAVIGATING) return OFFLINE_NAV_FALLBACK_SPEED_KMH
                return 0f
            }
            if (vehicleState != null && gearValid) {
                if (gearUpper == "P" || gearUpper == "R" || gearUpper == "N") return 0f
                if (gearUpper == "D" && vehicleState.speedKmh > 0) {
                    return vehicleState.speedKmh.toFloat()
                }
            }
            if ((allowSimSpeed && snap.isSimulation) || snap.isDemo) {
                if (locSpeed > 0f) return locSpeed
            }
            return 0f
        }
    }
}

/**
 * M5 主渲染编排器：
 * - 舞台止于 y=418，官方导航底栏止于 y=412，独立组件仍止于 y=406。
 * - 主指令与信号灯 + 随后、限速与事件 + 全宽 496px 道路与居中车模 + 单行底栏。
 */
internal class F510sAmapNavVectorRenderer(showRoadMessages: Boolean = false) {
    private companion object {
        const val FULLBLEED_WIDTH = 1280f
        const val FULLBLEED_HEIGHT = 480f
        const val FULLBLEED_SCALE = 3f
        // 视口底边 = 路面底 ROAD_BOTTOM(376)；高 = 480 / 3；左右以舞台中线 640 居中。
        val FULLBLEED_VIEW_TOP = F510sAmapNavVectorLogic.ROAD_BOTTOM - FULLBLEED_HEIGHT / FULLBLEED_SCALE
        val FULLBLEED_VIEW_LEFT = F510sAmapNavVectorLogic.STAGE_CX - (FULLBLEED_WIDTH / FULLBLEED_SCALE) / 2f
    }

    private val logic = F510sAmapNavVectorLogic
    private val style = F510sNavVisualStyle()
    private val assets = F510sNavVectorAssets(style)
    private val road = F510sNavRoadCanvas(style, assets)
    // 内置导航、编辑器全景和智驾道路共用原车消息及避让。单项导航控件仍可独立组合。
    private val messages = if (showRoadMessages) NavRoadMessageCanvas() else null
    private val assistRoad = if (showRoadMessages) NavAssistRoadCanvas() else null
    private val visualFrame = ThemeVisualFrame()
    private val footer = if (showRoadMessages) NavFooterLayout.OFFICIAL else NavFooterLayout.STANDARD
    private val widgets = F510sNavWidgets(style, assets, footer)
    private var officialFooter: F510sNavWidgets? = null
    private val motionController = NavRoadMotionController()
    private val laneLayout = NavLaneLayout()
    // Different editable nodes can be clipped, hidden, moved or reordered. The first
    // visible one prepares the frame, and all subsequent layers reuse the same plan.
    private var layerState: StandardVehicleState? = null
    private var layerSnapshot = ClusterNavSnapshot.EMPTY
    private var layerTime = 0L
    private var layerAssist = NavAssistDisplay.NONE
    private var layerMessageBottom = ROAD_TOP
    private var layerAdvance = false
    private var layerSim = false
    private var layerFallback = false
    private val displayLight = NavDisplayLight()
    private val cruiseLights = NavCruiseLights()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val headingMark = Path().apply {
        moveTo(394f, 116f)
        lineTo(410f, 109f)
        lineTo(404f, 125f)
        lineTo(402f, 118f)
        close()
    }
    private val compassTicks = Path().apply {
        for (i in -6..6) {
            val rad = i * Math.PI / 18.0
            val dx = sin(rad).toFloat()
            val dy = -cos(rad).toFloat()
            moveTo(dx * 76f, dy * 76f)
            lineTo(dx * 82f, dy * 82f)
        }
    }

    private val directions = NavDirectionResolver()
    private var lastDistance = Int.MIN_VALUE
    private var distance = logic.formatDistance(0)

    /** Preserve the stationary timestamp used for the first rolling dash step. */
    internal fun holdRoad(nowMs: Long) {
        motionController.motion.advance(nowMs, 0f, 0f, 0, rolling = false)
    }

    fun resetMotionState() {
        layerState = null
        layerSnapshot = ClusterNavSnapshot.EMPTY
        motionController.reset()
        laneLayout.reset()
        displayLight.reset()
    }

    fun clearCache() {
        directions.clear()
        lastDistance = Int.MIN_VALUE
        resetMotionState()
        assets.clearCache()
        road.clearCache()
        widgets.clearCache()
        officialFooter?.clearCache()
        officialFooter = null
        style.clearCache()
    }

    /** 自定义组件和整屏导航共用色板、转向裁决及红绿灯方向匹配。 */
    fun prepareWidgets(
        palette: L31AuroraWingPalette, driveMode: String, layout: NavFooterLayout = NavFooterLayout.STANDARD,
    ): F510sNavWidgets {
        style.prepare(palette, driveMode)
        if (layout != NavFooterLayout.OFFICIAL || footer == layout) return widgets
        return officialFooter ?: F510sNavWidgets(style, assets, layout).also { officialFooter = it }
    }

    fun drawTurnPanel(canvas: Canvas, snap: ClusterNavSnapshot, nowElapsedMs: Long, part: String = "") {
        if (snap.mode != NavMode.NAVIGATING || snap.guide == null) return
        val resolved = guidance(snap, nowElapsedMs)
        if (part == NavigationPart.NEXT_TURN) drawNextTurn(canvas, snap.guide, resolved.glyph)
        else drawTurnHeader(canvas, snap, resolved, hasLight = part == NavigationPart.COMPACT_TURN)
    }

    private var lastLightRenderLogMs = 0L

    private fun logLightRender(msg: String, nowElapsedMs: Long) {
        // 1s 节流，消除「数据层通过但画面无灯」的校验盲区，避免 60fps 刷屏
        if (nowElapsedMs - lastLightRenderLogMs >= 1_000L) {
            lastLightRenderLogMs = nowElapsedMs
            Log.d("ClusterNavLightRender", msg)
        }
    }

    fun drawLightPanel(canvas: Canvas, snap: ClusterNavSnapshot, nowElapsedMs: Long, part: String = "") {
        if (snap.mode == NavMode.CRUISE) {
            val count = cruiseLights.resolve(snap.trafficLight, nowElapsedMs)
            logLightRender("mode=CRUISE count=$count items=${snap.trafficLight?.items?.size ?: 0} " +
                "status=${snap.trafficLight?.status ?: -1} part=$part", nowElapsedMs)
            if (count > 0) widgets.drawCruiseSignals(canvas, cruiseLights, count,
                compact = part != NavigationPart.CRUISE_LIGHTS && part != NavigationPart.CRUISE_LIGHTS_ONLY,
                hasRoad = part != NavigationPart.CRUISE_LIGHTS_ONLY)
            return
        }
        val visual = if (snap.mode == NavMode.NAVIGATING) guidance(snap, nowElapsedMs) else null
        val shown = logic.resolveDisplayTrafficLight(snap.trafficLight, visual, snap.mode, nowElapsedMs, displayLight)
        logLightRender("mode=${snap.mode} shown=$shown dir=${displayLight.dir} phase=${displayLight.phase} " +
            "items=${snap.trafficLight?.items?.size ?: 0} status=${snap.trafficLight?.status ?: -1}", nowElapsedMs)
        if (shown) {
            widgets.drawSignal(canvas, displayLight)
        }
    }

    private fun drawLayer(canvas: Canvas, layer: RoadLayer, params: ThemeVisualParams, roadCar: Bitmap?) {
        if (layer.assist) {
            if (layerAssist.hasRoadGraphics) assistRoad?.draw(canvas, style.p.m5, layerAssist,
                layerMessageBottom, if (laneLayout.hasProtocolData) road else null, layerTime, layer)
        } else {
            road.draw(canvas, laneLayout, motionController.motion, params, layer, roadCar)
        }
    }

    fun render(
        canvas: Canvas,
        snapshot: ClusterNavSnapshot?,
        palette: L31AuroraWingPalette,
        driveMode: String,
        nowElapsedMs: Long,
        vehicleState: StandardVehicleState? = null,
        navRoadAdvance: Boolean = false,
        navRoadFrozenPhase: Float? = null,
        navRoadResetToken: Long = 0L,
        allowNavRoadSimSpeed: Boolean = false,
        allowNavRoadOfflineFallback: Boolean = false,
        roadOnly: Boolean = false,
        fullBleed: Boolean = false,
        visualKey: String = "",
        visualParams: ThemeVisualParams = ThemeVisualParams.EMPTY,
        inlineRoadMessages: Boolean = true,
        standbySurface: Boolean = false,
        roadLayer: RoadLayer? = null,
        roadCar: Bitmap? = null,
    ) {
        val saved = canvas.save()
        try {
            if (fullBleed) {
                // 1280×480 全幅：取景 520×314 舞台的下部窗口（宽 426.67 / 高 160，底边贴路面底 376），
                // 等比 ×3 放大铺满整屏 —— 无拉伸变形，路面左右延伸到屏边、底边落到屏底 480。
                canvas.clipRect(0f, 0f, FULLBLEED_WIDTH, FULLBLEED_HEIGHT)
            } else {
                // 画布、底栏和局部刷新共用同一底边，避免下移后的文字被裁切或残留。
                canvas.clipRect(logic.STAGE_LEFT, logic.STAGE_TOP, logic.STAGE_RIGHT, logic.STAGE_BOTTOM)
                canvas.clipRect(logic.STAGE_LEFT, logic.STAGE_TOP, logic.STAGE_RIGHT, footer.bottom)
            }
            val snap = snapshot ?: ClusterNavSnapshot.EMPTY
            // Layered widgets share a renderer only within their own source (navigation
            // or vehicle). Widget colours and transforms intentionally remain per leaf.
            val part = roadLayer?.takeIf { roadOnly && !fullBleed && !standbySurface && vehicleState != null }
            if (part != null && vehicleState === layerState && snap === layerSnapshot &&
                layerTime == nowElapsedMs && layerAdvance == navRoadAdvance &&
                layerSim == allowNavRoadSimSpeed && layerFallback == allowNavRoadOfflineFallback) {
                style.prepare(palette, driveMode)
                drawLayer(canvas, part, visualParams, roadCar)
                return
            }
            layerState = null
            val notice = messages?.takeIf { vehicleState != null && !fullBleed }
            val assist = if (notice != null && vehicleState != null)
                NavAssistDisplay.resolve(vehicleState) else NavAssistDisplay.NONE
            var messageBottom = logic.ROAD_TOP
            var roadWithLanes: F510sNavRoadCanvas? = null
            val stage = canvas.save()
            try {
                style.prepare(palette, driveMode)
                assets.prepareEgoCar(vehicleState)
                // 环境光由共享壳体全屏烘焙。这里仅绘制前景，不在裁剪边界叠加光场。
                val mode = logic.effectiveMode(snap)
                val visual = if (mode == NavMode.NAVIGATING) guidance(snap, nowElapsedMs) else null
                laneLayout.updateFrom(snap, nowElapsedMs)
                val motion = motionController.update(
                    snap, mode, visual, nowElapsedMs, vehicleState,
                    navRoadAdvance, navRoadFrozenPhase, navRoadResetToken,
                    allowNavRoadSimSpeed = allowNavRoadSimSpeed,
                    allowNavRoadOfflineFallback = allowNavRoadOfflineFallback,
                )
                if (fullBleed) {
                    // 1280×480 全幅自绘：按主题布局的 visual key 走注册表，渲染实现独立成模块。
                    val visualImpl = ThemeVisualRegistry.find(visualKey)
                    if (visualImpl != null) {
                        visualFrame.apply {
                            this.width = FULLBLEED_WIDTH
                            this.height = FULLBLEED_HEIGHT
                            this.dark = !this@F510sAmapNavVectorRenderer.style.p.isDay
                            this.snapshot = snap
                            this.mode = mode
                            this.visual = visual
                            this.lanes = laneLayout
                            this.motion = motion
                            this.nowMs = nowElapsedMs
                            this.style = this@F510sAmapNavVectorRenderer.style
                            this.assets = this@F510sAmapNavVectorRenderer.assets
                            this.displayLight = this@F510sAmapNavVectorRenderer.displayLight
                            this.params = visualParams
                        }
                        visualImpl.draw(canvas, visualFrame)
                    }
                    return
                }
                if (notice != null && vehicleState != null) {
                    messageBottom = notice.prepare(vehicleState, laneLayout.hasProtocolData, assist)
                }
                if (!roadOnly) drawModeLabel(canvas, logic.resolveModeChipText(snap))
                if (mode == NavMode.STANDBY && (!roadOnly || standbySurface)) {
                    displayLight.reset()
                    drawStandby(canvas, snap, showConnectionHint = !standbySurface)
                } else {
                    if (mode == NavMode.STANDBY) {
                        // 单独的智驾道路无需高德。没有引导时只按真实 D 挡车速滚动，不推断导航状态。
                        if (notice == null || vehicleState == null) return
                        val speed = if (vehicleState.gearValid && vehicleState.gear == "D")
                            vehicleState.speedKmh.coerceAtLeast(0).toFloat() else 0f
                        if (navRoadAdvance || speed == 0f) {
                            motion.advance(nowElapsedMs, speed, 0f, 0, rolling = speed > 0f)
                        }
                    }
                    road.prepare(laneLayout, messageBottom)
                    if (part != null) {
                        layerState = vehicleState
                        layerSnapshot = snap
                        layerTime = nowElapsedMs
                        layerAdvance = navRoadAdvance
                        layerSim = allowNavRoadSimSpeed
                        layerFallback = allowNavRoadOfflineFallback
                        layerAssist = assist
                        layerMessageBottom = messageBottom
                        drawLayer(canvas, part, visualParams, roadCar)
                        return
                    }
                    road.draw(canvas, laneLayout, motion, visualParams)
                    if (laneLayout.hasProtocolData) roadWithLanes = road
                    if (!roadOnly) {
                        if (visual != null) {
                            val hasLight = logic.resolveDisplayTrafficLight(snap.trafficLight, visual, mode, nowElapsedMs, displayLight)
                            drawTurnHeader(canvas, snap, visual, hasLight)
                            widgets.drawFooter(canvas, snap, nowElapsedMs)
                            if (hasLight) widgets.drawSignal(canvas, displayLight)
                        } else {
                            drawCruise(canvas, snap, nowElapsedMs)
                        }
                        val limit = snap.guide?.limitedSpeed ?: 0
                        if (limit > 0) widgets.drawLimit(canvas, limit)
                        widgets.drawEvent(canvas, snap.safetyAlert, snap.camera, nowElapsedMs)
                    }
                }
            } catch (_: Exception) {
                canvas.restoreToCount(stage)
                paint.style = Paint.Style.FILL
                paint.color = palette.m5.chip
                // 高德数据异常也要保留独立的原车提示，不能沿用上一帧。
                roadWithLanes = null
                if (notice != null && vehicleState != null) {
                    messageBottom = notice.prepare(vehicleState, lanes = false, assist = assist)
                }
                rect.set(464f, 172f, 816f, 232f)
                canvas.drawRoundRect(rect, 30f, 30f, paint)
                canvas.drawText("导航数据暂不可用", 640f, 208f, style.text(18f, palette.m5.ink, true, Paint.Align.CENTER))
            }
            // 原车信号独立于导航，待机、巡航及导航连接中断时也必须保留。
            if (assist.hasRoadGraphics) {
                assistRoad?.draw(canvas, palette.m5, assist, messageBottom, roadWithLanes, nowElapsedMs)
            }
            // 分离提示层时仍调用 prepare，车道箭头、前车目标和车模继续给原车信息让位。
            if (inlineRoadMessages) notice?.draw(canvas, palette.m5)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    /** 待机与巡航、导航共享同一车模姿态。高德连接就绪时隐藏连接提示。 */
    private fun drawStandby(canvas: Canvas, snap: ClusterNavSnapshot, showConnectionHint: Boolean) {
        val p = style.p.m5
        val saved = canvas.save()
        try {
            canvas.translate(logic.STAGE_CX, 260f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = L31AuroraWingPalette.withAlpha(p.mute, 0.46f)
            rect.set(-76f, -76f, 76f, 76f)
            canvas.drawArc(rect, 210f, 120f, false, paint)
            paint.color = p.mute
            paint.strokeWidth = 0.8f
            canvas.drawPath(compassTicks, paint)
        } finally {
            canvas.restoreToCount(saved)
        }

        assets.drawOemEgoCar(
            canvas,
            NavCarPose.CX,
            NavCarPose.GROUND_Y,
            NavCarPose.WIDTH,
            NavCarPose.HEIGHT,
        )

        // 隐藏常驻 READY；仅在非 READY 异常/连接态按需低权重提示，基线严格 <= 400
        if (!showConnectionHint) return
        val hint = NavigationPart.connectionHint(snap)
        if (hint.isNotEmpty()) {
            val color = if (snap.diagnostics.connectionState == NavConnectionState.BACKOFF) p.amber else p.sub
            val hintPaint = style.text(NavMaterial.BODY, color, false, Paint.Align.CENTER)
            canvas.drawText(style.fit(hint, 460f), logic.STAGE_CX, logic.FOOTER_BASELINE - 2f, hintPaint)
        }
    }

    /** 巡航首行给真实路名，第二行按方向排列信号灯。没有路名时不预留空行。 */
    private fun drawCruise(canvas: Canvas, snap: ClusterNavSnapshot, nowElapsedMs: Long) {
        val p = style.p.m5
        val count = cruiseLights.resolve(snap.trafficLight, nowElapsedMs)
        val roadName = snap.guide?.curRoadName.orEmpty()
        val hasRoad = roadName.isNotBlank()
        if (hasRoad) {
            val title = style.text(logic.CRUISE_ROAD_TEXT_SIZE, p.ink, true, Paint.Align.CENTER)
            val y = if (count > 0) 136f else logic.CRUISE_ROAD_BASELINE
            val width = if (snap.isDemo || snap.isSimulation) 340f else logic.CRUISE_ROAD_MAX_WIDTH
            canvas.drawText(style.fit(roadName, width), logic.STAGE_CX, y, title)
        }
        if (count > 0) widgets.drawCruiseSignals(canvas, cruiseLights, count, hasRoad = hasRoad)
    }

    private fun guidance(snap: ClusterNavSnapshot, now: Long): NavVisualGuidance =
        directions.resolve(snap, now)

    private fun drawTurnHeader(
        canvas: Canvas,
        snap: ClusterNavSnapshot,
        visual: NavVisualGuidance,
        hasLight: Boolean,
    ) {
        val p = style.p.m5
        val guide = snap.guide
        val hasExit = !guide?.exitNameInfo.isNullOrBlank() || !guide?.exitDirectionInfo.isNullOrBlank()
        val glyph = visual.glyph
        val cx = if (hasExit) 426f else logic.TURN_ICON_CX
        val cy = if (hasExit) 142f else logic.TURN_ICON_CY
        val size = if (hasExit) 68f else logic.TURN_ICON_SIZE
        if (!hasExit) {
            paint.style = Paint.Style.FILL
            paint.color = p.sub
            canvas.drawPath(headingMark, paint)
            canvas.drawText("导航中 · 前方", 416f, 124f, style.text(NavMaterial.BODY, p.sub))
        }
        // 30426 仍参与冲突裁决；只画可信动作的单一轮廓，不叠加路口底图或支路。
        when (glyph) {
            null -> assets.drawNeutralJunction(canvas, cx, cy, size)
            NavTurnGlyph.ROUNDABOUT -> assets.drawTurn(canvas, glyph, cx, cy, size, guide?.roundAboutNum ?: 0)
            else -> assets.drawTurn(canvas, glyph, cx, cy, size, p.turn, p.mute)
        }

        val meters = guide?.segRemainDis ?: 0
        if (meters != lastDistance) {
            distance = logic.formatDistance(meters)
            lastDistance = meters
        }
        val baseline = if (hasExit) logic.TBT_DIST_COMPACT_BASELINE else logic.TBT_DIST_BASELINE
        val numeric = style.distanceText(if (hasExit) NavMaterial.DISTANCE_COMPACT else NavMaterial.DISTANCE)
        val width = numeric.measureText(distance.first)
        if (width > 206f) numeric.textScaleX = 206f / width
        canvas.drawText(distance.first, logic.TBT_TEXT_X, baseline, numeric)
        if (distance.second.isNotEmpty()) {
            val unitX = logic.TBT_TEXT_X + minOf(width, 206f) + 6f
            canvas.drawText(distance.second, unitX, baseline - 1f, style.text(if (hasExit) 17f else NavMaterial.UNIT, p.sub))
        }

        val name = guide?.nextRoadName.orEmpty().ifBlank { guide?.curRoadName.orEmpty().ifBlank { "沿当前道路行驶" } }
        val maxWidth = if (hasLight) 720f - logic.TBT_TEXT_X else logic.TBT_TEXT_MAX_WIDTH
        val roadPaint = style.text(if (hasExit) NavMaterial.STREET_COMPACT else NavMaterial.STREET, p.ink, true)
        while (roadPaint.textSize > 18f && roadPaint.measureText(name) > maxWidth) roadPaint.textSize -= 2f
        val roadY = if (hasExit) logic.TBT_ROAD_COMPACT_BASELINE else logic.TBT_ROAD_BASELINE
        canvas.drawText(style.fit(name, maxWidth), logic.TBT_TEXT_X, roadY, roadPaint)
        if (hasExit && guide != null) {
            val side = if (glyph == null) 0f else F510sNavVisualGeometry.lateralSide(glyph).toFloat()
            widgets.drawExitSign(canvas, guide, side, hasLight)
        }

        drawNextTurn(canvas, guide, glyph)
    }

    private fun drawNextTurn(canvas: Canvas, guide: NavGuideData?, glyph: NavTurnGlyph?) {
        val p = style.p.m5
        if (!isDirection(glyph)) return
        val next = logic.resolveNextTurnGlyph(guide) ?: return
        if (!isDirection(next)) return
        canvas.drawText("随后", logic.NEXT_TURN_LABEL_X, logic.NEXT_TURN_LABEL_BASELINE, style.text(15f, p.sub))
        assets.drawTurn(
            canvas, next, logic.NEXT_TURN_ICON_CX, logic.NEXT_TURN_ICON_CY,
            logic.NEXT_TURN_ICON_SIZE, p.turn, p.mute, compact = true,
        )
    }

    private fun isDirection(glyph: NavTurnGlyph?): Boolean = glyph == NavTurnGlyph.STRAIGHT ||
        (glyph != null && F510sNavVisualGeometry.lateralSide(glyph) != 0)

    private fun drawModeLabel(canvas: Canvas, chip: String) {
        if (chip.isEmpty()) return
        canvas.drawText(chip, logic.MODE_LABEL_RIGHT, logic.MODE_LABEL_BASELINE,
            style.text(NavMaterial.NOTE, style.p.m5.sub, align = Paint.Align.RIGHT))
    }
}
