package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_RIGHT_WING

class OfficialEnergyTest {
    private val theme = OfficialTemplates.create(NAV_RIGHT_WING)
    private val sample = StandardVehicleState(
        vehicleFresh = true, modelId = "F510S", powertrain = "PHEV", soc = 73,
        fuelBars = 74, evRangeKm = 85, fuelRangeKm = 615,
    )

    @Test fun aDisconnectedPowertrainKeepsTheFrameButHidesEvenPlausibleOldNumbers() {
        for (value in listOf(sample, sample.copy(powertrain = "EV", modelId = "F410S"))) {
            val live = LiveScene(theme)
            assertTrue(live.update(value, 0))
            assertTrue(live.normal.any { it.binding == "soc" })
            val lost = value.copy(vehicleFresh = false)
            assertTrue(live.update(lost, 100))
            assertEquals(
                setOf("glow", "rule", "offline_soc", "offline_range", "offline_rail", "offline_caption", "offline_message"),
                live.normal.map { it.id }.toSet(),
            )
            assertTrue(live.normal.all { it.binding.isEmpty() })
            assertEquals("车况不可用", resolveBindingText(live.normal.single { it.id == "offline_message" }, lost))
            assertTrue(live.update(value, 200))
            assertFalse(live.normal.any { it.id.startsWith("offline_") })
            assertTrue(live.normal.any { it.binding == "soc" })
            assertEquals(value.powertrain == "PHEV", live.normal.any { it.id == "phev_fuel_icon" })
        }
    }

    @Test fun editableUnitsAndRailsDoNotLoseUserOverridesOrTheirOwnFuelScale() {
        val scene = theme.scene
        val range = scene.nodes.getValue("phev_range")
        assertEquals("700 km", resolveBindingText(range, sample))
        assertNotNull(OfficialEnergy.originalStyle(range.copy(x = 77)))
        assertNull(OfficialEnergy.originalStyle(range.copy(colorDark = "#22FF11")))
        assertNull(OfficialEnergy.originalStyle(range.copy(fontSize = 21f)))
        assertNull(OfficialEnergy.originalStyle(range.copy(binding = "ev_range")))
        assertNull(OfficialEnergy.originalStyle(range.copy(format = "续航 %s 公里")))
        val fuel = scene.nodes.getValue("phev_fuel_bar")
        assertNotNull(OfficialEnergy.originalStyle(fuel))
        assertEquals(FuelGauge.fraction(74), fuel.fraction(74f), .0001f)
        assertNull(OfficialEnergy.originalStyle(fuel.copy(max = 95f)))
        assertNull(OfficialEnergy.originalStyle(fuel.copy(reverse = true)))
        assertNull(OfficialEnergy.originalStyle(fuel.copy(accentColor = "#22FF11")))
        val outline = scene.nodes.getValue("phev_outline")
        assertNull(OfficialEnergy.originalStyle(outline.copy(stroke = 1f)))
    }

    @Test fun invalidBatteryNeverLooksFullAndMissingRangeHasAnExplicitFallback() {
        val bad = sample.copy(soc = 255, evRangeKm = -1)
        fun resolve(key: String): ThemeWidget? =
            EffectPlayer().resolve(theme.scene.world.getValue(key), bad, 1)?.widget
        assertNull(resolve("phev_soc_bar"))
        assertNull(resolve("phev_cell"))
        assertEquals("—", resolve("phev_soc")!!.format)
        assertEquals("—", resolve("phev_ev")!!.format)
        assertEquals("—", resolve("phev_range")!!.format)
    }
}
