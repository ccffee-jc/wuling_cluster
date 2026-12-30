package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

class BakedBackdropTest {
    private val cacheDir
        get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test
    fun lostOrCorruptDiskPixelsAreNeverUsedAndWritesAreLossless() {
        val dir = Files.createTempDirectory(cacheDir.toPath(), "cache").toFile()
        try {
            val file = File(dir, "test.pixels")
            val image = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
            image.setHasAlpha(false)
            image.eraseColor(Color.rgb(116, 32, 167))
            image.setPixel(0, 0, Color.WHITE)
            assertNull(BackdropCache.load(file, 640, 240))
            BackdropCache.save(file, image)
            val until = SystemClock.uptimeMillis() + 5000
            while (BackdropCache.inUse(image) && SystemClock.uptimeMillis() < until) Thread.sleep(
                20
            )
            assertFalse(BackdropCache.inUse(image))
            assertTrue(file.isFile)
            assertTrue(image.sameAs(BackdropCache.load(file, 640, 240)))
            assertNull(BackdropCache.load(file, 1280, 480))
            val bytes = file.readBytes()
            bytes[bytes.size / 2] = bytes[bytes.size / 2].inc()
            file.writeBytes(bytes)
            assertNull(BackdropCache.load(file, 640, 240))
            file.writeBytes(bytes.copyOf(12))
            assertNull(BackdropCache.load(file, 640, 240))
            image.recycle()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bakedLayersMatchUnoptimizedOrderAcrossLightsAndSafetyOverlays() {
        val dir = Files.createTempDirectory(cacheDir.toPath(), "images").toFile()
        val cache = Files.createTempDirectory(cacheDir.toPath(), "plans").toFile()
        try {
            fun asset(name: String, color: Int): String {
                val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(color)
                File(dir, name).outputStream().use {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bmp.recycle()
                return name
            }
            val solid = asset("car.png", Color.CYAN)
            val light = asset("light.png", Color.YELLOW)
            val tint = asset("cover.png", 0x6600ff00)
            val bg = ThemeWidget("bg", "bg", WidgetType.BACKGROUND, 0, 0, 1280, 480)
            val beam =
                ThemeWidget(
                    "light",
                    "light",
                    WidgetType.IMAGE,
                    480,
                    40,
                    240,
                    184,
                    lampKey = "low_beam",
                    assetDark = light,
                )
            val car = beam.copy(id = "car", y = 110, lampKey = "", assetDark = tint)
            val speed =
                ThemeWidget(
                    "gauge",
                    "gauge",
                    WidgetType.ARC_GAUGE,
                    50,
                    80,
                    230,
                    230,
                    binding = "speed_kmh",
                )
            val paint = car.copy(id = "painting", x = 900, assetDark = solid)
            val mask = paint.copy(id = "mask", assetLight = tint)
            val alert =
                car.copy(
                    id = "alert",
                    condition = "on:low_beam",
                    topSafety = true,
                    assetDark = solid,
                    opacity = 60,
                )
            val packageA =
                BuiltInPresets.f510sOemClean()
                    .copy(
                        rootDirPath = dir.path,
                        widgets = listOf(bg, beam, car, speed, paint, mask, alert),
                    )
            val info = mapOf(solid to ImageInfo(64, 64, true), tint to ImageInfo(64, 64, false))
            val disk = BakeCache.create(cache, packageA, "test")
            packageA.baked = ThemeCompiler.compile(packageA, info, disk)
            val expected = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
            val actual = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
            val src = Canvas(expected)
            val dst = Canvas(actual)
            val ref = ThemeCanvasRenderer()
            val renderer = ThemeCanvasRenderer()
            val live = LiveScene(packageA)
            val damage = DirtyRects(1280, 480)
            fun verify(state: StandardVehicleState, stage: String) {
                // render() composites one pass onto an existing target. Start the fresh
                // reference on the same opaque black surface as the dashboard, including
                // the uncovered pixels at all four corners of the rounded background.
                src.drawColor(Color.BLACK)
                ref.render(src, packageA, state, false, frozen = true)
                ref.render(src, packageA, state, true, frozen = true)
                assertEquals(stage, Color.BLACK, actual.getPixel(0, 0))
                if (!expected.sameAs(actual)) {
                    for (y in 0 until actual.height) for (x in 0 until actual.width) {
                        val a = actual.getPixel(x, y)
                        val b = expected.getPixel(x, y)
                        if (a != b) fail("$stage differs at $x,$y: expected ${b.toUInt().toString(16)}, got ${a.toUInt().toString(16)}")
                    }
                    fail("$stage bitmap format mismatch")
                }
            }
            for (i in 0 until 24) {
                val state =
                    StandardVehicleState(
                        speedKmh = 48,
                        gear = "D",
                        themeDark = i < 12,
                        activeLamps = if (i % 2 == 1) listOf("low_beam") else emptyList(),
                    )
                assertTrue(live.update(state, i * 50L))
                renderer.prepareLive(live, state, damage, false)
                if (i != 0 && i != 12) {
                    assertFalse(live.baseDirty)
                    assertFalse(damage.full)
                    assertEquals(1, damage.count)
                }
                renderer.composeLive(dst, live, state, damage, true) {}
                verify(state, "unoptimized comparison at $i")
            }
            assertFalse(disk.backdrop(0, true).exists())
            assertFalse(disk.backdrop(0, false).exists())
            // Build the stationary image once and load it with a fresh renderer.
            val stopped = StandardVehicleState()
            val file = disk.backdrop(0, true)
            repeat(2) { i ->
                val frame = LiveScene(packageA)
                val cold = ThemeCanvasRenderer()
                frame.update(stopped, 0, true)
                cold.prepareLive(frame, stopped, damage, true)
                cold.composeLive(dst, frame, stopped, damage, true) {}
                cold.clearCache()
                verify(stopped, "parked comparison $i")
                val until = SystemClock.uptimeMillis() + 5000
                while (!file.exists() && SystemClock.uptimeMillis() < until) Thread.sleep(25)
                assertTrue(file.isFile)
            }
        } finally {
            dir.deleteRecursively()
            cache.deleteRecursively()
        }
    }
}
