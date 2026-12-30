package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_BAY

class SpecialTemplatesCanvasTest {
    @Test fun editedTripPageYieldsToUnmodifiedFaultAndTireDetails() {
        val source = OfficialTemplates.create(NAV_BAY)
        val original = source.copy(
            widgets = listOf(NAV_BAY.create("bay", NAV_BAY.width, NAV_BAY.height)),
            componentRoots = emptySet(),
        )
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
                    renderer.preview(Canvas(old), original, state, elapsedMs = 1234L)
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
