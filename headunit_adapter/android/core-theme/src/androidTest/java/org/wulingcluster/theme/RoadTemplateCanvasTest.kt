package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState

class RoadTemplateCanvasTest {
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
