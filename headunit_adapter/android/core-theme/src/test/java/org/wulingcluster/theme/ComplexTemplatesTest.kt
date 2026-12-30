package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.ClusterLampLabels
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class ComplexTemplatesTest {
    private val base = StandardVehicleState(vehicleFresh = true)

    private fun component(kind: ClusterComponent) = ThemePackage(
        ThemeManifest("demo", "测试", width = kind.width, height = kind.height),
        ComplexTemplates.children(kind),
    )

    @Test fun allTemplatesFitLocalBoundsAndSurviveOrdinaryLayoutExport() {
        val target = TargetProfile("F510S", 1280, 480, listOf(0), ClusterLampLabels.names)
        for (kind in ComplexTemplates.kinds) {
            val pkg = component(kind)
            for (w in pkg.scene.ordered) {
                assertTrue("$kind · ${w.id}", !w.locked && w.x >= 0 && w.y >= 0 &&
                    w.x + w.width <= kind.width && w.y + w.height <= kind.height)
                if (w.component == kind) assertNotNull(SafetyPart.of(w))
            }
            assertEquals(kind.name, pkg.widgets, ThemePackage.parseWidgets(pkg.toLayoutJson(), 2))
            val nodes = if (kind == NAV_LEFT_WING) pkg.widgets else pkg.widgets +
                ThemeWidget("fallback", "车速", WidgetType.TEXT, 960, 20, 160, 80,
                    binding = "speed_kmh", topSafety = true)
            val scene = ThemePackage(ThemeManifest("full", "完整主题"), nodes).scene
            assertEquals(kind.name, emptyList<String>(), scene.problems(target))
        }
    }

    @Test fun tireAlertAndReadingAvailabilityFollowOemRulesAndDoNotLeakAcrossWheels() {
        val pkg = component(TIRE_STATUS)
        val titleStates = requireNotNull(pkg.scene.nodes.getValue("title").effects)
        val wheel = pkg.scene.nodes.getValue("wheel0_pressure")
        val mark = pkg.scene.world.getValue("wheel0_mark")
        val other = pkg.scene.world.getValue("wheel1_mark")
        val low = base.copy(tireKpa = intArrayOf(190, 215, 220, 235))
        assertNull(titleStates.matching(low))
        assertFalse(pkg.scene.shown(mark, low))
        assertEquals("190", resolveBindingText(wheel, low))
        val warning = low.copy(tireAlert = intArrayOf(4, 2, 3, 0))
        assertEquals("胎压异常", titleStates.matching(warning)?.format)
        assertTrue(pkg.scene.shown(mark, warning))
        assertFalse(pkg.scene.shown(other, warning))
        assertEquals("—", resolveBindingText(pkg.scene.nodes.getValue("wheel1_pressure"), warning))
        val hidden = warning.copy(tirePageUnavailable = true)
        assertFalse(pkg.scene.shown(mark, hidden))
        assertEquals("—", resolveBindingText(wheel, hidden))
        val total = hidden.copy(activeLamps = listOf("tire_pressure"))
        assertEquals("胎压异常", titleStates.matching(total)?.format)
        assertFalse(pkg.scene.shown(mark, total))
        assertNull(titleStates.matching(total.copy(vehicleFresh = false)))
    }

    @Test fun leftWingNeverGatesVehicleSpeedOnCruiseOrDriverAssist() {
        val scene = component(NAV_LEFT_WING).scene
        val speed = scene.world.getValue("speed")
        val lamp = scene.world.getValue("cruise_lamp")
        val ring = scene.world.getValue("cruise_ring")
        val set = scene.world.getValue("cruise_speed")
        val value = base.copy(speedKmh = 128, driverAssist = DriverAssistState(
            (2L shl 19) or (101L shl 8) or (1L shl 5), 0L,
        ))
        assertEquals(SafetyPart.CRUISE_LIGHT, SafetyPart.of(lamp))
        assertEquals(SafetyPart.CRUISE_RING, SafetyPart.of(ring))
        assertTrue(speed.topSafety && scene.shown(speed, base))
        assertEquals("128", resolveBindingText(speed, value))
        assertEquals("101", resolveBindingText(set, value))
        for (w in listOf(set, lamp, ring)) {
            assertTrue(scene.shown(w, value))
            assertFalse(scene.shown(w, value.copy(vehicleFresh = false)))
            assertFalse(scene.shown(w, base))
        }
        val invalid = value.copy(driverAssist = DriverAssistState(
            (2L shl 19) or (255L shl 8) or (1L shl 5), 0L,
        ))
        assertTrue(scene.shown(lamp, invalid))
        assertFalse(scene.shown(ring, invalid))
        assertFalse(scene.shown(set, invalid))
        assertTrue(scene.shown(speed, invalid))
    }

    @Test fun driverAssistRequiresARealPayloadAndValidIndividualLineStyles() {
        val scene = component(DRIVER_ASSIST).scene
        val dashed = scene.world.getValue("assist_left_dashed1")
        val solid = scene.world.getValue("assist_left_solid")
        val gap = scene.world.getValue("assist_gap")
        val sample = base.copy(driverAssist = DriverAssistState(
            (1L shl 5) or (4L shl 16), (2L shl 2) or (3L shl 5),
        ))
        assertFalse(scene.shown(dashed, base))
        assertTrue(scene.shown(dashed, sample))
        assertFalse(scene.shown(solid, sample))
        assertTrue(scene.shown(gap, sample))
        val badColor = sample.copy(driverAssist = DriverAssistState(4L shl 16, (1L shl 2) or (7L shl 5)))
        assertFalse(scene.shown(solid, badColor))
        assertFalse(scene.shown(dashed, badColor))
        assertFalse(scene.shown(gap, badColor))
        assertFalse(scene.shown(dashed, sample.copy(vehicleFresh = false)))
    }

    @Test fun rightWingSeparatesElectricAndHybridAndPreservesNonlinearFuelMapping() {
        val scene = component(NAV_RIGHT_WING).scene
        val ev = base.copy(powertrain = "EV")
        val fuel = scene.world.getValue("phev_fuel_bar")
        val battery = scene.world.getValue("ev_bar")
        assertTrue(scene.shown(battery, ev) && !scene.shown(fuel, ev))
        assertFalse(scene.shown(battery, base))
        assertTrue(scene.shown(fuel, base))
        assertEquals(FuelGauge.fraction(74), fuel.fraction(74f), .0001f)
        assertFalse(scene.shown(fuel, base.copy(fuelBars = 255)))
        assertTrue(scene.shown(scene.world.getValue("phev_unavailable"), base.copy(fuelBars = 255)))
        assertEquals("700 km", resolveBindingText(scene.world.getValue("phev_range"), base))
    }
}
