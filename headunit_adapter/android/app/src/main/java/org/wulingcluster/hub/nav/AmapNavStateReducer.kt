package org.wulingcluster.hub.nav

import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.AIDL_PREFERENCE_WINDOW_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.CRUISE_EXIT_CONFIRM_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.END_BARRIER_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.LANE_TURN_PREFETCH_GRACE_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TRAIL_MAX_AGE_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TRAIL_MAX_DISTANCE_M
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TRAIL_MAX_POINTS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TRAIL_MIN_STEP_M
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TRAIL_REANCHOR_GAP_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TRAIL_REANCHOR_JUMP_M
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_CAMERA_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_GUIDE_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_LANES_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_LOCATION_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_MANEUVER_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_OEM_STOPPED_GUIDE_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_REGULAR_CAMERA_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_ROUTE_OVERVIEW_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_SAFETY_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_TMC_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.TTL_TRAFFIC_LIGHT_MS
import org.wulingcluster.hub.nav.AmapNavStateReducer.Companion.haversineMeters
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavDiagnostics
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavRouteOverviewData
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.sdk.NavTrailPoint
import org.wulingcluster.sdk.NavTurnStatus
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private fun ParsedNavEvent.isFactoryBinder() = source == NavChannelSource.AIDL &&
    protocolId in PsmapNavSession.PROTO_STATE..PsmapNavSession.PROTO_TMC

/** 每张地图独立保留候选。后台地图按原始收包时间过期，重新选中时不重放报文、不延长时限。 */
private class NavMapSession(private val localTime: () -> ZonedDateTime) {

    // 只在有效引导到达时估算。刷新画面或重选通道时沿用同一时刻，避免到达时间随每次重绘后移。
    private fun arrivalText(guide: NavGuideData): String {
        if (guide.etaText.isNotBlank()) return guide.etaText
        if (guide.routeRemainTime <= 0) return ""
        val now = localTime()
        val arrival = now.plusSeconds(guide.routeRemainTime.toLong())
        val days = arrival.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()
        // 主题仅支持两位天数，不让异常大值（如 Int.MAX_VALUE）被误读为今日时刻。
        if (days !in 0L..99L) return ""
        val hhmm = arrival.format(ARRIVAL_FORMAT)
        return if (days == 0L) hhmm else "+$days $hhmm"
    }

    private val oemRoute = OemRouteOverlay()

    private class DualChannelSlot<T> {
        var aidl: T? = null
        var broadcast: T? = null

        fun put(source: NavChannelSource, value: T) {
            when (source) {
                NavChannelSource.AIDL -> aidl = value
                NavChannelSource.BROADCAST -> broadcast = value
                else -> aidl = value
            }
        }

        fun clear() {
            aidl = null
            broadcast = null
        }
    }

    private var routeEpoch = 0L
    private var isNavigating = false
    private var isCruising = false
    var broadcastHasEta = false
        private set
    private var cruiseStartedAfterNavEnd = false
    // 普通巡航的路名不设超时。仅在疑似退出、数据源更换或空巡航时等待新的巡航证据。
    private var cruiseRecheckAtMs = Long.MAX_VALUE
    private var emptyCruiseExpiresAtMs = Long.MAX_VALUE
    private var resumeEmptyCruiseOnLight = false
    private var cruiseStopBarrierUntilMs = 0L
    private var isSimulation = false
    private var endBarrierUntilElapsedMs = 0L
    private var autoEndBarrierUntilMs = 0L
    private var navigationExpiresAtMs = Long.MAX_VALUE
    private var vehicleStopped = false
    private var movingExpiryMs = Long.MAX_VALUE
    private var routeDestination = ""
    private var routeEnded = false
    private var aidlGuidePreferredUntilMs = -1L

    // 实车 30200 的组合提示，不把任何一个 autoStatus 当成确定的导航启停命令。
    private data class ExitHint(val primary: Boolean, val atMs: Long)
    private var lastExitHint: ExitHint? = null
    private var pendingAutoExitAtMs = Long.MAX_VALUE

    private val guides = NavGuideArbitrator()
    private val lanesSlot = DualChannelSlot<NavLaneData>()
    private val maneuverSlot = DualChannelSlot<NavManeuverVectorData>()
    private val lightSlot = DualChannelSlot<NavTrafficLightData>()
    private val intervalCameraSlot = DualChannelSlot<NavCameraAlertData>()
    private val regularCameraSlot = DualChannelSlot<NavCameraAlertData>()
    // 引导包会把普通眼和区间起终点放在同一字段。独立 80105/13019 的区间进度可与普通眼并存。
    private val guideIntervalSources = mutableSetOf<NavChannelSource>()
    private val safetySlot = DualChannelSlot<NavSafetyAlertData>()
    private val tmcSlot = DualChannelSlot<NavTmcData>()
    private val overviewSlot = DualChannelSlot<NavRouteOverviewData>()
    private val locationSlot = DualChannelSlot<NavLocationData>()

    private var curRoadFallback = ""
    private var curRoadSource = NavChannelSource.NONE
    private var curRoadUpdatedAtMs = 0L
    private var curRoadExpiresAtMs = 0L
    private var tmcFromOverviewFallback = false
    private var pendingManeuver: NavManeuverVectorData? = null
    private var laneRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var aidlLaneRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var lightRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var aidlLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var broadcastLightRevokeWatermarkElapsedMs = Long.MIN_VALUE

    private val trailBuffer = ArrayDeque<NavTrailPoint>()
    private var cachedTrail: List<NavTrailPoint>? = null
    private var roadDeadline = Long.MAX_VALUE
    var frame = ClusterNavSnapshot.EMPTY
        private set
    private var dirty = false

    val hasRoute: Boolean get() = frame.mode == NavMode.NAVIGATING &&
        (guides.current != null || oemRoute.hasGuide)
    val hasPerception: Boolean get() = frame.trafficLight != null || frame.camera != null ||
        frame.lanes != null || frame.safetyAlert != null
    val hasCruise: Boolean get() = frame.mode == NavMode.CRUISE &&
        (frame.guide != null || hasPerception)

    fun prefersAidl(now: Long) = now <= aidlGuidePreferredUntilMs

    fun supplement(base: ClusterNavSnapshot, hasEta: Boolean) = oemRoute.overlay(base, hasEta)

    fun disconnectBinder() {
        oemRoute.clear()
        dirty = true
    }

    fun setStopped(stopped: Boolean) {
        vehicleStopped = stopped
        if (stopped) return
        if (movingExpiryMs != Long.MAX_VALUE) {
            navigationExpiresAtMs = movingExpiryMs
            movingExpiryMs = Long.MAX_VALUE
        }
        dirty = true
    }

    fun connectionChanged(bumpSourceEpoch: Boolean, nowElapsedMs: Long): Long {
        dirty = true
        if (bumpSourceEpoch) {
            resumeEmptyCruiseOnLight = false
            pendingManeuver = null
            clearExitHints()
            autoEndBarrierUntilMs = 0L
            aidlGuidePreferredUntilMs = -1L
        }
        if (isCruising && !isNavigating) {
            // READY 会补查 30407。反复重试不能无限延长旧会话，且静默时也必须唤醒定时器。
            cruiseRecheckAtMs = minOf(cruiseRecheckAtMs, nowElapsedMs + TTL_GUIDE_MS)
        }
        return cruiseRecheckAtMs
    }

    fun accumulateLocation(event: ParsedNavEvent.LocationUpdate, atMs: Long) {
        dirty = true
        applyLocation(event, atMs)
    }

