package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_ODO

class OfficialOdometerTest {
    private val theme = OfficialTemplates.create(NAV_ODO)
    private val sample = StandardVehicleState(vehicleFresh = true, odoKm = 13575, tripKm = 38.6)

    @Test fun tripAndOdometerMeasureTheirOwnFollowersOnEveryChange() {
        val live = LiveScene(theme)
        val odometerPair = setOf("odo", "odo_unit")
        val tripPair = setOf("trip", "trip_label")
        fun changes() = buildSet {
            live.dirtyWidgets { w, _, _ -> add(w.id) }
        }
        assertTrue(live.update(sample, 0))
        val longer = sample.copy(odoKm = 1234567)
        assertTrue(live.update(longer, 20))
        assertEquals(odometerPair, changes())
        val reset = longer.copy(tripKm = 0.0)
        assertTrue(live.update(reset, 40))
        assertEquals(tripPair, changes())
        assertTrue(live.update(reset.copy(vehicleFresh = false), 60))
        assertTrue(changes().containsAll(odometerPair + tripPair))
        assertTrue(live.update(reset, 80))
        assertTrue(changes().containsAll(odometerPair + tripPair))
        assertFalse(live.update(reset, 100))
    }

    @Test fun lostAndInvalidSamplesNeverLeakThePreviousReadoutThroughTheTextFallback() {
        val odo = theme.scene.nodes.getValue("odo")
        val trip = theme.scene.nodes.getValue("trip")
        for (s in listOf(sample.copy(vehicleFresh = false), sample.copy(odoKm = -1, tripKm = -2.0),
            sample.copy(odoKm = -1, tripKm = Double.NaN), sample.copy(odoKm = -1, tripKm = Double.POSITIVE_INFINITY))) {
            assertEquals("—", resolveBindingText(odo, s))
            assertEquals("—", resolveBindingText(trip, s))
        }
        assertEquals("13575", resolveBindingText(odo, sample))
        assertEquals("km", resolveBindingText(theme.scene.nodes.getValue("odo_unit"), sample.copy(vehicleFresh = false)))
        assertEquals("小计", resolveBindingText(theme.scene.nodes.getValue("trip_label"), sample.copy(vehicleFresh = false)))
    }

    @Test fun portableSixNodeLayoutKeepsTheOpticalStyleUntilIndividuallyRestyled() {
        val items = ThemePackage.parseWidgets(theme.toLayoutJson(), 2).filter { it.type == WidgetType.TEXT }
        assertEquals(6, items.size)
        assertEquals(6, items.map { it.visual }.distinct().size)
        for (w in items) {
            assertNotNull(OfficialOdometer.originalStyle(w.copy(x = w.x + 5)))
            assertNull(OfficialOdometer.originalStyle(w.copy(fontSize = 28f)))
            assertNull(OfficialOdometer.originalStyle(w.copy(colorDark = "#FEDC11")))
            assertNull(OfficialOdometer.originalStyle(w.copy(format = "新内容")))
        }
    }
}
