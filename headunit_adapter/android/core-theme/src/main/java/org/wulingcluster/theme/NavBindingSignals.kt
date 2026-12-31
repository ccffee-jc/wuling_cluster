package org.wulingcluster.theme

import kotlin.math.abs
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTurnStatus

/**
 * V2 导航数据源。全部只读，取本帧高德快照和单调时钟，不与原车 vehicle.traffic_light 混用。
 * 每个数据域先统一校验有效性，失效后读数为 null，比较条件不会把未知值当作 0。
 */
internal object NavBindingSignals {
    private class Field(
        val label: String, val numeric: Boolean,
        val read: (ClusterNavSnapshot, Long) -> Any?,
    )
    private class Rule(val label: String, val test: (ClusterNavSnapshot, Long) -> Boolean)

    private val fields = linkedMapOf<String, Field>()
    private val rules = linkedMapOf<String, Rule>()

    private class Group<T : Any>(
        val prefix: String,
        val select: (ClusterNavSnapshot, Long) -> T?,
    ) {
        private fun field(key: String, label: String, numeric: Boolean, read: T.() -> Any?) {
            val id = "nav." + prefix + key
            check(id !in fields)
            fields[id] = Field("高德 · " + label, numeric) { nav, now -> select(nav, now)?.read() }
        }

        fun value(key: String, label: String, read: T.() -> Number?) = field(key, label, true, read)
        fun label(key: String, title: String, read: T.() -> String?) = field(key, title, false, read)

        fun rule(key: String, label: String, test: T.() -> Boolean = { true }) {
            val id = "nav:" + key
            check(id !in rules)
            rules[id] = Rule("高德 · " + label) { nav, now -> select(nav, now)?.test() == true }
        }
    }

    private fun Int.positive() = takeIf { it > 0 }
    private fun Int.distanceText() = positive()?.let(F510sAmapNavVectorLogic::formatDistanceCompact)
    private fun Boolean.bit() = if (this) 1 else 0

    // 引导、车道、路线和定位的外部快照可以不设有效期。灯组、电子眼和设施始终遵守 SDK 的硬过期边界。
    private fun Long.current(now: Long) = this == 0L || now < this
    private fun ClusterNavSnapshot.sameRoute(epoch: Long) = epoch == 0L || routeEpoch == 0L || routeEpoch == epoch
    private fun ClusterNavSnapshot.active() = mode != NavMode.STANDBY
    private fun ClusterNavSnapshot.guiding() = mode == NavMode.NAVIGATING

    // 各渲染线程复用已有方向与灯组解析器，不缓存位置、目的地、灯色或上一次读数作为回退。
    private class Resolver {
        val turn = NavDirectionResolver()
        val group = NavCruiseLights()
        val selected = NavDisplayLight()
    }
    private val resolvers = object : ThreadLocal<Resolver>() {
        override fun initialValue() = Resolver()
    }
    private fun resolver() = checkNotNull(resolvers.get())

    private fun light(nav: ClusterNavSnapshot, now: Long, dir: Int): NavDisplayLight? {
        if (!nav.active() || nav.trafficLight == null) return null
        val r = resolver()
        if (dir != 0 || nav.mode == NavMode.CRUISE) {
            val count = r.group.resolve(nav.trafficLight, now, nav.mode)
            if (dir != 0) {
                for (i in 0 until count) if (r.group[i].dir == dir) return r.group[i]
                return null
            }
            // 巡航多向时没有唯一主灯；绝不拿直行或第一项代替本向。
            if (count != 1) return null
            if (r.group[0].isUndirectedYellow) return r.group[0]
        }
        val guidance = if (nav.guiding()) r.turn.resolve(nav, now) else null
        return if (resolveDisplayTrafficLight(nav.trafficLight, guidance, nav.mode, now, r.selected)) r.selected else null
    }

