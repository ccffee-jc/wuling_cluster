package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_BAY

class SpecialTemplatesCanvasTest {
    @Test fun independentAlertPagesMatchTheOriginalCanvasAndSavedLegacyLayer() {
        val template = OfficialTemplates.create(NAV_BAY)
        val split = ThemePackage(template.portableManifest(), ThemePackage.parseWidgets(template.toLayoutJson(), 2))
        val original = NAV_BAY.create("bay", 304, 220)
        val reference = ThemePackage(template.manifest, listOf(original)).originalInstrument()
        // Old exported layouts contain this special leaf alongside the trip and music groups.
        val legacy = split.copy(widgets = listOf(original.copy(visual = SpecialTemplates.BAY_ALERTS)))
        val edited = split.copy(widgets = split.widgets.map {
            if (it.binding == "tire_kpa_0") it.copy(colorDark = "#ff00ff", colorLight = "#ff00ff") else it
        })
        val previousBindings = BindingFrame.current
        val previousMedia = ThemeMediaState.current
        val renderer = ThemeCanvasRenderer()
        val old = Bitmap.createBitmap(304, 220, Bitmap.Config.ARGB_8888)
        val next = Bitmap.createBitmap(304, 220, Bitmap.Config.ARGB_8888)
        fun paint(out: Bitmap, theme: ThemePackage, car: StandardVehicleState) {
            out.eraseColor(Color.TRANSPARENT)
            renderer.preview(Canvas(out), theme, car, elapsedMs = 1234L)
        }
        fun compare(car: StandardVehicleState, prefs: L31VisualPrefs, label: String, withLegacy: Boolean = true) {
            renderer.setL31VisualPrefs(prefs)
            paint(old, reference, car)
            paint(next, split, car)
            assertTrue("$label ${prefs.colorTone} dark=${car.themeDark}", old.sameAs(next))
            if (withLegacy) {
                paint(next, legacy, car)
                assertTrue("legacy $label", old.sameAs(next))
            }
        }
        val lamps = listOf("thermal_runaway", "vehicle_fault", "insulated_fault", "eng_oil_prs",
            "water_overheat", "motor_overheat", "batt_12v_fault", "airbag")
        try {
            for (tone in L31ColorTone.entries) for (dark in listOf(true, false)) {
                val car = StandardVehicleState(modelId = "F510S", themeDark = dark, vehicleFresh = true,
                    tireKpa = intArrayOf(213, 215, 221, 200), tireTempC = intArrayOf(21, 22, 23, 24))
                val tires = L31VisualPrefs(colorTone = tone, subPanelMode = L31SubPanelMode.TPMS)
                val trip = tires.copy(subPanelMode = L31SubPanelMode.TRIP)
                compare(car, tires, "normal")
                paint(next, edited, car)
                val changed = (0 until 304 * 220).filter {
                    old.getPixel(it % 304, it / 304) != next.getPixel(it % 304, it / 304)
                }
                assertTrue(changed.isNotEmpty())
                assertTrue(changed.all { it % 304 in 0..71 && it / 304 in 67..105 })
                compare(car.copy(tirePageUnavailable = true), tires, "no readings")
                val alarm = car.copy(tireAlert = intArrayOf(4, 0, 0, 4))
                compare(alarm, trip, "two wheels")
                compare(alarm, trip.copy(manualPanelAlerts = L31AuroraWingLogic.panelAlerts(alarm)),
                    "acknowledged tire warning", withLegacy = false)
                for (count in 1..9) {
                    val fault = car.copy(activeLamps = lamps.take(count), brakeRedActive = count == 9)
                    assertEquals(count, VehicleAlerts.criticalMask(fault).countOneBits())
                    compare(fault, trip, "faults $count")
                    compare(fault.copy(tireAlert = alarm.tireAlert), trip, "faults $count and tire warning")
                }
                val fault = car.copy(activeLamps = listOf("vehicle_fault"))
                val manual = L31AuroraWingLogic.panelAlerts(fault)
                compare(fault, trip.copy(manualPanelAlerts = manual), "trip reminder", withLegacy = false)
                compare(fault, tires.copy(manualPanelAlerts = manual), "tires reminder")
            }
        } finally {
            renderer.clearCache()
            BindingFrame.current = previousBindings
            ThemeMediaState.current = previousMedia
            old.recycle()
            next.recycle()
        }
    }

    @Test fun editedTripPageYieldsToUnmodifiedFaultAndTireDetails() {
        val source = OfficialTemplates.create(NAV_BAY)
        val original = source.copy(
            widgets = listOf(NAV_BAY.create("bay", NAV_BAY.width, NAV_BAY.height)),
            componentRoots = emptySet(),
        )
        val reference = original.originalInstrument()
        val edited = source.copy(widgets = source.widgets.map {
            if (it.id == "trip_title") it.copy(format = "自选", fontSize = 24f) else it
        })
        val received = ThemePackage(edited.portableManifest(), ThemePackage.parseWidgets(edited.toLayoutJson(), 2))
        val old = Bitmap.createBitmap(NAV_BAY.width, NAV_BAY.height, Bitmap.Config.ARGB_8888)
        val next = Bitmap.createBitmap(NAV_BAY.width, NAV_BAY.height, Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        val previousBindings = BindingFrame.current
        val previousMedia = ThemeMediaState.current
        try {
            val trip = L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP)
            for (dark in listOf(false, true)) {
                val car = StandardVehicleState(modelId = "F510S", themeDark = dark, tireKpa = IntArray(4) { 216 })
                fun compare(state: StandardVehicleState, prefs: L31VisualPrefs): Boolean {
                    renderer.setL31VisualPrefs(prefs)
                    old.eraseColor(Color.TRANSPARENT)
                    next.eraseColor(Color.TRANSPARENT)
                    renderer.preview(Canvas(old), reference, state, elapsedMs = 1234L)
                    renderer.preview(Canvas(next), received, state, elapsedMs = 1234L)
                    return old.sameAs(next)
                }
                assertFalse(compare(car, trip))
                assertTrue(compare(car, trip.copy(subPanelMode = L31SubPanelMode.TPMS)))
                val warning = car.copy(activeLamps = listOf("tire_pressure"))
                assertTrue(compare(warning, trip))
                assertTrue(compare(warning.copy(activeLamps = listOf("tire_pressure", "vehicle_fault")), trip))
            }
        } finally {
            BindingFrame.current = previousBindings
            ThemeMediaState.current = previousMedia
            renderer.clearCache()
            old.recycle()
            next.recycle()
        }
    }
}
