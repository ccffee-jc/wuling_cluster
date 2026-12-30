package org.wulingcluster.theme

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.theme.ClusterComponent.*

/** The same named regions are used by the editable children and the original canvas. */
internal object NavigationPart {
    const val STANDBY = "native.nav.standby"
    const val CONNECTION = "native.nav.connection"
    const val COMPACT_TURN = "native.nav.compactTurn"
    const val NEXT_TURN = "native.nav.nextTurn"
    const val CRUISE_LIGHTS = "native.nav.cruiseLights"
    const val CRUISE_LIGHTS_ONLY = "native.nav.cruiseLightsOnly"
    const val FOOTER = "native.nav.footer"
    const val EVENTS = "native.nav.events"
    // Avoid clipping the service icon stroke and event chip's antialiased corners
    // exactly on their outer edges on older Android software canvases.
    const val INSET = 2

    fun connectionHint(snap: ClusterNavSnapshot): String = when (snap.diagnostics.connectionState) {
        NavConnectionState.READY -> ""
        NavConnectionState.BINDING, NavConnectionState.REGISTERING -> "正在连接高德导航"
        NavConnectionState.BACKOFF -> snap.diagnostics.lastError.ifBlank { "导航连接恢复中" }
        NavConnectionState.STOPPED -> "等待高德导航连接"
    }
}

