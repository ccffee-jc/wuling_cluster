package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
            assertEquals(2, nodes.size)
            assertEquals(RoadTemplates.SURFACE, nodes[0].visual)
            assertEquals(RoadTemplates.MESSAGES, nodes[1].visual)
            assertEquals(if (kind == NAV_LANES) 3 else 0, nodes[1].y)
            assertTrue(pkg.scene.ordered.all { it.width == kind.width && it.y + it.height <= kind.height })
            assertEquals(2, pkg.copy(widgets = listOf(kind.create("old", kind.width, kind.height))).portableManifest().minRuntime)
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
    }
}