    private fun registerLights() {
        Group("light.") { nav, now ->
            if (!nav.active()) null else {
                val count = resolver().group.resolve(nav.trafficLight, now, nav.mode)
                // 路线导航的旧版单灯包可无方向。保持总数与主灯可见性一致，不给它补方向。
                if (count == 0 && nav.guiding() && nav.trafficLight?.items?.isEmpty() == true &&
                    light(nav, now, 0) != null) 1 else count
            }
        }.apply {
            value("count", "可显示灯组数") { this }
            rule("light", "存在有效路口信号灯") { this > 0 }
            rule("multiLight", "路口有多个有效方向灯") { this > 1 }
        }
        for ((dir, id) in listOf("", "left", "straight", "right", "uturn").withIndex()) {
            val title = listOf("主灯", "左转灯", "直行灯", "右转灯", "掉头灯")[dir]
            val group = if (dir == 0) "light" else "light." + id
            Group(group + ".") { nav, now -> light(nav, now, dir) }.apply {
                label("color", title + "颜色") {
                    when (phase) {
                        NavSignalPhase.RED -> "红灯"
                        NavSignalPhase.GREEN -> "绿灯"
                        NavSignalPhase.YELLOW -> "黄灯"
                        NavSignalPhase.NONE -> null
                    }
                }
                value("phase", title + "色码（红1、绿2、黄3）") {
                    when (phase) {
                        NavSignalPhase.RED -> 1
                        NavSignalPhase.GREEN -> 2
                        NavSignalPhase.YELLOW -> 3
                        NavSignalPhase.NONE -> null
                    }
                }
                value("seconds", title + "剩余（秒）") { remainingSec.positive() }
                value("waitRound", title + "红灯等待轮次") { waitRound.positive().takeIf { phase == NavSignalPhase.RED } }
                if (dir == 0) {
                    label("direction", "主灯方向") {
                        when (this.dir) {
                            1 -> "左转"
                            2 -> "直行"
                            3 -> "右转"
                            4 -> "掉头"
                            else -> null
                        }
                    }
                    value("dir", "主灯方向码（左1、直2、右3、掉头4）") { this.dir.takeIf { it in 1..4 } }
                    rule("mainLight", "可以确定唯一主灯")
                } else rule(group, title + "有效")
                rule(group + ".red", title + "为红灯") { phase == NavSignalPhase.RED }
                rule(group + ".green", title + "为绿灯") { phase == NavSignalPhase.GREEN }
                rule(group + ".yellow", title + "为黄灯") { phase == NavSignalPhase.YELLOW }
            }
        }
    }

    private fun registerGuide() {
        Group("") { nav, _ -> nav }.apply {
            label("mode", "导航状态") {
                when (mode) {
                    NavMode.STANDBY -> "待机"
                    NavMode.CRUISE -> "道路巡航"
                    NavMode.NAVIGATING -> "路线导航"
                }
            }
            value("active", "导航或巡航（0/1）") { active().bit() }
            value("isNavigating", "路线导航（0/1）") { guiding().bit() }
            value("isCruising", "道路巡航（0/1）") { (mode == NavMode.CRUISE).bit() }
            value("isSimulation", "模拟导航（0/1）") { isSimulation.bit() }
            value("isDemo", "本地演示（0/1）") { isDemo.bit() }
            rule("active", "导航或巡航中") { active() }
            rule("standby", "导航待机") { !active() }
            rule("cruise", "道路巡航中") { mode == NavMode.CRUISE }
            rule("navigating", "路线导航中") { guiding() }
            rule("simulation", "模拟导航中") { isSimulation }
            rule("demo", "本地演示中") { isDemo }
        }
        Group("") { nav, now -> nav.guide?.takeIf { nav.active() && it.expiresAtElapsedMs.current(now) } }.apply {
            label("curRoadName", "当前道路") { curRoadName }
            value("limitedSpeed", "道路限速（km/h）") { limitedSpeed.positive() }
            value("roadType", "当前道路类型码") { roadType }
            label("guideSource", "引导数据通道") { source.name }
            rule("road", "有当前道路") { curRoadName.isNotBlank() }
            rule("limit", "有有效限速") { limitedSpeed > 0 }
        }
        // 巡航包可能残留上条路线的转向和剩余里程，只在导航状态开放这些字段。
        Group("") { nav, now -> nav.guide?.takeIf { nav.guiding() && it.expiresAtElapsedMs.current(now) } }.apply {
            label("nextRoadName", "下一道路") { nextRoadName }
            label("nextNextRoadName", "再下一道路") { nextNextRoadName }
            value("turnIcon", "路口转向图标码") { turnIcon.positive() }
            value("newTurnIcon", "路口新版转向图标码") { newTurnIcon.positive() }
            value("nextNextTurnIcon", "随后转向图标码") { nextNextTurnIcon.positive() }
            value("roundAboutNum", "环岛出口序号") { roundAboutNum.positive() }
            value("roundAllNum", "环岛出口总数") { roundAllNum.positive() }
            value("roundaboutOutAngle", "环岛驶出角（°）") { roundaboutOutAngle.takeIf { roundAboutNum > 0 } }
            value("segRemainDis", "当前路段剩余距离（米）") { segRemainDis.positive() }
            label("segRemainText", "当前路段剩余距离（含单位）") { segRemainDis.distanceText() }
            value("segRemainTime", "当前路段剩余时间（秒）") { segRemainTime.positive() }
            value("nextSegRemainDis", "下个路段距离（米）") { nextSegRemainDis.positive() }
            value("nextSegRemainTime", "下个路段剩余时间（秒）") { nextSegRemainTime }
            value("curSegNum", "当前路段编号") { curSegNum }
            value("mapSpeed", "地图速度原始值") { mapSpeed }
            value("roadSpeedRaw", "地图道路速度原始值") { roadSpeedRaw }
            value("nextRoadProgressPercent", "下一道路进度（%）") { nextRoadProgressPercent.takeIf { it in 0..100 } }
            value("routeRemainDis", "路线剩余距离（米）") { routeRemainDis.positive() }
            label("routeRemainText", "路线剩余距离（含单位）") { routeRemainDis.distanceText() }
            value("routeRemainTime", "路线剩余时间（秒）") { routeRemainTime.positive() }
            label("routeTimeText", "路线剩余时间（时/分）") {
                routeRemainTime.positive()?.let(F510sAmapNavVectorLogic::formatRemainTime)
            }
            value("routeAllDis", "路线总长（米）") { routeAllDis.positive() }
            value("routeAllTime", "路线总时间（秒）") { routeAllTime }
            label("etaText", "预计到达时间") { etaText }
            value("routeRemainTrafficLightNum", "剩余红绿灯数") { routeRemainTrafficLightNum }
            label("exitNameInfo", "出口名称") { exitNameInfo }
            label("exitDirectionInfo", "出口方向") { exitDirectionInfo }
            label("sapaName", "前方服务区或收费站") { sapaName }
            value("sapaDist", "前方设施距离（米）") { sapaDist.positive() }
            value("sapaType", "服务区或收费站类型码") { sapaType.takeIf { sapaName.isNotBlank() || sapaDist > 0 } }
            label("endPoiName", "引导目的地") { endPoiName }
            rule("nextRoad", "有下一道路") { nextRoadName.isNotBlank() }
            rule("exit", "有出口信息") { exitNameInfo.isNotBlank() || exitDirectionInfo.isNotBlank() }
            rule("service", "临近沿途设施") { F510sNavWidgetLayout.hasVisibleService(this) }
            rule("eta", "有预计到达时间") { etaText.isNotBlank() }
        }
        Group("") { nav, now -> if (nav.guiding()) resolver().turn.resolve(nav, now).glyph else null }.apply {
            label("turn", "已确认的转向指引") { directionText() }
            rule("turn", "有可信转向")
        }
    }

