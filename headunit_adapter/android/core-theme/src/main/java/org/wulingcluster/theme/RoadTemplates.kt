package org.wulingcluster.theme

import kotlin.math.roundToInt
import org.wulingcluster.theme.ClusterComponent.ASSIST_ROAD
import org.wulingcluster.theme.ClusterComponent.NAV_LANES

/** A paint operation within the shared road projection. The asset supplies order,
 * geometry, visibility and labels. Unmarked instruments keep the original full pass. */
enum class RoadLayer(key: String, internal val assist: Boolean = false) {
    PAVEMENT("pavement"), WASH("wash"), LEFT_EDGE("leftEdge"), RIGHT_EDGE("rightEdge"),
    GUIDE("guide"), DASHES("dashes"), EGO("ego"), MARKINGS("markings"),
    TARGET("target", true), GAP("gap", true), LEFT_LINE("leftLine", true), RIGHT_LINE("rightLine", true),
    CHANGE("change", true), DEPARTURE("departure", true), REAR("rear", true);

    val visual = "native.road.$key"
    companion object {
        private val byVisual = entries.associateBy { it.visual }
        fun of(visual: String): RoadLayer? = byVisual[visual]
    }
}

/** 车道和自车保持同一投影与避让坐标。提示层可单独定位，仍使用原车的状态和优先级。 */
internal object RoadTemplates {
    // V2 layouts exported before the layer split combine everything except messages.
    const val SURFACE = "native.road.surface"
    const val MESSAGES = "native.road.messages"
    const val MESSAGE_HEIGHT = 48
    val kinds = setOf(ASSIST_ROAD, NAV_LANES)

    fun children(kind: ClusterComponent, width: Int = kind.width, height: Int = kind.height): List<ThemeWidget> {
        require(kind in kinds)
        val layers = ComponentAssets.children(kind)
        if (width == kind.width && height == kind.height) return layers
        // Match the surface's aspect-fit projection. The standalone lane panel is
        // 126px high, while the very same road in the panorama is only 120px high.
        val scale = minOf(width / (ROAD_RIGHT - ROAD_LEFT), height / (ROAD_BOTTOM - ROAD_TOP))
        val top = (height - (ROAD_BOTTOM - ROAD_TOP) * scale) / 2
        val defaultTop = (kind.height - (ROAD_BOTTOM - ROAD_TOP)) / 2
        val sx = width.toFloat() / kind.width
        val sy = height.toFloat() / kind.height
        return layers.map { layer ->
            val message = layer.visual == MESSAGES
            layer.copy(
                x = (layer.x * sx).roundToInt(),
                y = if (message) (top + (layer.y - defaultTop) * scale).roundToInt() else (layer.y * sy).roundToInt(),
                width = (layer.width * sx).roundToInt().coerceAtLeast(1),
                height = (layer.height * if (message) scale else sy).roundToInt().coerceAtLeast(1),
            )
        }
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
        val edge = rgb(params.string("roadEdge$suffix", ""))
        val wash = rgb(params.string("roadWash$suffix", ""))
        val original get() = pavement == null && dash == null && rail == null && edge == null && wash == null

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
