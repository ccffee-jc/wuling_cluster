package org.wulingcluster.theme

import org.wulingcluster.theme.ClusterComponent.ASSIST_ROAD
import org.wulingcluster.theme.ClusterComponent.NAV_LANES

/** 车道和自车保持同一投影与避让坐标。提示层可单独定位，仍使用原车的状态和优先级。 */
internal object RoadTemplates {
    const val SURFACE = "native.road.surface"
    const val MESSAGES = "native.road.messages"
    const val MESSAGE_HEIGHT = 48
    val kinds = setOf(ASSIST_ROAD, NAV_LANES)

    fun children(kind: ClusterComponent): List<ThemeWidget> {
        require(kind in kinds)
        val surface = ThemeWidget(
            "surface", "道路、车模与智驾", WidgetType.INSTRUMENT, 0, 0,
            kind.width, kind.height, component = kind, zIndex = 0, visual = SURFACE,
        )
        // NAV_LANES 高 126px，496×120 道路在其中垂直居中；独立的智驾道路恰为 120px。
        val top = (kind.height - (ROAD_BOTTOM - ROAD_TOP).toInt()) / 2
        return listOf(surface, surface.copy(
            id = "messages", label = "路面提示与告警", y = top, height = MESSAGE_HEIGHT,
            visual = MESSAGES,
        ))
    }
}

/** 保留原厂色板作为缺省值。用户仅能定制道路，不覆盖原车辅助驾驶标线或告警色。 */
internal class RoadAppearance(params: ThemeVisualParams) {
    val glow = params.bool("roadGlow", true)
    val carScale = params.float("roadCarScale", 1f).coerceIn(.7f, 1f)
    val dashCount = params.int("roadDashCount", 7).coerceIn(3, 12)

    class Colors(params: ThemeVisualParams, suffix: String) {
        val pavement = rgb(params.string("roadPavement$suffix", ""))
        val dash = rgb(params.string("roadDash$suffix", ""))
        val rail = rgb(params.string("roadRail$suffix", ""))
        val original get() = pavement == null && dash == null && rail == null

        private fun rgb(value: String): Int? {
            if (value.length !in setOf(7, 9) || value[0] != '#') return null
            if (value.drop(1).any { it.digitToIntOrNull(16) == null }) return null
            return value.takeLast(6).toInt(16) or 0xff000000.toInt()
        }
    }

    private val day = Colors(params, "Light")
    private val night = Colors(params, "Dark")
    fun colors(isDay: Boolean): Colors = if (isDay) day else night
}
