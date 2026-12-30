package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import org.wulingcluster.theme.ClusterComponent.*
import org.wulingcluster.theme.RoadLayer
import org.wulingcluster.theme.ThemeWidget

/** Keep unrelated visual fields when adjusting one native renderer option. */
private fun StudioState.setParam(n: ThemeWidget, key: String, value: Any?) {
    edit(n.id) { current ->
        val json = JSONObject(current.paramsValue.toString().ifBlank { "{}" })
        if (value == null) json.remove(key) else json.put(key, value)
        current.copy(params = if (json.length() == 0) "" else json.toString())
    }
}

@Composable
internal fun SpecialInspector(s: StudioState, n: ThemeWidget) {
    val layer = RoadLayer.of(n.visual)
    val title = when (n.component) {
        MAP_FULLBLEED -> "地图样式与提示"
        NAVIGATION, NAV_LANES, ASSIST_ROAD -> when {
            n.visual == "native.road.messages" -> return
            layer == null -> "道路与车模样式"
            else -> "道路图层"
        }
        else -> return
    }
    var open by remember(n.id, n.component) { mutableStateOf(false) }
    Action(if (open) "收起$title" else title, Modifier.fillMaxWidth(), selected = open) { open = !open }
    if (open) {
        if (n.component == MAP_FULLBLEED) MapInspector(s, n)
        else RoadInspector(s, n, layer)
    }
}

@Composable
private fun MapInspector(s: StudioState, n: ThemeWidget) {
    val style = n.paramsValue
    Pick("地图布局", n.visual.ifBlank { "nav.fullbleed" },
        mapOf("nav.fullbleed" to "全幅", "nav.card" to "圆角卡片")) { v ->
        s.edit(n.id) { it.copy(visual = v) }
    }
    if (n.visual == "nav.card") {
        Num("卡片圆角", n.cornerRadius.takeIf { it > 0f } ?: 20f, Modifier.fillMaxWidth()) { v ->
            s.edit(n.id) { it.copy(cornerRadius = v.coerceIn(1f, 512f)) }
        }
    }
    Text("车模按 1280 × 480 地图坐标设置，接地点为后轮所在的 Y 坐标。", color = BizColors.TextSecondary, fontSize = 14.sp)
    Num("车模宽", style.float("carWidth", 92f), Modifier.fillMaxWidth()) {
        s.setParam(n, "carWidth", it.coerceIn(8f, 320f))
    }
    Num("车模高", style.float("carHeight", 98f), Modifier.fillMaxWidth()) {
        s.setParam(n, "carHeight", it.coerceIn(8f, 320f))
    }
    Num("接地点", style.float("carGround", 428f), Modifier.fillMaxWidth()) {
        s.setParam(n, "carGround", it.coerceIn(1f, 480f))
    }
    for ((id, label) in mapOptions) {
        key(id) {
            Toggle(label, style.bool(id, true)) { v -> s.setParam(n, id, v) }
        }
    }
}

private val mapOptions = mapOf(
    "showLimit" to "限速牌", "showTrafficLight" to "红绿灯",
    "showCamera" to "电子眼与安全提醒", "showFooter" to "行程信息",
    "showCruiseHud" to "巡航提示",
)