/** 官方全景各区块在中央 520 × 314 舞台上分别可选取，子控件仍使用原车有效性和避让逻辑。 */
internal fun navigationTemplate(): List<ThemeWidget> = buildList {
    fun group(id: String, label: String, condition: String, parent: String = "") {
        add(ThemeWidget(id, label, WidgetType.GROUP, 0, 0, NAVIGATION.width, NAVIGATION.height,
            zIndex = 0, condition = condition, parentId = parent))
    }

    fun panel(
        kind: ClusterComponent, x: Int, y: Int, w: Int, h: Int,
        parent: String = "", condition: String = "",
        id: String = kind.name.lowercase(), label: String = kind.label, visual: String = "",
    ) {
        add(ThemeWidget(id, label, WidgetType.INSTRUMENT, x, y, w, h, zIndex = 0,
            component = kind, parentId = parent, condition = condition, visual = visual))
    }

    fun text(
        id: String, label: String, x: Int, y: Int, w: Int, h: Int, size: Int,
        parent: String = "", condition: String = "", binding: String = "", bold: Boolean = false,
        visual: String = "", effects: WidgetEffects? = null,
    ) {
        add(ThemeWidget(id, label, WidgetType.TEXT, x, y, w, h, zIndex = 0,
            parentId = parent, condition = condition, binding = binding,
            format = if (binding.isBlank()) label else "%s", fontSize = size.toFloat(), bold = bold,
            colorDark = if (bold) "#F1F8FF" else "#A6BFD4",
            colorLight = if (bold) "#112A3F" else "#405B70", visual = visual, effects = effects))
    }

    // 待机只显示原生罗盘和车模。仍由道路绘制器独立叠加原车提示及智驾告警。
    group("standby", "导航待机", "nav:standby")
    text("title", "官方导航", 108, 18, 304, 24, 14, parent = "standby")
    panel(ASSIST_ROAD, 12, 44, 496, 232, parent = "standby",
        label = "待机罗盘、车模与驾驶提示", visual = NavigationPart.STANDBY)
    text("connection", "高德连接提示", 30, 278, 460, 22, 14, parent = "standby",
        binding = "nav.diagnostics.connectionState", visual = NavigationPart.CONNECTION,
        effects = WidgetEffects(states = listOf(
            StateStyle(listOf("nav:connected"), hidden = true),
            StateStyle(listOf("has:nav.diagnostics.lastError"), colorDark = "#FFBE5B", colorLight = "#9A5004"),
        )))

    // 巡航时有路名和灯组就分两行；缺少任一项时让另一项使用完整宽度。
    group("cruise", "道路巡航", "nav:cruise")
    group("road_known", "有路名", "nav:road", "cruise")
    group("road_missing", "无路名", "missing:nav.curRoadName", "cruise")
    text("road", "当前道路", 20, 4, 480, 40, 28, parent = "road_known",
        condition = "nav:light", binding = "nav.curRoadName", bold = true)
    panel(NAV_LIGHT, 12, 44, 496, 56, "road_known", "nav:light", "cruise_lights",
        "巡航多向信号灯", NavigationPart.CRUISE_LIGHTS)
    panel(NAV_LIGHT, 12, 4, 496, 96, "road_missing", "nav:light", "cruise_lights_only",
        "巡航多向信号灯 · 无路名", NavigationPart.CRUISE_LIGHTS_ONLY)
    text("cruise_label", "道路巡航", 20, 12, 480, 26, 14, parent = "road_known", condition = "eq:nav.light.count:0")
    text("road_only", "当前道路", 20, 42, 480, 46, 28, parent = "road_known",
        condition = "eq:nav.light.count:0", binding = "nav.curRoadName", bold = true)
    text("unnamed", "道路巡航", 12, 8, 496, 94, 14, parent = "road_missing", condition = "eq:nav.light.count:0")

    group("route", "路线引导", "nav:navigating")
    // roadType 的 0 也是有效值，字段只在引导包有效期间存在，防止断流时显示旧数据。
    group("guide", "有效引导信息", "has:nav.roadType", parent = "route")
    text("waiting", "等待路线引导", 12, 4, 332, 96, 22, parent = "route",
        condition = "missing:nav.roadType")
    panel(NAV_TURN, 12, 4, 496, 96, "guide", "missing:nav.light.phase",
        id = "turn_full", label = "路口转向与出口 · 全宽")
    panel(NAV_TURN, 12, 4, 332, 96, "guide", "nav:mainLight",
        id = "turn_compact", label = "路口转向与出口 · 有信号灯", visual = NavigationPart.COMPACT_TURN)
    panel(NAV_LIGHT, 356, 4, 152, 96, "route", "nav:mainLight", label = "导航主信号灯")

    // “随后”位于感知带；头部节点裁剪到 96px 时不能顺带绘制此项。
    panel(NAV_TURN, 12, 108, 84, 40, "guide", "has:nav.nextNextTurnIcon", "next_turn",
        "随后转向与图标", NavigationPart.NEXT_TURN)
    group("active", "导航或巡航", "nav:active")
    text("demo", "本地演示", 104, 110, 120, 36, 14, "active", "nav:demo")
    group("simulation", "模拟导航", "nav:simulation", "active")
    text("sim_tag", "模拟导航", 104, 110, 120, 36, 14, parent = "simulation", condition = "eq:nav.isDemo:0")
    panel(NAV_LIMIT, 240, 108, 40, 40, condition = "nav:limit")
    val inset = NavigationPart.INSET
    panel(NAV_EVENTS, 292 - inset, 110 - inset, 216 + inset * 2, 36 + inset * 2,
        condition = "nav:active", visual = NavigationPart.EVENTS)
    panel(NAV_LANES, 12, 152, 496, 120, condition = "nav:active")

    val footer = NavFooterLayout.OFFICIAL
    val footerHeight = (footer.bottom - F510sNavWidgetLayout.FOOTER_TOP).toInt()
    panel(NAV_TRIP, 12, 280, 224, footerHeight, parent = "guide", visual = NavigationPart.FOOTER)
    panel(NAV_TRAFFIC, 252, (footer.tickTop - F510sAmapNavVectorLogic.STAGE_TOP).toInt(),
        76, (footer.tickBottom - footer.tickTop).toInt(), parent = "route", condition = "nav:traffic",
        visual = NavigationPart.FOOTER)
    panel(NAV_SERVICE, 344 - inset, 280, 160 + inset * 2, footerHeight, parent = "guide", condition = "nav:service",
        visual = NavigationPart.FOOTER)
}