    private fun NavTurnGlyph.directionText(): String = when (this) {
        NavTurnGlyph.STRAIGHT -> "直行"
        NavTurnGlyph.LEFT -> "左转"
        NavTurnGlyph.RIGHT -> "右转"
        NavTurnGlyph.SLIGHT_LEFT -> "向左前方"
        NavTurnGlyph.SLIGHT_RIGHT -> "向右前方"
        NavTurnGlyph.SHARP_LEFT -> "向左后方"
        NavTurnGlyph.SHARP_RIGHT -> "向右后方"
        NavTurnGlyph.U_TURN_LEFT -> "向左掉头"
        NavTurnGlyph.U_TURN_RIGHT -> "向右掉头"
        NavTurnGlyph.ROUNDABOUT -> "环岛"
        NavTurnGlyph.KEEP_LEFT -> "靠左行驶"
        NavTurnGlyph.KEEP_RIGHT -> "靠右行驶"
        NavTurnGlyph.EXIT_LEFT -> "左侧出口"
        NavTurnGlyph.EXIT_RIGHT -> "右侧出口"
        NavTurnGlyph.DESTINATION -> "目的地"
        NavTurnGlyph.TOLL_STATION -> "收费站"
        NavTurnGlyph.TUNNEL -> "隧道"
        NavTurnGlyph.MAIN_ROAD -> "主路"
        NavTurnGlyph.SIDE_ROAD -> "辅路"
        NavTurnGlyph.MERGE -> "汇入"
        NavTurnGlyph.WAYPOINT -> "途经点"
        NavTurnGlyph.PARKING -> "停车场"
    }