@Composable
private fun RoadInspector(s: StudioState, n: ThemeWidget, layer: RoadLayer?) {
    val style = n.paramsValue
    if (layer != null) {
        Text("图层与道路共用投影坐标。移动、缩放和调整透明度只影响当前图层。", color = BizColors.TextSecondary, fontSize = 14.sp)
    }
    if (layer == null || layer == RoadLayer.PAVEMENT || layer == RoadLayer.EGO) {
        Toggle(if (layer == RoadLayer.EGO) "车头柔光" else "道路柔光", style.bool("roadGlow", true)) {
            s.setParam(n, "roadGlow", it)
        }
    }
    if (layer == null || layer == RoadLayer.DASHES) {
        Num("虚线段数", style.int("roadDashCount", 7), Modifier.fillMaxWidth()) {
            s.setParam(n, "roadDashCount", it.toInt().coerceIn(3, 12))
        }
    }
    if (layer == null || layer == RoadLayer.EGO) {
        Num("车模比例 %", (style.float("roadCarScale", 1f) * 100).toInt(), Modifier.fillMaxWidth()) {
            s.setParam(n, "roadCarScale", it.coerceIn(70f, 100f) / 100f)
        }
    }
    val colors = when (layer) {
        null -> "road"
        RoadLayer.PAVEMENT -> "roadPavement"
        RoadLayer.LEFT_EDGE, RoadLayer.RIGHT_EDGE -> "roadEdge"
        RoadLayer.GUIDE -> "roadRail"
        RoadLayer.WASH -> "roadWash"
        RoadLayer.DASHES -> "roadDash"
        RoadLayer.EGO -> {
            RoadCarImages(s, n)
            return
        }
        else -> {
            Text("导航方向、智驾识别与告警样式跟随实时信号。", color = BizColors.TextSecondary, fontSize = 14.sp)
            return
        }
    }
    Text("颜色未指定时跟随原车色板。智驾识别标线与告警颜色由车辆状态决定。", color = BizColors.TextSecondary, fontSize = 14.sp)
    for ((key, label) in roadColors) {
        if (!key.startsWith(colors)) continue
        if (n.component == ASSIST_ROAD && (key.startsWith("roadWash") || key.startsWith("roadRail"))) continue
        key(key) {
            val value = style.string(key, "")
            if (value.isEmpty()) {
                Action("$label · 跟随色板", Modifier.fillMaxWidth()) {
                    s.setParam(n, key, roadDefaults.getValue(key))
                }
            } else {
                PaintField(label, value) { s.setParam(n, key, "#" + it.takeLast(6)) }
                Action("恢复跟随色板") { s.setParam(n, key, null) }
            }
        }
    }
}

@Composable
private fun RoadCarImages(s: StudioState, n: ThemeWidget) {
    Text("整车图按底边对齐后轮接地点，自动缩小以避让车道和告警。自定义图不叠加原车门灯。只选一张时日夜共用。",
        color = BizColors.TextSecondary, fontSize = 14.sp)
    for (night in listOf(true, false)) {
        val path = if (night) n.assetDark else n.assetLight
        val label = if (night) "夜间整车图" else "日间整车图"
        Action("$label · " + path.substringAfterLast('/').ifBlank { "选择素材" }, Modifier.fillMaxWidth()) {
            s.popup = if (night) "dark" else "light"
        }
        if (path.isNotEmpty()) Action("清除$label") {
            s.edit(n.id) { if (night) it.copy(assetDark = "") else it.copy(assetLight = "") }
        }
    }
    if (n.assetDark.isNotEmpty() || n.assetLight.isNotEmpty()) {
        Action("恢复原车车模与门灯联动", Modifier.fillMaxWidth()) {
            s.edit(n.id) { it.copy(assetDark = "", assetLight = "") }
        }
    }
}

private val roadColors = mapOf(
    "roadPavementDark" to "夜间路面", "roadPavementLight" to "日间路面",
    "roadWashDark" to "夜间推荐车道底色", "roadWashLight" to "日间推荐车道底色",
    "roadEdgeDark" to "夜间边界线", "roadEdgeLight" to "日间边界线",
    "roadDashDark" to "夜间虚线", "roadDashLight" to "日间虚线",
    "roadRailDark" to "夜间引导线", "roadRailLight" to "日间引导线",
)

private val roadDefaults = mapOf(
    "roadPavementDark" to "#152C3E", "roadPavementLight" to "#C9DDEB",
    "roadWashDark" to "#264967", "roadWashLight" to "#AFCBDE",
    "roadEdgeDark" to "#83A4BC", "roadEdgeLight" to "#64879F",
    "roadDashDark" to "#90AEC5", "roadDashLight" to "#567790",
    "roadRailDark" to "#9DDCFF", "roadRailLight" to "#004A73",
)
