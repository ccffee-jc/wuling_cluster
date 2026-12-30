package org.wulingcluster.theme

import org.wulingcluster.sdk.*
import org.wulingcluster.theme.ClusterComponent.*

/**
 * 对应 InstrumentExtras.draw 的导航分支。只比较两帧实际使用的内容，不能拿定位包的
 * visibleVersion 或全局定时器让全部导航控件失效。道路滚动由 LiveScene 单独处理。
 */
internal fun navWidgetChanged(
    w: ThemeWidget, old: ClusterNavSnapshot, new: ClusterNavSnapshot,
    now: Long, previous: Long, due: Boolean,
): Boolean {
    val kind = w.component ?: return false
    if (old.mode != new.mode || old.routeEpoch != new.routeEpoch || old.sourceEpoch != new.sourceEpoch ||
        old.isDemo != new.isDemo || old.isSimulation != new.isSimulation
    ) return true
    if (kind == MAP_FULLBLEED) {
        if (due || old.visibleVersion != new.visibleVersion) return true
        if (old === new) return false
        // nav.card 裁入的也是内置全幅地图。未知注册实现可读取完整快照，保留原有刷新语义。
        return when (ThemeVisualRegistry.keyOf(w)) {
            MAP_FULLBLEED.defaultVisualKey, "nav.card" -> mapContentChanged(old, new)
            else -> old != new
        }
    }
    if (new.mode == NavMode.STANDBY) {
        // 兼容仅以版本/到期信号通知刷新的空快照数据源。
        if ((due || old.visibleVersion != new.visibleVersion) && old.versionOnly() && new.versionOnly()) return true
        return kind == NAVIGATION && (old.diagnostics.connectionState != new.diagnostics.connectionState ||
            new.diagnostics.connectionState == NavConnectionState.BACKOFF &&
            old.diagnostics.lastError != new.diagnostics.lastError)
    }
    val guiding = new.mode == NavMode.NAVIGATING
    val a = old.guide
    val b = new.guide
    return when (kind) {
        NAV_LIMIT -> a?.limitedSpeed != b?.limitedSpeed
        NAV_ROAD -> a?.curRoadName != b?.curRoadName
        NAV_SERVICE -> guiding && serviceChanged(a, b)
        NAV_TRIP -> guiding && tripChanged(a, b)
        NAV_TRAFFIC -> guiding && trafficChanged(old.tmc, new.tmc, previous, now)
        NAV_TURN -> guiding && (a != null || b != null) && (turnChanged(a, b) ||
            guidanceChanged(old, new, previous, now))
        NAV_LIGHT -> lightChanged(old, new, previous, now)
        NAV_EVENTS -> eventChanged(old, new, previous, now)
        NAV_LANES -> roadChanged(old, new, previous, now)
        NAVIGATION -> a?.limitedSpeed != b?.limitedSpeed ||
            roadChanged(old, new, previous, now) || lightChanged(old, new, previous, now) ||
            eventChanged(old, new, previous, now) ||
            if (guiding) turnChanged(a, b) || tripChanged(a, b) || serviceChanged(a, b) ||
                trafficChanged(old.tmc, new.tmc, previous, now)
            else a?.curRoadName != b?.curRoadName
        else -> false
    }
}

/** 忽略诊断统计和下次唤醒时间。兼容未递增 visibleVersion 的源，仍核对导航内容与完整轨迹。 */
private fun mapContentChanged(old: ClusterNavSnapshot, new: ClusterNavSnapshot): Boolean {
    val a = old.location
    val b = new.location
    return old.guide != new.guide || old.trafficLight != new.trafficLight ||
        old.camera != new.camera || old.safetyAlert != new.safetyAlert || old.tmc != new.tmc ||
        old.lanes != new.lanes || old.maneuverVector != new.maneuverVector ||
        old.routeOverview != new.routeOverview ||
        (a !== b && (a == null || b == null || a.valid != b.valid || a.lat != b.lat || a.lon != b.lon ||
            a.bearingDeg != b.bearingDeg || a.speedKmh != b.speedKmh || a.trail != b.trail))
}

private fun ClusterNavSnapshot.versionOnly() =
    roadVisibleVersion == null && guide == null && location == null && trafficLight == null &&
        lanes == null && maneuverVector == null && camera == null && safetyAlert == null &&
        tmc == null && routeOverview == null

private fun tripChanged(a: NavGuideData?, b: NavGuideData?) =
    a?.routeRemainDis != b?.routeRemainDis || a?.routeRemainTime != b?.routeRemainTime ||
        a?.etaText != b?.etaText

private fun serviceChanged(a: NavGuideData?, b: NavGuideData?): Boolean {
    val before = a?.takeIf { F510sNavWidgetLayout.hasVisibleService(it) }
    val after = b?.takeIf { F510sNavWidgetLayout.hasVisibleService(it) }
    return before?.sapaDist != after?.sapaDist || before?.sapaName != after?.sapaName ||
        before?.sapaType != after?.sapaType
}