    private fun registerRoad() {
        Group("lanes.") { nav, now ->
            nav.lanes?.takeIf { nav.active() && it.enabled && it.items.isNotEmpty() && it.expiresAtElapsedMs.current(now) }
        }.apply {
            value("count", "车道数") { items.size }
            value("advisedCount", "推荐车道数") { items.count { it.advised } }
            label("numbers", "车道编号（协议原序）") { items.joinToString(" ") { it.laneNo.toString() } }
            label("advised", "推荐车道编号（协议原序）") {
                items.filter { it.advised }.joinToString(" ") { it.laneNo.toString() }
            }
            label("icons", "各车道图标码") { items.joinToString(" ") { it.icon.toString() } }
            label("types", "各车道类型码") { items.joinToString(" ") { it.laneType.toString() } }
            label("extended", "各车道扩展码") { items.joinToString(" ") { it.extended.toString() } }
            rule("lanes", "有车道信息")
            rule("advisedLane", "有推荐车道") { items.any { it.advised } }
        }
        Group("maneuver.") { nav, now ->
            val guide = nav.guide
            nav.maneuverVector?.takeIf {
                nav.guiding() && guide != null && guide.expiresAtElapsedMs.current(now) &&
                    it.expiresAtElapsedMs.current(now) && nav.sameRoute(it.routeEpoch) && guide.acceptsManeuverIcon(it.iconId)
            }
        }.apply {
            value("iconId", "路口矢量图标码") { iconId.positive() }
            value("aroundNum", "路口矢量环岛出口编号") { aroundNum.positive() }
            value("roadCount", "路口矢量道路数") { roads.size }
            value("pointCount", "路口矢量点数") { roads.sumOf { it.vectorPoints.size / 2 } }
            label("roadTypes", "路口矢量道路类型码") { roads.joinToString(" ") { it.roadType.toString() } }
            label("roadUsages", "路口矢量道路用途码") { roads.joinToString(" ") { it.roadUsage.toString() } }
            rule("maneuver", "有匹配的路口矢量") { roads.isNotEmpty() }
        }
        Group("overview.") { nav, now ->
            nav.routeOverview?.takeIf { nav.guiding() && it.expiresAtElapsedMs.current(now) && nav.sameRoute(it.routeEpoch) }
        }.apply {
            label("streetNames", "路线途经道路") { streetNames.joinToString(" · ") }
            label("endPoiName", "路线概览目的地") { endPoiName }
            value("totalDistance", "路线概览总长（米）") { totalDistance.positive() }
            value("totalTime", "路线概览总时长（秒）") { totalTime.positive() }
            value("trafficLights", "路线概览红绿灯总数") { trafficLights }
            value("tolls", "路线过路费（高德原值）") { tolls }
            rule("overview", "有路线概览")
        }
        Group("tmc.") { nav, now ->
            nav.tmc?.takeIf { nav.guiding() && it.enabled && it.expiresAtElapsedMs.current(now) && it.items.isNotEmpty() }
        }.apply {
            value("totalDistance", "路况总距离（米）") { totalDistance.positive() }
            value("remainDistance", "路况剩余距离（米）") { remainDistance }
            value("finishDistance", "路况已行驶距离（米）") { finishDistance }
            value("progress", "路况进度（%）") { F510sAmapNavVectorLogic.computeTmcProgressFrac(this)?.times(100f) }
            value("count", "路况分段数") { items.size }
            label("statuses", "分段路况码（按路线顺序）") { items.joinToString(" ") { it.status.toString() } }
            label("distances", "分段路况长度（米）") { items.joinToString(" ") { it.distance.toString() } }
            label("fractions", "路况各段占比（0–1）") { items.joinToString(" ") { it.percent.toString() } }
            rule("traffic", "有分段路况")
        }
        Group("location.") { nav, now ->
            nav.location?.takeIf {
                it.valid && it.expiresAtElapsedMs.current(now) && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 &&
                    (abs(it.lat) >= 0.001 || abs(it.lon) >= 0.001)
            }
        }.apply {
            value("lat", "定位纬度（°）") { lat }
            value("lon", "定位经度（°）") { lon }
            value("bearingDeg", "定位航向（°）") { bearingDeg.takeIf { it.isFinite() } }
            label("cardinal", "定位方向") { F510sAmapNavVectorLogic.formatCardinal(bearingDeg) }
            value("speedKmh", "定位速度（km/h）") { speedKmh.takeIf { it.isFinite() && it >= 0f } }
            value("trailCount", "有效轨迹点数") { trail.size }
            label("source", "定位通道") { source.name }
            rule("location", "有有效定位")
        }
    }

