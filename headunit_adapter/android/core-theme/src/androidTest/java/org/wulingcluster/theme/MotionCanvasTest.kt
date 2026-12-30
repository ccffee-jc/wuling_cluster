package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

/** Compare retained, partial updates against a full software canvas at the same phase. */
class MotionCanvasTest {
    private val manifest = ThemeManifest("effects", "test", minRuntime = 4)
    private val box = ThemeWidget("test", "test", WidgetType.BACKGROUND, 120, 180, 100, 40,
        locked = false, cornerRadius = 0f, colorDark = "#00FF00")
    private val state = StandardVehicleState(themeDark = true)

    @Test fun stateSwapAndAnimationEraseOldPixelsAndRepaintOccluders() {
        val moving = box.copy(
            effects = WidgetEffects(
                shape = ShapeStyle(EffectShape.RECT),
                motions = listOf(
                    WidgetMotion(EffectKind.ROTATE, source = "speed_kmh", to = 200f),
                    WidgetMotion(EffectKind.TRANSLATE_X, source = "speed_kmh", to = 800f),
                    WidgetMotion(EffectKind.SCALE, source = "speed_kmh", from = 1f, to = 2f),
                ),
                states = listOf(
                    StateStyle(listOf("gear:R"), hidden = true),
                    StateStyle(listOf("gear:D"), dy = 20, colorDark = "#FF0000", opacity = 72),
                ),
            ),
        )
        val overlay = box.copy(id = "rim", x = 630, y = 100, width = 12, height = 200,
            colorDark = "#FFFFFF", opacity = 53)
        val title = ThemeWidget(
            "text", "title", WidgetType.TEXT, 160, 180, 110, 40, binding = "gear", topSafety = true,
            effects = WidgetEffects(states = listOf(
                StateStyle(listOf("gear:D"), dx = 400, fontSize = 35f, colorDark = "#00BBDD"),
                StateStyle(listOf("gear:R"), dx = 130, dy = 90, fontSize = 35f, colorDark = "#FF4400"),
            )),
        )
        val pkg = ThemePackage(manifest, listOf(moving, overlay, title))
        val retained = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        val reference = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        val incremental = ThemeCanvasRenderer()
        val full = ThemeCanvasRenderer()
        val scene = LiveScene(pkg)
        val damage = DirtyRects(1280, 480)
        try {
            val dst = Canvas(retained)
            val src = Canvas(reference)
            var partial = 0
            for (i in 0..32) {
                val now = i * 34L
                val sample = state.copy(
                    gear = when (i % 10) { 0 -> "P"; 9 -> "R"; else -> "D" },
                    speedKmh = (i * 7) % 101,
                )
                if (scene.update(sample, now)) {
                    incremental.prepareLive(scene, sample, damage, false)
                    if (!damage.full && damage.count > 0) partial++
                    incremental.composeLive(dst, scene, sample, damage, true) {}
                }
                reference.eraseColor(Color.BLACK)
                full.preview(src, pkg, sample, elapsedMs = now)
                assertTrue("different retained pixels at $i", reference.sameAs(retained))
            }
            assertTrue(partial > 20)
        } finally {
            incremental.clearCache()
            full.clearCache()
            retained.recycle()
            reference.recycle()
        }
    }

    @Test fun longTitlesAnimateOnlyWhileTheyOverflow() {
        val title = ThemeWidget(
            "title", "song", WidgetType.TEXT, 40, 40, 90, 32, format = "Short", fontSize = 24f,
            effects = WidgetEffects(
                motions = listOf(WidgetMotion(EffectKind.SCROLL, durationMs = 2000)),
                states = listOf(StateStyle(listOf("gear:D"), format = "Long scrolling title 1234567890")),
            ),
        )
        val scene = LiveScene(ThemePackage(manifest, listOf(title)))
        val bitmap = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        val damage = DirtyRects(1280, 480)
        try {
            fun paint(s: StandardVehicleState, time: Long) {
                assertTrue(scene.update(s, time))
                renderer.prepareLive(scene, s, damage, false)
                renderer.composeLive(Canvas(bitmap), scene, s, damage, true) {}
            }
            paint(state, 0)
            assertFalse(scene.needsMotionFrames)
            paint(state.copy(gear = "D"), 100)
            assertTrue(scene.needsMotionFrames)
            val first = Bitmap.createBitmap(bitmap, 40, 40, 90, 32)
            paint(state.copy(gear = "D"), 1100)
            assertFalse(first.sameAs(Bitmap.createBitmap(bitmap, 40, 40, 90, 32)))
            paint(state, 1200)
            assertFalse(scene.needsMotionFrames)
            assertFalse(scene.update(state, 1300))
        } finally {
            renderer.clearCache()
            bitmap.recycle()
        }
    }
}
