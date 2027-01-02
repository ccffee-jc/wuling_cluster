package org.wulingcluster.hub.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.StandardVehicleState

class AmapNavStateReducerTest {

    @Test
    fun endBarrierBlocksLatePacketsThenAllowsNewNavigation() {
        val reducer = AmapNavStateReducer()

        val s1 = reducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 8, NavStateKind.NAV_START),
            1_000L,
        )
        assertEquals(NavMode.NAVIGATING, s1.mode)
        val epoch1 = s1.routeEpoch

        reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 320), 1_200L)
        val stopped = reducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 9, NavStateKind.NAV_STOP),
            2_000L,
        )
        assertEquals(NavMode.STANDBY, stopped.mode)
        assertTrue(stopped.routeEpoch > epoch1)
        assertNull(stopped.guide)
        assertNull(stopped.lanes)

        // 屏障期内（2000..4499）迟到 30407/10001/30424 不得复活旧导航
        val lateAidl = reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 300), 3_000L)
        val lateBc = reducer.applyEvent(guideEvent(NavChannelSource.BROADCAST, 10001, "民族大道", "金湖路", 290), 3_200L)
        val lateLane = reducer.applyEvent(
            ParsedNavEvent.LanesUpdate(
                NavChannelSource.AIDL,
                30424,
                NavLaneData(enabled = true, items = listOf(NavLaneItem(0, 0, true))),
            ),
            3_500L,
        )
        assertEquals(NavMode.STANDBY, lateAidl.mode)
        assertNull(lateAidl.guide)
        assertEquals(NavMode.STANDBY, lateBc.mode)
        assertNull(lateBc.guide)
        assertNull(lateLane.lanes)

        // 超过 2500ms 屏障后中途接入有效 30407 可重新进入导航
        val resumed = reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "竹溪大道", "青秀路", 500), 4_500L)
        assertEquals(NavMode.NAVIGATING, resumed.mode)
        assertNotNull(resumed.guide)
        assertEquals("青秀路", resumed.guide?.nextRoadName)
        assertTrue(resumed.routeEpoch > stopped.routeEpoch)
    }

    @Test
    fun cruiseEndDoesNotDropActiveNavigation() {
        val reducer = AmapNavStateReducer()
        reducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 24, NavStateKind.CRUISE_START),
            1_000L,
        )
        assertEquals(NavMode.CRUISE, reducer.currentSnapshot().mode)

        reducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 10, NavStateKind.NAV_START, isSimulation = true),
            1_500L,
        )
        assertEquals(NavMode.NAVIGATING, reducer.currentSnapshot().mode)
        assertTrue(reducer.currentSnapshot().isSimulation)

        val afterCruiseStop = reducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 25, NavStateKind.CRUISE_STOP),
            2_000L,
        )
        assertEquals(NavMode.NAVIGATING, afterCruiseStop.mode)
        assertTrue(afterCruiseStop.isSimulation)

        val afterNavStop = reducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.BROADCAST, 10019, 12, NavStateKind.NAV_STOP),
            3_000L,
        )
        assertEquals(NavMode.STANDBY, afterNavStop.mode)
        assertFalse(afterNavStop.isSimulation)
    }

    @Test
    fun dualChannelSwitchesWithout1500msBlackout() {
        val reducer = AmapNavStateReducer()
        reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "A路", "AIDL目标", 400), 0L)
        reducer.applyEvent(guideEvent(NavChannelSource.BROADCAST, 10001, "B路", "BC目标", 350), 500L)

        // 1500ms 内仍优先 AIDL
        assertEquals(NavChannelSource.AIDL, reducer.currentSnapshot().guide?.source)
        assertNull(reducer.onTick(1_500L))
        assertEquals(NavChannelSource.AIDL, reducer.currentSnapshot().guide?.source)

        // 1501ms 立即无缝切到未过期的 BROADCAST
        val switched = reducer.onTick(1_501L)
        assertNotNull(switched)
        assertEquals(NavChannelSource.BROADCAST, switched?.guide?.source)
        assertEquals("BC目标", switched?.guide?.nextRoadName)

        // 若只有 AIDL 候选且未超过 12s TTL，超过 1500ms 也不出现黑洞
        val singleChannel = AmapNavStateReducer()
        singleChannel.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "单路", "目标", 200), 0L)
        assertNull(singleChannel.onTick(5_000L))
        assertEquals(NavChannelSource.AIDL, singleChannel.currentSnapshot().guide?.source)
        val expired = singleChannel.onTick(12_000L)
        assertNotNull(expired)
        assertNull(expired?.guide)
    }

    @Test
    fun activeTtlExpiryAndTrafficLightDeadlineTick() {
        val reducer = AmapNavStateReducer()
        val parsed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":10,"greenLightLastSecond":99,"waitRound":1}}""",
        )!!
        val s0 = reducer.applyEvent(parsed, 1_000L)
        assertEquals(10, s0.trafficLight?.redCountDownSec)
        assertEquals(0, s0.trafficLight?.greenLastSec)
        // 下一整秒 tick 应在 2000ms
        assertEquals(2_000L, s0.nextVisualDeadlineElapsedMs)

        // 跨整秒触发 visibleVersion 递增与倒计时递减
        val v0 = s0.visibleVersion
        val s1 = reducer.onTick(2_000L)
        assertNotNull(s1)
        assertTrue(s1!!.visibleVersion > v0)
        assertEquals(9, s1.effectiveLightRemainingSec(2_000L))
        assertEquals(3_000L, s1.nextVisualDeadlineElapsedMs)

        // 5s TTL 到期（1000 + 5000 = 6000ms）主动清除
        val expired = reducer.onTick(6_000L)
        assertNotNull(expired)
        assertNull(expired?.trafficLight)
        assertEquals(0, expired?.effectiveLightRemainingSec(6_000L))

        // 短倒计时（3s）应早于 5s TTL 在 3s 时主动清除
        val shortLight = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":3,"greenLightLastSecond":0,"waitRound":2}}""",
        )!!
        val ss = reducer.applyEvent(shortLight, 10_000L)
        assertEquals(0, ss.trafficLight?.redCountDownSec)
        assertEquals(3, ss.trafficLight?.greenLastSec)
        assertEquals(0, ss.trafficLight?.waitRound)
        assertNotNull(reducer.onTick(13_000L))
        assertNull(reducer.currentSnapshot().trafficLight)
    }

    @Test
    fun yellowTrafficLightClearsBothCountdownsAndPreservesRedGreenRules() {
        // 黄灯（status=3）仅有单侧绿灯倒计时：两侧必须清零，不得产出有效倒计时或伪绿灯 tick
        val yellowGreenOnly = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":2,"trafficLightStatus":3,"redLightCountDownSeconds":0,"greenLightLastSecond":3,"waitRound":1}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(3, yellowGreenOnly.light.status)
        assertEquals(0, yellowGreenOnly.light.redCountDownSec)
        assertEquals(0, yellowGreenOnly.light.greenLastSec)
        assertEquals(0, yellowGreenOnly.light.waitRound)

        val reducerGreen = AmapNavStateReducer()
        val snapGreen = reducerGreen.applyEvent(yellowGreenOnly, 1_000L)
        assertEquals(0, snapGreen.trafficLight?.redCountDownSec)
        assertEquals(0, snapGreen.trafficLight?.greenLastSec)
        assertEquals(0, snapGreen.effectiveLightRemainingSec(1_000L))
        assertEquals(1_000L + AmapNavStateReducer.TTL_TRAFFIC_LIGHT_MS, snapGreen.nextVisualDeadlineElapsedMs)

        // 黄灯（status=3）仅有单侧红灯倒计时：两侧同样必须清零，不得产出有效倒计时
        val yellowRedOnly = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 2,
                    "TRAFFIC_LIGHT_STATUS" to 3,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 4,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                    "WAIT_ROUND" to 2,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(3, yellowRedOnly.light.status)
        assertEquals(0, yellowRedOnly.light.redCountDownSec)
        assertEquals(0, yellowRedOnly.light.greenLastSec)
        assertEquals(0, yellowRedOnly.light.waitRound)

        val reducerRed = AmapNavStateReducer()
        val snapRed = reducerRed.applyEvent(yellowRedOnly, 2_000L)
        assertEquals(0, snapRed.trafficLight?.redCountDownSec)
        assertEquals(0, snapRed.trafficLight?.greenLastSec)
        assertEquals(0, snapRed.effectiveLightRemainingSec(2_000L))

        // 高德 9.5 原始枚举归一：1=红；4=绿（秒数在 redLightCountDownSeconds）；0/2/3/5/6=黄灯族；0 且全零=灭灯
        val yellowBoth = AmapNavProtocolParser.normalizeTrafficLight(4, 3, 4, 3, 1, NavChannelSource.AIDL)
        assertEquals(3, yellowBoth.status)
        assertEquals(0, yellowBoth.redCountDownSec)
        assertEquals(0, yellowBoth.greenLastSec)
        assertEquals(0, yellowBoth.waitRound)

        val redStatus1 = AmapNavProtocolParser.normalizeTrafficLight(4, 1, 12, 8, 2, NavChannelSource.AIDL)
        assertEquals(1, redStatus1.status)
        assertEquals(12, redStatus1.redCountDownSec)
        assertEquals(0, redStatus1.greenLastSec)
        assertEquals(2, redStatus1.waitRound)
        assertEquals(2, redStatus1.dir)

        // 真实绿灯：trafficLightStatus=4，倒计时仍写在 redLightCountDownSeconds（优先于 green 字段）
        val greenStatus4 = AmapNavProtocolParser.normalizeTrafficLight(4, 4, 9, 7, 1, NavChannelSource.AIDL)
        assertEquals(2, greenStatus4.status)
        assertEquals(0, greenStatus4.redCountDownSec)
        assertEquals(9, greenStatus4.greenLastSec)
        assertEquals(0, greenStatus4.waitRound)

        // 绿灯尾秒（red=0 且 greenLightLastSecond=1..3）归黄灯；red 缺失时 green 可兜底为绿灯读秒
        val greenTail = AmapNavProtocolParser.normalizeTrafficLight(4, 4, 0, 3, 1, NavChannelSource.AIDL)
        assertEquals(3, greenTail.status)
        assertEquals(0, greenTail.greenLastSec)
        val greenFallback = AmapNavProtocolParser.normalizeTrafficLight(4, 4, 0, 8, 0, NavChannelSource.AIDL)
        assertEquals(2, greenFallback.status)
        assertEquals(8, greenFallback.greenLastSec)

        // 原始 2/5/6 与带正秒数的 0 均为黄灯族
        val yellowStatus2 = AmapNavProtocolParser.normalizeTrafficLight(4, 2, 15, 6, 3, NavChannelSource.AIDL)
        assertEquals(3, yellowStatus2.status)
        assertEquals(0, yellowStatus2.redCountDownSec)
        assertEquals(0, yellowStatus2.greenLastSec)
        assertEquals(0, yellowStatus2.waitRound)
        for (ys in intArrayOf(5, 6)) {
            assertEquals(3, AmapNavProtocolParser.normalizeTrafficLight(4, ys, 3, 2, 1, NavChannelSource.AIDL).status)
        }
        val yellowStatus0 = AmapNavProtocolParser.normalizeTrafficLight(4, 0, 5, 0, 1, NavChannelSource.AIDL)
        assertEquals(3, yellowStatus0.status)
        assertEquals(0, yellowStatus0.redCountDownSec)

        val offStatus0 = AmapNavProtocolParser.normalizeTrafficLight(4, 0, 0, 0, 1, NavChannelSource.AIDL)
        assertEquals(0, offStatus0.status)
        assertEquals(0, offStatus0.redCountDownSec)
        assertEquals(0, offStatus0.greenLastSec)
        assertEquals(0, offStatus0.waitRound)

        // 原始方向归一：0=掉头、1=左、2/3=右、4=直行、5/6=左斜、7/8=右斜、其它未知
        assertEquals(4, AmapNavProtocolParser.canonicalLightDir(0))
        assertEquals(1, AmapNavProtocolParser.canonicalLightDir(1))
        assertEquals(3, AmapNavProtocolParser.canonicalLightDir(2))
        assertEquals(3, AmapNavProtocolParser.canonicalLightDir(3))
        assertEquals(2, AmapNavProtocolParser.canonicalLightDir(4))
        assertEquals(1, AmapNavProtocolParser.canonicalLightDir(5))
        assertEquals(3, AmapNavProtocolParser.canonicalLightDir(8))
        assertEquals(0, AmapNavProtocolParser.canonicalLightDir(999))

        // 未知 status(!in 0..4) 严格只接受单侧唯一正倒计时，双正一律归零（对齐 SDK 规则，不强归红灯）
        val unknownBoth = AmapNavProtocolParser.normalizeTrafficLight(2, 99, 7, 5, 1, NavChannelSource.AIDL)
        assertEquals(0, unknownBoth.redCountDownSec)
        assertEquals(0, unknownBoth.greenLastSec)
        assertEquals(0, unknownBoth.waitRound)

        val unknownRedOnly = AmapNavProtocolParser.normalizeTrafficLight(2, 99, 7, 0, 1, NavChannelSource.AIDL)
        assertEquals(7, unknownRedOnly.redCountDownSec)
        assertEquals(0, unknownRedOnly.greenLastSec)
        assertEquals(1, unknownRedOnly.waitRound)

        val unknownGreenOnly = AmapNavProtocolParser.normalizeTrafficLight(2, 99, 0, 5, 2, NavChannelSource.AIDL)
        assertEquals(0, unknownGreenOnly.redCountDownSec)
        assertEquals(5, unknownGreenOnly.greenLastSec)
        assertEquals(0, unknownGreenOnly.waitRound)
    }

    @Test
    fun trailRingBufferReanchorsOnGapOrJumpAndFiltersJitter() {
        val reducer = AmapNavStateReducer()
        val baseLat = 22.8150
        val baseLon = 108.3660

        reducer.applyEvent(locEvent(baseLat, baseLon), 0L)
        assertEquals(1, reducer.currentSnapshot().location?.trail?.size)

        // <2.5m 抖动不追加
        reducer.applyEvent(locEvent(baseLat + 0.00001, baseLon), 1_000L)
        assertEquals(1, reducer.currentSnapshot().location?.trail?.size)

        // 正常推进（约 11m）追加
        reducer.applyEvent(locEvent(baseLat + 0.0001, baseLon), 2_000L)
        assertEquals(2, reducer.currentSnapshot().location?.trail?.size)

        // 间隔 >5s 触发重新锚定并清空旧尾迹
        reducer.applyEvent(locEvent(baseLat + 0.0002, baseLon), 8_000L)
        assertEquals(1, reducer.currentSnapshot().location?.trail?.size)

        // 跳变 >200m 触发重新锚定并清空旧尾迹
        reducer.applyEvent(locEvent(baseLat + 0.0003, baseLon), 9_000L)
        assertEquals(2, reducer.currentSnapshot().location?.trail?.size)
        reducer.applyEvent(locEvent(baseLat + 0.0030, baseLon), 10_000L)
        assertEquals(1, reducer.currentSnapshot().location?.trail?.size)

        // 连续推进 >96 点时上限裁至 96
        var lat = baseLat + 0.0030
        var t = 10_500L
        repeat(120) {
            lat += 0.00005 // 约 5.5m
            t += 500L
            reducer.applyEvent(locEvent(lat, baseLon), t)
        }
        val trail = reducer.currentSnapshot().location?.trail.orEmpty()
        assertTrue(trail.size <= AmapNavStateReducer.TRAIL_MAX_POINTS)
        assertEquals(AmapNavStateReducer.TRAIL_MAX_POINTS, trail.size)
    }

    @Test
    fun visibleVersionDeduplicatesIdenticalUpdatesAndDiagnostics() {
        val reducer = AmapNavStateReducer()
        val ev1 = guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 250)
        val s1 = reducer.applyEvent(ev1, 1_000L)
        val v1 = s1.visibleVersion

        // 同值重复包只更新诊断计数，不递增 visibleVersion
        val s2 = reducer.applyEvent(ev1, 1_500L)
        assertEquals(v1, s2.visibleVersion)
        assertFalse(reducer.lastEventChangedVisible)
        assertEquals(2L, s2.diagnostics.aidlPackets)

        // AIDL 与 BROADCAST 同值切主不递增 visibleVersion，但推进内部 deadline 避免死循环
        val bcSame = guideEvent(NavChannelSource.BROADCAST, 10001, "民族大道", "金湖路", 250)
        reducer.applyEvent(bcSame, 2_000L)
        assertEquals(v1, reducer.currentSnapshot().visibleVersion)
        assertNull(reducer.onTick(3_001L))
        assertTrue(reducer.nextDeadlineElapsedMs() > 3_001L)

        // 可见字段变化才递增 visibleVersion
        val changed = reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 240), 3_100L)
        assertTrue(changed.visibleVersion > v1)
        assertTrue(reducer.lastEventChangedVisible)
    }

    @Test
    fun protocolParserHandlesAllCoreAidlMessagesAndCapsVectors() {
        val g = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"curRoadName":"民族大道","nextRoadName":"金湖路","nextNextRoadName":"双拥路","icon":3,"newIcon":3,"nextNextTurnIcon":2,"roundAboutNum":1,"roundAllNum":4,"roundaboutOutAngle":90,"segRemainDis":180,"segRemainTime":28,"nextSegRemainDis":640,"nextRoadProgressPrecent":77,"routeRemainDis":4600,"routeRemainTime":840,"routeAllDis":8200,"etaText":"14:28","routeRemainTrafficLightNum":5,"exitNameInfo":"B出口","exitDirectionInfo":"南宁东","sapaName":"伶俐服务区","sapaDist":3200,"sapaType":0,"endPOIName":"青秀山","limitedSpeed":60,"roadType":2,"carLatitude":22.815,"carLongitude":108.366,"carDirection":75,"curSpeed":42,"cameraDist":150,"cameraType":1,"cameraSpeed":60}}""",
        ) as ParsedNavEvent.GuideUpdate
        assertTrue(g.isNavigationPacket)
        assertEquals("民族大道", g.guide.curRoadName)
        assertEquals(77, g.guide.nextRoadProgressPercent)
        assertEquals("青秀山", g.guide.endPoiName)
        assertEquals(150, g.camera?.distanceMeters)
        assertEquals(22.815, g.location?.lat ?: 0.0, 1e-6)

        val emptyGuide = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"curRoadName":"","nextRoadName":"","segRemainDis":0,"routeRemainDis":0}}""",
        ) as ParsedNavEvent.GuideUpdate
        assertFalse(emptyGuide.isNavigationPacket)

        val lanes = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[{"trafficLaneNo":0,"trafficLaneIcon":0,"trafficLaneAdvised":true,"trafficLaneType":0,"trafficLaneExtended":1}]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertTrue(lanes.lanes.enabled)
        assertEquals(1, lanes.lanes.items.size)
        assertTrue(lanes.lanes.items[0].advised)

        val rawPoints = (0 until 200).joinToString(",")
        val maneuver = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30426,"data":{"iconId":3,"aroundNum":2,"iconRoadInfoList":[{"roadType":1,"roadUsage":1,"vectorPoints":[$rawPoints]}]}}""",
        ) as ParsedNavEvent.ManeuverVectorUpdate
        assertEquals(3, maneuver.maneuver.iconId)
        assertEquals(128, maneuver.maneuver.roads[0].vectorPoints.size)

        val tmc = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30435,"data":{"tmcEnabled":true,"totalDistance":1000,"remainDistance":600,"finishDistance":400,"tmcInfoList":[{"status":1,"distance":400,"percent":40},{"status":3,"distance":600}]}}""",
        ) as ParsedNavEvent.TmcUpdate
        assertTrue(tmc.tmc.enabled)
        assertEquals(2, tmc.tmc.items.size)
        assertEquals(0.4f, tmc.tmc.items[0].percent, 1e-4f)
        assertEquals(0.6f, tmc.tmc.items[1].percent, 1e-4f)

        val overview = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30005,"data":{"protocolRouteInfos":[{"streetNames":["民族大道","金湖路"],"distance":8200,"time":1320,"trafficLights":9,"tolls":0,"endPOIName":"青秀山"}]}}""",
        ) as ParsedNavEvent.RouteOverviewUpdate
        assertEquals(listOf("民族大道", "金湖路"), overview.overview.streetNames)
        assertEquals(8200, overview.overview.totalDistance)
        assertEquals("青秀山", overview.overview.endPoiName)
    }

    @Test
    fun standbyConnectionStateBumpsVisibleVersionOnlyInStandby() {
        val reducer = AmapNavStateReducer()
        val v0 = reducer.currentSnapshot().visibleVersion

        val ready = reducer.updateConnectionState(NavConnectionState.READY, aidlBound = true, bumpSourceEpoch = true)
        assertTrue(ready.visibleVersion > v0)
        assertTrue(reducer.lastEventChangedVisible)
        val vReady = ready.visibleVersion

        // 相同连接态重复上报不递增 visibleVersion
        val readyAgain = reducer.updateConnectionState(NavConnectionState.READY, aidlBound = true)
        assertEquals(vReady, readyAgain.visibleVersion)
        assertFalse(reducer.lastEventChangedVisible)

        // 导航态下单纯连接态变化不驱动 visibleVersion
        val nav = reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 200), 1_000L)
        val vNav = nav.visibleVersion
        val navBackoff = reducer.updateConnectionState(NavConnectionState.BACKOFF, aidlBound = false, lastError = "drop")
        assertEquals(vNav, navBackoff.visibleVersion)
        assertFalse(reducer.lastEventChangedVisible)
    }

    @Test
    fun longLivedOverviewAndManeuverClearOnTurnSwitchAndFallbackTmc() {
        val reducer = AmapNavStateReducer()
        val waitingGuide = guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 300)
        val epoch = reducer.applyEvent(waitingGuide, 1_000L).routeEpoch

        // 30005 携带 tmcSegments JSON 串时兜底填充 TMC，且 60s 后概览依然有效（30 分钟 TTL）
        val overviewWithTmc = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30005,"data":{"protocolRouteInfos":[{"streetNames":["民族大道","金湖路"],"distance":1000,"time":120,"endPOIName":"青秀山","tmcSegments":"{\"tmc_info\":[{\"status\":1,\"distance\":400},{\"status\":2,\"distance\":600}]}"}]}}""",
        ) as ParsedNavEvent.RouteOverviewUpdate
        assertNotNull(overviewWithTmc.initialTmc)
        assertEquals(2, overviewWithTmc.initialTmc?.items?.size)
        val sOverview = reducer.applyEvent(overviewWithTmc, 1_100L)
        assertNotNull(sOverview.tmc)
        assertEquals(2, sOverview.tmc?.items?.size)

        // 30435 正式 TMC 到达后，再次收到带 tmcSegments 的 30005 不得覆盖正式 30435
        val liveTmc = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30435,"data":{"tmcEnabled":true,"totalDistance":1000,"remainDistance":800,"finishDistance":200,"tmcInfoList":[{"status":3,"distance":1000,"percent":100}]}}""",
        )!!
        reducer.applyEvent(liveTmc, 1_200L)
        reducer.applyEvent(overviewWithTmc, 1_300L)
        assertEquals(1, reducer.currentSnapshot().tmc?.items?.size)
        assertEquals(3, reducer.currentSnapshot().tmc?.items?.get(0)?.status)

        // 30426 等红灯 60s 不误过期
        val vec = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30426,"data":{"iconId":2,"aroundNum":0,"iconRoadInfoList":[{"roadType":1,"roadUsage":1,"vectorPoints":[0,0,10,10]}]}}""",
        )!!
        reducer.applyEvent(vec, 1_400L)
        // 持续导航时只重发相同引导，不能刷新 30426 / 30005 的时间戳。
        for (t in 11_000L..61_000L step 10_000L) reducer.applyEvent(waitingGuide, t)
        reducer.onTick(62_000L)
        assertEquals(epoch, reducer.currentSnapshot().routeEpoch)
        assertNotNull(reducer.currentSnapshot().routeOverview)
        assertNotNull(reducer.currentSnapshot().maneuverVector)

        // 30407 转向路口切换时清理旧矢量
        reducer.applyEvent(
            guideEvent(NavChannelSource.AIDL, 30407, "金湖路", "双拥路", 180).let {
                it.copy(guide = it.guide.copy(turnIcon = 3, newTurnIcon = 3))
            },
            63_000L,
        )
        assertNull(reducer.currentSnapshot().maneuverVector)

        // 30426 抢先于新路口 30407 到达时，同 iconId 在宽限窗内不被误清
        val prefetchVec = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30426,"data":{"iconId":4,"aroundNum":0,"iconRoadInfoList":[{"roadType":1,"roadUsage":1,"vectorPoints":[0,0,20,20]}]}}""",
        )!!
        reducer.applyEvent(prefetchVec, 64_000L)
        val prefetchedGuide = guideEvent(NavChannelSource.AIDL, 30407, "双拥路", "青山路", 220).let {
            it.copy(guide = it.guide.copy(turnIcon = 4, newTurnIcon = 4))
        }
        reducer.applyEvent(prefetchedGuide, 64_200L)
        assertNotNull(reducer.currentSnapshot().maneuverVector)
        assertEquals(4, reducer.currentSnapshot().maneuverVector?.iconId)

        // 在同一条未中断的导航中验证 10/30 分钟 TTL，排除整条路线退出导致的假通过。
        val vectorExpiry = 64_000L + AmapNavStateReducer.TTL_MANEUVER_MS
        val overviewExpiry = 1_300L + AmapNavStateReducer.TTL_ROUTE_OVERVIEW_MS
        for (t in 74_200L until vectorExpiry step 10_000L) reducer.applyEvent(prefetchedGuide, t)
        reducer.onTick(vectorExpiry - 1L)
        assertNotNull(reducer.currentSnapshot().maneuverVector)
        reducer.onTick(vectorExpiry)
        assertNull(reducer.currentSnapshot().maneuverVector)
        for (t in vectorExpiry until overviewExpiry step 10_000L) reducer.applyEvent(prefetchedGuide, t)
        reducer.onTick(overviewExpiry - 1L)
        assertNotNull(reducer.currentSnapshot().routeOverview)
        reducer.onTick(overviewExpiry)
        assertNull(reducer.currentSnapshot().routeOverview)
        assertEquals(epoch, reducer.currentSnapshot().routeEpoch)
        assertEquals(NavMode.NAVIGATING, reducer.currentSnapshot().mode)
    }

    @Test
    fun broadcastParserSmoke() {
        val bcGuide = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 10001,
                    "CUR_ROAD_NAME" to "民族大道",
                    "NEXT_ROAD_NAME" to "金湖路",
                    "SEG_REMAIN_DIS" to 210,
                    "ROUNG_ALL_NUM" to 5,
                    "ROUTE_REMAIN_DIS" to 3200,
                ),
            ),
        ) as ParsedNavEvent.GuideUpdate
        assertEquals(NavChannelSource.BROADCAST, bcGuide.source)
        assertEquals(5, bcGuide.guide.roundAllNum)

        val bcLight = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 4,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 20,
                    "GREEN_LIGHT_LAST_SECOND" to 15,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, bcLight.light.status)
        assertEquals(2, bcLight.light.dir)
        assertEquals(0, bcLight.light.redCountDownSec)
        assertEquals(20, bcLight.light.greenLastSec)
    }

    @Test
    fun aidlLaneRevokePreventsOldBroadcastResurrectionAfterPreferenceWindow() {
        val reducer = AmapNavStateReducer()
        val laneItems = listOf(NavLaneItem(0, 1, advised = true), NavLaneItem(1, 0, advised = false))

        // 1. 广播与 AIDL 均先上报有效车道，随后 AIDL 显式关闭车道
        reducer.applyEvent(lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = laneItems), 1_000L)
        reducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = laneItems), 1_200L)
        val revoked = reducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = false), 2_000L)
        assertTrue(revoked.lanes == null || !revoked.lanes!!.enabled)

        // 2. 关闭后 1500ms 优先窗内（含 1500ms 边界）迟到的 13011 广播不得入槽复活
        val lateBcInWindow = reducer.applyEvent(
            lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = laneItems),
            2_400L,
        )
        assertTrue(lateBcInWindow.lanes == null || !lateBcInWindow.lanes!!.enabled)
        val lateBcBoundary = reducer.applyEvent(
            lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = laneItems),
            3_500L,
        )
        assertTrue(lateBcBoundary.lanes == null || !lateBcBoundary.lanes!!.enabled)

        // 3. 超过 1500ms AIDL 优先窗（3501ms）仍不得复活任何旧广播车道
        assertNull(reducer.onTick(3_501L))
        assertTrue(reducer.currentSnapshot().lanes == null || !reducer.currentSnapshot().lanes!!.enabled)

        // 4. 超过 1500ms 后若进入全新路段且仅广播送达新车道，允许降级通道正常接管
        val freshBroadcastItems = listOf(NavLaneItem(0, 2, advised = true))
        val resumedByBroadcast = reducer.applyEvent(
            lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = freshBroadcastItems),
            3_501L,
        )
        assertTrue(resumedByBroadcast.lanes?.enabled == true)
        assertEquals(NavChannelSource.BROADCAST, resumedByBroadcast.lanes?.source)
        assertEquals(freshBroadcastItems, resumedByBroadcast.lanes?.items)

        // 5. NAV_STOP / 新路线推进 routeEpoch 会同步复位撤销水位，新导航不继承旧水位
        reducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = false), 4_000L)
        reducer.applyEvent(ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 9, NavStateKind.NAV_STOP), 4_100L)
        reducer.applyEvent(ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 8, NavStateKind.NAV_START), 4_200L)
        val nextRouteBc = reducer.applyEvent(
            lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = freshBroadcastItems),
            4_300L,
        )
        assertTrue(nextRouteBc.lanes?.enabled == true)
        assertEquals(freshBroadcastItems, nextRouteBc.lanes?.items)
    }

    @Test
    fun broadcast13011ObjectRespectsOuterTrafficLaneEnabledFalse() {
        // 外层显式关闭 + 内层对象含数组（无内层 enabled 字段）：必须关闭
        val closedObjNoInnerFlag = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13011,
                    "TRAFFIC_LANE_ENABLED" to false,
                    "TRAFFIC_LANE_INFOS" to """{"trafficLaneInfos":[{"trafficLaneNo":0,"trafficLaneIcon":1,"trafficLaneAdvised":true}]}""",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertFalse(closedObjNoInnerFlag.lanes.enabled)
        assertTrue(closedObjNoInnerFlag.lanes.items.isEmpty())

        // 外层显式关闭 + 内层对象甚至带 trafficLaneEnabled=true：外层优先，必须关闭
        val closedObjInnerTrue = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13011,
                    "TRAFFIC_LANE_ENABLED" to "false",
                    "TRAFFIC_LANE_INFOS" to """{"trafficLaneEnabled":true,"trafficLaneInfos":[{"trafficLaneNo":0,"trafficLaneIcon":0,"trafficLaneAdvised":true}]}""",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertFalse(closedObjInnerTrue.lanes.enabled)
        assertTrue(closedObjInnerTrue.lanes.items.isEmpty())

        // 无外层关闭标志时，对象格式正常按内部字段解析启用
        val openObj = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13011,
                    "TRAFFIC_LANE_INFOS" to """{"trafficLaneInfos":[{"trafficLaneNo":0,"trafficLaneIcon":3,"trafficLaneAdvised":true}]}""",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertTrue(openObj.lanes.enabled)
        assertEquals(1, openObj.lanes.items.size)
        assertEquals(3, openObj.lanes.items[0].icon)
    }

    @Test
    fun parseLaneArrayPreservesUnknownNegativeAndOutOfRangeIcons() {
        val parsedAidl = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneAdvised":false},
                {"trafficLaneNo":1,"trafficLaneIcon":-1,"trafficLaneAdvised":false},
                {"trafficLaneNo":2,"trafficLaneIcon":-5,"trafficLaneBackIcon":-2,"trafficLaneAdvised":false},
                {"trafficLaneNo":3,"trafficLaneIcon":0,"trafficLaneAdvised":true},
                {"trafficLaneNo":4,"trafficLaneIcon":23,"trafficLaneAdvised":true},
                {"trafficLaneNo":5,"trafficLaneIcon":24,"trafficLaneAdvised":false},
                {"trafficLaneNo":6,"trafficLaneIcon":255,"trafficLaneAdvised":false},
                {"trafficLaneNo":7,"trafficLaneIcon":-1,"trafficLaneBackIcon":2,"trafficLaneAdvised":false}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate

        assertTrue(parsedAidl.lanes.enabled)
        assertEquals(8, parsedAidl.lanes.items.size)
        assertEquals(AmapNavProtocolParser.UNKNOWN_LANE_ICON, parsedAidl.lanes.items[0].icon)
        assertEquals(-1, parsedAidl.lanes.items[1].icon)
        assertEquals(-1, parsedAidl.lanes.items[2].icon)
        assertEquals(0, parsedAidl.lanes.items[3].icon)
        assertEquals(8, parsedAidl.lanes.items[4].icon)
        assertTrue(parsedAidl.lanes.items[4].advised)
        assertEquals(9, parsedAidl.lanes.items[5].icon)
        assertFalse(parsedAidl.lanes.items[5].advised)
        assertEquals(255, parsedAidl.lanes.items[6].icon)
        assertEquals(2, parsedAidl.lanes.items[7].icon)

        // 广播数组格式同样遵循 -1 / 超界保留语义
        val parsedBc = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13011,
                    "TRAFFIC_LANE_ENABLED" to true,
                    "TRAFFIC_LANE_INFOS" to """[{"trafficLaneNo":0},{"trafficLaneNo":1,"trafficLaneIcon":-1},{"trafficLaneNo":2,"trafficLaneIcon":255}]""",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(listOf(-1, -1, 255), parsedBc.lanes.items.map { it.icon })
    }

    @Test
    fun normalizeLaneItemCoversFull0To89TruthTableHolesAndOutOfRange() {
        // Triple(expectedIcon, forceAdvisedTrue, defaultLaneTypeWhenZero)
        val truthTable = linkedMapOf<Int, Triple<Int, Boolean, Int>>().apply {
            for (code in 0..14) put(code, Triple(code, false, 0))
            for (code in 15..29) put(code, Triple(code - 15, false, 0))
            put(30, Triple(2, true, 0))
            put(31, Triple(2, true, 0))
            put(32, Triple(4, true, 0))
            put(33, Triple(4, true, 0))
            put(34, Triple(6, true, 0))
            put(35, Triple(6, true, 0))
            put(36, Triple(7, true, 0))
            put(37, Triple(7, true, 0))
            put(38, Triple(7, true, 0))
            put(39, Triple(9, true, 0))
            put(40, Triple(9, true, 0))
            put(41, Triple(10, true, 0))
            put(42, Triple(10, true, 0))
            put(43, Triple(11, true, 0))
            put(44, Triple(11, true, 0))
            put(45, Triple(12, true, 0))
            put(46, Triple(12, true, 0))
            put(47, Triple(14, true, 0))
            put(48, Triple(14, true, 0))
            for (code in 49..53) put(code, Triple(code - 33, false, 0))
            put(54, Triple(21, false, 1))
            put(55, Triple(23, false, 3))
            for (code in 56..60) put(code, Triple(code - 40, false, 0))
            put(61, Triple(21, false, 1))
            put(62, Triple(23, false, 3))
            put(63, Triple(0, true, 0))
            put(64, Triple(1, true, 0))
            put(65, Triple(3, true, 0))
            put(66, Triple(5, true, 0))
            put(67, Triple(8, true, 0))
            put(68, Triple(13, true, 0))
            put(69, Triple(21, true, 1))
            put(70, Triple(23, true, 3))
            put(71, Triple(16, true, 0))
            put(72, Triple(16, true, 0))
            put(73, Triple(16, true, 0))
            put(74, Triple(17, true, 0))
            put(75, Triple(17, true, 0))
            put(76, Triple(18, true, 0))
            put(77, Triple(18, true, 0))
            put(78, Triple(18, true, 0))
            put(79, Triple(19, true, 0))
            put(80, Triple(19, true, 0))
            put(81, Triple(19, true, 0))
            put(82, Triple(20, true, 0))
            put(83, Triple(20, true, 0))
            put(84, Triple(AmapNavProtocolParser.UNKNOWN_LANE_ICON, false, 0))
            put(85, Triple(25, false, 2))
            put(86, Triple(AmapNavProtocolParser.UNKNOWN_LANE_ICON, false, 0))
            put(87, Triple(AmapNavProtocolParser.UNKNOWN_LANE_ICON, false, 0))
            put(88, Triple(24, false, 5))
            put(89, Triple(22, false, 0)) // 89=未划线车道，不再推断 ETC(laneType=6)
        }
        assertEquals(90, truthTable.size)

        for ((rawCode, expected) in truthTable) {
            val (expectedIcon, forceAdvised, defaultLaneType) = expected
            val withFalse = AmapNavProtocolParser.normalizeLaneItem(
                laneNo = rawCode,
                rawIcon = rawCode,
                explicitAdvised = false,
                rawLaneType = 0,
            )
            assertEquals("rawCode=$rawCode icon (explicit=false)", expectedIcon, withFalse.icon)
            assertEquals("rawCode=$rawCode advised (explicit=false)", forceAdvised, withFalse.advised)
            assertEquals("rawCode=$rawCode laneType (raw=0)", defaultLaneType, withFalse.laneType)

            val withTrue = AmapNavProtocolParser.normalizeLaneItem(
                laneNo = rawCode,
                rawIcon = rawCode,
                explicitAdvised = true,
                rawLaneType = 4,
                extended = 2,
            )
            assertEquals("rawCode=$rawCode icon (explicit=true)", expectedIcon, withTrue.icon)
            assertTrue("rawCode=$rawCode advised (explicit=true)", withTrue.advised)
            assertEquals("rawCode=$rawCode explicit non-zero laneType preserved", 4, withTrue.laneType)
            assertEquals(2, withTrue.extended)
        }

        // 负数统一归为 UNKNOWN_LANE_ICON (-1)
        for (neg in listOf(-1, -15, -99)) {
            val item = AmapNavProtocolParser.normalizeLaneItem(0, neg, explicitAdvised = false, rawLaneType = 0)
            assertEquals(AmapNavProtocolParser.UNKNOWN_LANE_ICON, item.icon)
            assertFalse(item.advised)
            assertEquals(0, item.laneType)
        }

        // > 89 原值透传（由下游渲染层判定未知并跳过）
        for (over in listOf(90, 128, 255)) {
            val item = AmapNavProtocolParser.normalizeLaneItem(1, over, explicitAdvised = true, rawLaneType = 0)
            assertEquals(over, item.icon)
            assertTrue(item.advised)
            assertEquals(0, item.laneType)
        }
    }

    @Test
    fun normalizeEastChanganLanesAndRespectExplicitAdvisedOn15To29() {
        // 1. 东长安街实测典型 5 车道：[30, 15(advised=true), 15(advised=true), 15(advised=true), 54]
        val eastChangan = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneIcon":30,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":1,"trafficLaneIcon":15,"trafficLaneAdvised":true,"trafficLaneType":0},
                {"trafficLaneNo":2,"trafficLaneIcon":15,"trafficLaneAdvised":true,"trafficLaneType":0},
                {"trafficLaneNo":3,"trafficLaneIcon":15,"trafficLaneAdvised":true,"trafficLaneType":0},
                {"trafficLaneNo":4,"trafficLaneIcon":54,"trafficLaneAdvised":false,"trafficLaneType":0}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate

        assertTrue(eastChangan.lanes.enabled)
        assertEquals(
            listOf(
                NavLaneItem(laneNo = 0, icon = 2, advised = true, laneType = 0),
                NavLaneItem(laneNo = 1, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 2, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 3, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 4, icon = 21, advised = false, laneType = 1),
            ),
            eastChangan.lanes.items,
        )

        // 2. 混合单向推荐与特殊车道：[15(advised=false), 63, 64, 65, 85, 88, 89]
        val mixed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneIcon":15,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":1,"trafficLaneIcon":63,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":2,"trafficLaneIcon":64,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":3,"trafficLaneIcon":65,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":4,"trafficLaneIcon":85,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":5,"trafficLaneIcon":88,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":6,"trafficLaneIcon":89,"trafficLaneAdvised":false,"trafficLaneType":0}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate

        assertEquals(
            listOf(
                NavLaneItem(laneNo = 0, icon = 0, advised = false, laneType = 0),
                NavLaneItem(laneNo = 1, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 2, icon = 1, advised = true, laneType = 0),
                NavLaneItem(laneNo = 3, icon = 3, advised = true, laneType = 0),
                NavLaneItem(laneNo = 4, icon = 25, advised = false, laneType = 2),
                NavLaneItem(laneNo = 5, icon = 24, advised = false, laneType = 5),
                NavLaneItem(laneNo = 6, icon = 22, advised = false, laneType = 0),
            ),
            mixed.lanes.items,
        )

        // 3. 巡航 vs 导航：15..29 在 trafficLaneAdvised=false 时必须保持 false，在 true 时为 true
        val cruiseInfos = (15..29).joinToString(",") { code ->
            """{"trafficLaneNo":${code - 15},"trafficLaneIcon":$code,"trafficLaneAdvised":false}"""
        }
        val cruiseParsed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[$cruiseInfos]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(15, cruiseParsed.lanes.items.size)
        cruiseParsed.lanes.items.forEachIndexed { idx, item ->
            assertEquals(idx, item.icon)
            assertFalse("15..29 巡航态(explicit=false)不可强置 advised=true", item.advised)
        }

        val navInfos = (15..29).joinToString(",") { code ->
            """{"trafficLaneNo":${code - 15},"trafficLaneIcon":$code,"trafficLaneAdvised":true}"""
        }
        val navParsed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[$navInfos]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(15, navParsed.lanes.items.size)
        navParsed.lanes.items.forEachIndexed { idx, item ->
            assertEquals(idx, item.icon)
            assertTrue("15..29 导航态(explicit=true)必须保持 advised=true", item.advised)
        }
    }

    @Test
    fun broadcast13012SupportsDriveWayLanesWithoutAffectingTrafficLight() {
        val reducer = AmapNavStateReducer()

        // 1. 正常 13012 红绿灯广播行为不变
        val normalLightEvent = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 4,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 12,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, normalLightEvent.light.status)
        assertEquals(12, normalLightEvent.light.greenLastSec)
        val afterLight = reducer.applyEvent(normalLightEvent, 1_000L)
        assertNotNull(afterLight.trafficLight)
        assertEquals(12, afterLight.trafficLight?.greenLastSec)

        // 2. 13012 携带 EXTRA_DRIVE_WAY（无红绿灯键）走车道解析，兼容 drive_way_enabled/drive_way_info/drive_way_number/drive_way_lane_Back_icon，且不误清活跃红绿灯
        val bc13012LaneEvent = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "EXTRA_DRIVE_WAY" to """{"drive_way_enabled":true,"drive_way_size":4,"drive_way_info":[
                        {"drive_way_number":0,"drive_way_lane_Back_icon":30},
                        {"drive_way_number":1,"drive_way_lane_Back_icon":15},
                        {"drive_way_number":2,"drive_way_lane_Back_icon":54},
                        {"drive_way_number":3,"drive_way_lane_Back_icon":89}
                    ]}""",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(13012, bc13012LaneEvent.protocolId)
        assertTrue(bc13012LaneEvent.lanes.enabled)
        assertEquals(
            listOf(
                NavLaneItem(laneNo = 0, icon = 2, advised = true, laneType = 0),
                NavLaneItem(laneNo = 1, icon = 0, advised = false, laneType = 0),
                NavLaneItem(laneNo = 2, icon = 21, advised = false, laneType = 1),
                NavLaneItem(laneNo = 3, icon = 22, advised = false, laneType = 0),
            ),
            bc13012LaneEvent.lanes.items,
        )

        val afterLane = reducer.applyEvent(bc13012LaneEvent, 1_500L)
        assertTrue(afterLane.lanes?.enabled == true)
        assertEquals(4, afterLane.lanes?.items?.size)
        assertNotNull("13012 车道广播不得误清已有活跃红绿灯", afterLane.trafficLight)
        assertEquals(2, afterLane.trafficLight?.status)
        assertEquals(12, afterLane.trafficLight?.greenLastSec)

        // 3. 13012 携带 drive_way_enabled=false 关闭车道，同样不得误清红绿灯
        val bc13012LaneOff = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "EXTRA_DRIVE_WAY" to """{"drive_way_enabled":false,"drive_way_info":[]}""",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertFalse(bc13012LaneOff.lanes.enabled)
        val afterLaneOff = reducer.applyEvent(bc13012LaneOff, 2_000L)
        assertTrue(afterLaneOff.lanes == null || !afterLaneOff.lanes!!.enabled)
        assertNotNull(afterLaneOff.trafficLight)

        // 4. 13012 同时携带红绿灯键与车道键时，必须优先走红绿灯解析，绝不误伤红绿灯（含别名键 STATUS/RED_COUNT_DOWN/GREEN_LAST_SECOND）
        val mixed13012 = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "TRAFFIC_LIGHT_STATUS" to 1,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 18,
                    "EXTRA_DRIVE_WAY" to """{"drive_way_enabled":true,"drive_way_info":[{"drive_way_number":0,"drive_way_lane_Back_icon":30}]}""",
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(1, mixed13012.light.status)
        assertEquals(18, mixed13012.light.redCountDownSec)

        val mixedAlias13012 = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "STATUS" to 4,
                    "GREEN_LAST_SECOND" to 9,
                    "EXTRA_DRIVE_WAY" to """{"drive_way_enabled":true,"drive_way_info":[{"drive_way_number":0,"drive_way_lane_Back_icon":30}]}""",
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, mixedAlias13012.light.status)
        assertEquals(9, mixedAlias13012.light.greenLastSec)

        // 5. 13012 仅携带外层 drive_way_enabled=false 时应按车道关闭处理，不误落红绿灯
        val outerDriveWayOff = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "drive_way_enabled" to false,
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertFalse(outerDriveWayOff.lanes.enabled)
    }

    @Test
    fun reducerResolvesSingleDirAdvisedByNavigatingStateOrNaviSignature() {
        // 1. 导航态东长安街 6 车道：[30, 15, 15, 15, 15(type=1), 3]（trafficLaneAdvised=false）-> 前 5 道 advised=true，最右道 3(R) advised=false
        val navReducer = AmapNavStateReducer()
        navReducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 8, NavStateKind.NAV_START),
            1_000L,
        )
        val eastChangan6Event = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneIcon":30,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":1,"trafficLaneIcon":15,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":2,"trafficLaneIcon":15,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":3,"trafficLaneIcon":15,"trafficLaneAdvised":false,"trafficLaneType":0},
                {"trafficLaneNo":4,"trafficLaneIcon":15,"trafficLaneAdvised":false,"trafficLaneType":1},
                {"trafficLaneNo":5,"trafficLaneIcon":3,"trafficLaneAdvised":false,"trafficLaneType":0}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(0b011110, eastChangan6Event.singleDirAdvisedMask)
        assertTrue(eastChangan6Event.hasNaviLaneSignature)

        val eastChanganSnap = navReducer.applyEvent(eastChangan6Event, 1_200L)
        assertEquals(
            listOf(
                NavLaneItem(laneNo = 0, icon = 2, advised = true, laneType = 0),
                NavLaneItem(laneNo = 1, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 2, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 3, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 4, icon = 0, advised = true, laneType = 1),
                NavLaneItem(laneNo = 5, icon = 3, advised = false, laneType = 0),
            ),
            eastChanganSnap.lanes?.items,
        )

        // 2. 导航态纯直行 4 车道：[15, 15, 15, 15]（trafficLaneAdvised=false）-> 全部 advised=true
        val straight4Event = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneIcon":15,"trafficLaneAdvised":false},
                {"trafficLaneNo":1,"trafficLaneIcon":15,"trafficLaneAdvised":false},
                {"trafficLaneNo":2,"trafficLaneIcon":15,"trafficLaneAdvised":false},
                {"trafficLaneNo":3,"trafficLaneIcon":15,"trafficLaneAdvised":false}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(0b1111, straight4Event.singleDirAdvisedMask)
        assertFalse(straight4Event.hasNaviLaneSignature)

        val straight4Snap = navReducer.applyEvent(straight4Event, 1_500L)
        assertEquals(listOf(0, 0, 0, 0), straight4Snap.lanes?.items?.map { it.icon })
        assertEquals(listOf(true, true, true, true), straight4Snap.lanes?.items?.map { it.advised })

        // 3. 巡航态：[15, 15, 18]（trafficLaneAdvised=false）-> 全部 advised=false（绝不误亮发光边栏）
        val cruiseReducer = AmapNavStateReducer()
        cruiseReducer.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 24, NavStateKind.CRUISE_START),
            2_000L,
        )
        val cruiseLanesEvent = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneIcon":15,"trafficLaneAdvised":false},
                {"trafficLaneNo":1,"trafficLaneIcon":15,"trafficLaneAdvised":false},
                {"trafficLaneNo":2,"trafficLaneIcon":18,"trafficLaneAdvised":false}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(0b111, cruiseLanesEvent.singleDirAdvisedMask)
        assertFalse(cruiseLanesEvent.hasNaviLaneSignature)

        val cruiseSnap = cruiseReducer.applyEvent(cruiseLanesEvent, 2_200L)
        assertEquals(NavMode.CRUISE, cruiseSnap.mode)
        assertEquals(listOf(0, 0, 3), cruiseSnap.lanes?.items?.map { it.icon })
        assertEquals(listOf(false, false, false), cruiseSnap.lanes?.items?.map { it.advised })

        // 4. 30424 先于 30407 到达但带 [30, 15, 3] 导航特征 -> 车道 0/1 advised=true、车道 2 advised=false
        val coldReducer = AmapNavStateReducer()
        val earlyLaneEvent = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30424,"data":{"trafficLaneEnabled":true,"trafficLaneInfos":[
                {"trafficLaneNo":0,"trafficLaneIcon":30,"trafficLaneAdvised":false},
                {"trafficLaneNo":1,"trafficLaneIcon":15,"trafficLaneAdvised":false},
                {"trafficLaneNo":2,"trafficLaneIcon":3,"trafficLaneAdvised":false}
            ]}}""",
        ) as ParsedNavEvent.LanesUpdate
        assertEquals(0b010, earlyLaneEvent.singleDirAdvisedMask)
        assertTrue(earlyLaneEvent.hasNaviLaneSignature)

        val earlySnap = coldReducer.applyEvent(earlyLaneEvent, 3_000L)
        assertEquals(NavMode.STANDBY, earlySnap.mode)
        assertEquals(
            listOf(
                NavLaneItem(laneNo = 0, icon = 2, advised = true, laneType = 0),
                NavLaneItem(laneNo = 1, icon = 0, advised = true, laneType = 0),
                NavLaneItem(laneNo = 2, icon = 3, advised = false, laneType = 0),
            ),
            earlySnap.lanes?.items,
        )
    }

    @Test
    fun turnSwitchClearsStaleLanesButPreservesPrefetchedNewLanes() {
        val reducer = AmapNavStateReducer()
        val oldLanes = listOf(NavLaneItem(0, 1, advised = true))
        val newLanes = listOf(NavLaneItem(0, 3, advised = true))

        // 建立首个路口引导 + 双通道旧车道
        reducer.applyEvent(
            guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 200).let {
                it.copy(guide = it.guide.copy(turnIcon = 2, newTurnIcon = 2))
            },
            1_000L,
        )
        reducer.applyEvent(lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = oldLanes), 1_100L)
        reducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = oldLanes), 1_200L)

        // 同一路口仅剩余距离变化，不得误清车道
        reducer.applyEvent(
            guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 120).let {
                it.copy(guide = it.guide.copy(turnIcon = 2, newTurnIcon = 2))
            },
            2_500L,
        )
        assertTrue(reducer.currentSnapshot().lanes?.enabled == true)
        assertEquals(oldLanes, reducer.currentSnapshot().lanes?.items)

        // 路口切换（距离旧车道更新 > 1000ms）：清除旧 AIDL 与旧 BROADCAST 兜底槽
        val afterTurn1 = reducer.applyEvent(
            guideEvent(NavChannelSource.AIDL, 30407, "金湖路", "双拥路", 300).let {
                it.copy(guide = it.guide.copy(turnIcon = 3, newTurnIcon = 3))
            },
            3_000L,
        )
        assertNull(afterTurn1.lanes)
        assertNull(reducer.onTick(4_600L))
        assertNull(reducer.currentSnapshot().lanes)

        // 旧广播在 3_500L 到达，新车道在 4_600L（提前 <1000ms）抢先于 5_500L 路口切换到达
        reducer.applyEvent(lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = oldLanes), 3_500L)
        reducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = newLanes), 4_600L)
        val afterTurn2 = reducer.applyEvent(
            guideEvent(NavChannelSource.AIDL, 30407, "双拥路", "青山路", 260).let {
                it.copy(guide = it.guide.copy(turnIcon = 4, newTurnIcon = 4))
            },
            5_500L,
        )
        // 提前 900ms(<1000ms) 到达的新 AIDL 车道保留，且 2000ms 前的旧广播槽已被清掉
        assertTrue(afterTurn2.lanes?.enabled == true)
        assertEquals(newLanes, afterTurn2.lanes?.items)
        assertEquals(NavChannelSource.AIDL, afterTurn2.lanes?.source)
        assertNull(reducer.onTick(6_200L))
        assertEquals(newLanes, reducer.currentSnapshot().lanes?.items)
    }

    @Test
    fun lanePreferenceWindowTtlBoundariesAndSameContentRenewal() {
        // 1. AIDL 优先窗边界 1499 / 1500 / 1501ms
        val dualReducer = AmapNavStateReducer()
        val aidlItems = listOf(NavLaneItem(0, 0, advised = true))
        val bcItems = listOf(NavLaneItem(0, 1, advised = true))
        dualReducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = aidlItems), 0L)
        dualReducer.applyEvent(lanesEvent(NavChannelSource.BROADCAST, 13011, enabled = true, items = bcItems), 500L)

        assertNull(dualReducer.onTick(1_499L))
        assertEquals(NavChannelSource.AIDL, dualReducer.currentSnapshot().lanes?.source)
        assertNull(dualReducer.onTick(1_500L))
        assertEquals(NavChannelSource.AIDL, dualReducer.currentSnapshot().lanes?.source)
        val switched = dualReducer.onTick(1_501L)
        assertNotNull(switched)
        assertEquals(NavChannelSource.BROADCAST, switched?.lanes?.source)
        assertEquals(bcItems, switched?.lanes?.items)

        // 2. 车道 TTL 精确边界 59999 / 60000 / 60001ms（60s 事件型车道长周期保活）
        val ttlReducer = AmapNavStateReducer()
        ttlReducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = aidlItems), 0L)
        assertNull(ttlReducer.onTick(AmapNavStateReducer.TTL_LANES_MS - 1L))
        assertTrue(ttlReducer.currentSnapshot().lanes?.enabled == true)

        val expiredAtTtl = ttlReducer.onTick(AmapNavStateReducer.TTL_LANES_MS)
        assertNotNull(expiredAtTtl)
        assertNull(expiredAtTtl?.lanes)

        assertNull(ttlReducer.onTick(AmapNavStateReducer.TTL_LANES_MS + 1L))
        assertNull(ttlReducer.currentSnapshot().lanes)

        // 3. 同语义续命：仅刷新时间戳与 TTL，不递增 visibleVersion
        val renewReducer = AmapNavStateReducer()
        val first = renewReducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = aidlItems), 1_000L)
        val v1 = first.visibleVersion
        assertTrue(renewReducer.lastEventChangedVisible)
        assertEquals(1_000L + AmapNavStateReducer.TTL_LANES_MS, first.lanes?.expiresAtElapsedMs)

        val renewed = renewReducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = aidlItems), 5_000L)
        assertEquals(v1, renewed.visibleVersion)
        assertFalse(renewReducer.lastEventChangedVisible)
        assertEquals(5_000L, renewed.lanes?.updatedAtElapsedMs)
        assertEquals(5_000L + AmapNavStateReducer.TTL_LANES_MS, renewed.lanes?.expiresAtElapsedMs)

        // 原 61000ms 到期点仍存活，直到续命后的 65000ms 才过期
        assertNull(renewReducer.onTick(1_000L + AmapNavStateReducer.TTL_LANES_MS))
        assertTrue(renewReducer.currentSnapshot().lanes?.enabled == true)
        assertNull(renewReducer.onTick(5_000L + AmapNavStateReducer.TTL_LANES_MS - 1L))
        val expiredAfterRenew = renewReducer.onTick(5_000L + AmapNavStateReducer.TTL_LANES_MS)
        assertNotNull(expiredAfterRenew)
        assertNull(expiredAfterRenew?.lanes)
    }

    @Test
    fun malformedBroadcast13011JsonDoesNotRevokeActiveAidlLanes() {
        val reducer = AmapNavStateReducer()
        val aidlItems = listOf(NavLaneItem(0, 1, advised = true), NavLaneItem(1, 0, advised = false))
        reducer.applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = aidlItems), 1_000L)
        assertTrue(reducer.currentSnapshot().lanes?.enabled == true)

        val malformedPayloads = listOf("[bad json", "{bad json", "not-json")
        malformedPayloads.forEachIndexed { idx, raw ->
            val parsed = requireNotNull(
                AmapNavProtocolParser.parseBroadcast(
                    MapNavExtraReader(
                        mapOf(
                            "KEY_TYPE" to 13011,
                            "TRAFFIC_LANE_INFOS" to raw,
                        ),
                    ),
                ),
            )
            assertTrue("非法 JSON($raw) 应返回 UnhandledPacket", parsed is ParsedNavEvent.UnhandledPacket)
            val snap = reducer.applyEvent(parsed, 1_500L + idx * 100L)
            assertTrue(snap.lanes?.enabled == true)
            assertEquals(NavChannelSource.AIDL, snap.lanes?.source)
            assertEquals(aidlItems, snap.lanes?.items)
        }

        // 协议合法的空数组 [] 仍按显式关闭处理
        val emptyArrayEvent = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13011,
                    "TRAFFIC_LANE_INFOS" to "[]",
                ),
            ),
        ) as ParsedNavEvent.LanesUpdate
        assertFalse(emptyArrayEvent.lanes.enabled)
        assertTrue(emptyArrayEvent.lanes.items.isEmpty())
        val afterEmpty = reducer.applyEvent(emptyArrayEvent, 2_000L)
        assertTrue(afterEmpty.lanes == null || !afterEmpty.lanes!!.enabled)
    }

    @Test
    fun multiLightGroupPreservesSecondaryWhenPrimaryExpiresAndDedupsReorders() {
        // 1. 80189 多灯解析：主灯 dir=2 仅剩 1s，次灯 dir=1 剩 10s；乱序重排不得抖动 visibleVersion
        val jsonOrderA =
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":1,"trafficLightStatus":1,"redLightCountDownSeconds":10,"greenLightLastSecond":0,"waitRound":1},
                {"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":1,"greenLightLastSecond":0,"waitRound":0}
            ]}}"""
        val jsonOrderB =
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":1,"greenLightLastSecond":0,"waitRound":0},
                {"dir":1,"trafficLightStatus":1,"redLightCountDownSeconds":10,"greenLightLastSecond":0,"waitRound":1}
            ]}}"""
        val evA = AmapNavProtocolParser.parseAidlJson(jsonOrderA) as ParsedNavEvent.TrafficLightUpdate
        val evB = AmapNavProtocolParser.parseAidlJson(jsonOrderB) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, evA.light.dir)
        assertEquals(1, evA.light.redCountDownSec)
        assertEquals(evA.light.items, evB.light.items)
        assertEquals(2, evA.light.items.size)

        // items 必须是不可变副本
        var mutationBlocked = false
        try {
            @Suppress("UNCHECKED_CAST")
            (evA.light.items as MutableList<Any>).clear()
        } catch (_: UnsupportedOperationException) {
            mutationBlocked = true
        }
        assertTrue("trafficLight.items 应为不可变副本", mutationBlocked)

        val reducer = AmapNavStateReducer()
        val s0 = reducer.applyEvent(evA, 1_000L)
        val v0 = s0.visibleVersion
        assertEquals(6_000L, s0.trafficLight?.expiresAtElapsedMs)
        assertEquals(2_000L, s0.nextVisualDeadlineElapsedMs)

        // 同内容数组重排包不推进 visibleVersion（仅续期）
        val sReorder = reducer.applyEvent(evB, 1_200L)
        assertEquals(v0, sReorder.visibleVersion)
        assertFalse(reducer.lastEventChangedVisible)

        // 重新测试精确锚点 t=1000：t=2000 时主灯 dir=2 归零，不得误杀次灯 dir=1（仍剩 9s）
        val r2 = AmapNavStateReducer()
        val initSnap = r2.applyEvent(evA, 1_000L)
        val tick1 = r2.onTick(2_000L)
        assertNotNull(tick1)
        assertTrue(tick1!!.visibleVersion > initSnap.visibleVersion)
        val lightAt2s = tick1.trafficLight
        assertNotNull("主灯 1s 到期不得误杀次灯 10s", lightAt2s)
        assertEquals(0, lightAt2s!!.effectiveLightRemainingSec(2_000L))
        val secondaryItem = lightAt2s.items.first { it.dir == 1 }
        assertEquals(9, lightAt2s.itemRemainingSec(secondaryItem, 2_000L))
        assertEquals(3_000L, tick1.nextVisualDeadlineElapsedMs)

        // 次灯跨秒持续推进，直至 5s 组保鲜上限（6000ms）统一按 now >= expiresAt 过期清除
        val tick2 = r2.onTick(3_000L)
        assertNotNull(tick2)
        assertEquals(8, tick2!!.trafficLight!!.itemRemainingSec(secondaryItem, 3_000L))
        val at5999 = r2.onTick(5_999L)
        assertNotNull(at5999)
        assertNotNull(at5999!!.trafficLight)
        assertFalse(at5999.trafficLight!!.isExpiredAt(5_999L))
        assertEquals(6, at5999.trafficLight!!.itemRemainingSec(secondaryItem, 5_999L))
        val expired = r2.onTick(6_000L)
        assertNotNull(expired)
        assertNull(expired!!.trafficLight)

        // 同 dir 异色冲突保留交由渲染层判定，且超 8 项按上限 8 截断
        val conflictAndCap = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":9},
                {"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":7},
                {"dir":1,"trafficLightStatus":1,"redLightCountDownSeconds":12},
                {"dir":2,"trafficLightStatus":4,"redLightCountDownSeconds":6},
                {"dir":0,"trafficLightStatus":3},
                {"dir":10,"trafficLightStatus":1,"redLightCountDownSeconds":5},
                {"dir":11,"trafficLightStatus":1,"redLightCountDownSeconds":5},
                {"dir":12,"trafficLightStatus":1,"redLightCountDownSeconds":5},
                {"dir":13,"trafficLightStatus":1,"redLightCountDownSeconds":5},
                {"dir":14,"trafficLightStatus":1,"redLightCountDownSeconds":5}
            ]}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        // 合法方向 1/2/3/4 各归一直行/右转等，非法方向 10..14 统一归未知(0) 且同组去重
        assertEquals(6, conflictAndCap.light.items.size)
        assertEquals(2, conflictAndCap.light.items.count { it.dir == 2 })
        assertEquals(1, conflictAndCap.light.items.count { it.dir == 3 })
        assertEquals(1, conflictAndCap.light.items.count { it.dir == 4 })
        assertEquals(1, conflictAndCap.light.items.count { it.dir == 0 })

        // 主灯黄灯(status=3) + 次灯 2s 绿灯：次灯归零后黄灯续留至 5s 组 TTL，deadline 跳至组过期时刻
        val yellowPlusGreen = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":4,"trafficLightStatus":3},
                {"dir":1,"trafficLightStatus":4,"redLightCountDownSeconds":2}
            ]}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        val rYellow = AmapNavStateReducer()
        val sy0 = rYellow.applyEvent(yellowPlusGreen, 1_000L)
        assertEquals(2_000L, sy0.nextVisualDeadlineElapsedMs)
        assertNotNull(rYellow.onTick(2_000L))
        val sy2 = rYellow.onTick(3_000L)
        assertNotNull(sy2)
        assertNotNull(sy2!!.trafficLight)
        assertEquals(6_000L, sy2.nextVisualDeadlineElapsedMs)
        assertNotNull(rYellow.onTick(6_000L))
        assertNull(rYellow.currentSnapshot().trafficLight)
    }

    @Test
    fun safetyFacility30425IndependentSlotLifecycleAndCruiseTransition() {
        // 1. 30425 解析为独立 SafetyFacilityUpdate；空数组/无正距离/仅借用区间字段均返回 UnhandledPacket
        val valid30425 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30425,"data":{"safetyInfos":[
                {"facilityType":3,"distance":0,"limitSpeed":40},
                {"facilityType":2,"distance":380,"limitSpeed":50},
                {"facilityType":1,"distance":210,"limitSpeed":40}
            ]}}""",
        ) as ParsedNavEvent.SafetyFacilityUpdate
        assertTrue(valid30425.safety.active)
        assertEquals(1, valid30425.safety.facilityType)
        assertEquals(210, valid30425.safety.distanceMeters)
        assertEquals(40, valid30425.safety.limitSpeed)
        assertEquals(NavChannelSource.AIDL, valid30425.safety.source)

        assertTrue(
            AmapNavProtocolParser.parseAidlJson("""{"protocolId":30425,"data":{"safetyInfos":[]}}""")
                is ParsedNavEvent.UnhandledPacket,
        )
        assertTrue(
            AmapNavProtocolParser.parseAidlJson("""{"protocolId":30425,"data":{"averageSpeed":95,"intervalDistance":4000}}""")
                is ParsedNavEvent.UnhandledPacket,
        )
        assertTrue(
            AmapNavProtocolParser.parseAidlJson("""{"protocolId":30425,"data":{"type":1,"distance":0}}""")
                is ParsedNavEvent.UnhandledPacket,
        )

        // 2. 与 80105 电子眼独立并存、互不覆盖；同内容续期不递增 visibleVersion；6s TTL 精确到期
        val reducer = AmapNavStateReducer()
        val cam80105 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80105,"data":{"cameraType":0,"cameraDist":320,"cameraSpeed":60}}""",
        )!!
        reducer.applyEvent(cam80105, 1_000L)
        val withBoth = reducer.applyEvent(valid30425, 1_500L)
        assertNotNull(withBoth.camera)
        assertNotNull(withBoth.safetyAlert)
        assertEquals(320, withBoth.camera?.distanceMeters)
        assertEquals(210, withBoth.safetyAlert?.distanceMeters)
        val vBoth = withBoth.visibleVersion

        // 空 30425 不误清电子眼或已有设施
        val empty30425 = AmapNavProtocolParser.parseAidlJson("""{"protocolId":30425,"data":{"safetyInfos":[]}}""")!!
        val afterEmpty = reducer.applyEvent(empty30425, 2_000L)
        assertNotNull(afterEmpty.camera)
        assertNotNull(afterEmpty.safetyAlert)
        assertEquals(vBoth, afterEmpty.visibleVersion)

        // 同内容 30425 续期刷新 TTL 不递增 visibleVersion
        val renewed = reducer.applyEvent(valid30425, 3_000L)
        assertEquals(vBoth, renewed.visibleVersion)
        assertFalse(reducer.lastEventChangedVisible)
        assertEquals(9_000L, renewed.safetyAlert?.expiresAtElapsedMs)

        // 80105 过期（7000ms）不影响仍在 TTL 内的 30425（9000ms）
        val camExpired = reducer.onTick(7_000L)
        assertNotNull(camExpired)
        assertNull(camExpired?.camera)
        assertNotNull(camExpired?.safetyAlert)
        assertNull(reducer.onTick(8_999L))
        val safetyExpired = reducer.onTick(9_000L)
        assertNotNull(safetyExpired)
        assertNull(safetyExpired?.safetyAlert)

        // 3. 导航+巡航并行 -> NAV_STOP 清旧路线与旧感知防回灌，新巡航 30425 不被旧导航 END_BARRIER_MS 误挡
        val navCruise = AmapNavStateReducer()
        navCruise.applyEvent(ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 24, NavStateKind.CRUISE_START), 1_000L)
        navCruise.applyEvent(ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 8, NavStateKind.NAV_START), 1_100L)
        navCruise.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 200), 1_200L)
        navCruise.applyEvent(valid30425, 1_300L)
        assertNotNull(navCruise.currentSnapshot().safetyAlert)

        val afterNavStop = navCruise.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 9, NavStateKind.NAV_STOP),
            2_000L,
        )
        assertEquals(NavMode.CRUISE, afterNavStop.mode)
        assertNull("NAV_STOP 宁清旧设施防路线回灌", afterNavStop.safetyAlert)
        assertNull(afterNavStop.guide)

        // 屏障期内（2500ms）迟到 30407 仍拦截，但新巡航 30425 立即生效
        val lateGuide = navCruise.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 180), 2_400L)
        assertEquals(NavMode.CRUISE, lateGuide.mode)
        assertNull(lateGuide.guide)

        val newCruiseSafety = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30425,"data":{"facilityType":2,"distance":160,"limitSpeed":40}}""",
        )!!
        val acceptedInCruise = navCruise.applyEvent(newCruiseSafety, 2_500L)
        assertNotNull("巡航态新 30425 不得被旧导航 END_BARRIER_MS 误挡", acceptedInCruise.safetyAlert)
        assertEquals(160, acceptedInCruise.safetyAlert?.distanceMeters)

        // 4. CRUISE_STOP 进入 STANDBY 清空全部感知域，重进巡航不复活旧提醒
        navCruise.applyEvent(cam80105, 5_000L) // 屏障外写入电子眼
        val light80189 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":10}}""",
        )!!
        navCruise.applyEvent(light80189, 5_100L)
        navCruise.applyEvent(newCruiseSafety, 5_200L)

        val standby = navCruise.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 25, NavStateKind.CRUISE_STOP),
            5_500L,
        )
        assertEquals(NavMode.STANDBY, standby.mode)
        assertNull(standby.safetyAlert)
        assertNull(standby.camera)
        assertNull(standby.trafficLight)

        val reCruise = navCruise.applyEvent(
            ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 24, NavStateKind.CRUISE_START),
            6_000L,
        )
        assertEquals(NavMode.CRUISE, reCruise.mode)
        assertNull(reCruise.safetyAlert)
        assertNull(reCruise.camera)
        assertNull(reCruise.trafficLight)

        // 5. 显式 30425 撤销仅清 safetyAlert 不影响 camera；完全 reset() 清空全部感知槽
        val rExplicit = AmapNavStateReducer()
        rExplicit.applyEvent(cam80105, 1_000L)
        rExplicit.applyEvent(valid30425, 1_100L)
        val revoke30425 = AmapNavProtocolParser.parseAidlJson("""{"protocolId":30425,"data":{"active":false}}""")!!
        val afterSafetyRevoke = rExplicit.applyEvent(revoke30425, 1_500L)
        assertNull(afterSafetyRevoke.safetyAlert)
        assertNotNull("显式 30425 撤销不得误清 80105 电子眼", afterSafetyRevoke.camera)

        rExplicit.applyEvent(valid30425, 1_600L)
        val afterReset = rExplicit.reset()
        assertEquals(NavMode.STANDBY, afterReset.mode)
        assertNull(afterReset.safetyAlert)
        assertNull(afterReset.camera)
        assertNull(afterReset.trafficLight)

        // 6. 纯待机态下 NAV_STOP 屏障内迟到 30425 仍被挡住
        val navOnly = AmapNavStateReducer()
        navOnly.applyEvent(ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 8, NavStateKind.NAV_START), 1_000L)
        navOnly.applyEvent(ParsedNavEvent.StateUpdate(NavChannelSource.AIDL, 30200, 9, NavStateKind.NAV_STOP), 2_000L)
        val blockedStandbySafety = navOnly.applyEvent(newCruiseSafety, 2_500L)
        assertEquals(NavMode.STANDBY, blockedStandbySafety.mode)
        assertNull(blockedStandbySafety.safetyAlert)
    }

    @Test
    fun reducerPrioritizesIntervalSpeedCameraOverRegularAndHonors80105Revoke() {
        val reducer = AmapNavStateReducer()
        val interval80105 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80105,"data":{"cameraType":5,"cameraDist":1200,"cameraSpeed":120,"averageSpeed":104,"intervalDistance":8000}}""",
        )!!
        val guideWithRegularCam = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"curRoadName":"泉南高速","nextRoadName":"南宁东","segRemainDis":800,"routeRemainDis":12000,"cameraDist":300,"cameraType":0,"cameraSpeed":120}}""",
        )!!
        val bcRegular13019 = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13019,
                    "CAMERA_DIST" to 250,
                    "CAMERA_TYPE" to 1,
                    "CAMERA_SPEED" to 100,
                ),
            ),
        )!!

        // t=0 上报 80105 区间测速；t=500 同源 30407 普通眼、t=1000 广播 13019 普通眼均不得覆盖区间测速
        reducer.applyEvent(interval80105, 0L)
        reducer.applyEvent(guideWithRegularCam, 500L)
        assertTrue(reducer.currentSnapshot().camera!!.isIntervalSpeedCamera())
        assertEquals(8_000, reducer.currentSnapshot().camera!!.intervalDistance)

        reducer.applyEvent(bcRegular13019, 1_000L)
        assertTrue(reducer.currentSnapshot().camera!!.isIntervalSpeedCamera())

        // t=1501 超过 AIDL 优先窗后，有效区间测速依然高于广播普通眼
        reducer.onTick(1_501L)
        assertTrue(reducer.currentSnapshot().camera!!.isIntervalSpeedCamera())
        assertEquals(NavChannelSource.AIDL, reducer.currentSnapshot().camera!!.source)

        // 广播 13019 空包撤销仅清广播槽，不得误清 AIDL 区间测速
        val bcRevoke = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(mapOf("KEY_TYPE" to 13019, "CAMERA_DIST" to -1, "CAMERA_TYPE" to -1)),
        )!!
        reducer.applyEvent(bcRevoke, 2_000L)
        assertTrue(reducer.currentSnapshot().camera!!.isIntervalSpeedCamera())

        // 重新写入广播普通眼于 t=2500（过期时间 8500）；t=6000 区间测速自然过期后自动回退到仍有效的普通眼
        reducer.applyEvent(bcRegular13019, 2_500L)
        val afterIntervalExpired = reducer.onTick(6_000L)
        assertNotNull(afterIntervalExpired)
        assertFalse(afterIntervalExpired!!.camera!!.isIntervalSpeedCamera())
        assertEquals(250, afterIntervalExpired.camera!!.distanceMeters)
        assertEquals(NavChannelSource.BROADCAST, afterIntervalExpired.camera!!.source)

        // 80105 显式撤销（isShow=false）立即清除 AIDL 区间测速，不会锁死到 TTL
        val rRevoke = AmapNavStateReducer()
        rRevoke.applyEvent(interval80105, 1_000L)
        assertTrue(rRevoke.currentSnapshot().camera!!.isIntervalSpeedCamera())
        val aidlRevoke = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80105,"data":{"isShow":false}}""",
        )!!
        val afterAidlRevoke = rRevoke.applyEvent(aidlRevoke, 2_000L)
        assertNull(afterAidlRevoke.camera)

        // 30426 / 30005 / 60073 正确写入 NavManeuverVectorData 与 NavRouteOverviewData 的 source
        val vec = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30426,"data":{"iconId":3,"aroundNum":0,"iconRoadInfoList":[{"roadType":1,"roadUsage":1,"vectorPoints":[0,0,10,10]}]}}""",
        ) as ParsedNavEvent.ManeuverVectorUpdate
        assertEquals(NavChannelSource.AIDL, vec.maneuver.source)

        val ovAidl = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30005,"data":{"protocolRouteInfos":[{"streetNames":["民族大道"],"distance":5000,"time":600}]}}""",
        ) as ParsedNavEvent.RouteOverviewUpdate
        assertEquals(NavChannelSource.AIDL, ovAidl.overview.source)

        val ovBc = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 60073,
                    "STREET_NAMES" to """["民族大道","金湖路"]""",
                    "ROUTE_ALL_DIS" to 4200,
                ),
            ),
        ) as ParsedNavEvent.RouteOverviewUpdate
        assertEquals(NavChannelSource.BROADCAST, ovBc.overview.source)
    }

    @Test
    fun unknownTrafficLightStatusPreservesConflictAndRejectsDirtyBothPositive() {
        // 1. 同 dir=2 两个未知 status=99 分别仅红 5s 与仅绿 8s：必须按实际推导灯色分入红/绿两组并保留冲突，不得去重仅剩绿 8s
        val conflictEvent = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":4,"trafficLightStatus":99,"redLightCountDownSeconds":5,"greenLightLastSecond":0,"waitRound":1},
                {"dir":4,"trafficLightStatus":99,"redLightCountDownSeconds":0,"greenLightLastSecond":8,"waitRound":0}
            ]}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, conflictEvent.light.items.size)
        assertTrue(conflictEvent.light.items.any { it.dir == 2 && it.redCountDownSec == 5 && it.greenLastSec == 0 })
        assertTrue(conflictEvent.light.items.any { it.dir == 2 && it.redCountDownSec == 0 && it.greenLastSec == 8 })

        // 2. 数组中仅含未知 status 双正倒计时脏项：必须全部丢弃并返回 UnhandledPacket，不得借主字段回退复活脏项
        val dirtyArray = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":4,"trafficLightStatus":99,"redLightCountDownSeconds":7,"greenLightLastSecond":5,"waitRound":1}
            ]}}""",
        )
        assertTrue("未知 status 双正数组应判 UnhandledPacket 不复活脏项", dirtyArray is ParsedNavEvent.UnhandledPacket)

        // 3. 扁平 80189 未知 status 双正或双零同样判 UnhandledPacket，不复活脏项亦不误触灭灯撤销
        val dirtyFlatBoth = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":99,"redLightCountDownSeconds":7,"greenLightLastSecond":5}}""",
        )
        assertTrue(dirtyFlatBoth is ParsedNavEvent.UnhandledPacket)
        val dirtyFlatZero = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":99,"redLightCountDownSeconds":0,"greenLightLastSecond":0}}""",
        )
        assertTrue(dirtyFlatZero is ParsedNavEvent.UnhandledPacket)
    }

    @Test
    fun aidlTrafficLightExplicitOffSuppressesStaleBroadcastAndAllowsFreshRecovery() {
        val reducer = AmapNavStateReducer()
        val bcGreen10 = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 4,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 10,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        )!!
        val aidlOff = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[{"dir":4,"trafficLightStatus":0,"redLightCountDownSeconds":0,"greenLightLastSecond":0}]}}""",
        )!!

        // t=1000 广播绿灯 10s 生效
        val s1 = reducer.applyEvent(bcGreen10, 1_000L)
        assertNotNull(s1.trafficLight)
        assertEquals(2, s1.trafficLight?.status)
        assertEquals(10, s1.trafficLight?.greenLastSec)

        // t=2000 AIDL 显式灭灯 status=0：必须立即熄灭，不得回选 TTL 内残留的旧广播绿灯
        val sOff = reducer.applyEvent(aidlOff, 2_000L)
        assertNull("AIDL 显式灭灯后不得回选旧广播绿灯", sOff.trafficLight)

        // t=2500 及 t=3500（1500ms 优先窗边界内）迟到广播绿灯必须被压制
        assertNull(reducer.applyEvent(bcGreen10, 2_500L).trafficLight)
        assertNull(reducer.applyEvent(bcGreen10, 3_500L).trafficLight)

        // t=3501 超过优先窗后，旧广播已被清槽不得自动复活
        assertNull(reducer.onTick(3_501L))
        assertNull(reducer.currentSnapshot().trafficLight)

        // t=3501 超过优先窗后收到新广播有效灯可正常恢复
        val recoveredBc = reducer.applyEvent(bcGreen10, 3_501L)
        assertNotNull(recoveredBc.trafficLight)
        assertEquals(NavChannelSource.BROADCAST, recoveredBc.trafficLight?.source)

        // 再次 AIDL 灭灯后，在优先窗内收到新 AIDL 有效灯可立即重新激活
        assertNull(reducer.applyEvent(aidlOff, 4_000L).trafficLight)
        val freshAidlRed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[{"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":12,"waitRound":1}]}}""",
        )!!
        val recoveredAidl = reducer.applyEvent(freshAidlRed, 4_400L)
        assertNotNull(recoveredAidl.trafficLight)
        assertEquals(NavChannelSource.AIDL, recoveredAidl.trafficLight?.source)
        assertEquals(12, recoveredAidl.trafficLight?.redCountDownSec)
    }

    @Test
    fun broadcastTrafficLightExplicitOffRevokesOldAidlAfterPreferenceWindow() {
        val reducer = AmapNavStateReducer()
        val aidlGreen10 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[{"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":10,"greenLightLastSecond":0}]}}""",
        )!!
        val bcOff = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 0,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 0,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        )!!

        // 0ms 收到 AIDL 绿灯 10s
        val s0 = reducer.applyEvent(aidlGreen10, 0L)
        assertNotNull(s0.trafficLight)
        assertEquals(NavChannelSource.AIDL, s0.trafficLight?.source)
        assertEquals(1_000L, s0.nextVisualDeadlineElapsedMs)

        // 500ms 收到广播显式灭灯：1500ms 优先窗内仍保留 AIDL 候选；1000ms 跨秒后下一 deadline 精准指向 1500ms
        val s500 = reducer.applyEvent(bcOff, 500L)
        assertNotNull("优先窗内广播灭灯不得误杀新鲜 AIDL", s500.trafficLight)
        assertEquals(NavChannelSource.AIDL, s500.trafficLight?.source)

        val s1000 = reducer.onTick(1_000L)
        assertNotNull(s1000)
        assertNotNull(s1000!!.trafficLight)
        assertEquals(9, s1000.effectiveLightRemainingSec(1_000L))
        assertEquals(1_500L, s1000.nextVisualDeadlineElapsedMs)

        // 1499ms 仍在优先窗内；1500ms 到达边界准时撤销旧绿灯（不残留到 5000ms TTL）
        assertNull(reducer.onTick(1_499L))
        assertNotNull(reducer.currentSnapshot().trafficLight)
        assertEquals(1_500L, reducer.nextDeadlineElapsedMs())

        val revokedAt1500 = reducer.onTick(1_500L)
        assertNotNull("1500ms 边界到达后必须撤销早于广播灭灯水位的旧 AIDL 绿灯", revokedAt1500)
        assertNull(revokedAt1500!!.trafficLight)

        // 若直接跳至 1501ms 同样立即撤销；且 1600ms 收到新 AIDL 有效灯正常恢复
        val rJump = AmapNavStateReducer()
        rJump.applyEvent(aidlGreen10, 0L)
        rJump.applyEvent(bcOff, 500L)
        val revokedAt1501 = rJump.onTick(1_501L)
        assertNotNull(revokedAt1501)
        assertNull(revokedAt1501!!.trafficLight)

        val freshAidlRed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[{"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":15,"waitRound":1}]}}""",
        )!!
        val recovered = reducer.applyEvent(freshAidlRed, 1_600L)
        assertNotNull(recovered.trafficLight)
        assertEquals(NavChannelSource.AIDL, recovered.trafficLight?.source)
        assertEquals(15, recovered.trafficLight?.redCountDownSec)
        // 验证新 AIDL 有效灯超过 1500ms 后不再受旧 500ms 广播灭灯水位误伤
        assertNotNull(reducer.onTick(3_200L))
        assertNotNull(reducer.currentSnapshot().trafficLight)

        // 黄灯（无每秒倒计时）在 500ms 收到广播灭灯时，deadline 直接指向 1500ms
        val aidlYellow = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[{"dir":4,"trafficLightStatus":3}]}}""",
        )!!
        val rYellow = AmapNavStateReducer()
        rYellow.applyEvent(aidlYellow, 0L)
        val sy500 = rYellow.applyEvent(bcOff, 500L)
        assertNotNull(sy500.trafficLight)
        assertEquals(1_500L, sy500.nextVisualDeadlineElapsedMs)
        assertNull(rYellow.onTick(1_500L)?.trafficLight)
        assertNull(rYellow.currentSnapshot().trafficLight)
    }

    @Test
    fun safety30425TriStateRevokeIgnoresMissingNullAndGarbageFields() {
        val reducer = AmapNavStateReducer()
        val valid30425 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30425,"data":{"facilityType":11,"distance":260,"limitSpeed":40}}""",
        )!!
        reducer.applyEvent(valid30425, 1_000L)
        assertNotNull(reducer.currentSnapshot().safetyAlert)

        // 缺失/null/非布尔垃圾值 active/isShow/show 不得误判撤销
        val nonRevokePayloads = listOf(
            """{"protocolId":30425,"data":{}}""",
            """{"protocolId":30425,"data":{"active":null}}""",
            """{"protocolId":30425,"data":{"isShow":"garbage"}}""",
            """{"protocolId":30425,"data":{"show":""}}""",
            """{"protocolId":30425,"data":{"active":2}}""",
        )
        nonRevokePayloads.forEachIndexed { idx, json ->
            val ev = AmapNavProtocolParser.parseAidlJson(json)!!
            assertTrue("非显式撤销负载($json)不应产出 SafetyFacilityUpdate", ev is ParsedNavEvent.UnhandledPacket)
            val snap = reducer.applyEvent(ev, 1_200L + idx * 100L)
            assertNotNull("非布尔垃圾值($json)不得误清活跃 safetyAlert", snap.safetyAlert)
        }

        // 显式 false / 0 / "false" / "0" 均严格触发撤销
        val explicitRevokePayloads = listOf(
            """{"protocolId":30425,"data":{"active":false}}""",
            """{"protocolId":30425,"data":{"isShow":0}}""",
            """{"protocolId":30425,"data":{"show":"false"}}""",
            """{"protocolId":30425,"data":{"active":"0"}}""",
        )
        explicitRevokePayloads.forEachIndexed { idx, json ->
            val tBase = 2_000L + idx * 1_000L
            reducer.applyEvent(valid30425, tBase)
            assertNotNull(reducer.currentSnapshot().safetyAlert)
            val revokeEv = AmapNavProtocolParser.parseAidlJson(json) as ParsedNavEvent.SafetyFacilityUpdate
            assertFalse(revokeEv.safety.active)
            assertNull(reducer.applyEvent(revokeEv, tBase + 100L).safetyAlert)
        }
    }

    @Test
    fun cruise30407Type2WithResidualIconExitsStickyNavigatingAndPreservesPerception() {
        val reducer = AmapNavStateReducer()
        // 先进入模拟导航并填充路线域（guide/lanes/maneuver/tmc/overview）与感知域（30425）
        reducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson("""{"protocolId":30200,"data":{"EXTRA_STATE":10}}""")!!,
            1_000L,
        )
        reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "西长安街", "府右街", 260), 1_100L)
        reducer.applyEvent(
            lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = listOf(NavLaneItem(0, 0, true))),
            1_200L,
        )
        reducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":30426,"data":{"iconId":2,"aroundNum":0,"iconRoadInfoList":[{"roadType":1,"roadUsage":1,"vectorPoints":[0,0,10,10]}]}}""",
            )!!,
            1_250L,
        )
        reducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":30435,"data":{"tmcEnabled":true,"totalDistance":1000,"remainDistance":800,"finishDistance":200,"tmcInfoList":[{"status":1,"distance":1000,"percent":100}]}}""",
            )!!,
            1_300L,
        )
        reducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":30005,"data":{"protocolRouteInfos":[{"streetNames":["西长安街","府右街"],"distance":1000,"time":120,"endPOIName":"天安门"}]}}""",
            )!!,
            1_350L,
        )
        reducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":30425,"data":{"facilityType":11,"distance":220,"limitSpeed":50}}""",
            )!!,
            1_400L,
        )
        val navSnap = reducer.currentSnapshot()
        assertEquals(NavMode.NAVIGATING, navSnap.mode)
        assertTrue(navSnap.isSimulation)
        val navEpoch = navSnap.routeEpoch

        // 漏掉退出广播后收到高德 9.5 明确巡航 30407（type=2、残留非零 icon/newIcon、segRemainDis=0）
        val cruise30407 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"type":2,"curRoadName":"东长安街","nextRoadName":"","icon":9,"newIcon":9,"segRemainDis":0,"routeRemainDis":0,"limitedSpeed":60,"carLatitude":39.9087,"carLongitude":116.4105,"carDirection":90,"curSpeed":48,"cameraDist":180,"cameraType":1,"cameraSpeed":60}}""",
        ) as ParsedNavEvent.GuideUpdate
        assertEquals(2, cruise30407.guideType)
        assertFalse("type=2 巡航包即使带非零 icon 也不得判为导航包", cruise30407.isNavigationPacket)

        val afterCruise = reducer.applyEvent(cruise30407, 2_000L)
        assertEquals(NavMode.CRUISE, afterCruise.mode)
        assertFalse(afterCruise.isSimulation)
        assertTrue(afterCruise.routeEpoch > navEpoch)
        assertEquals("东长安街", afterCruise.guide?.curRoadName)
        assertEquals(60, afterCruise.guide?.limitedSpeed)
        assertNotNull(afterCruise.camera)
        assertEquals(180, afterCruise.camera?.distanceMeters)
        assertNotNull(afterCruise.location)
        assertEquals(39.9087, afterCruise.location?.lat ?: 0.0, 1e-5)
        // 旧导航路线域必须清空，有效感知域（30425）继续保留
        assertNull(afterCruise.lanes)
        assertNull(afterCruise.maneuverVector)
        assertNull(afterCruise.tmc)
        assertNull(afterCruise.routeOverview)
        assertNotNull(afterCruise.safetyAlert)

        // 广播 10001 带 TYPE=2 且残留非零 ICON 同样判为巡航包，且无 type 仅带非零 icon/newIcon 也不得误判导航
        val bcCruise = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 10001,
                    "TYPE" to 2,
                    "CUR_ROAD_NAME" to "东长安街",
                    "NEXT_ROAD_NAME" to "王府井大街",
                    "SEG_REMAIN_DIS" to 120,
                    "ICON" to 9,
                ),
            ),
        ) as ParsedNavEvent.GuideUpdate
        assertEquals(2, bcCruise.guideType)
        assertFalse(bcCruise.isNavigationPacket)

        val iconOnlyGuide = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"curRoadName":"东长安街","nextRoadName":"","icon":9,"newIcon":9,"segRemainDis":0,"routeRemainDis":0}}""",
        ) as ParsedNavEvent.GuideUpdate
        assertEquals(-1, iconOnlyGuide.guideType)
        assertFalse("仅带 icon/newIcon 而无路线距离和下条路名不得误判为导航包", iconOnlyGuide.isNavigationPacket)
    }

    @Test
    fun coldStartCruise30407Without30200EntersCruiseDirectly() {
        // 1. 冷接入无 30200、无 type 字段但带 curRoadName 的巡航 30407 直接进入 CRUISE
        val reducerNoType = AmapNavStateReducer()
        val cruiseNoType = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"curRoadName":"西长安街","nextRoadName":"","icon":2,"segRemainDis":0,"routeRemainDis":0,"limitedSpeed":50,"carLatitude":39.9062,"carLongitude":116.3812,"curSpeed":42,"cameraDist":240,"cameraType":1,"cameraSpeed":50}}""",
        ) as ParsedNavEvent.GuideUpdate
        assertFalse(cruiseNoType.isNavigationPacket)

        val snap1 = reducerNoType.applyEvent(cruiseNoType, 1_000L)
        assertEquals(NavMode.CRUISE, snap1.mode)
        assertEquals("西长安街", snap1.guide?.curRoadName)
        assertEquals(50, snap1.guide?.limitedSpeed)
        assertEquals(240, snap1.camera?.distanceMeters)
        assertEquals(39.9062, snap1.location?.lat ?: 0.0, 1e-5)

        // 2. 冷接入明确 type=2 巡航 30407 直接进入 CRUISE，且后续仅带限速的心跳不擦掉当前路名
        val reducerType2 = AmapNavStateReducer()
        val cruiseType2 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"type":2,"curRoadName":"东长安街","nextRoadName":"","segRemainDis":0,"routeRemainDis":0,"limitedSpeed":60}}""",
        ) as ParsedNavEvent.GuideUpdate
        val snap2 = reducerType2.applyEvent(cruiseType2, 1_000L)
        assertEquals(NavMode.CRUISE, snap2.mode)
        assertEquals("东长安街", snap2.guide?.curRoadName)
        assertEquals(60, snap2.guide?.limitedSpeed)

        val limitOnlyCruise = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30407,"data":{"type":2,"curRoadName":"","nextRoadName":"","segRemainDis":0,"routeRemainDis":0,"limitedSpeed":70}}""",
        ) as ParsedNavEvent.GuideUpdate
        val snap3 = reducerType2.applyEvent(limitOnlyCruise, 2_000L)
        assertEquals(NavMode.CRUISE, snap3.mode)
        assertEquals("东长安街", snap3.guide?.curRoadName)
        assertEquals(70, snap3.guide?.limitedSpeed)
    }

    @Test
    fun state11And35TriggerNavStopAcrossAidlAndBroadcast() {
        // AIDL 30200 state=11（模拟导航结束）
        val stop11 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30200,"data":{"EXTRA_STATE":11}}""",
        ) as ParsedNavEvent.StateUpdate
        assertEquals(NavStateKind.NAV_STOP, stop11.kind)

        // AIDL 30200 state=35（新版模拟导航结束）
        val stop35 = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30200,"data":{"EXTRA_STATE":35}}""",
        ) as ParsedNavEvent.StateUpdate
        assertEquals(NavStateKind.NAV_STOP, stop35.kind)

        // 广播 10019 state=11/35
        val bcStop11 = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(mapOf("KEY_TYPE" to 10019, "EXTRA_STATE" to 11)),
        ) as ParsedNavEvent.StateUpdate
        val bcStop35 = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(mapOf("KEY_TYPE" to 10019, "EXTRA_STATE" to 35)),
        ) as ParsedNavEvent.StateUpdate
        assertEquals(NavStateKind.NAV_STOP, bcStop11.kind)
        assertEquals(NavStateKind.NAV_STOP, bcStop35.kind)

        // 状态机端到端验证：10 -> 11 与 34 -> 35 均退出导航并清路线域
        val reducer = AmapNavStateReducer()
        reducer.applyEvent(AmapNavProtocolParser.parseAidlJson("""{"protocolId":30200,"data":{"EXTRA_STATE":10}}""")!!, 1_000L)
        reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "民族大道", "金湖路", 300), 1_100L)
        assertEquals(NavMode.NAVIGATING, reducer.currentSnapshot().mode)
        assertTrue(reducer.currentSnapshot().isSimulation)

        val after11 = reducer.applyEvent(stop11, 2_000L)
        assertEquals(NavMode.STANDBY, after11.mode)
        assertFalse(after11.isSimulation)
        assertNull(after11.guide)

        reducer.applyEvent(AmapNavProtocolParser.parseAidlJson("""{"protocolId":30200,"data":{"EXTRA_STATE":34}}""")!!, 5_000L)
        reducer.applyEvent(guideEvent(NavChannelSource.AIDL, 30407, "竹溪大道", "青秀路", 400), 5_100L)
        assertEquals(NavMode.NAVIGATING, reducer.currentSnapshot().mode)
        assertTrue(reducer.currentSnapshot().isSimulation)

        val after35 = reducer.applyEvent(stop35, 6_000L)
        assertEquals(NavMode.STANDBY, after35.mode)
        assertFalse(after35.isSimulation)
        assertNull(after35.guide)
    }

    @Test
    fun lanes30424Survives30SecondsButClearsImmediatelyOnExplicitDisableOrTurnSwitch() {
        val items = listOf(NavLaneItem(0, 0, advised = true), NavLaneItem(1, 2, advised = false))

        // 等灯 30 秒：30424 仅到达一次，期间 30407 持续上报相同内容。
        fun waitingAtJunction() = AmapNavStateReducer().apply {
            val guide = guideEvent(NavChannelSource.AIDL, 30407, "东长安街", "正义路", 370).let {
                it.copy(guide = it.guide.copy(turnIcon = 2, newTurnIcon = 2))
            }
            val epoch = applyEvent(guide, 1_000L).routeEpoch
            applyEvent(lanesEvent(NavChannelSource.AIDL, 30424, enabled = true, items = items), 1_000L)
            for (t in 11_000L..31_000L step 10_000L) applyEvent(guide, t)
            onTick(31_000L)
            assertEquals(epoch, currentSnapshot().routeEpoch)
            assertEquals(1_000L, currentSnapshot().lanes?.updatedAtElapsedMs)
        }

        // 1. 30424 在 30s 后依然有效，收到 trafficLaneEnabled=false 立即清空
        val rDisable = waitingAtJunction()
        assertTrue(rDisable.currentSnapshot().lanes?.enabled == true)
        assertEquals(items, rDisable.currentSnapshot().lanes?.items)

        // 驶过路口收到 trafficLaneEnabled=false 立即清空
        val disabled = rDisable.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":30424,"data":{"trafficLaneEnabled":false,"trafficLaneInfos":[]}}""",
            )!!,
            32_000L,
        )
        assertTrue(disabled.lanes == null || !disabled.lanes!!.enabled)

        // 2. 30s 后依然有效的车道，在 30407 转向路口切换时立即清空
        val rTurn = waitingAtJunction()
        assertTrue(rTurn.currentSnapshot().lanes?.enabled == true)

        val afterTurn = rTurn.applyEvent(
            guideEvent(NavChannelSource.AIDL, 30407, "正义路", "前门东大街", 280).let {
                it.copy(guide = it.guide.copy(turnIcon = 3, newTurnIcon = 3))
            },
            31_500L,
        )
        assertNull("转向切换必须立即清空上一路口的 30424 车道", afterTurn.lanes)
    }

    private fun lanesEvent(
        source: NavChannelSource,
        protocolId: Int,
        enabled: Boolean,
        items: List<NavLaneItem> = emptyList(),
    ) = ParsedNavEvent.LanesUpdate(
        source = source,
        protocolId = protocolId,
        lanes = NavLaneData(
            enabled = enabled,
            items = items,
            source = source,
        ),
    )

    @Test
    fun rawAmapTrafficLightEnumDecodesToCanonicalPhasesAcrossChannels() {
        // 高德 9.5 真实原始枚举：1=红、4=绿（秒数在 redLightCountDownSeconds）、0/2/3/5/6=黄灯族；
        // 原始方向：0=掉头、1=左、2/3=右、4=直行。解析层必须归一为规范灯态 1/2/3 与规范方向 1..4。
        val rawGreenAidl = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":20,"greenLightLastSecond":0,"waitRound":1}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, rawGreenAidl.light.status)
        assertEquals(2, rawGreenAidl.light.dir)
        assertEquals(0, rawGreenAidl.light.redCountDownSec)
        assertEquals(20, rawGreenAidl.light.greenLastSec)
        assertEquals(0, rawGreenAidl.light.waitRound)

        val rawGreenBroadcast = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 4,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 18,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(2, rawGreenBroadcast.light.status)
        assertEquals(2, rawGreenBroadcast.light.dir)
        assertEquals(18, rawGreenBroadcast.light.greenLastSec)

        // 红 status=1 → 规范红；黄灯族 status=2/3/5/6 与带秒数的 0 → 规范黄（无倒计时）；绿灯尾秒 → 规范黄
        val rawRed = AmapNavProtocolParser.normalizeTrafficLight(4, 1, 15, 0, 2, NavChannelSource.AIDL)
        assertEquals(1, rawRed.status)
        assertEquals(15, rawRed.redCountDownSec)
        assertEquals(2, rawRed.waitRound)
        for (ys in intArrayOf(2, 3, 5, 6)) {
            val yellow = AmapNavProtocolParser.normalizeTrafficLight(4, ys, 6, 2, 1, NavChannelSource.AIDL)
            assertEquals("raw status=$ys 应为黄灯", 3, yellow.status)
            assertEquals(0, yellow.redCountDownSec)
            assertEquals(0, yellow.greenLastSec)
        }
        val rawYellowZero = AmapNavProtocolParser.normalizeTrafficLight(4, 0, 4, 0, 1, NavChannelSource.AIDL)
        assertEquals(3, rawYellowZero.status)
        val rawGreenTail = AmapNavProtocolParser.normalizeTrafficLight(4, 4, 0, 3, 1, NavChannelSource.AIDL)
        assertEquals(3, rawGreenTail.status)

        // 回归主症状：红灯(20s) 转 绿灯(20s) 后快照必须切到绿灯规范态并清零红灯字段，不得继续红灯读秒
        val reducer = AmapNavStateReducer()
        val rawRedAidl = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":20,"greenLightLastSecond":0,"waitRound":1}}""",
        )!!
        val sRed = reducer.applyEvent(rawRedAidl, 1_000L)
        assertEquals(1, sRed.trafficLight?.status)
        assertEquals(20, sRed.trafficLight?.redCountDownSec)
        assertEquals(0, sRed.trafficLight?.greenLastSec)

        val sGreen = reducer.applyEvent(rawGreenAidl, 5_000L)
        assertEquals(2, sGreen.trafficLight?.status)
        assertEquals(0, sGreen.trafficLight?.redCountDownSec)
        assertEquals(20, sGreen.trafficLight?.greenLastSec)
        assertEquals(2, sGreen.trafficLight?.dir)
        assertEquals(19, sGreen.effectiveLightRemainingSec(6_000L))
        assertEquals(0, sGreen.trafficLight?.waitRound)

        // 实车 80189 黄灯/过渡态：status=-1、dir=0、r=2/1/0，必须归为黄灯且方向未知，绝不能落回红灯
        val rawYellowTransition = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":0,"trafficLightStatus":-1,"redLightCountDownSeconds":2,"greenLightLastSecond":0,"waitRound":0}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(3, rawYellowTransition.light.status)
        assertEquals(0, rawYellowTransition.light.dir)
        assertEquals(0, rawYellowTransition.light.redCountDownSec)
        assertEquals(0, rawYellowTransition.light.greenLastSec)
        val rawYellowTransitionZero = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"dir":0,"trafficLightStatus":-1,"redLightCountDownSeconds":0,"greenLightLastSecond":0,"waitRound":0}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        assertEquals(3, rawYellowTransitionZero.light.status)

        // 完整实车周期回归：绿灯(st4 r=3..1) → 归零(st4 r=0 g=3) → 黄灯(st=-1 r=2/1/0) → 红灯(st=1 r=36)
        val rCycle = AmapNavStateReducer()
        val cGreen = rCycle.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":3,"greenLightLastSecond":3,"waitRound":0}}""",
            )!!,
            0L,
        )
        assertEquals(2, cGreen.trafficLight?.status)
        assertEquals(3, cGreen.trafficLight?.greenLastSec)
        val cGreenZero = rCycle.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":0,"greenLightLastSecond":3,"waitRound":0}}""",
            )!!,
            1_000L,
        )
        assertEquals(3, cGreenZero.trafficLight?.status)
        val cYellow2 = rCycle.applyEvent(rawYellowTransition, 2_000L)
        assertEquals(3, cYellow2.trafficLight?.status)
        assertEquals(0, cYellow2.trafficLight?.dir)
        val cYellow1 = rCycle.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":80189,"data":{"dir":0,"trafficLightStatus":-1,"redLightCountDownSeconds":1,"greenLightLastSecond":0,"waitRound":0}}""",
            )!!,
            3_000L,
        )
        assertEquals(3, cYellow1.trafficLight?.status)
        val cYellow0 = rCycle.applyEvent(rawYellowTransitionZero, 4_000L)
        assertEquals(3, cYellow0.trafficLight?.status)
        val cRed = rCycle.applyEvent(
            AmapNavProtocolParser.parseAidlJson(
                """{"protocolId":80189,"data":{"dir":4,"trafficLightStatus":1,"redLightCountDownSeconds":36,"greenLightLastSecond":0,"waitRound":0}}""",
            )!!,
            5_000L,
        )
        assertEquals(1, cRed.trafficLight?.status)
        assertEquals(2, cRed.trafficLight?.dir)
        assertEquals(36, cRed.trafficLight?.redCountDownSec)
    }

    @Test
    fun mixedGroupUntimedGreenSurvivesBroadcastZeroGreenMention() {
        // v5.14 mixedZeroGreenFix 回归：AIDL 80189 混合灯组（dir1 红 + dir4 原始直行无秒绿灯）
        // 遇到 13012 广播对同方向的「绿灯通行」双零包时，不得剥除无秒绿灯（广播双零=按值确认）。
        // 协议注意：80189/13012 原始 status 4=绿（2/3/5/6=黄族）；原始 dir 4=直行 → canonical 2。
        val reducer = AmapNavStateReducer()
        // 前置：进入巡航态（无秒绿灯仅 isCruising && !isNavigating 时被允许）
        val cruiseEnter = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30200,"data":{"EXTRA_STATE":24}}""",
        ) as ParsedNavEvent.StateUpdate
        reducer.applyEvent(cruiseEnter, 500L)
        val mixedAidl = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":1,"trafficLightStatus":1,"redLightCountDownSeconds":15},
                {"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":0,"greenLightLastSecond":0,"waitRound":0}
            ]}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        val s1 = reducer.applyEvent(mixedAidl, 1_000L)
        val t1 = s1.trafficLight
        assertNotNull(t1)
        assertTrue("混合组应包含 dir1 红", t1!!.items.any { it.dir == 1 && it.status == 1 && it.redCountDownSec == 15 })
        assertTrue("混合组应包含直行无秒绿灯", t1.items.any { it.dir == 2 && it.isUntimedGreen() })

        // 13012 广播对直行（canonical 2）的绿灯通行双零包
        val bcZeroGreen = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 4,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 0,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        val s2 = reducer.applyEvent(bcZeroGreen, 1_300L)
        val t2 = s2.trafficLight
        assertNotNull(t2)
        assertTrue(t2!!.items.any { it.dir == 2 && it.isUntimedGreen() })
        assertTrue(t2.items.any { it.dir == 1 && it.status == 1 })
    }

    @Test
    fun mixedGroupUntimedGreenStrippedWhenBroadcastTurnsRed() {
        // 广播明确提及同方向转红（灯色相悖）→ 无秒绿灯被剥离，权威红灯保留
        val reducer = AmapNavStateReducer()
        // 前置：进入巡航态（无秒绿灯仅 isCruising && !isNavigating 时被允许）
        val cruiseEnter = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":30200,"data":{"EXTRA_STATE":24}}""",
        ) as ParsedNavEvent.StateUpdate
        reducer.applyEvent(cruiseEnter, 500L)
        val mixedAidl = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":1,"trafficLightStatus":1,"redLightCountDownSeconds":15},
                {"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":0,"greenLightLastSecond":0,"waitRound":0}
            ]}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        reducer.applyEvent(mixedAidl, 1_000L)

        val bcRed = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 1,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 8,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        val s = reducer.applyEvent(bcRed, 1_300L)
        val t = s.trafficLight
        assertNotNull(t)
        assertFalse("直行无秒绿灯应被广播转红剥离", t!!.items.any { it.dir == 2 && it.isUntimedGreen() } ||
            (t.isUntimedGreen() && t.dir == 2))
        // 广播红灯成为直行方向权威项：AIDL 优先窗内快照取 AIDL 槽（已剥绿，dir1 红保留）；
        // 优先窗结束后广播槽接管（直行红 8，单灯形态 items 空 primary 承载）
        assertTrue("dir1 红保留或广播红灯接管",
            t.items.any { it.dir == 1 && it.status == 1 && it.redCountDownSec == 15 } ||
                (t.dir == 2 && t.status == 1 && t.redCountDownSec == 8 && t.items.isEmpty()))
    }

    @Test
    fun broadcastZeroGreenDoesNotRevokeWhenNothingDisplayed() {
        // 空态下广播绿灯双零包（13012 原始 status=4 双零 → 规范 status=2 双零）
        // 不得产生撤灯水位/异常，也不得凭空造灯
        val reducer = AmapNavStateReducer()
        val bcZeroGreen = AmapNavProtocolParser.parseBroadcast(
            MapNavExtraReader(
                mapOf(
                    "KEY_TYPE" to 13012,
                    "DIR" to 4,
                    "TRAFFIC_LIGHT_STATUS" to 4,
                    "RED_LIGHT_COUNT_DOWN_SECONDS" to 0,
                    "GREEN_LIGHT_LAST_SECOND" to 0,
                ),
            ),
        ) as ParsedNavEvent.TrafficLightUpdate
        val s = reducer.applyEvent(bcZeroGreen, 1_000L)
        assertNull(s.trafficLight)
        assertNull(reducer.onTick(1_400L))
        assertNull(reducer.currentSnapshot().trafficLight)
    }

    @Test
    fun untimedGreenTtlStaysBoundedAndConsistentAcrossSingleAndGroupedItems() {
        assertTrue(
            "无读秒绿灯 TTL 必须不大于红绿灯断流上限",
            NavTrafficLightData.UNTIMED_GREEN_TTL_MS <= AmapNavStateReducer.TTL_TRAFFIC_LIGHT_MS,
        )
        assertEquals(3_000L, NavTrafficLightData.UNTIMED_GREEN_TTL_MS)

        // 1. 列表形态无秒绿灯：3s 准时过期
        val groupedReducer = AmapNavStateReducer()
        groupedReducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson("""{"protocolId":30200,"data":{"EXTRA_STATE":24}}""")!!,
            500L,
        )
        val groupedUntimed = AmapNavProtocolParser.parseAidlJson(
            """{"protocolId":80189,"data":{"trafficLightInfos":[
                {"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":0,"greenLightLastSecond":0,"waitRound":0}
            ]}}""",
        ) as ParsedNavEvent.TrafficLightUpdate
        val g1 = groupedReducer.applyEvent(groupedUntimed, 1_000L)
        assertNotNull(g1.trafficLight)
        assertEquals(4_000L, g1.trafficLight!!.expiresAtElapsedMs)
        assertTrue(g1.trafficLight!!.isUntimedGreenActive(3_999L, g1.trafficLight!!.items.single()))
        assertNull(groupedReducer.onTick(4_000L)!!.trafficLight)

        // 2. 单灯形态无秒绿灯：同样 3s 准时过期，与列表形态一致
        val singleReducer = AmapNavStateReducer()
        singleReducer.applyEvent(
            AmapNavProtocolParser.parseAidlJson("""{"protocolId":30200,"data":{"EXTRA_STATE":24}}""")!!,
            500L,
        )
        val singleUntimed = ParsedNavEvent.TrafficLightUpdate(
            source = NavChannelSource.AIDL,
            protocolId = AmapNavProtocolParser.PROTO_TRAFFIC_LIGHT,
            light = NavTrafficLightData(
                dir = 2,
                status = 2,
                redCountDownSec = 0,
                greenLastSec = 0,
                greenWithoutCountdown = true,
            ),
        )
        val s1 = singleReducer.applyEvent(singleUntimed, 1_000L)
        assertNotNull(s1.trafficLight)
        assertEquals(4_000L, s1.trafficLight!!.expiresAtElapsedMs)
        assertTrue(s1.trafficLight!!.isUntimedGreenActive(3_999L))
        assertNull(singleReducer.onTick(4_000L)!!.trafficLight)
    }

    private fun guideEvent(
        source: NavChannelSource,
        protocolId: Int,
        curRoad: String,
        nextRoad: String,
        segRemainDis: Int,
    ) = ParsedNavEvent.GuideUpdate(
        source = source,
        protocolId = protocolId,
        guide = NavGuideData(
            curRoadName = curRoad,
            nextRoadName = nextRoad,
            segRemainDis = segRemainDis,
            routeRemainDis = 2_000,
            source = source,
        ),
        isNavigationPacket = true,
    )

    private fun locEvent(lat: Double, lon: Double) = ParsedNavEvent.LocationUpdate(
        source = NavChannelSource.AIDL,
        protocolId = 80063,
        location = NavLocationData(valid = true, lat = lat, lon = lon, source = NavChannelSource.AIDL),
    )
}