    fun accept(event: ParsedNavEvent, nowElapsedMs: Long) {
        dirty = true
        val inEndBarrier = nowElapsedMs < endBarrierUntilElapsedMs || nowElapsedMs < autoEndBarrierUntilMs

        // 这四个内部编号只由已校验的原车 Binder 产生，普通广播不能伪装此通道。
        if (event.isFactoryBinder()) {
            if (!inEndBarrier && !isSimulation) {
                oemRoute.accept(event, nowElapsedMs, vehicleStopped, ::arrivalText)
                // 仅有效的完整引导可以结束同一地图的旧巡航。
                if (isCruising && !isNavigating && oemRoute.hasGuide) stopCruise(enteringRoute = true)
            }
            return
        }
        when (event) {
            is ParsedNavEvent.StateUpdate -> {
                applyStateUpdate(event, nowElapsedMs)
                if (isCruising && !isNavigating &&
                    (event.kind == NavStateKind.CRUISE_START || event.kind == NavStateKind.OTHER)
                ) {
                    recordRoad(event.curRoadName, event.source, nowElapsedMs)
                }
                event.location?.let { putLocationCandidate(event.source, it, nowElapsedMs) }
            }
            is ParsedNavEvent.GuideUpdate -> {
                val effectiveNavPacket = event.isNavigationPacket && event.guideType != 2
                val changedDestination = effectiveNavPacket && conflictsWithDestination(event.guide.endPoiName)
                // 槽位优先级只影响显示；还须避免旧广播先于选槽就撤销 AIDL 巡航或切回旧终点。
                val conflictingBroadcast = event.source == NavChannelSource.BROADCAST && prefersAidl(nowElapsedMs) &&
                    when {
                        event.guideType == 2 -> isNavigating
                        effectiveNavPacket -> !isNavigating || changedDestination || guides.isPreviousJunction(event.guide)
                        else -> false
                    }
                val staleCruise = !effectiveNavPacket && nowElapsedMs < cruiseStopBarrierUntilMs
                if ((!inEndBarrier || event.guideType == 2) && !conflictingBroadcast && !staleCruise) {
                    if (event.guideType == 2) {
                        if (isNavigating) leaveNavigation()
                        confirmCruise(nowElapsedMs)
                    } else if (effectiveNavPacket) {
                        // 两次明确终点不同，即便退出通知丢失或仍在确认期，也不能续用原路线。
                        if (changedDestination) clearRoadFallback()
                        if (!isNavigating || changedDestination) {
                            enterNavigation(event.guideType == 1, nowElapsedMs)
                        } else {
                            // 即使画面没有变化，有效引导也能续期；定位、状态、空引导均不能续期。
                            clearExitHints()
                        }
                        // 原车静止时实测约 60–61 秒才推一次。地图和仪表均确认静止才延长，
                        // 一旦起步或车况失联，按原始收包时刻恢复 12 秒期限。
                        val hold = event.oemBroadcast && event.guide.mapSpeed == 0 && vehicleStopped
                        movingExpiryMs = if (hold) nowElapsedMs + TTL_GUIDE_MS else Long.MAX_VALUE
                        navigationExpiresAtMs = nowElapsedMs + if (hold) TTL_OEM_STOPPED_GUIDE_MS else TTL_GUIDE_MS
                        if (event.guide.endPoiName.isNotEmpty()) routeDestination = event.guide.endPoiName
                    } else if (!isNavigating && event.guideType == -1 && event.guide.curRoadName.isNotEmpty() &&
                        (event.guide.limitedSpeed > 0 || event.camera?.active == true)
                    ) {
                        // 旧版冷接入可能没有 type；只有路名的普通定位不能启动或恢复巡航。
                        confirmCruise(nowElapsedMs)
                    }
                    if (event.source == NavChannelSource.AIDL && (effectiveNavPacket || event.guideType == 2)) {
                        aidlGuidePreferredUntilMs = nowElapsedMs + AIDL_PREFERENCE_WINDOW_MS
                    }

                    val hasCruiseGuideContent =
                        event.guide.curRoadName.isNotEmpty() || event.guide.limitedSpeed > 0
                    if (effectiveNavPacket || (!isNavigating && isCruising && hasCruiseGuideContent)) {
                        if (!effectiveNavPacket) recordRoad(event.guide.curRoadName, event.source, nowElapsedMs)
                        // 巡航包可能带有上一条路线的图标、目的地和剩余距离，只接收巡航字段。
                        val g = if (effectiveNavPacket) event.guide.copy(
                            etaText = arrivalText(event.guide),
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = navigationExpiresAtMs,
                            source = event.source,
                        ) else NavGuideData(
                            // 巡航路名独立保留，限速等短时字段仍按引导期限失效。
                            limitedSpeed = event.guide.limitedSpeed,
                            roadType = event.guide.roadType,
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = nowElapsedMs + TTL_GUIDE_MS,
                            source = event.source,
                        )
                        if (event.source == NavChannelSource.BROADCAST) {
                            broadcastHasEta = event.guide.etaText.isNotBlank()
                        }
                        guides.put(event, g)
                    }
                    event.camera?.let { putCameraCandidate(event.source, it, nowElapsedMs, fromGuide = true) }
                }
                event.location?.let { putLocationCandidate(event.source, it, nowElapsedMs) }
            }
            is ParsedNavEvent.LanesUpdate -> {
                // 保留冷接入的先到车道；结束路线后只接收不带导航特征的巡航车道。
                if (!inEndBarrier && (!routeEnded || (isCruising && !event.hasNaviLaneSignature))) {
                    applyLanesUpdate(event, nowElapsedMs)
                }
            }
            is ParsedNavEvent.ManeuverVectorUpdate -> {
                if (isNavigating) {
                    pendingManeuver = event.maneuver.copy(
                        routeEpoch = routeEpoch,
                        updatedAtElapsedMs = nowElapsedMs,
                        expiresAtElapsedMs = nowElapsedMs + TTL_MANEUVER_MS,
                        source = event.source,
                    )
                }
            }
            is ParsedNavEvent.TmcUpdate -> {
                if (isNavigating) {
                    tmcFromOverviewFallback = false
                    tmcSlot.put(
                        event.source,
                        event.tmc.copy(
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = nowElapsedMs + TTL_TMC_MS,
                            source = event.source,
                        ),
                    )
                }
            }
            is ParsedNavEvent.RouteOverviewUpdate -> {
                if (isNavigating && !conflictsWithDestination(event.overview.endPoiName)) {
                    // 部分 30407 不含终点，允许本次会话的 30005 补充，缺字段不抹掉已知终点。
                    if (routeDestination.isEmpty()) routeDestination = event.overview.endPoiName
                    overviewSlot.put(
                        event.source,
                        event.overview.copy(
                            routeEpoch = routeEpoch,
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = nowElapsedMs + TTL_ROUTE_OVERVIEW_MS,
                            source = event.source,
                        ),
                    )
                    val fallbackTmc = event.initialTmc
                    if (fallbackTmc != null && fallbackTmc.enabled && fallbackTmc.items.isNotEmpty()) {
                        val existing = pickActive(tmcSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
                        if (existing == null || tmcFromOverviewFallback || !existing.enabled || existing.items.isEmpty()) {
                            tmcFromOverviewFallback = true
                            tmcSlot.put(
                                event.source,
                                fallbackTmc.copy(
                                    updatedAtElapsedMs = nowElapsedMs,
                                    expiresAtElapsedMs = nowElapsedMs + TTL_TMC_MS,
                                    source = event.source,
                                ),
                            )
                        }
                    }
                }
            }
            is ParsedNavEvent.TrafficLightUpdate -> {
                if ((isCruising || !inEndBarrier) && (isNavigating || nowElapsedMs >= cruiseStopBarrierUntilMs)) {
                    val allowsUntimed = isCruising && !isNavigating &&
                        event.protocolId == AmapNavProtocolParser.PROTO_TRAFFIC_LIGHT
                    // 非巡航的双零仍走原来的无信号撤销路径，混合灯组保留其它方向。
                    val light = if (allowsUntimed) event.light else event.light.withoutUntimedGreen() ?: NavTrafficLightData()
                    putTrafficLightCandidate(event.source, light, nowElapsedMs)
                }
            }
            is ParsedNavEvent.CameraUpdate -> {
                if ((isCruising || !inEndBarrier) && (isNavigating || nowElapsedMs >= cruiseStopBarrierUntilMs)) {
                    putCameraCandidate(event.source, event.camera, nowElapsedMs)
                }
            }
            is ParsedNavEvent.SafetyFacilityUpdate -> {
                // 导航结束仍处于巡航态时，旧路线事件已清且新巡航 30425 不被旧导航 END_BARRIER_MS 误挡
                if (isCruising || !inEndBarrier) {
                    putSafetyCandidate(event.source, event.safety, nowElapsedMs)
                }
            }
            is ParsedNavEvent.LocationUpdate -> applyLocation(event, nowElapsedMs)
            is ParsedNavEvent.RoadNameUpdate -> recordRoad(event.curRoadName, event.source, nowElapsedMs)
            is ParsedNavEvent.UnhandledPacket -> Unit
        }
    }

    private fun applyStateUpdate(event: ParsedNavEvent.StateUpdate, nowElapsedMs: Long) {
        when (event.kind) {
            NavStateKind.NAV_START -> {
                endBarrierUntilElapsedMs = 0L
                autoEndBarrierUntilMs = 0L
                if (pendingAutoExitAtMs != Long.MAX_VALUE) leaveNavigation()
                if (!isNavigating) {
                    enterNavigation(event.isSimulation, nowElapsedMs)
                } else {
                    clearExitHints()
                    isSimulation = event.isSimulation
                }
            }
            NavStateKind.NAV_STOP -> {
                oemRoute.clear()
                // 已切到巡航时，迟到的导航结束包不能清掉巡航路名和新灯组。
                if (isNavigating || !isCruising) {
                    leaveNavigation()
                    clearPerceptionSubdomains()
                }
                endBarrierUntilElapsedMs = nowElapsedMs + END_BARRIER_MS
                autoEndBarrierUntilMs = 0L
            }
            NavStateKind.CRUISE_START -> if (!oemRoute.hasGuide) confirmCruise(nowElapsedMs)
            NavStateKind.CRUISE_STOP -> {
                stopCruise()
                cruiseStopBarrierUntilMs = nowElapsedMs + END_BARRIER_MS
            }
            NavStateKind.AUTO_STATUS -> applyAutoStatus(event.rawState, nowElapsedMs)
            NavStateKind.OTHER -> Unit
        }
    }

    private fun confirmCruise(nowElapsedMs: Long) {
        oemRoute.clear()
        resumeEmptyCruiseOnLight = false
        isCruising = true
        cruiseStartedAfterNavEnd = !isNavigating
        cruiseStopBarrierUntilMs = 0L
        cruiseRecheckAtMs = Long.MAX_VALUE
        emptyCruiseExpiresAtMs = nowElapsedMs + TTL_GUIDE_MS
    }

    private fun stopCruise(allowLightResume: Boolean = false, enteringRoute: Boolean = false) {
        resumeEmptyCruiseOnLight = allowLightResume
        isCruising = false
        cruiseStartedAfterNavEnd = false
        if (!isNavigating) clearNavSubdomains(enteringRoute)
    }

    private fun expireSessions(nowElapsedMs: Long) {
        expireNavigation(nowElapsedMs)
        if (!isCruising || isNavigating) return
        if (nowElapsedMs >= cruiseRecheckAtMs) {
            stopCruise()
        } else if (nowElapsedMs >= emptyCruiseExpiresAtMs) {
            // 无路名且路口间隔较长时隐藏空标题，下一路口的有效灯仍可显示。
            stopCruise(allowLightResume = true)
        }
    }

    private fun applyAutoStatus(code: Int, nowElapsedMs: Long) {
        // 9.5 的 autoStatus 与 state 不同。25 也出现在导航结束序列中，只能提示复核巡航。
        if (code == 25 && isCruising && !isNavigating &&
            nowElapsedMs >= maxOf(autoEndBarrierUntilMs, endBarrierUntilElapsedMs)
        ) {
            cruiseRecheckAtMs = minOf(cruiseRecheckAtMs, nowElapsedMs + CRUISE_EXIT_CONFIRM_MS)
            return
        }
        // 16 在实车重进阶段出现。只允许结束已配对的旧路线、解除推断屏障，
        // 不直接启动导航，也不能解除旧版 NAV_STOP 的明确屏障。
        if (code == 16) {
            if (pendingAutoExitAtMs != Long.MAX_VALUE) leaveNavigation()
            clearExitHints()
            autoEndBarrierUntilMs = 0L
            return
        }
        if (!isNavigating || pendingAutoExitAtMs != Long.MAX_VALUE) return
        // 实车退出阶段的相关性规则，非官方枚举。两个不同组的提示须在同一短窗内出现。
        val primary = when (code) {
            17 -> true
            1113, 1316, 1308 -> false
            else -> return
        }
        val prev = lastExitHint
        if (prev != null && prev.primary != primary && nowElapsedMs - prev.atMs in 0L..AUTO_EXIT_PAIR_WINDOW_MS) {
            pendingAutoExitAtMs = nowElapsedMs + AUTO_EXIT_CONFIRM_MS
            lastExitHint = null
        } else {
            lastExitHint = ExitHint(primary, nowElapsedMs)
        }
    }

    private fun clearExitHints() {
        lastExitHint = null
        pendingAutoExitAtMs = Long.MAX_VALUE
    }

    private fun expireNavigation(nowElapsedMs: Long) {
        if (!isNavigating || nowElapsedMs < minOf(navigationExpiresAtMs, pendingAutoExitAtMs)) return
        // 以实际截止点起算，避免迟到的定时回调再多挡 2.5s。纯引导失联不设屏障。
        if (pendingAutoExitAtMs <= navigationExpiresAtMs) {
            autoEndBarrierUntilMs = pendingAutoExitAtMs + END_BARRIER_MS
        }
        leaveNavigation()
    }

    private fun conflictsWithDestination(destination: String): Boolean =
        destination.isNotEmpty() && routeDestination.isNotEmpty() && destination != routeDestination

    private fun leaveNavigation() {
        cruiseStartedAfterNavEnd = false
        if (isNavigating) {
            routeEpoch++
            clearCameras()
        }
        routeEnded = true
        isNavigating = false
        isSimulation = false
        clearRouteSubdomains()
        clearRoadFallback()
    }

    private fun enterNavigation(simulation: Boolean, nowElapsedMs: Long) {
        if (isNavigating) clearCameras() // 导航中切换目的地，旧线路拍照不能沿用。
        if (isCruising) {
            clearRoadFallback()
            clearCruiseGreen()
        }
        resumeEmptyCruiseOnLight = false
        cruiseRecheckAtMs = Long.MAX_VALUE
        emptyCruiseExpiresAtMs = Long.MAX_VALUE
        routeEpoch++
        routeEnded = false
        isNavigating = true
        isSimulation = simulation
        // 进入新导航仅清路线域，保留冷接入或巡航时仍有效的感知提醒。
        clearRouteSubdomains()
        navigationExpiresAtMs = nowElapsedMs + TTL_GUIDE_MS
    }

    private fun selectJunction(nowElapsedMs: Long) {
        val changed = guides.select(nowElapsedMs)
        if (!isNavigating) return
        if (changed) {
            // 已绑定旧路口的矢量即使同图标、刚到达也不可复用。仅允许尚未绑定的抢先包。
            maneuverSlot.clear()
            clearStaleLanesOnTurnSwitch(nowElapsedMs)
        }
        val pending = pendingManeuver ?: return
        if (nowElapsedMs - pending.updatedAtElapsedMs > MANEUVER_PREFETCH_GRACE_MS ||
            guides.status == NavTurnStatus.CLEARED || guides.status == NavTurnStatus.EXPIRED
        ) {
            pendingManeuver = null
            return
        }
        val guide = guides.current ?: return
        if (!guide.acceptsManeuverIcon(pending.iconId) ||
            (changed && (pending.iconId <= 0 || (guide.turnIcon <= 0 && guide.newTurnIcon <= 0)))
        ) {
            if (changed) pendingManeuver = null
            return
        }
        maneuverSlot.put(pending.source, pending)
        pendingManeuver = null
    }

    private fun clearStaleLanesOnTurnSwitch(nowElapsedMs: Long) {
        val aidl = lanesSlot.aidl
        if (aidl != null && (nowElapsedMs - aidl.updatedAtElapsedMs) > LANE_TURN_PREFETCH_GRACE_MS) {
            lanesSlot.aidl = null
        }
        val broadcast = lanesSlot.broadcast
        if (broadcast != null && (nowElapsedMs - broadcast.updatedAtElapsedMs) > LANE_TURN_PREFETCH_GRACE_MS) {
            lanesSlot.broadcast = null
        }
    }

    private fun applyLanesUpdate(event: ParsedNavEvent.LanesUpdate, nowElapsedMs: Long) {
        val effectiveEnabled = event.lanes.enabled && event.lanes.items.isNotEmpty()
        if (!effectiveEnabled) {
            if (nowElapsedMs > laneRevokeWatermarkElapsedMs) {
                laneRevokeWatermarkElapsedMs = nowElapsedMs
            }
            if (event.source == NavChannelSource.AIDL && nowElapsedMs > aidlLaneRevokeWatermarkElapsedMs) {
                aidlLaneRevokeWatermarkElapsedMs = nowElapsedMs
            }
            // 清除另一通道早于等于撤销水位的滞留车道槽，防止优先窗结束后复活旧车道
            if (event.source != NavChannelSource.AIDL) {
                val oldAidl = lanesSlot.aidl
                if (oldAidl != null && oldAidl.updatedAtElapsedMs <= laneRevokeWatermarkElapsedMs) {
                    lanesSlot.aidl = null
                }
            }
            if (event.source != NavChannelSource.BROADCAST) {
                val oldBroadcast = lanesSlot.broadcast
                if (oldBroadcast != null && oldBroadcast.updatedAtElapsedMs <= laneRevokeWatermarkElapsedMs) {
                    lanesSlot.broadcast = null
                }
            }
            lanesSlot.put(
                event.source,
                NavLaneData(
                    enabled = false,
                    items = emptyList(),
                    updatedAtElapsedMs = nowElapsedMs,
                    expiresAtElapsedMs = nowElapsedMs + TTL_LANES_MS,
                    source = event.source,
                ),
            )
            return
        }

        // 防旧广播复活：早于等于撤销水位，或处于 AIDL 显式关闭后优先窗内的广播启用包直接拦截
        if (event.source == NavChannelSource.BROADCAST) {
            if (laneRevokeWatermarkElapsedMs != Long.MIN_VALUE && nowElapsedMs <= laneRevokeWatermarkElapsedMs) {
                return
            }
            if (aidlLaneRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                (nowElapsedMs - aidlLaneRevokeWatermarkElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS
            ) {
                return
            }
        } else if (event.source == NavChannelSource.AIDL) {
            if (aidlLaneRevokeWatermarkElapsedMs != Long.MIN_VALUE && nowElapsedMs >= aidlLaneRevokeWatermarkElapsedMs) {
                aidlLaneRevokeWatermarkElapsedMs = Long.MIN_VALUE
            }
        }

        val resolvedItems = if (
            event.singleDirAdvisedMask != 0 &&
            (isNavigating || event.hasNaviLaneSignature)
        ) {
            event.lanes.items.mapIndexed { index, item ->
                if (index < 32 && ((event.singleDirAdvisedMask ushr index) and 1) != 0 && !item.advised) {
                    item.copy(advised = true)
                } else {
                    item
                }
            }
        } else {
            event.lanes.items
        }

        lanesSlot.put(
            event.source,
            event.lanes.copy(
                enabled = true,
                items = resolvedItems,
                updatedAtElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = nowElapsedMs + TTL_LANES_MS,
                source = event.source,
            ),
        )
    }

    private fun applyLocation(event: ParsedNavEvent.LocationUpdate, now: Long) {
        putLocationCandidate(event.source, event.location, now)
        if (isCruising && !isNavigating) {
            recordRoad(event.curRoadName, event.source, now)
        }
    }

    // 同一次巡航只用非空路名替换上次结果。空定位、限速、灯组和通道重连都不清空路名。
    private fun recordRoad(name: String, source: NavChannelSource, now: Long) {
        if (name.isBlank() || (!isNavigating && now < cruiseStopBarrierUntilMs)) return
        val cruise = isCruising && !isNavigating
        // 导航结束保护期内，只有明确开启的新巡航能接收路名。旧路线的引导仍受原屏障约束。
        if ((now < endBarrierUntilElapsedMs || now < autoEndBarrierUntilMs) &&
            !(cruise && cruiseStartedAfterNavEnd)
        ) return
        if (cruise && source == NavChannelSource.BROADCAST && curRoadSource == NavChannelSource.AIDL &&
            now - curRoadUpdatedAtMs <= AIDL_PREFERENCE_WINDOW_MS
        ) return
        curRoadFallback = name
        curRoadSource = source
        curRoadUpdatedAtMs = now
        curRoadExpiresAtMs = if (cruise) Long.MAX_VALUE else now + TTL_LOCATION_MS
    }

    private fun clearRoadFallback() {
        curRoadFallback = ""
        curRoadSource = NavChannelSource.NONE
        curRoadUpdatedAtMs = 0L
        curRoadExpiresAtMs = 0L
    }

    private fun clearCruiseGreen() {
        lightSlot.aidl = lightSlot.aidl?.withoutUntimedGreen()
        lightSlot.broadcast = lightSlot.broadcast?.withoutUntimedGreen()
    }

    private fun clearNavSubdomains(enteringRoute: Boolean = false) {
        cruiseRecheckAtMs = Long.MAX_VALUE
        emptyCruiseExpiresAtMs = Long.MAX_VALUE
        cruiseStartedAfterNavEnd = false
        clearRouteSubdomains()
        clearRoadFallback()
        // 接入新路线时保留尚未过期的真实灯态和预警。
        if (enteringRoute) clearCruiseGreen() else clearPerceptionSubdomains()
    }

    /** 仅清理导航路线域（guide / lanes / maneuver / tmc / overview 及路口/撤销状态）。 */
    private fun clearRouteSubdomains() {
        navigationExpiresAtMs = Long.MAX_VALUE
        movingExpiryMs = Long.MAX_VALUE
        routeDestination = ""
        aidlGuidePreferredUntilMs = -1L
        clearExitHints()
        broadcastHasEta = false
        guides.clear()
        lanesSlot.clear()
        maneuverSlot.clear()
        tmcSlot.clear()
        tmcFromOverviewFallback = false
        overviewSlot.clear()
        pendingManeuver = null
        laneRevokeWatermarkElapsedMs = Long.MIN_VALUE
        aidlLaneRevokeWatermarkElapsedMs = Long.MIN_VALUE
    }

    /** 清理感知事件域（红绿灯 / 区间与普通电子眼 / 30425 安全设施）。 */
    private fun clearPerceptionSubdomains() {
        lightSlot.clear()
        clearCameras()
        safetySlot.clear()
        lightRevokeWatermarkElapsedMs = Long.MIN_VALUE
        aidlLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
        broadcastLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
    }

    private fun NavTrafficLightData.withoutUntimedGreen(confirmedBy: NavTrafficLightData? = null): NavTrafficLightData? {
        if (!isUntimedGreen() && items.none { it.isUntimedGreen() }) return this
        // 高德原生 13012 广播的绿灯通行项经旧协议归一为 status=2/red=0/green=0，且不带
        // greenWithoutCountdown 标记（该标记仅 80189 通道设置），且广播按方向单灯逐条发送。
        // 因此跨通道确认采用「提及且未确认才剥，未提及保留」：
        // - 双零绿灯项按值视为确认（等价于 AIDL 无秒绿灯），混合灯组（带秒灯 + 无秒绿灯）不再被剥；
        // - 广播未提及的方向保留 AIDL 权威值（桥按 1Hz 跟随原生数据自纠，不会产生残灯）；
        // - 广播明确提及且灯色相悖（如转红/灭灯）才剥离。
        // 显式灭灯与过期撤销路径（confirmedBy=null）语义不变，仍剥除全部无秒绿灯。
        fun isValueZeroGreen(status: Int, red: Int, green: Int) = status == 2 && red == 0 && green == 0
        fun mentioned(direction: Int): Boolean = confirmedBy != null && (
            confirmedBy.items.any { it.dir == direction } ||
                (confirmedBy.items.isEmpty() && confirmedBy.dir == direction)
            )
        fun confirmed(direction: Int): Boolean = confirmedBy != null && (
            (confirmedBy.dir == direction && (
                confirmedBy.isUntimedGreen() ||
                    (confirmedBy.items.isEmpty() &&
                        isValueZeroGreen(confirmedBy.status, confirmedBy.redCountDownSec, confirmedBy.greenLastSec))
                )) ||
                confirmedBy.items.any {
                    it.dir == direction &&
                        (it.isUntimedGreen() || isValueZeroGreen(it.status, it.redCountDownSec, it.greenLastSec))
                }
            )
        fun stripUntimed(direction: Int): Boolean =
            confirmedBy == null || (mentioned(direction) && !confirmed(direction))
        if (items.isEmpty()) return if (stripUntimed(dir)) null else this
        val remaining = items.filterNot { it.isUntimedGreen() && stripUntimed(it.dir) }
        if (remaining.size == items.size) return this
        val primary = remaining.firstOrNull { it.dir == 2 } ?: remaining.firstOrNull() ?: return null
        return copy(
            dir = primary.dir,
            status = primary.status,
            redCountDownSec = primary.redCountDownSec,
            greenLastSec = primary.greenLastSec,
            waitRound = primary.waitRound,
            items = java.util.Collections.unmodifiableList(remaining),
            greenWithoutCountdown = primary.greenWithoutCountdown,
        )
    }

    private fun putTrafficLightCandidate(
        source: NavChannelSource,
        light: NavTrafficLightData,
        nowElapsedMs: Long,
    ) {
        // 高德原生 13012 广播在「绿灯通行」时同样推 status=4/red=0/green=0，
        // 解析器按旧协议归一为 status=2 双零（不标记 greenWithoutCountdown），导致该包立即过期。
        // 它不是显式灭灯：不得更新撤灯水位，更不得反向清除 AIDL 80189 已权威判定的无秒绿灯。
        fun isZeroGreen(status: Int, red: Int, green: Int) = status == 2 && red == 0 && green == 0
        val isBroadcastZeroGreen = source == NavChannelSource.BROADCAST && if (light.items.isEmpty()) {
            isZeroGreen(light.status, light.redCountDownSec, light.greenLastSec)
        } else {
            light.items.all { !it.isUntimedGreen() && isZeroGreen(it.status, it.redCountDownSec, it.greenLastSec) }
        }
        val expireAt = computeLightGroupExpireAt(light, nowElapsedMs)
        if (expireAt <= nowElapsedMs) {
            clearChannel(lightSlot, source)
            if (isBroadcastZeroGreen) return
            if (nowElapsedMs > lightRevokeWatermarkElapsedMs) {
                lightRevokeWatermarkElapsedMs = nowElapsedMs
            }
            if (source == NavChannelSource.AIDL) {
                if (nowElapsedMs > aidlLightRevokeWatermarkElapsedMs) {
                    aidlLightRevokeWatermarkElapsedMs = nowElapsedMs
                }
                // 清除早于等于灭灯水位的旧广播候选，防止回退或 1500ms 优先窗结束后旧广播绿灯复活
                val oldBroadcast = lightSlot.broadcast
                if (oldBroadcast != null && oldBroadcast.anchorElapsedMs <= lightRevokeWatermarkElapsedMs) {
                    lightSlot.broadcast = null
                }
            } else if (source == NavChannelSource.BROADCAST) {
                if (nowElapsedMs > broadcastLightRevokeWatermarkElapsedMs) {
                    broadcastLightRevokeWatermarkElapsedMs = nowElapsedMs
                }
                // 广播明确撤灯时无秒通行立即失效，正常读秒和黄灯保留原 AIDL 优先窗。
                val oldAidl = lightSlot.aidl
                if (oldAidl != null && oldAidl.anchorElapsedMs <= broadcastLightRevokeWatermarkElapsedMs) {
                    lightSlot.aidl = if (nowElapsedMs - oldAidl.anchorElapsedMs >= AIDL_PREFERENCE_WINDOW_MS) {
                        null
                    } else oldAidl.withoutUntimedGreen()
                }
            } else {
                lightSlot.clear()
            }
            return
        }

        // 防旧广播复活：早于等于灭灯水位，或处于 AIDL 显式灭灯后 1500ms 优先窗内的广播灯包直接压制
        if (source == NavChannelSource.BROADCAST) {
            if (lightRevokeWatermarkElapsedMs != Long.MIN_VALUE && nowElapsedMs <= lightRevokeWatermarkElapsedMs) {
                return
            }
            if (aidlLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                (nowElapsedMs - aidlLightRevokeWatermarkElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS
            ) {
                return
            }
        } else if (source == NavChannelSource.AIDL) {
            if (aidlLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                nowElapsedMs >= aidlLightRevokeWatermarkElapsedMs
            ) {
                aidlLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
            }
            if (broadcastLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                nowElapsedMs >= broadcastLightRevokeWatermarkElapsedMs
            ) {
                broadcastLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
            }
        }

        // 通过通道裁决后才处理另一通道，避免回退时复活新灯组不再确认的无秒绿灯。
        if (source == NavChannelSource.AIDL) {
            lightSlot.broadcast = lightSlot.broadcast?.withoutUntimedGreen(confirmedBy = light)
        } else if (source == NavChannelSource.BROADCAST) {
            lightSlot.aidl = lightSlot.aidl?.withoutUntimedGreen(confirmedBy = light)
        }

        // 通行心跳只续灯，不能启动、恢复或无限延长巡航会话。
        val confirmsCruise = (!light.isUntimedGreen() && (light.dir in 1..4 || light.status == 3)) ||
            light.items.any { !it.isUntimedGreen() && (it.dir in 1..4 || it.status == 3) }
        if (!isNavigating && (isCruising || resumeEmptyCruiseOnLight) && confirmsCruise) {
            if (resumeEmptyCruiseOnLight) confirmCruise(nowElapsedMs)
            cruiseRecheckAtMs = Long.MAX_VALUE
            emptyCruiseExpiresAtMs = nowElapsedMs + TTL_GUIDE_MS
        }
        lightSlot.put(
            source,
            light.copy(
                anchorElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = expireAt,
                source = source,
            ),
        )
    }

    private fun computeLightGroupExpireAt(light: NavTrafficLightData, nowElapsedMs: Long): Long {
        if (light.items.isNotEmpty()) {
            var groupTtlMs = 0L
            for (item in light.items) {
                val ttlMs = when {
                    item.status == 3 -> TTL_TRAFFIC_LIGHT_MS
                    item.isUntimedGreen() -> NavTrafficLightData.UNTIMED_GREEN_TTL_MS
                    else -> itemBaseCountdownSec(item) * 1_000L
                }
                groupTtlMs = maxOf(groupTtlMs, ttlMs)
            }
            return nowElapsedMs + minOf(TTL_TRAFFIC_LIGHT_MS, groupTtlMs)
        }
        if (light.status == 3) return nowElapsedMs + TTL_TRAFFIC_LIGHT_MS
        if (light.isUntimedGreen()) {
            return nowElapsedMs + minOf(TTL_TRAFFIC_LIGHT_MS, NavTrafficLightData.UNTIMED_GREEN_TTL_MS)
        }
        val baseSec = when (light.status) {
            0 -> 0
            1, 4 -> light.redCountDownSec
            2 -> light.greenLastSec
            else -> if (light.redCountDownSec > 0) light.redCountDownSec else light.greenLastSec
        }
        if (baseSec <= 0) return nowElapsedMs
        return minOf(nowElapsedMs + TTL_TRAFFIC_LIGHT_MS, nowElapsedMs + baseSec.toLong() * 1_000L)
    }

    private fun itemBaseCountdownSec(item: NavTrafficLightItem): Int = when (item.status) {
        0, 3 -> 0
        1, 4 -> item.redCountDownSec
        2 -> item.greenLastSec
        else -> when {
            item.redCountDownSec > 0 && item.greenLastSec <= 0 -> item.redCountDownSec
            item.greenLastSec > 0 && item.redCountDownSec <= 0 -> item.greenLastSec
            else -> 0
        }
    }

    private fun clearCameras() {
        intervalCameraSlot.clear()
        regularCameraSlot.clear()
        guideIntervalSources.clear()
    }

    private fun putCameraCandidate(
        source: NavChannelSource,
        camera: NavCameraAlertData,
        nowElapsedMs: Long,
        fromGuide: Boolean = false,
    ) {
        fun revoke(slot: DualChannelSlot<NavCameraAlertData>) {
            // 主通道撤销已显示的提醒后，不能重新选中此前缓存的旧广播。
            if (source == NavChannelSource.AIDL && slot.aidl != null) slot.broadcast = null
            clearChannel(slot, source)
            if (slot === intervalCameraSlot) guideIntervalSources.remove(source)
        }

        val interval = camera.isIntervalSpeedCamera()
        if (!camera.active) {
            // 引导中 -1/0 表示前方无电子眼，不能中止独立上报的区间进度。
            if (!interval) revoke(regularCameraSlot)
            if (interval || (fromGuide && source in guideIntervalSources) ||
                (!fromGuide && camera.cameraType < 0)
            ) revoke(intervalCameraSlot)
            return
        }

        if (interval) {
            if (fromGuide) {
                guideIntervalSources.add(source)
                revoke(regularCameraSlot)
            } else {
                guideIntervalSources.remove(source)
            }
        } else if (fromGuide && source in guideIntervalSources) {
            revoke(intervalCameraSlot)
        }
        val slot = if (interval) intervalCameraSlot else regularCameraSlot
        if (!interval && fromGuide && camera.cameraName.isEmpty() && camera.breakRuleSubTypes.isEmpty()) {
            // 同一时刻的引导简报可能只有编号。只保护相同距离、同源同类的详情，不借到下一个点或反复续期。
            val prior = if (source == NavChannelSource.BROADCAST) slot.broadcast else slot.aidl
            if (prior != null && nowElapsedMs - prior.updatedAtElapsedMs in 0L..CAMERA_DETAIL_PAIR_MS &&
                camera.distanceMeters > 0 && prior.distanceMeters == camera.distanceMeters &&
                prior.cameraType == camera.cameraType && (prior.cameraName.isNotEmpty() || prior.breakRuleSubTypes.isNotEmpty())
            ) return
        }
        // 新 AIDL 提醒取代之前的广播，优先窗口结束后只允许更新的广播接续。
        if (source == NavChannelSource.AIDL) slot.broadcast = null
        slot.put(
            source,
            camera.copy(
                updatedAtElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = nowElapsedMs + if (interval) TTL_CAMERA_MS else TTL_REGULAR_CAMERA_MS,
                source = source,
            ),
        )
    }

    private fun putSafetyCandidate(
        source: NavChannelSource,
        safety: NavSafetyAlertData,
        nowElapsedMs: Long,
    ) {
        if (!safety.active) {
            clearChannel(safetySlot, source)
            return
        }
        safetySlot.put(
            source,
            safety.copy(
                updatedAtElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = nowElapsedMs + TTL_SAFETY_MS,
                source = source,
            ),
        )
    }

    private fun <T> clearChannel(slot: DualChannelSlot<T>, source: NavChannelSource) {
        when (source) {
            NavChannelSource.AIDL -> slot.aidl = null
            NavChannelSource.BROADCAST -> slot.broadcast = null
            else -> slot.clear()
        }
    }

    private fun putLocationCandidate(
        source: NavChannelSource,
        location: NavLocationData,
        nowElapsedMs: Long,
    ) {
        if (!location.valid) return
        val stamped = location.copy(
            updatedAtElapsedMs = nowElapsedMs,
            expiresAtElapsedMs = nowElapsedMs + TTL_LOCATION_MS,
            source = source,
        )
        locationSlot.put(source, stamped)

        val active = pickActive(locationSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        if (active === stamped) {
            appendTrailPoint(
                NavTrailPoint(
                    lat = stamped.lat,
                    lon = stamped.lon,
                    bearingDeg = stamped.bearingDeg,
                    speedKmh = stamped.speedKmh,
                    timestampElapsedMs = nowElapsedMs,
                ),
                nowElapsedMs,
            )
        }
    }

    private fun appendTrailPoint(point: NavTrailPoint, nowElapsedMs: Long) {
        pruneTrailByAge(nowElapsedMs)
        val last = trailBuffer.peekLast()
        if (last != null) {
            val dt = point.timestampElapsedMs - last.timestampElapsedMs
            if (dt < 0L) return
            val dist = haversineMeters(last.lat, last.lon, point.lat, point.lon)
            if (dt > TRAIL_REANCHOR_GAP_MS || dist > TRAIL_REANCHOR_JUMP_M) {
                // 断档或大跳变时重新锚定，清空旧尾迹避免永久冻结
                trailBuffer.clear()
                cachedTrail = null
                trailBuffer.addLast(point)
                return
            }
            if (dist < TRAIL_MIN_STEP_M) return
        }
        cachedTrail = null
        trailBuffer.addLast(point)
        trimTrailByDistanceAndCount()
    }

    private fun pruneTrailByAge(nowElapsedMs: Long): Boolean {
        var removed = false
        while (trailBuffer.isNotEmpty()) {
            val head = trailBuffer.peekFirst() ?: break
            if (nowElapsedMs - head.timestampElapsedMs > TRAIL_MAX_AGE_MS) {
                trailBuffer.removeFirst()
                cachedTrail = null
                removed = true
            } else {
                break
            }
        }
        return removed
    }

    private fun trimTrailByDistanceAndCount() {
        while (trailBuffer.size > TRAIL_MAX_POINTS) {
            trailBuffer.removeFirst()
        }
        if (trailBuffer.size <= 1) return
        val points = trailBuffer.descendingIterator()
        var newer = points.next()
        var acc = 0.0
        var keepFrom = trailBuffer.size - 1
        while (points.hasNext()) {
            val older = points.next()
            val seg = haversineMeters(older.lat, older.lon, newer.lat, newer.lon)
            if (acc + seg > TRAIL_MAX_DISTANCE_M) break
            newer = older
            acc += seg
            keepFrom--
        }
        repeat(keepFrom) {
            trailBuffer.removeFirst()
        }
    }

    private fun <T> pickActive(
        slot: DualChannelSlot<T>,
        nowElapsedMs: Long,
        updatedAt: (T) -> Long,
        expiresAt: (T) -> Long,
    ): T? {
        val a = slot.aidl?.takeIf { nowElapsedMs < expiresAt(it) }
        val b = slot.broadcast?.takeIf { nowElapsedMs < expiresAt(it) }
        if (a == null) slot.aidl = null
        if (b == null) slot.broadcast = null

        if (a != null && (nowElapsedMs - updatedAt(a)) <= AIDL_PREFERENCE_WINDOW_MS) {
            return a
        }
        if (b != null) return b
        return a
    }

    private fun <T> contributeSwitchAndExpiryDeadline(
        slot: DualChannelSlot<T>,
        nowElapsedMs: Long,
        currentDeadline: Long,
        updatedAt: (T) -> Long,
        expiresAt: (T) -> Long,
        broadcastRevokeWatermarkMs: Long = Long.MIN_VALUE,
    ): Long {
        var d = currentDeadline
        val a = slot.aidl
        val b = slot.broadcast
        if (a != null) {
            val exp = expiresAt(a)
            if (exp > nowElapsedMs) d = minOf(d, exp)
            if (b != null && expiresAt(b) > nowElapsedMs) {
                val switchAt = updatedAt(a) + AIDL_PREFERENCE_WINDOW_MS + 1L
                if (switchAt > nowElapsedMs) d = minOf(d, switchAt)
            }
            if (broadcastRevokeWatermarkMs != Long.MIN_VALUE && broadcastRevokeWatermarkMs >= updatedAt(a)) {
                val revokeAt = updatedAt(a) + AIDL_PREFERENCE_WINDOW_MS
                if (revokeAt > nowElapsedMs) d = minOf(d, revokeAt)
            }
        }
        if (b != null) {
            val exp = expiresAt(b)
            if (exp > nowElapsedMs) d = minOf(d, exp)
        }
        return d
    }

    fun refresh(nowElapsedMs: Long) {
        if (!dirty && nowElapsedMs < frame.nextVisualDeadlineElapsedMs) return
        dirty = false
        expireSessions(nowElapsedMs)
        pruneTrailByAge(nowElapsedMs)

        val mode = when {
            isNavigating -> NavMode.NAVIGATING
            isCruising -> NavMode.CRUISE
            else -> NavMode.STANDBY
        }

        if (curRoadFallback.isNotEmpty() && curRoadExpiresAtMs != Long.MAX_VALUE) {
            // 80057 可能早于巡航开始。只接续仍有效的待机路名，不复活过期数据。
            if (nowElapsedMs >= curRoadExpiresAtMs) clearRoadFallback()
            else if (mode == NavMode.CRUISE) curRoadExpiresAtMs = Long.MAX_VALUE
        }

        if (mode != NavMode.CRUISE || curRoadFallback.isNotEmpty()) {
            emptyCruiseExpiresAtMs = Long.MAX_VALUE
        } else if (emptyCruiseExpiresAtMs == Long.MAX_VALUE) {
            // 例如正式导航刚刚结束，只剩旧的巡航标志，没有路名或灯组。
            emptyCruiseExpiresAtMs = nowElapsedMs + TTL_GUIDE_MS
        }

        selectJunction(nowElapsedMs)
        val rawGuide = guides.current?.let {
            // 车辆起步后，同步收紧主题和绑定读到的有效期。
            if (isNavigating && it.expiresAtElapsedMs > navigationExpiresAtMs)
                it.copy(expiresAtElapsedMs = navigationExpiresAtMs) else it
        }
        val guide = when {
            rawGuide != null && curRoadFallback.isNotEmpty() && rawGuide.curRoadName != curRoadFallback &&
                (mode == NavMode.CRUISE || rawGuide.curRoadName.isEmpty()) ->
                rawGuide.copy(curRoadName = curRoadFallback)
            rawGuide == null && (isNavigating || isCruising) && curRoadFallback.isNotEmpty() ->
                NavGuideData(
                    curRoadName = curRoadFallback,
                    updatedAtElapsedMs = curRoadUpdatedAtMs,
                    expiresAtElapsedMs = curRoadExpiresAtMs,
                    source = curRoadSource,
                )
            else -> rawGuide
        }
        // 车道可能先于巡航开始到达，也可能在双通道切换后重新选中。按最终模式过滤，保留原始候选。
        val activeLanes = pickActive(lanesSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val lanes = if (mode == NavMode.CRUISE && activeLanes != null && activeLanes.items.any { it.advised }) {
            activeLanes.copy(items = activeLanes.items.map { if (it.advised) it.copy(advised = false) else it })
        } else activeLanes
        val maneuver = pickActive(maneuverSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
            ?.takeIf { isNavigating && it.routeEpoch == routeEpoch }
        // 混合灯组有独立的失效时刻。去掉已失效的无秒项，同时重选主灯供只读单灯的组件使用。
        val light = pickActiveLight(nowElapsedMs)?.let {
            if (nowElapsedMs - it.anchorElapsedMs >= NavTrafficLightData.UNTIMED_GREEN_TTL_MS) {
                it.withoutUntimedGreen()
            } else it
        }
        val intervalCamera = pickActive(intervalCameraSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val regularCamera = pickActive(regularCameraSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val camera = intervalCamera ?: regularCamera
        val safety = pickActive(safetySlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val tmc = pickActive(tmcSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val overview = pickActive(overviewSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
            ?.takeIf { isNavigating && it.routeEpoch == routeEpoch }
        val rawLoc = pickActive(locationSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val location = rawLoc?.copy(
            trail = cachedTrail ?: trailBuffer.toList().also { cachedTrail = it },
        )

        oemRoute.expire(nowElapsedMs, vehicleStopped)
        val deadline = computeNextDeadline(nowElapsedMs, light)
        frame = oemRoute.overlay(ClusterNavSnapshot(
            routeEpoch = routeEpoch,
            mode = mode,
            isSimulation = isSimulation,
            isDemo = false,
            guide = guide,
            lanes = lanes,
            maneuverVector = maneuver,
            trafficLight = light,
            camera = camera,
            tmc = tmc,
            routeOverview = overview,
            location = location,
            nextVisualDeadlineElapsedMs = deadline,
            roadDeadlineElapsedMs = roadDeadline,
            diagnostics = NavDiagnostics(turnStatus = guides.status, pendingVectorIcon = pendingManeuver?.iconId),
            safetyAlert = safety,
        ), broadcastHasEta)
    }

    private fun pickActiveLight(nowElapsedMs: Long): NavTrafficLightData? {
        val a = lightSlot.aidl?.takeIf {
            !it.isExpiredAt(nowElapsedMs) &&
                it.hasAnyActiveItem(nowElapsedMs) &&
                !(
                    broadcastLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                        broadcastLightRevokeWatermarkElapsedMs >= it.anchorElapsedMs &&
                        (nowElapsedMs - it.anchorElapsedMs) >= AIDL_PREFERENCE_WINDOW_MS
                    )
        }
        val b = lightSlot.broadcast?.takeIf {
            !it.isExpiredAt(nowElapsedMs) &&
                it.hasAnyActiveItem(nowElapsedMs) &&
                (lightRevokeWatermarkElapsedMs == Long.MIN_VALUE || it.anchorElapsedMs > lightRevokeWatermarkElapsedMs)
        }
        if (a == null) lightSlot.aidl = null
        if (b == null) lightSlot.broadcast = null

        if (a != null && (nowElapsedMs - a.anchorElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS) {
            return a
        }
        val broadcastSuppressedByAidlOff = aidlLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
            (nowElapsedMs - aidlLightRevokeWatermarkElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS
        if (b != null && !broadcastSuppressedByAidlOff) return b
        return a
    }

    private fun computeNextDeadline(nowElapsedMs: Long, activeLight: NavTrafficLightData?): Long {
        var d = minOf(navigationExpiresAtMs, pendingAutoExitAtMs)
        d = minOf(d, cruiseRecheckAtMs, emptyCruiseExpiresAtMs)
        d = minOf(d, guides.deadline)
        d = contributeSwitchAndExpiryDeadline(lanesSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(maneuverSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(
            lightSlot,
            nowElapsedMs,
            d,
            { it.anchorElapsedMs },
            { it.expiresAtElapsedMs },
            broadcastRevokeWatermarkMs = broadcastLightRevokeWatermarkElapsedMs,
        )
        d = contributeSwitchAndExpiryDeadline(intervalCameraSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(regularCameraSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(safetySlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(tmcSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(overviewSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })

        if (curRoadFallback.isNotEmpty()) d = minOf(d, curRoadExpiresAtMs)
        if (activeLight != null && !activeLight.isExpiredAt(nowElapsedMs)) {
            if (activeLight.items.any { activeLight.isUntimedGreenActive(nowElapsedMs, it) }) {
                d = minOf(d, activeLight.anchorElapsedMs + NavTrafficLightData.UNTIMED_GREEN_TTL_MS)
            }
            val hasCountdown = if (activeLight.items.isNotEmpty()) {
                activeLight.items.any { activeLight.itemRemainingSec(it, nowElapsedMs) > 0 }
            } else {
                activeLight.effectiveLightRemainingSec(nowElapsedMs) > 0
            }
            if (hasCountdown) {
                val elapsedMs = (nowElapsedMs - activeLight.anchorElapsedMs).coerceAtLeast(0L)
                val nextSecTick = activeLight.anchorElapsedMs + ((elapsedMs / 1_000L) + 1L) * 1_000L
                if (nextSecTick < activeLight.expiresAtElapsedMs) {
                    d = minOf(d, nextSecTick)
                }
            }
            if (activeLight.expiresAtElapsedMs > nowElapsedMs) {
                d = minOf(d, activeLight.expiresAtElapsedMs)
            }
        }
        d = minOf(d, oemRoute.nextDeadline())
        roadDeadline = d
        d = contributeSwitchAndExpiryDeadline(locationSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        if (trailBuffer.isNotEmpty() && (locationSlot.aidl != null || locationSlot.broadcast != null)) {
            val oldest = trailBuffer.peekFirst()
            if (oldest != null) {
                val trailExpireAt = oldest.timestampElapsedMs + TRAIL_MAX_AGE_MS
                if (trailExpireAt > nowElapsedMs) {
                    d = minOf(d, trailExpireAt)
                }
            }
        }
        return d
    }

    private companion object {
        private const val AUTO_EXIT_PAIR_WINDOW_MS = 2_500L
        private const val AUTO_EXIT_CONFIRM_MS = 2_500L
        private val ARRIVAL_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        private const val CAMERA_DETAIL_PAIR_MS = 500L
        private const val MANEUVER_PREFETCH_GRACE_MS = 1_000L
    }
}

/**
 * 单写者高德导航归并状态机（纯 JVM 可测，无 Android/Binder 依赖）。
 * - 正交三态：connectionState/sourceEpoch、routeEpoch、NavMode（巡航与导航分离维护）；
 * - 官方与原车各自结算路线、巡航、退出屏障和时限，再按有效业务数据选出整份快照；
 * - 结束屏障：state=9/11/12/35 后 2.5s 内拦截迟到引导/车道包防旧导航复活；
 * - 双通道无缝切主：每子域并存 AIDL 与 BROADCAST 两路候选，AIDL 1.5s 内新鲜优先，超时立即切未过期 BROADCAST；
 * - 主动 TTL 过期、轨迹环形缓冲重锚定与 visibleVersion 可见变更去重。
 */
class AmapNavStateReducer(
    private val localTime: () -> ZonedDateTime = { ZonedDateTime.now() },
) {

    private var official = NavMapSession(localTime)
    private var factory: NavMapSession? = null
    private var selected = official
    private var selectedEpoch = 0L
    private var vehicleStopped = false
    private var oemConnected = false
    private var sourceEpoch = 0L
    private var routeEpoch = 0L
    private var visibleVersion = 0L

    private var connectionState = NavConnectionState.STOPPED
    private var aidlBound = false
    private var aidlPackets = 0L
    private var broadcastPackets = 0L
    private var lastProtocolId = 0
    private val seenProtocolIds = LinkedHashSet<Int>()
    private var lastPacketElapsedMs = 0L
    private var lastError = ""

    private data class LightVisibleItem(
        val dir: Int,
        val status: Int,
        val remainingSec: Int,
        val waitRound: Int,
    )
    private var roadDeadline = Long.MAX_VALUE
    private var lastCommittedLightSignature: List<LightVisibleItem> = emptyList()
    private var cachedSnapshot = ClusterNavSnapshot.EMPTY
    private var lastNextDeadlineElapsedMs = Long.MAX_VALUE

    /** 最近一次 applyEvent 是否引起了仪表可见字段变更。 */
    var lastEventChangedVisible: Boolean = false
        private set

    fun currentSnapshot(): ClusterNavSnapshot = cachedSnapshot

    fun nextDeadlineElapsedMs(): Long = lastNextDeadlineElapsedMs

    internal fun setOemConnected(value: Boolean, nowElapsedMs: Long): Boolean {
        val changed = oemConnected != value
        oemConnected = value
        if (!value) factory?.disconnectBinder()
        return rebuildSnapshot(nowElapsedMs).second || changed
    }

    internal fun setVehicleStopped(stopped: Boolean, nowElapsedMs: Long): Boolean {
        vehicleStopped = stopped
        official.setStopped(stopped)
        factory?.setStopped(stopped)
        return !stopped && onTick(nowElapsedMs) != null
    }

    fun updateConnectionState(
        state: NavConnectionState,
        aidlBound: Boolean,
        lastError: String = this.lastError,
        bumpSourceEpoch: Boolean = false,
        nowElapsedMs: Long = lastPacketElapsedMs,
    ): ClusterNavSnapshot {
        val prevState = this.connectionState
        val lostAidl = prevState == NavConnectionState.READY && this.aidlBound && !aidlBound
        this.connectionState = state
        this.aidlBound = aidlBound
        this.lastError = lastError.take(MAX_ERROR_LEN)
        if (bumpSourceEpoch) sourceEpoch++
        if (bumpSourceEpoch || lostAidl) {
            // 官方服务重连只复核官方会话，不能给原厂路线或巡航设置退出期限。
            val recheck = official.connectionChanged(bumpSourceEpoch, nowElapsedMs)
            lastNextDeadlineElapsedMs = minOf(lastNextDeadlineElapsedMs, recheck)
            roadDeadline = minOf(roadDeadline, recheck)
        }
        val diagnostics = buildDiagnostics()
        val isStandby = cachedSnapshot.mode == NavMode.STANDBY
        // A new source resets the road animation even when the vehicle is stationary.
        val connectionVisible = (isStandby && prevState != state) || bumpSourceEpoch
        if (connectionVisible) {
            visibleVersion++
        }
        cachedSnapshot = cachedSnapshot.copy(
            sourceEpoch = sourceEpoch,
            visibleVersion = visibleVersion,
            roadVisibleVersion = if (connectionVisible) visibleVersion else cachedSnapshot.roadVisibleVersion ?: 0L,
            nextVisualDeadlineElapsedMs = lastNextDeadlineElapsedMs,
            roadDeadlineElapsedMs = roadDeadline,
            diagnostics = diagnostics,
        )
        lastEventChangedVisible = connectionVisible
        return cachedSnapshot
    }

    fun reset(): ClusterNavSnapshot {
        oemConnected = false
        official = NavMapSession(localTime)
        selected = official
        selectedEpoch = 0L
        factory = null
        vehicleStopped = false
        roadDeadline = Long.MAX_VALUE
        routeEpoch++
        connectionState = NavConnectionState.STOPPED
        aidlBound = false
        aidlPackets = 0L
        broadcastPackets = 0L
        lastProtocolId = 0
        seenProtocolIds.clear()
        lastPacketElapsedMs = 0L
        lastError = ""
        lastCommittedLightSignature = emptyList()
        lastNextDeadlineElapsedMs = Long.MAX_VALUE
        val next = ClusterNavSnapshot(
            sourceEpoch = sourceEpoch,
            routeEpoch = routeEpoch,
            visibleVersion = visibleVersion + 1L,
            roadVisibleVersion = visibleVersion + 1L,
            roadDeadlineElapsedMs = Long.MAX_VALUE,
            mode = NavMode.STANDBY,
            diagnostics = buildDiagnostics(),
        )
        visibleVersion = next.visibleVersion
        cachedSnapshot = next
        lastEventChangedVisible = true
        return next
    }

    // 无来源的老版引导广播保留原有双通道仲裁。部分原车用 JSON 引导、平铺状态退出。
    private fun sessionFor(event: ParsedNavEvent, atMs: Long): NavMapSession? {
        if (event.isFactoryBinder() || event.oemBroadcast) {
            return factory ?: NavMapSession(localTime).also {
                it.setStopped(vehicleStopped)
                factory = it
            }
        }
        if (event.source != NavChannelSource.BROADCAST || event is ParsedNavEvent.GuideUpdate) return official
        if (event is ParsedNavEvent.StateUpdate) {
            val mode = when (event.kind) {
                NavStateKind.NAV_STOP -> NavMode.NAVIGATING
                NavStateKind.CRUISE_STOP -> NavMode.CRUISE
                else -> return official
            }
            val oem = factory?.takeIf { it.frame.mode == mode } ?: return official
            if (official.frame.mode != mode) return oem
            // 两边都有同类有效数据时，来源不明的结束包不能撤销刚确认的官方引导。
            val bothActive = if (mode == NavMode.NAVIGATING) official.hasRoute && oem.hasRoute
                else official.hasCruise && oem.hasCruise
            return if (bothActive && official.prefersAidl(atMs)) null else official
        }
        return chooseSession()
    }

    /** Called only between deadlines, for consecutive points on the same input channel.
     * Preserve arbitration, timestamps and trajectory. The pump calls onTick before any
     * other event or publication to build a single immutable snapshot for this batch. */
    internal fun accumulateLocation(event: ParsedNavEvent.LocationUpdate, atMs: Long) {
        check(atMs < lastNextDeadlineElapsedMs)
        recordDiagnostics(event, atMs)
        sessionFor(event, atMs)?.accumulateLocation(event, atMs)
    }

    fun applyEvent(event: ParsedNavEvent, nowElapsedMs: Long): ClusterNavSnapshot {
        recordDiagnostics(event, nowElapsedMs)
        // 定时回调可能排在报文之后。先结算过期数据，防止附件落在刚过期的地图上。
        if (nowElapsedMs >= lastNextDeadlineElapsedMs) {
            official.refresh(nowElapsedMs)
            factory?.refresh(nowElapsedMs)
        }
        val target = sessionFor(event, nowElapsedMs)
        // 非零路线号是对已发布快照的引用，切换地图后迟到的矢量不能绑定到新路口。
        if (event !is ParsedNavEvent.ManeuverVectorUpdate || event.maneuver.routeEpoch == 0L ||
            (target === selected && event.maneuver.routeEpoch == routeEpoch)
        ) {
            target?.accept(event, nowElapsedMs)
        }
        val result = rebuildSnapshot(nowElapsedMs)
        lastEventChangedVisible = result.second
        return result.first
    }

    /** 主动到期、双通道切换、轨迹时间窗裁剪与红绿灯跨秒推进；无可见变化时返回 null。 */
    fun onTick(nowElapsedMs: Long): ClusterNavSnapshot? {
        val result = rebuildSnapshot(nowElapsedMs)
        return if (result.second) result.first else null
    }

    private fun recordDiagnostics(event: ParsedNavEvent, nowElapsedMs: Long) {
        when (event.source) {
            NavChannelSource.AIDL -> aidlPackets++
            NavChannelSource.BROADCAST -> broadcastPackets++
            else -> Unit
        }
        lastPacketElapsedMs = nowElapsedMs
        if (event.protocolId > 0) {
            lastProtocolId = event.protocolId
            if (!seenProtocolIds.contains(event.protocolId)) {
                if (seenProtocolIds.size >= MAX_SEEN_PROTOCOLS) {
                    val it = seenProtocolIds.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
                seenProtocolIds.add(event.protocolId)
            }
        }
    }

    private fun buildDiagnostics(): NavDiagnostics = NavDiagnostics(
        connectionState = connectionState,
        aidlBound = aidlBound,
        oemAidlBound = oemConnected,
        aidlPackets = aidlPackets,
        broadcastPackets = broadcastPackets,
        lastProtocolId = lastProtocolId,
        seenProtocolIds = seenProtocolIds.toList(),
        lastPacketElapsedMs = lastPacketElapsedMs,
        lastError = lastError,
        turnStatus = selected.frame.diagnostics.turnStatus,
        pendingVectorIcon = selected.frame.diagnostics.pendingVectorIcon,
    )

    private fun chooseSession(): NavMapSession {
        val oem = factory ?: return official
        // 没有引导的 NAV_START 和没有内容的巡航只在没有其它有效数据时显示。
        return when {
            official.hasRoute -> official
            oem.hasRoute -> oem
            official.hasCruise -> official
            oem.hasCruise -> oem
            official.frame.mode != NavMode.STANDBY -> official
            oem.frame.mode != NavMode.STANDBY -> oem
            // 单独的定位和路口感知仍能显示，不能启动导航或给路线续期。
            !official.hasPerception && oem.hasPerception -> oem
            !official.hasPerception && official.frame.location == null && oem.frame.location != null -> oem
            else -> official
        }
    }

    private fun rebuildSnapshot(nowElapsedMs: Long): Pair<ClusterNavSnapshot, Boolean> {
        official.refresh(nowElapsedMs)
        factory?.refresh(nowElapsedMs)
        val active = chooseSession()
        // 两个会话的局部路线号可能相同。只为前台路线推进全局编号，后台更新不触发重绘。
        if (active !== selected) {
            routeEpoch++
            selected = active
        } else {
            routeEpoch += active.frame.routeEpoch - selectedEpoch
        }
        selectedEpoch = active.frame.routeEpoch
        val frame = active.frame
        val other = if (active === official) factory else official
        lastNextDeadlineElapsedMs = minOf(frame.nextVisualDeadlineElapsedMs,
            other?.frame?.nextVisualDeadlineElapsedMs ?: Long.MAX_VALUE)
        roadDeadline = minOf(frame.roadDeadlineElapsedMs ?: Long.MAX_VALUE,
            other?.frame?.roadDeadlineElapsedMs ?: Long.MAX_VALUE)
        val visibleFrame = frame.copy(
            sourceEpoch = sourceEpoch,
            routeEpoch = routeEpoch,
            visibleVersion = visibleVersion,
            roadVisibleVersion = cachedSnapshot.roadVisibleVersion ?: 0L,
            nextVisualDeadlineElapsedMs = lastNextDeadlineElapsedMs,
            roadDeadlineElapsedMs = roadDeadline,
            diagnostics = buildDiagnostics(),
            maneuverVector = frame.maneuverVector?.let { if (it.routeEpoch == routeEpoch) it else it.copy(routeEpoch = routeEpoch) },
            routeOverview = frame.routeOverview?.let { if (it.routeEpoch == routeEpoch) it else it.copy(routeEpoch = routeEpoch) },
        )
        // 传统平铺广播没有地图标识。保留它与原车 Binder 同一路口补缺的原有规则。
        val candidate = if (active === official && active.hasRoute && frame.guide?.source == NavChannelSource.BROADCAST) {
            factory?.supplement(visibleFrame, active.broadcastHasEta) ?: visibleFrame
        } else visibleFrame
        val lightSigNow = buildLightVisibleSignature(candidate.trafficLight, nowElapsedMs)
        val roadChanged = hasRoadChange(cachedSnapshot, candidate, lastCommittedLightSignature, lightSigNow)
        val visibleChanged = roadChanged || !sameLocationVisible(cachedSnapshot.location, candidate.location)
        cachedSnapshot = if (visibleChanged) {
            visibleVersion++
            lastCommittedLightSignature = lightSigNow
            candidate.copy(
                visibleVersion = visibleVersion,
                roadVisibleVersion = if (roadChanged) visibleVersion else candidate.roadVisibleVersion,
            )
        } else candidate
        return cachedSnapshot to visibleChanged
    }

    private fun buildLightVisibleSignature(
        light: NavTrafficLightData?,
        nowElapsedMs: Long,
    ): List<LightVisibleItem> {
        if (light == null || light.isExpiredAt(nowElapsedMs)) return emptyList()
        if (light.items.isNotEmpty()) {
            val out = ArrayList<LightVisibleItem>(light.items.size)
            for (i in 0 until light.items.size) {
                val item = light.items[i]
                val rem = light.itemRemainingSec(item, nowElapsedMs)
                if (item.status == 3 || rem > 0 || light.isUntimedGreenActive(nowElapsedMs, item)) {
                    out.add(LightVisibleItem(item.dir, item.status, rem, item.waitRound))
                }
            }
            return out
        }
        val rem = light.effectiveLightRemainingSec(nowElapsedMs)
        return if (light.status == 3 || rem > 0 || light.isUntimedGreenActive(nowElapsedMs)) {
            listOf(LightVisibleItem(light.dir, light.status, rem, light.waitRound))
        } else {
            emptyList()
        }
    }

    private fun hasRoadChange(
        prev: ClusterNavSnapshot,
        next: ClusterNavSnapshot,
        prevLightSig: List<LightVisibleItem>,
        nextLightSig: List<LightVisibleItem>,
    ): Boolean {
        if (prev.mode != next.mode) return true
        if (next.mode == NavMode.STANDBY && prev.diagnostics.connectionState != next.diagnostics.connectionState) return true
        if (prev.isSimulation != next.isSimulation) return true
        if (prev.isDemo != next.isDemo) return true
        if (prev.routeEpoch != next.routeEpoch) return true
        if (!sameGuideVisible(prev.guide, next.guide)) return true
        if (!sameLanesVisible(prev.lanes, next.lanes)) return true
        if (!sameManeuverVisible(prev.maneuverVector, next.maneuverVector)) return true
        if (!sameLightVisible(prevLightSig, nextLightSig)) return true
        if (!sameCameraVisible(prev.camera, next.camera)) return true
        if (!sameSafetyVisible(prev.safetyAlert, next.safetyAlert)) return true
        if (!sameTmcVisible(prev.tmc, next.tmc)) return true
        if (!sameOverviewVisible(prev.routeOverview, next.routeOverview)) return true
        return false
    }

    private fun sameGuideVisible(a: NavGuideData?, b: NavGuideData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.curRoadName == b.curRoadName &&
            a.nextRoadName == b.nextRoadName &&
            a.nextNextRoadName == b.nextNextRoadName &&
            a.turnIcon == b.turnIcon &&
            a.newTurnIcon == b.newTurnIcon &&
            a.nextNextTurnIcon == b.nextNextTurnIcon &&
            a.roundAboutNum == b.roundAboutNum &&
            a.roundAllNum == b.roundAllNum &&
            a.roundaboutOutAngle == b.roundaboutOutAngle &&
            a.segRemainDis == b.segRemainDis &&
            a.segRemainTime == b.segRemainTime &&
            a.nextSegRemainDis == b.nextSegRemainDis &&
            a.nextSegRemainTime == b.nextSegRemainTime &&
            a.curSegNum == b.curSegNum &&
            a.mapSpeed == b.mapSpeed &&
            a.roadSpeedRaw == b.roadSpeedRaw &&
            a.nextRoadProgressPercent == b.nextRoadProgressPercent &&
            a.routeRemainDis == b.routeRemainDis &&
            a.routeRemainTime == b.routeRemainTime &&
            a.routeAllDis == b.routeAllDis &&
            a.routeAllTime == b.routeAllTime &&
            a.etaText == b.etaText &&
            a.routeRemainTrafficLightNum == b.routeRemainTrafficLightNum &&
            a.exitNameInfo == b.exitNameInfo &&
            a.exitDirectionInfo == b.exitDirectionInfo &&
            a.sapaName == b.sapaName &&
            a.sapaDist == b.sapaDist &&
            a.sapaType == b.sapaType &&
            a.endPoiName == b.endPoiName &&
            a.limitedSpeed == b.limitedSpeed &&
            a.roadType == b.roadType
    }

    private fun sameLanesVisible(a: NavLaneData?, b: NavLaneData?): Boolean {
        val aActive = a != null && a.enabled && a.items.isNotEmpty()
        val bActive = b != null && b.enabled && b.items.isNotEmpty()
        if (!aActive && !bActive) return true
        if (aActive != bActive) return false
        return a!!.items == b!!.items
    }

    private fun sameManeuverVisible(a: NavManeuverVectorData?, b: NavManeuverVectorData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.iconId == b.iconId &&
            a.aroundNum == b.aroundNum &&
            a.contentHash == b.contentHash &&
            a.routeEpoch == b.routeEpoch && a.roads == b.roads
    }

    private fun sameLightVisible(
        prevSig: List<LightVisibleItem>,
        nextSig: List<LightVisibleItem>,
    ): Boolean = prevSig == nextSig

    private fun sameCameraVisible(a: NavCameraAlertData?, b: NavCameraAlertData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.sameDisplayAs(b)
    }

    private fun sameSafetyVisible(a: NavSafetyAlertData?, b: NavSafetyAlertData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.active == b.active &&
            a.facilityType == b.facilityType &&
            a.distanceMeters == b.distanceMeters &&
            a.limitSpeed == b.limitSpeed
    }

    private fun sameTmcVisible(a: NavTmcData?, b: NavTmcData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.enabled == b.enabled &&
            a.totalDistance == b.totalDistance &&
            a.remainDistance == b.remainDistance &&
            a.finishDistance == b.finishDistance &&
            a.items == b.items
    }

    private fun sameOverviewVisible(a: NavRouteOverviewData?, b: NavRouteOverviewData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.streetNames == b.streetNames &&
            a.totalDistance == b.totalDistance &&
            a.totalTime == b.totalTime &&
            a.trafficLights == b.trafficLights &&
            a.tolls == b.tolls &&
            a.endPoiName == b.endPoiName &&
            a.routeEpoch == b.routeEpoch
    }

    private fun sameLocationVisible(a: NavLocationData?, b: NavLocationData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        if (a.valid != b.valid || a.lat != b.lat || a.lon != b.lon ||
            a.bearingDeg != b.bearingDeg || a.speedKmh != b.speedKmh
        ) return false
        if (a.trail.size != b.trail.size) return false
        for (i in a.trail.indices) {
            val p1 = a.trail[i]
            val p2 = b.trail[i]
            if (p1.lat != p2.lat || p1.lon != p2.lon) return false
        }
        return true
    }

    companion object {
        const val AIDL_PREFERENCE_WINDOW_MS = 1_500L
        const val END_BARRIER_MS = 2_500L
        internal const val CRUISE_EXIT_CONFIRM_MS = 5_000L

        const val TTL_GUIDE_MS = 12_000L
        internal const val TTL_OEM_STOPPED_GUIDE_MS = 75_000L
        const val TTL_LANES_MS = 60_000L
        const val TTL_MANEUVER_MS = 10 * 60_000L
        const val TTL_TRAFFIC_LIGHT_MS = 5_000L
        const val TTL_CAMERA_MS = 6_000L
        const val TTL_REGULAR_CAMERA_MS = 4_000L
        const val TTL_SAFETY_MS = 6_000L
        const val TTL_TMC_MS = 20_000L
        const val TTL_ROUTE_OVERVIEW_MS = 30 * 60_000L
        const val TTL_LOCATION_MS = 10_000L
        const val LANE_TURN_PREFETCH_GRACE_MS = 1_000L

        const val TRAIL_MAX_POINTS = 96
        const val TRAIL_MAX_AGE_MS = 90_000L
        const val TRAIL_MAX_DISTANCE_M = 1_500.0
        const val TRAIL_REANCHOR_GAP_MS = 5_000L
        const val TRAIL_REANCHOR_JUMP_M = 200.0
        const val TRAIL_MIN_STEP_M = 2.5

        private const val MAX_SEEN_PROTOCOLS = 32
        private const val MAX_ERROR_LEN = 128
        private const val EARTH_RADIUS_M = 6_371_000.0

        internal fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2.0).pow(2.0) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2.0).pow(2.0)
            val c = 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
            return EARTH_RADIUS_M * c
        }
    }
}
