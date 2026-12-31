package org.wulingcluster.theme

import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

/** 原车实线、虚线各有灰蓝黄红四种颜色。道路绘制和自制主题的显示条件共用此判断。 */
internal fun isValidLaneLine(type: Int, color: Int) = type in 1..2 && color in 0..3

/**
 * 官方导航只比较可见的辅助驾驶信号。各值沿用仪表编码，类型为 0 时颜色归零。
 * 与高德路线、道路动画和转向灯无关，避免用导航路径推断车辆的控制状态。
 */
data class NavAssistDisplay(
    val followingGap: Int = 0,
    val targetType: Int = 0,
    val targetColor: Int = 0,
    val leftLineType: Int = 0,
    val leftLineColor: Int = 0,
    val rightLineType: Int = 0,
    val rightLineColor: Int = 0,
    val laneChange: Int = 0,
    val laneDeparture: Int = 0,
    val rearCollision: Boolean = false,
    val takeover: Int = 0,
    val memoryDriving: Int = 0,
) {
    val hasRoadGraphics: Boolean
        get() = followingGap != 0 || targetType != 0 || leftLineType != 0 || rightLineType != 0 ||
            laneChange != 0 || laneDeparture != 0 || rearCollision

    val hasWarning: Boolean get() = takeover != 0 || laneDeparture != 0 || rearCollision

    /** 与巡航灯共用单调时钟。接管时只闪外框，提醒主体不能随灭相消失。 */
    fun blinkOn(elapsedMs: Long): Boolean = blinkPhaseOn(elapsedMs)

    fun nextBlinkDeadlineMs(elapsedMs: Long): Long? {
        if (laneChange == 0 && takeover !in 2..3) return null
        val now = elapsedMs.coerceAtLeast(0L)
        val remaining = HALF_PERIOD_MS - now % HALF_PERIOD_MS
        return if (now <= Long.MAX_VALUE - remaining) now + remaining else null
    }

    companion object {
        internal const val HALF_PERIOD_MS = 500L
        internal fun blinkPhaseOn(elapsedMs: Long): Boolean =
            elapsedMs.coerceAtLeast(0L) / HALF_PERIOD_MS % 2L == 0L

        val NONE = NavAssistDisplay()
        private val TAKEOVER_ONLY = NavAssistDisplay(takeover = 2)

        fun takeoverFor(state: StandardVehicleState): Int {
            if (state.vehicleFresh == false || !DriverAssistState.supports(state.modelId)) return 0
            // 原车明确要求接管时，不能让空白或蓝色图标弱化紧急提示。原始报文保持不变。
            val raw = state.driverAssist?.takeover ?: 0
            return if (raw < 2 && NavRoadMessages.requiresTakeover(state)) 2 else raw
        }

        fun resolve(state: StandardVehicleState): NavAssistDisplay {
            val request = takeoverFor(state)
            val a = NavDriverAssist.forVehicle(state) ?: return if (request != 0) TAKEOVER_ONLY else NONE
            val gap = a.followingGap ?: 0
            // 目标识别与 ACC 档位是独立信号。仅档位受 ACC 状态约束。
            val target = NavFrontTarget.fromCode(a.targetType)?.takeIf { it.icon(a.targetColor) != null }

            // 13 是明确的记忆领航退出弹窗。无信号时直接清空，不根据颜色变化推断退出。
            val pilot = InstrumentSignals.pilotCode(a, state.modelId, state.adasPopupId)
            val memory = pilot?.takeIf { state.adasPopupId != 13 && it in 1..2 } ?: 0
            // 车道线只表示原车识别结果。左右分别取 pkt10[0x64] 的线型和颜色，辅助开关与领航状态独立显示。
            val left = if (isValidLaneLine(a.leftLineType, a.leftLineColor)) a.leftLineType else 0
            val right = if (isValidLaneLine(a.rightLineType, a.rightLineColor)) a.rightLineType else 0
            // 变道和告警都有独立信号。即使车道线不显示也不能丢弃。
            val change = if (a.laneChange in 1..2) a.laneChange else 0
            val departure = if (state.modelId != "EQ100" && a.laneDeparture in 1..2) a.laneDeparture else 0
            if (gap == 0 && target == null && left == 0 && right == 0 && memory == 0 &&
                change == 0 && departure == 0 && !a.rearCollision && request == 0
            ) return NONE

            return NavAssistDisplay(
                followingGap = gap,
                targetType = target?.code ?: 0,
                targetColor = target?.colorCode(a.targetColor) ?: 0,
                leftLineType = left,
                leftLineColor = if (left != 0) a.leftLineColor else 0,
                rightLineType = right,
                rightLineColor = if (right != 0) a.rightLineColor else 0,
                laneChange = change,
                laneDeparture = departure,
                rearCollision = a.rearCollision,
                takeover = request,
                memoryDriving = memory,
            )
        }
    }
}
