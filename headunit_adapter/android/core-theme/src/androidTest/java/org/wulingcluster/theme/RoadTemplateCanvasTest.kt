package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState

class RoadTemplateCanvasTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun roadCarKeepsDayNightAssetsGroundContactAndClearRestoresOemDoors() {
        val dir = folder.newFolder()
        val archive = ThemeArchive(folder.newFolder())
        val kind = ClusterComponent.NAV_LANES
        val oldBindings = BindingFrame.current
        val renderer = ThemeCanvasRenderer()
        val screen = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        val source = Bitmap.createBitmap(25, 28, Bitmap.Config.ARGB_8888)
        val state = StandardVehicleState(modelId = "F510S", powertrainCode = 1, themeDark = true, vehicleFresh = true)
        val lanes = ClusterNavSnapshot(mode = NavMode.NAVIGATING, lanes = NavLaneData(
            enabled = true, items = List(3) { NavLaneItem(icon = 0, advised = it == 1, laneType = 1) },
        ))
        val open = state.copy(carBodyWord = 0x2101)
        fun paint(theme: ThemePackage, car: StandardVehicleState, nav: ClusterNavSnapshot = lanes): List<Int> {
            screen.eraseColor(Color.TRANSPARENT)
            renderer.preview(Canvas(screen), theme, car, elapsedMs = 1000L, navSnapshot = nav)
            return (3..122).map { screen.getPixel(248, it) }
        }
        try {
            File(dir, "assets").mkdirs()
            val paths = mapOf("assets/night.png" to Color.MAGENTA, "assets/day.png" to Color.CYAN)
            for ((path, color) in paths) {
                source.eraseColor(color)
                File(dir, path).outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 600, 0, 120, 48,
                topSafety = true, binding = "speed_kmh")
            val base = ThemePackage(ThemeManifest("road", "道路"), RoadTemplates.children(kind) + speed, dir.path)
            fun change(pkg: ThemePackage, night: String, day: String) = pkg.copy(widgets = pkg.widgets.map {
                if (it.visual == RoadLayer.EGO.visual) it.copy(assetDark = night, assetLight = day) else it
            })
            val edited = change(base, "assets/night.png", "assets/day.png")
            val bytes = ByteArrayOutputStream()
            archive.exportZip(edited, bytes)
            val portable = archive.importZip(bytes.toByteArray().inputStream())
            assertEquals(paths.keys, portable.assets().toSet())
            val normal = paint(portable, state)
            assertTrue(normal.count { it == Color.MAGENTA } > 40)
            assertEquals(110, normal.indexOfLast { it == Color.MAGENTA })
            assertEquals(normal, paint(portable, open))
            assertTrue(paint(portable, state.copy(themeDark = false)).count { it == Color.CYAN } > 40)
            val alert = paint(portable, state.copy(faultPopupId = 62, adasPopupId = 2))
            assertEquals(110, alert.indexOfLast { it == Color.MAGENTA })
            assertTrue(alert.indexOf(Color.MAGENTA) > normal.indexOf(Color.MAGENTA))
            val shared = change(portable, "assets/night.png", "")
            assertTrue(paint(shared, state.copy(themeDark = false)).contains(Color.MAGENTA))
            val restored = change(portable, "", "")
            assertEquals(paint(base, state), paint(restored, state))
            fun carPixels() = IntArray(112 * 90).also { screen.getPixels(it, 0, 112, 192, 33, 112, 90) }
            val closed = carPixels()
            assertEquals(paint(base, open), paint(restored, open))
            assertFalse("door/brake response", closed.contentEquals(carPixels()))
        } finally {
            BindingFrame.current = oldBindings
            renderer.clearCache()
            source.recycle()
            screen.recycle()
        }
    }

    @Test fun orderedLayersMatchLegacyAndRepaintIndependently() {
        val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING, lanes = NavLaneData(
            enabled = true, items = List(4) { NavLaneItem(icon = 0, advised = it == 1) },
            expiresAtElapsedMs = 2000,
        ))
        val front = 1L shl 16 or (1L shl 20)
        val alerts = 1L or (1L shl 2) or (2L shl 8) or (1L shl 28)
        val acc = 2L shl 5 or (3L shl 16)
        val car = StandardVehicleState(modelId = "F510S", gear = "D", speedKmh = 60, vehicleFresh = true,
            powertrainCode = 1, carBodyWord = 0x2501, driverAssist = DriverAssistState(acc or 8, alerts or front))
        val prefs = L31VisualPrefs()
        for (kind in RoadTemplates.kinds) {
            val whole = OfficialRoadComponents()
            val layered = OfficialRoadComponents()
            val before = Bitmap.createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
            val after = Bitmap.createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
            val source = kind.create("road", kind.width, kind.height)
            val layers = RoadTemplates.children(kind)
            fun paint(
                renderer: OfficialRoadComponents, bitmap: Bitmap, nodes: List<ThemeWidget>,
                now: Long = 1000, state: StandardVehicleState = car,
            ) {
                bitmap.eraseColor(Color.TRANSPARENT)
                val canvas = Canvas(bitmap)
                for (node in nodes) {
                    if (!node.matches(state)) continue
                    val save = canvas.save()
                    canvas.translate(node.x.toFloat(), node.y.toFloat())
                    canvas.clipRect(0, 0, node.width, node.height)
                    renderer.draw(canvas, kind, node, state, now, nav, prefs, true, false, false)
                    canvas.restoreToCount(save)
                }
            }
            try {
                paint(whole, before, listOf(source))
                paint(layered, after, layers)
                assertTrue("$kind at 1000", before.sameAs(after))
                val oldSurface = listOf(source.copy(visual = RoadTemplates.SURFACE), layers.last())
                paint(layered, after, oldSurface)
                assertTrue("old surface + messages $kind", before.sameAs(after))
                for (part in listOf(RoadLayer.EGO, RoadLayer.TARGET, RoadLayer.GAP, RoadLayer.LEFT_LINE,
                    RoadLayer.RIGHT_LINE, RoadLayer.CHANGE, RoadLayer.REAR, RoadLayer.DEPARTURE)) {
                    paint(layered, after, layers.filterNot { it.visual == part.visual })
                    assertFalse("$kind missing $part", before.sameAs(after))
                }
                // Shared motion must advance once at a timestamp even when clipping
                // starts in the middle of the tree, and expire lanes at exactly 2000.
                for ((index, state) in listOf(car, car.copy(driverAssist = DriverAssistState(acc, 0)),
                    car.copy(driverAssist = DriverAssistState(0, front)), car).withIndex()) {
                    val time = listOf(1240L, 1500L, 1999L, 2000L)[index]
                    paint(whole, before, listOf(source), time, state)
                    paint(layered, after, listOf(layers.single { it.visual == RoadLayer.DASHES.visual }), time, state)
                    paint(layered, after, layers, time, state)
                    assertTrue("motion and expiry $kind $time", before.sameAs(after))
                }
            } finally {
                whole.clear()
                layered.clear()
                before.recycle()
                after.recycle()
            }
        }
    }

    @Test fun noticeAndPavementMatchOriginalWithAndWithoutLaneExpiry() {
        val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING, lanes = NavLaneData(
            enabled = true, items = List(3) { NavLaneItem(advised = it == 1) }, expiresAtElapsedMs = 2000,
        ))
        val state = StandardVehicleState(modelId = "F510S", faultPopupId = 62, adasPopupId = 2)
        for (kind in RoadTemplates.kinds) {
            val renderer = OfficialRoadComponents()
            val old = Bitmap.createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
            val edited = Bitmap.createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
            val base = kind.create("road", kind.width, kind.height)
            val layers = RoadTemplates.children(kind)
            fun paint(bitmap: Bitmap, now: Long, nodes: List<ThemeWidget>) {
                bitmap.eraseColor(Color.TRANSPARENT)
                val canvas = Canvas(bitmap)
                for (n in nodes) {
                    val saved = canvas.save()
                    canvas.translate(n.x.toFloat(), n.y.toFloat())
                    canvas.clipRect(0, 0, n.width, n.height)
                    renderer.draw(canvas, kind, n, state, now, nav, L31VisualPrefs(), false, false, false)
                    canvas.restoreToCount(saved)
                }
            }
            try {
                for (time in listOf(1000L, 2000L)) {
                    paint(old, time, listOf(base))
                    paint(edited, time, layers)
                    assertTrue("层级展开后布局变化 $kind $time", old.sameAs(edited))
                    paint(edited, time, listOf(layers[0]))
                    assertFalse("缺少路面提示 $kind", old.sameAs(edited))
                    paint(edited, time, listOf(base.copy(params = """{"roadGlow":false,"roadCarScale":0.7,"roadDashCount":4}""")))
                    assertFalse("未使用道路属性 $kind", old.sameAs(edited))
                }
            } finally {
                renderer.clear()
                old.recycle()
                edited.recycle()
            }
        }
    }
}
