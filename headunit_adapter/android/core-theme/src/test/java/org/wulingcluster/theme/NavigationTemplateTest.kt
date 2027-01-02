package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class NavigationTemplateTest {
    @Test fun serviceCaptionRefitsWhenOnlyDistanceChanges() {
        val original = BindingFrame.current
        try {
            val car = StandardVehicleState(modelId = "F510S")
            val live = LiveScene(OfficialTemplates.create(NAVIGATION))
            assertTrue(live.update(car, 1000, nav = route))
            val closer = route.copy(guide = requireNotNull(route.guide).copy(sapaDist = 80))
            assertTrue(live.update(car, 1010, nav = closer))
            val changed = mutableSetOf<String>()
            live.dirtyWidgets { w, shown, _ -> if (shown) changed.add(w.binding) }
            assertTrue("service name needs the new distance width", "nav.sapaName" in changed)
            assertTrue("nav.sapaDist" in changed)
        } finally {
            BindingFrame.current = original
        }
    }

    private val template = ThemePackage(
        ThemeManifest("central", "导航", width = NAVIGATION.width, height = NAVIGATION.height),
        navigationTemplate(),
    )
    private val route = ClusterNavSnapshot(
        mode = NavMode.NAVIGATING, isSimulation = true,
        guide = NavGuideData(curRoadName = "测试路", limitedSpeed = 80, routeRemainDis = 8500,
            sapaName = "测试服务区", sapaDist = 2400, expiresAtElapsedMs = 5000),
        trafficLight = NavTrafficLightData(status = 1, redCountDownSec = 10,
            anchorElapsedMs = 1000L, expiresAtElapsedMs = 3000L),
        tmc = NavTmcData(enabled = true, items = listOf(NavTmcItem(status = 2, distance = 300))),
    )

    /** 用实际信号规则检查所有可见矩形，包含嵌套父级的模式选择。 */
    private fun visible(nav: ClusterNavSnapshot, now: Long = 2000L): List<ThemeWidget> {
        val prior = BindingFrame.current
        try {
            BindingFrame.current = BindingFrame(nav, now)
            val state = StandardVehicleState()
            val shown = template.scene.ordered.filter {
                it.type != WidgetType.GROUP && template.scene.shown(it, state)
            }
            for ((i, a) in shown.withIndex()) {
                for (b in shown.drop(i + 1)) {
                    assertTrue("${a.label} 与 ${b.label} 重叠",
                        a.x + a.width <= b.x || b.x + b.width <= a.x ||
                            a.y + a.height <= b.y || b.y + b.height <= a.y)
                }
            }
            return shown
        } finally {
            BindingFrame.current = prior
        }
    }

    @Test fun editableChildrenRemainOrdinaryV2NodesInNativeBounds() {
        assertTrue(template.usesNavigationWidgets && template.usesRoadMessageWidgets)
        assertFalse(NAVIGATION in template.components)
        assertTrue(template.scene.ordered.all {
            it.x >= 0 && it.y >= 0 && it.x + it.width <= 520 && it.y + it.height <= 314 && !it.locked
        })
        assertEquals(template.widgets, ThemePackage.parseWidgets(template.toLayoutJson(), 2))
        val target = TargetProfile("F510C", 1280, 480, listOf(0), emptyMap())
        val stage = ThemeWidget("stage", "中央导航", WidgetType.GROUP, 380, 104, 520, 314)
        val children = template.widgets.map { if (it.parentId.isEmpty()) it.copy(parentId = stage.id) else it }
        val packaged = ThemePackage(ThemeManifest("test", "导航与车速"),
            listOf(stage, NAV_LEFT_WING.create("wing", 1280, 480)) + children)
        assertEquals(emptyList<String>(), packaged.scene.problems(target))
    }

    @Test fun guideExpiryHidesOldValuesAndLightExpiryRestoresFullTurnPanel() {
        val guided = visible(route)
        assertTrue(guided.mapNotNull { it.component }.containsAll(listOf(
            NAV_LIGHT, NAV_LIMIT, NAV_EVENTS, NAV_TURN, NAV_LANES, NAV_TRIP, NAV_TRAFFIC, NAV_SERVICE,
        )))
        val expired = visible(route, 3000L)
        assertFalse(expired.any { it.component == NAV_LIGHT })
        assertTrue(expired.single { it.component == NAV_TURN }.width >
            guided.single { it.component == NAV_TURN }.width)
        val withoutGuide = visible(route, 5000L)
        assertFalse(withoutGuide.any { it.component in listOf(NAV_TURN, NAV_TRIP, NAV_SERVICE, NAV_LIMIT) })
        assertTrue(withoutGuide.any { it.component == NAV_LANES })
    }

    @Test fun conflictingLightsDoNotReplaceTheTurnInstructions() {
        val conflict = route.copy(isDemo = true, trafficLight = route.trafficLight!!.copy(
            items = listOf(
                NavTrafficLightItem(dir = 2, status = 1, redCountDownSec = 20),
                NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 10),
            )))
        val shown = visible(conflict)
        assertTrue(shown.any { it.format == "本地演示" })
        assertFalse(shown.any { it.component == NAV_LIGHT || it.format == "模拟导航" })
        assertEquals(496, shown.single { it.component == NAV_TURN }.width)
    }

    @Test fun navigatingMultiDirectionFallbackShowsCompactLightPanelWithoutOverlap() {
        // 导航态引导方向未知 + 多个异向活跃灯：显示右侧信号灯槽位降级并排绘制，转向头切换紧凑宽度不重叠
        val multiNav = route.copy(
            guide = route.guide!!.copy(turnIcon = 0, newTurnIcon = 0),
            trafficLight = route.trafficLight!!.copy(
                items = listOf(
                    NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 20),
                    NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 12),
                ),
            ),
        )
        val shown = visible(multiNav)
        assertTrue(shown.any { it.component == NAV_LIGHT })
        assertEquals(332, shown.single { it.component == NAV_TURN }.width)
    }

    @Test fun cruiseSupportsSeveralLightsAndStandbyRetainsCarWarnings() {
        val cruise = route.copy(mode = NavMode.CRUISE, trafficLight = route.trafficLight!!.copy(
            items = listOf(
                NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 20),
                NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 10),
                NavTrafficLightItem(dir = 3, status = 3),
                NavTrafficLightItem(dir = 4, status = 1, redCountDownSec = 18),
            )))
        val road = visible(cruise)
        assertTrue(road.any { it.binding == "nav.curRoadName" })
        assertTrue(road.any { it.component == NAV_LIGHT })
        assertFalse(road.any { it.component in listOf(NAV_TURN, NAV_TRIP, NAV_SERVICE, NAV_TRAFFIC) })
        val standby = visible(ClusterNavSnapshot.EMPTY)
        assertEquals(listOf(ASSIST_ROAD), standby.mapNotNull { it.component })
        assertTrue(standby.any { it.binding == "nav.diagnostics.connectionState" })
    }
}
