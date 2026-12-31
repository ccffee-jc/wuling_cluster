package org.wulingcluster.theme

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.*
import org.wulingcluster.theme.ClusterComponent.*

class NavigationFidelityTest {
    private val car = StandardVehicleState(modelId = "F510S", vehicleFresh = true)
    private val layout = OfficialTemplates.create(NAVIGATION)
    private val route = ClusterNavSnapshot(
        mode = NavMode.NAVIGATING,
        guide = NavGuideData(curRoadName = "东路", turnIcon = 2, nextNextTurnIcon = 3,
            segRemainDis = 320, nextSegRemainDis = 190, sapaDist = 100, sapaName = "东站",
            expiresAtElapsedMs = 5000L),
        trafficLight = NavTrafficLightData(dir = 1, status = 1, redCountDownSec = 20, expiresAtElapsedMs = 3500L,
            items = listOf(NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 20))),
    )

    @After fun clearBindings() {
        BindingFrame.current = BindingFrame.empty
    }

    private fun shown(nav: ClusterNavSnapshot, now: Long = 1200L): List<ThemeWidget> {
        BindingFrame.current = BindingFrame(nav, now)
        return layout.scene.ordered.filter { layout.scene.shown(it, car) }
    }

    @Test fun nextTurnAndFooterHaveTheirOwnUnclippedOriginalRegions() {
        val elements = shown(route)
        val next = elements.single { it.visual == NavigationPart.NEXT_TURN }
        val turn = elements.single { it.visual == NavigationPart.COMPACT_TURN }
        assertTrue(turn.y + turn.height <= next.y)
        assertTrue(F510sAmapNavVectorLogic.NEXT_TURN_ICON_CY - F510sAmapNavVectorLogic.STAGE_TOP in
            next.y.toFloat()..(next.y + next.height).toFloat())
        assertTrue(next.x + next.width <= elements.single { it.component == NAV_LIGHT }.x)
        assertEquals(308, elements.single { it.component == NAV_TRIP }.let { it.y + it.height })
        assertEquals(308, elements.single { it.component == NAV_SERVICE }.let { it.y + it.height })
        val noLight = shown(route, 3500L)
        assertTrue(noLight.none { it.visual == NavigationPart.COMPACT_TURN })
        assertTrue(noLight.any { it.visual == NavigationPart.NEXT_TURN })
        assertTrue(shown(route, 5000L).none { it.visual == NavigationPart.NEXT_TURN })
    }

    @Test fun cruisingLightsUseFullRowAndLeaveRoomOnlyForAKnownRoad() {
        val cruise = route.copy(mode = NavMode.CRUISE)
        val row = shown(cruise).single { it.component == NAV_LIGHT }
        assertEquals(NavigationPart.CRUISE_LIGHTS, row.visual)
        assertEquals(496, row.width)
        val wide = shown(cruise.copy(guide = null)).single { it.component == NAV_LIGHT }
        assertEquals(NavigationPart.CRUISE_LIGHTS_ONLY, wide.visual)
        assertEquals(496, wide.width)
        assertTrue(wide.height > row.height)
        val noLight = shown(cruise, 3500L)
        assertTrue(noLight.any { it.binding == "nav.curRoadName" })
        assertFalse(noLight.any { it.format == "道路巡航" })
    }

    @Test fun standbyConnectionHintAndBackoffUpdatesRetainNativeRules() {
        val live = LiveScene(layout)
        val node = layout.widgets.single { it.visual == NavigationPart.CONNECTION }
        val stale = ClusterNavSnapshot(diagnostics = NavDiagnostics(
            connectionState = NavConnectionState.BACKOFF, lastError = "连接重试"))
        assertTrue(live.update(car, 1200L, nav = stale))
        live.activateBindings()
        assertEquals("连接重试", resolveBindingText(node, car))
        assertTrue(live.update(car, 1300L, nav = stale.copy(diagnostics = stale.diagnostics.copy(lastError = "等待网络"))))
        live.activateBindings()
        assertEquals("等待网络", resolveBindingText(node, car))
        val ready = stale.copy(diagnostics = NavDiagnostics(connectionState = NavConnectionState.READY))
        assertTrue(live.update(car, 1400L, nav = ready))
        live.activateBindings()
        assertEquals("", resolveBindingText(node, car))
        assertTrue(live.normal.any { it.visual == NavigationPart.STANDBY })
    }

    @Test fun editableBayKeepsCoverGroovesSpectrumPlaybackAndIndependentTripUnits() {
        val bay = OfficialTemplates.create(NAV_BAY)
        assertTrue(bay.widgets.any { it.dynamic == DYNAMIC_COVER })
        assertEquals(4, bay.widgets.count { it.label.startsWith("唱片纹路") })
        assertTrue(bay.widgets.any { it.visual == SpecialTemplates.BAY_SPECTRUM && it.width < 60 })
        assertTrue(bay.widgets.any { it.visual == SpecialTemplates.BAY_PROGRESS && it.height < 18 })
        assertEquals(3, bay.widgets.count { it.format == "km" })
        assertTrue(bay.widgets.any {
            it.binding == "media_lyric_current" && it.visual == BasicTemplates.SYNCED_LYRIC
        })
    }

    @Test fun editableClockUsesClockFallbackAndHonoursCustomFormat() {
        for (kind in listOf(NAV_TOP_BAR, SAFETY_BAR)) {
            val clock = OfficialTemplates.create(kind).widgets.single { it.binding == "clock" }
            assertEquals("--:--", resolveBindingText(clock, car.copy(clockText = "")))
            assertEquals("--:--", resolveBindingText(clock, car.copy(vehicleFresh = false, clockText = "08:36")))
            assertEquals("时间 08:36", resolveBindingText(clock.copy(format = "时间 %s"), car.copy(clockText = "08:36")))
            assertEquals("校时", resolveBindingText(clock.copy(format = "校时"), car.copy(vehicleFresh = false)))
        }
    }
}