    private fun registerEvents() {
        Group("camera.") { nav, now -> nav.camera?.takeIf { nav.active() && it.isValidAt(now) } }.apply {
            label("name", "电子眼提示（名称优先）") { NavCameraNotice.text(this, short = false) }
            label("shortName", "电子眼提示（短）") { NavCameraNotice.text(this, short = true) }
            label("rawName", "电子眼原始名称") { cameraName }
            label("kind", "电子眼图标标识") { NavCameraNotice.resolve(this).kind.name }
            value("type", "电子眼主类型码") { cameraType.takeIf { it >= 0 } }
            value("subType", "首个违章子类型码") { breakRuleSubTypes.firstOrNull() }
            label("subTypes", "全部违章子类型码") { breakRuleSubTypes.joinToString(" ") }
            value("distance", "电子眼显示距离（米）") { F510sNavWidgetLayout.cameraDisplayDistance(this).positive() }
            value("distanceMeters", "电子眼原始距离（米）") { distanceMeters.positive() }
            value("limitSpeed", "电子眼限速（km/h）") { limitSpeed.positive() }
            value("averageSpeed", "区间均速（km/h）") { averageSpeed.positive().takeIf { isIntervalSpeedCamera() } }
            value("intervalDistance", "区间剩余距离（米）") { intervalDistance.positive().takeIf { isIntervalSpeedCamera() } }
            label("intervalText", "区间均速与余程") {
                if (isIntervalSpeedCamera()) F510sNavWidgetLayout.formatIntervalProgressText(this) else null
            }
            value("isInterval", "区间测速（0/1）") { isIntervalSpeedCamera().bit() }
            rule("camera", "有电子眼提醒")
            rule("interval", "有区间测速提醒") { isIntervalSpeedCamera() }
        }
        Group("safety.") { nav, now -> nav.safetyAlert?.takeIf { nav.active() && it.isValidAt(now) } }.apply {
            label("name", "安全设施提示") { F510sNavWidgetLayout.resolveSafetyLabel(facilityType) }
            value("type", "安全设施类型码") { facilityType.takeIf { it >= 0 } }
            value("distance", "安全设施距离（米）") { distanceMeters.positive() }
            value("limitSpeed", "安全设施限速（km/h）") { limitSpeed.positive() }
            rule("safety", "有安全设施提醒")
        }
    }

    private fun registerDiagnostics() {
        Group("diagnostics.") { nav, _ -> nav.diagnostics }.apply {
            label("connectionState", "连接状态") {
                when (connectionState) {
                    NavConnectionState.STOPPED -> "已停止"
                    NavConnectionState.BINDING -> "绑定中"
                    NavConnectionState.REGISTERING -> "注册中"
                    NavConnectionState.READY -> if (aidlBound) "已连接" else "广播监听中"
                    NavConnectionState.BACKOFF -> "重连中"
                }
            }
            label("turnStatus", "转向数据状态") {
                when (turnStatus) {
                    NavTurnStatus.MISSING -> "未收到"
                    NavTurnStatus.DIRECT -> "当前引导"
                    NavTurnStatus.CLEARED -> "已清除"
                    NavTurnStatus.RETAINED -> "沿用同一路口"
                    NavTurnStatus.OTHER_CHANNEL -> "其他通道"
                    NavTurnStatus.EXPIRED -> "已过期"
                }
            }
            value("aidlBound", "AIDL 已绑定（0/1）") { aidlBound.bit() }
            value("aidlPackets", "AIDL 收包数（快照）") { aidlPackets }
            value("broadcastPackets", "广播收包数（快照）") { broadcastPackets }
            value("lastProtocolId", "最近协议编号") { lastProtocolId.positive() }
            label("seenProtocolIds", "已收协议编号") { seenProtocolIds.joinToString(" ") }
            value("lastPacketElapsedMs", "最近收包时刻（开机后毫秒）") { lastPacketElapsedMs.takeIf { it > 0L } }
            label("lastError", "最近连接错误") { lastError }
            value("pendingVectorIcon", "等待匹配的矢量图标码") { pendingVectorIcon }
            rule("connected", "高德连接就绪") { connectionState == NavConnectionState.READY }
        }
    }

    init {
        registerGuide()
        registerLights()
        registerEvents()
        registerRoad()
        registerDiagnostics()
    }

    val names: Map<String, String> = fields.mapValues { it.value.label }
    val numeric: List<String> = fields.filterValues { it.numeric }.keys.toList()
    val conditions: Map<String, String> = rules.mapValues { it.value.label }

    fun text(key: String, nav: ClusterNavSnapshot, now: Long): String? {
        val field = fields[key] ?: return null
        return field.read(nav, now)?.toString()?.takeIf { it.isNotBlank() } ?: "—"
    }

    fun number(key: String, nav: ClusterNavSnapshot, now: Long): Float? {
        val field = fields[key]?.takeIf { it.numeric } ?: return null
        return (field.read(nav, now) as? Number)?.toFloat()?.takeIf { it.isFinite() }
    }

    fun matches(condition: String, nav: ClusterNavSnapshot, now: Long): Boolean =
        rules[condition]?.test?.invoke(nav, now) == true
}