private fun turnChanged(a: NavGuideData?, b: NavGuideData?) =
    a?.segRemainDis != b?.segRemainDis || a?.nextSegRemainDis != b?.nextSegRemainDis ||
        a?.nextNextTurnIcon != b?.nextNextTurnIcon || a?.nextRoadName != b?.nextRoadName ||
        a?.curRoadName != b?.curRoadName || a?.exitNameInfo != b?.exitNameInfo ||
        a?.exitDirectionInfo != b?.exitDirectionInfo

private fun ClusterNavSnapshot.vectorAt(time: Long) = maneuverVector?.takeIf {
    (it.routeEpoch == 0L || routeEpoch == 0L || it.routeEpoch == routeEpoch) &&
        (it.expiresAtElapsedMs <= 0L || time < it.expiresAtElapsedMs)
}

private fun guidanceChanged(old: ClusterNavSnapshot, new: ClusterNavSnapshot, previous: Long, now: Long): Boolean {
    val a = old.guide
    val b = new.guide
    return a?.newTurnIcon != b?.newTurnIcon || a?.turnIcon != b?.turnIcon ||
        a?.roundAboutNum != b?.roundAboutNum ||
        !F510sNavVisualGeometry.isSameManeuverCache(old.vectorAt(previous), new.vectorAt(now))
}

private fun roadChanged(old: ClusterNavSnapshot, new: ClusterNavSnapshot, previous: Long, now: Long): Boolean {
    // 路面仅模拟/离线回退时可能使用定位速度，坐标、时间戳和轨迹不参与绘制。
    if ((old.location?.speedKmh ?: 0f) != (new.location?.speedKmh ?: 0f)) return true
    return old.activeLanes(previous)?.items != new.activeLanes(now)?.items ||
        (new.mode == NavMode.NAVIGATING && guidanceChanged(old, new, previous, now))
}

private fun trafficChanged(old: NavTmcData?, new: NavTmcData?, previous: Long, now: Long): Boolean {
    fun NavTmcData.visible(time: Long) = enabled && items.isNotEmpty() &&
        (expiresAtElapsedMs <= 0L || time < expiresAtElapsedMs)
    val a = old?.takeIf { it.visible(previous) }
    val b = new?.takeIf { it.visible(now) }
    return a?.totalDistance != b?.totalDistance || a?.remainDistance != b?.remainDistance ||
        a?.finishDistance != b?.finishDistance || a?.items != b?.items
}

private fun eventChanged(old: ClusterNavSnapshot, new: ClusterNavSnapshot, previous: Long, now: Long): Boolean {
    // 安全设施优先，过期后必须立即露出仍有效的电子眼。
    val first = old.safetyAlert?.takeIf { it.isValidAt(previous) }
    val last = new.safetyAlert?.takeIf { it.isValidAt(now) }
    if (first != null || last != null) return first?.facilityType != last?.facilityType ||
        first?.distanceMeters != last?.distanceMeters
    val a = old.camera?.takeIf { it.isValidAt(previous) }
    val b = new.camera?.takeIf { it.isValidAt(now) }
    if (a == null || b == null) return a !== b
    return !a.sameDisplayAs(b)
}

private fun lightChanged(old: ClusterNavSnapshot, new: ClusterNavSnapshot, previous: Long, now: Long): Boolean {
    val a = old.trafficLight?.takeUnless { it.isExpiredAt(previous) }
    val b = new.trafficLight?.takeUnless { it.isExpiredAt(now) }
    if (a == null || b == null) return a !== b
    if (new.mode == NavMode.NAVIGATING && guidanceChanged(old, new, previous, now)) return true
    if (a.items.size != b.items.size) return true
    if (a.items.isEmpty()) {
        val logic = F510sAmapNavVectorLogic
        if (a.isUntimedGreenActive(previous) != b.isUntimedGreenActive(now)) return true
        val phase = logic.resolveTrafficLightPhase(a, previous)
        return phase != logic.resolveTrafficLightPhase(b, now) || a.dir != b.dir || a.waitRound != b.waitRound ||
            logic.resolveTrafficLightDisplaySec(a, phase, previous) != logic.resolveTrafficLightDisplaySec(b, phase, now)
    }
    // 灯组可能同向冲突，任一方向归零后都要重新裁决，不能只比较首项。
    for (i in a.items.indices) {
        val x = a.items[i]
        val y = b.items[i]
        if (x.dir != y.dir || x.status != y.status || x.waitRound != y.waitRound ||
            (x.redCountDownSec > 0) != (y.redCountDownSec > 0) ||
            (x.greenLastSec > 0) != (y.greenLastSec > 0) ||
            a.isUntimedGreenActive(previous, x) != b.isUntimedGreenActive(now, y) ||
            a.itemRemainingSec(x, previous) != b.itemRemainingSec(y, now)
        ) return true
    }
    return false
}
