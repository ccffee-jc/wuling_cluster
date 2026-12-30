package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomComponentsTest {
    @Test
    fun enhancedNodesAreIndependentComponentsWithRequestedNames() {
        val labels = ClusterComponent.entries.associateWith { it.label }
        assertEquals("三态安全顶栏改", labels[ClusterComponent.SAFETY_TOP_BAR_CUSTOM])
        assertEquals("官方智能副舱改五行", labels[ClusterComponent.NAV_BAY_FIVE_LINE])
        assertEquals("里程四项版", labels[ClusterComponent.NAV_ODO_FOUR_ITEM])

        // The official entries remain unchanged and independent from the new variants.
        assertEquals("官方三态安全顶栏", labels[ClusterComponent.NAV_TOP_BAR])
        assertEquals("官方智能副舱（音乐、行程、胎压）", labels[ClusterComponent.NAV_BAY])
        assertEquals("官方总里程与小计", labels[ClusterComponent.NAV_ODO])
    }

    @Test
    fun createdNodesDefaultToTheV6PositionsAndSafetyRules() {
        val top = ClusterComponent.SAFETY_TOP_BAR_CUSTOM.create("top", 1280, 480)
        assertEquals(listOf(0, 0, 1280, 104), listOf(top.x, top.y, top.width, top.height))
        assertEquals(40, top.zIndex)
        assertTrue(top.topSafety)
        assertTrue(top.isSafetyLamp)
        assertTrue(top.component?.isOfficialWing == true)

        val bay = ClusterComponent.NAV_BAY_FIVE_LINE.create("bay", 1280, 480)
        assertEquals(listOf(925, 65, 345, 385), listOf(bay.x, bay.y, bay.width, bay.height))
        assertEquals(10, bay.zIndex)
        assertFalse(bay.topSafety)
        assertTrue(bay.component?.isNavBayNode == true)

        val odo = ClusterComponent.NAV_ODO_FOUR_ITEM.create("odo", 1280, 480)
        assertEquals(listOf(380, 418, 520, 32), listOf(odo.x, odo.y, odo.width, odo.height))
        assertEquals(10, odo.zIndex)
        assertFalse(odo.topSafety)
    }

    @Test
    fun themePackageRecognizesEnhancedBayAndOfficialWingComponents() {
        val widgets = listOf(
            ClusterComponent.SAFETY_TOP_BAR_CUSTOM.create("top", 1280, 480),
            ClusterComponent.NAV_BAY_FIVE_LINE.create("bay", 1280, 480),
            ClusterComponent.NAV_ODO_FOUR_ITEM.create("odo", 1280, 480),
        )
        val pkg = ThemePackage(ThemeManifest(id = "unit_test_custom_nodes", name = "独立组件测试"), widgets)
        assertTrue(pkg.usesOfficialWidgets)
        assertTrue(pkg.usesNavBay)
        assertEquals(3, pkg.components.size)
    }
}
