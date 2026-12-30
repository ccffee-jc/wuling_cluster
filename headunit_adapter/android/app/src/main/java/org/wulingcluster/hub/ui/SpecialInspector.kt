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
    val title = when (n.component) {
        MAP_FULLBLEED -> "地图样式与提示"
        NAVIGATION, NAV_LANES, ASSIST_ROAD ->
            if (n.visual == "native.road.messages") return else "道路与车模样式"
        else -> return
    }
    var open by remember(n.id, n.component) { mutableStateOf(false) }
    Action(if (open) "收起$title" else title, Modifier.fillMaxWidth(), selected = open) { open = !open }
    if (open) {
        if (n.component == MAP_FULLBLEED) MapInspector(s, n)
        else RoadInspector(s, n)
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
private fun RoadInspector(s: StudioState, n: ThemeWidget) {
    val style = n.paramsValue
    Toggle("道路柔光", style.bool("roadGlow", true)) { s.setParam(n, "roadGlow", it) }
    Num("虚线段数", style.int("roadDashCount", 7), Modifier.fillMaxWidth()) {
        s.setParam(n, "roadDashCount", it.toInt().coerceIn(3, 12))
    }
    Num("车模比例 %", (style.float("roadCarScale", 1f) * 100).toInt(), Modifier.fillMaxWidth()) {
        s.setParam(n, "roadCarScale", it.coerceIn(70f, 100f) / 100f)
    }
    Text("颜色未指定时跟随原车色板。智驾识别标线与告警颜色由车辆状态决定。", color = BizColors.TextSecondary, fontSize = 14.sp)
    for ((key, label) in roadColors) {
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

private val roadColors = mapOf(
    "roadPavementDark" to "夜间路面", "roadPavementLight" to "日间路面",
    "roadDashDark" to "夜间虚线", "roadDashLight" to "日间虚线",
    "roadRailDark" to "夜间引导线", "roadRailLight" to "日间引导线",
)

private val roadDefaults = mapOf(
    "roadPavementDark" to "#152C3E", "roadPavementLight" to "#C9DDEB",
    "roadDashDark" to "#90AEC5", "roadDashLight" to "#567790",
    "roadRailDark" to "#9DDCFF", "roadRailLight" to "#004A73",
)
