package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.ASSIST_ROAD
import org.wulingcluster.theme.ClusterComponent.NAV_LANES

class RoadTemplatesTest {
    @Test fun separateNoticeKeepsVehicleDataAndNavigationDependency() {
        for (kind in listOf(ASSIST_ROAD, NAV_LANES)) {
            val nodes = RoadTemplates.children(kind)
            val pkg = ThemePackage(ThemeManifest("road", "道路", width = kind.width, height = kind.height), nodes)
            assertEquals(kind == NAV_LANES, pkg.usesNavigationWidgets)
            assertTrue(pkg.usesRoadWidgets && pkg.usesRoadMessageWidgets)
            assertEquals(nodes, ThemePackage.parseWidgets(pkg.toLayoutJson(), 2))
            assertEquals(4, pkg.portableManifest().minRuntime)
            assertEquals(ComponentAssets.children(kind), nodes)
            val layers = RoadLayer.entries.filter {
                kind == NAV_LANES || it !in setOf(RoadLayer.WASH, RoadLayer.GUIDE, RoadLayer.MARKINGS)
            }
            assertEquals(layers.map { it.visual } + RoadTemplates.MESSAGES, nodes.map { it.visual })
            assertEquals(if (kind == NAV_LANES) 3 else 0, nodes.last().y)
            assertTrue(nodes.none(OfficialTemplates::canConvert))
            assertTrue(nodes.all { validThemeCondition(it.condition) })
            assertTrue(nodes.none { it.locked })
            assertTrue(pkg.scene.ordered.all { it.width == kind.width && it.y + it.height <= kind.height })
            assertEquals(2, pkg.copy(widgets = listOf(kind.create("old", kind.width, kind.height))).portableManifest().minRuntime)
        }
    }

    @Test fun independentAdasSignalsAreSerializedAsEditableVisibilityConditions() {
        val active = StandardVehicleState(modelId = "F510S", vehicleFresh = true,
            driverAssist = DriverAssistState(
                (1L shl 3) or (2L shl 5) or (3L shl 16),
                1L or (2L shl 2) or (1L shl 8) or (1L shl 16) or (1L shl 28),
            ))
        for (kind in RoadTemplates.kinds) {
            val items = RoadTemplates.children(kind).filter { RoadLayer.of(it.visual)?.assist == true }
            assertEquals(7, items.size)
            for (item in items) {
                assertTrue(item.visual, item.matches(active))
                assertFalse(item.visual, item.matches(active.copy(driverAssist = null)))
                assertFalse(item.visual, item.matches(active.copy(driverAssist = DriverAssistState(0L, 0L))))
            }
            val resized = RoadTemplates.children(kind, 248, 90)
            assertTrue(resized.dropLast(1).all { it.width == 248 && it.height == 90 })
            assertEquals(15, resized.last().y)
            assertEquals(24, resized.last().height)
        }
    }

    @Test fun appearanceDefaultsAndOverridesRetainSafeMarkingAndVehicleBounds() {
        val original = RoadAppearance(ThemeVisualParams.EMPTY)
        assertTrue(original.glow && original.colors(true).original && original.colors(false).original)
        assertEquals(7, original.dashCount)
        assertEquals(1f, original.carScale, 0f)
        val dark = RoadAppearance(ThemeVisualParams("""{"roadPavementDark":"#07161a","roadRailDark":"#00cc4400",
            "roadDashLight":"wrong","roadGlow":false,"roadDashCount":0,"roadCarScale":20}"""))
        assertFalse(dark.glow)
        assertEquals(3, dark.dashCount)
        assertEquals(1f, dark.carScale, 0f)
        assertEquals(0xff07161a.toInt(), dark.colors(false).pavement)
        assertEquals(0xffcc4400.toInt(), dark.colors(false).rail)
        assertTrue(dark.colors(true).original)
        val light = RoadAppearance(ThemeVisualParams("""{"roadDashLight":"#5D87AA","roadDashCount":23,"roadCarScale":0.3}"""))
        assertEquals(12, light.dashCount)
        assertEquals(.7f, light.carScale, 0f)
        assertEquals(0xff5d87aa.toInt(), light.colors(true).dash)
        assertTrue(light.colors(false).original)
        val guide = RoadAppearance(ThemeVisualParams("""{"roadEdgeDark":"#735731","roadWashLight":"#cab258"}"""))
        assertEquals(0xff735731.toInt(), guide.colors(false).edge)
        assertEquals(0xffcab258.toInt(), guide.colors(true).wash)
        assertFalse(guide.colors(false).original)
    }
}
