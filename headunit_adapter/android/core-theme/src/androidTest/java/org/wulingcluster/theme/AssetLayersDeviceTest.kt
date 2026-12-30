package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

/** Exercise resources through the packaged class loader and the real V2 scene renderer. */
class AssetLayersDeviceTest {
    @Test fun packagedAssetsDriveTheWholeSceneAndItsIndividualLayers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val save = InstrumentationRegistry.getArguments().getString("saveLayers") == "true"
        val output = File(context.getExternalFilesDir(null), "layers")
        val before = BindingFrame.current
        val oldMusic = ThemeMediaState.current
        val renderer = ThemeCanvasRenderer()
        val normal = StandardVehicleState(
            modelId = "F510S", themeDark = true, vehicleFresh = true, speedKmh = 60, gear = "D",
            powertrainCode = 1, carBodyWord = 0x2501,
            tireKpa = intArrayOf(214, 231, 242, 239), tireTempC = intArrayOf(20, 23, 21, 24),
        )
        val tire = normal.copy(tireAlert = intArrayOf(1, 0, 0, 0))
        val fault = tire.copy(activeLamps = listOf("vehicle_fault", "airbag"))
        val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING, lanes = NavLaneData(
            enabled = true, items = List(4) { NavLaneItem(icon = 0, advised = it == 1) },
            expiresAtElapsedMs = 3000L,
        ))
        fun draw(name: String, doc: ThemePackage, state: StandardVehicleState): IntArray {
            val image = Bitmap.createBitmap(doc.manifest.width, doc.manifest.height, Bitmap.Config.ARGB_8888)
            try {
                renderer.preview(Canvas(image), doc, state, elapsedMs = 1000L,
                    navSnapshot = nav, navRoadFrozenPhase = 0f)
                if (save) {
                    output.mkdirs()
                    File(output, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
                return IntArray(image.width * image.height).also {
                    image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
                }
            } finally { image.recycle() }
        }
        try {
            val card = OfficialTemplates.bundled(context.cacheDir).single { it.manifest.id == "template_alert_summary" }
            assertTrue(card.components.isEmpty())
            assertTrue(draw("card-clear", card, normal).all { it == Color.TRANSPARENT })
            val warning = draw("card-tire", card, tire)
            val critical = draw("card-critical", card, fault)
            assertTrue(warning.any { it == Color.parseColor("#FFC45A") })
            assertTrue(critical.any { it == Color.parseColor("#FF6666") })
            assertTrue(draw("card-stale", card, fault.copy(vehicleFresh = false)).all { it == Color.TRANSPARENT })
            val bay = OfficialTemplates.create(NAV_BAY)
            renderer.setL31VisualPrefs(L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS))
            val first = draw("bay-normal", bay, normal)
            val second = draw("bay-tire", bay, tire)
            assertFalse(first.contentEquals(second))
            assertFalse(second.contentEquals(draw("bay-fault", bay, fault)))
            val road = OfficialTemplates.create(NAV_LANES)
            val car = normal.copy(driverAssist = DriverAssistState((2L shl 5) or (3L shl 16) or 8,
                (1L shl 16) or (1L shl 20) or (1L shl 2) or (2L shl 8)))
            val all = draw("road", road, car)
            val ego = road.widgets.single { it.visual == RoadLayer.EGO.visual }
            val without = draw("road-without-ego", road.copy(widgets = road.widgets - ego), car)
            val isolated = draw("road-ego", road.copy(widgets = listOf(road.widgets.first(), ego)), car)
            assertFalse(all.contentEquals(without))
            assertTrue(isolated.count { Color.alpha(it) > 128 } > 100)
            assertTrue(without.any { it != Color.TRANSPARENT })
        } finally {
            renderer.clearCache()
            BindingFrame.current = before
            ThemeMediaState.current = oldMusic
        }
    }
}
