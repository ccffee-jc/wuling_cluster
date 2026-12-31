package org.wulingcluster.hub.nav

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTurnStatus

/** 原车 Binder 单独持有候选。停止、断连、车道撤销不能清空其它来源。仅 reducer 线程访问。 */
internal class OemRouteOverlay {
    private var guide: NavGuideData? = null
    val hasGuide: Boolean get() = guide != null
    private var suppliedEta = false
    private var lanes: NavLaneData? = null
    private var tmc: NavTmcData? = null

    fun clear() {
        guide = null
        suppliedEta = false
        lanes = null
        tmc = null
    }

    fun expire(now: Long, stopped: Boolean) {
        val g = guide
        if (g != null) {
            val until = if (stopped) g.expiresAtElapsedMs else minOf(
                g.expiresAtElapsedMs, g.updatedAtElapsedMs + AmapNavStateReducer.TTL_GUIDE_MS,
            )
            if (now >= until) clear()
            else if (g.expiresAtElapsedMs > until) guide = g.copy(expiresAtElapsedMs = until)
        }
        if (now >= (lanes?.expiresAtElapsedMs ?: Long.MAX_VALUE)) lanes = null
        if (now >= (tmc?.expiresAtElapsedMs ?: Long.MAX_VALUE)) tmc = null
    }

    fun nextDeadline() = minOf(
        guide?.expiresAtElapsedMs ?: Long.MAX_VALUE,
        lanes?.expiresAtElapsedMs ?: Long.MAX_VALUE,
        tmc?.expiresAtElapsedMs ?: Long.MAX_VALUE,
    )

    fun accept(event: ParsedNavEvent, now: Long, stopped: Boolean, arrival: (NavGuideData) -> String) {
        expire(now, stopped)
        when (event) {
            is ParsedNavEvent.StateUpdate -> if (event.kind == NavStateKind.NAV_STOP) clear()
            is ParsedNavEvent.GuideUpdate -> {
                val g = event.guide
                val old = guide
                if (event.partialGuide) {
                    // 附件可能晚于下一路口，不能单独启动、续命或重新推算到达时间。
                    if (old == null || old.nextRoadName != g.nextRoadName) return
                    guide = old.copy(
                        turnIcon = if (event.hasTurnFields) g.turnIcon else old.turnIcon,
                        nextNextTurnIcon = g.nextNextTurnIcon, nextSegRemainDis = g.nextSegRemainDis,
                        sapaName = g.sapaName, sapaDist = g.sapaDist, sapaType = g.sapaType,
                        exitNameInfo = g.exitNameInfo, exitDirectionInfo = g.exitDirectionInfo,
                    )
                    return
                }
                if (!event.isNavigationPacket || (g.nextRoadName.isBlank() && g.segRemainDis <= 0 &&
                        g.routeRemainDis <= 0 && g.routeRemainTime <= 0)) return
                if (old != null && (old.nextRoadName != g.nextRoadName ||
                        (old.segRemainDis > 0 && g.segRemainDis > old.segRemainDis))) lanes = null
                val ttl = if (stopped) AmapNavStateReducer.TTL_OEM_STOPPED_GUIDE_MS
                    else AmapNavStateReducer.TTL_GUIDE_MS
                suppliedEta = g.etaText.isNotBlank()
                guide = g.copy(etaText = arrival(g), source = NavChannelSource.AIDL,
                    updatedAtElapsedMs = now, expiresAtElapsedMs = now + ttl)
            }
            is ParsedNavEvent.LanesUpdate -> lanes = event.lanes.takeIf { it.enabled && it.items.isNotEmpty() }
                ?.copy(source = NavChannelSource.AIDL, updatedAtElapsedMs = now,
                    expiresAtElapsedMs = now + AmapNavStateReducer.TTL_LANES_MS)
            is ParsedNavEvent.TmcUpdate -> tmc = event.tmc.takeIf { it.enabled && it.items.isNotEmpty() }
                ?.copy(source = NavChannelSource.AIDL, updatedAtElapsedMs = now,
                    expiresAtElapsedMs = now + AmapNavStateReducer.TTL_TMC_MS)
            else -> Unit
        }
    }

    /** 官方引导独立显示。标准广播只在同一路口补缺，保留它独有的车速、灯数和连续转向。 */
    fun overlay(base: ClusterNavSnapshot, broadcastHasEta: Boolean): ClusterNavSnapshot {
        val g = guide ?: return base
        val b = base.guide
        if (base.isSimulation || base.mode == NavMode.CRUISE || b?.source == NavChannelSource.AIDL) return base
        if (b != null && (b.nextRoadName.isBlank() || b.nextRoadName != g.nextRoadName ||
                (b.routeRemainDis > 0 && g.routeRemainDis > 0 &&
                    kotlin.math.abs(b.routeRemainDis - g.routeRemainDis) > 200))) return base
        // 两个相邻路口可以同名。全程距离仍在减少而本段距离回跳时，不能跨路口借用箭头。
        if (b != null && b.segRemainDis > 0 && g.segRemainDis > 0) {
            val older = if (b.updatedAtElapsedMs < g.updatedAtElapsedMs) b else g
            val newer = if (older === b) g else b
            if (kotlin.math.abs(b.segRemainDis - g.segRemainDis) > 200 ||
                (newer.updatedAtElapsedMs > older.updatedAtElapsedMs &&
                    newer.segRemainDis > older.segRemainDis && newer.routeRemainDis <= older.routeRemainDis)) return base
        }
        val hasSapa = b != null && b.sapaName.isNotBlank()
        val hasExit = b != null && b.exitNameInfo.isNotBlank()
        val supplementTurn = b != null && b.turnIcon <= 0 && b.newTurnIcon <= 0 &&
            base.diagnostics.turnStatus == NavTurnStatus.MISSING && g.turnIcon > 0
        // 两个字段只能来自同一份次转向，不能把另一来源的距离配给本地箭头。
        val supplementNear = b != null && b.nextNextTurnIcon <= 0 && b.nextSegRemainDis <= 0 &&
            g.nextNextTurnIcon > 0 && g.nextSegRemainDis > 0
        val fused = b?.copy(
            turnIcon = if (supplementTurn) g.turnIcon else b.turnIcon,
            nextNextTurnIcon = if (supplementNear) g.nextNextTurnIcon else b.nextNextTurnIcon,
            nextSegRemainDis = if (supplementNear) g.nextSegRemainDis else b.nextSegRemainDis,
            sapaName = if (hasSapa) b.sapaName else g.sapaName,
            sapaDist = if (hasSapa) b.sapaDist else g.sapaDist,
            sapaType = if (hasSapa) b.sapaType else g.sapaType,
            exitNameInfo = if (hasExit) b.exitNameInfo else g.exitNameInfo,
            exitDirectionInfo = if (hasExit) b.exitDirectionInfo else g.exitDirectionInfo,
            routeAllDis = b.routeAllDis.takeIf { it > 0 } ?: g.routeAllDis,
            etaText = if (suppliedEta && !broadcastHasEta) g.etaText else b.etaText.ifBlank { g.etaText },
        ) ?: g
        val turn = when {
            supplementTurn -> NavTurnStatus.OTHER_CHANNEL
            b == null && g.turnIcon > 0 -> NavTurnStatus.DIRECT
            else -> base.diagnostics.turnStatus
        }
        return base.copy(
            mode = NavMode.NAVIGATING,
            guide = fused,
            lanes = base.lanes ?: lanes,
            tmc = base.tmc ?: tmc,
            diagnostics = base.diagnostics.copy(turnStatus = turn),
        )
    }
}
