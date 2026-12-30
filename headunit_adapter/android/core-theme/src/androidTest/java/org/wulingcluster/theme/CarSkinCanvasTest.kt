package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

class CarSkinCanvasTest {
    private fun png(color: Int, left: Int, right: Int, height: Int = 40): ByteArray {
        val bmp = Bitmap.createBitmap(80, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawRect(left.toFloat(), 0f, right.toFloat(), height.toFloat(), Paint().apply { this.color = color })
        val out = ByteArrayOutputStream()
        assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun vehicleTemplatesDecodeToAlignedPngsWithModelSpecificLights() {
        val repo = ThemeRepository(InstrumentationRegistry.getInstrumentation().targetContext)
        val id = repo.cloneTheme(BuiltInPresets.f510sOemClean(), "内置车模副本").manifest.id
        try {
            val commonLights = InstrumentSignals.body.filterNot { it.door }.map { it.key }.toSet()
            for (model in listOf("F510S", "F510C", "F410S", "EQ100")) {
                val skin = repo.addCarSkin(id, carSkinTemplate(model))
                assertTrue("body" in skin.images)
                assertTrue("front_left_open" in skin.images)
                assertTrue("brake+tail" in skin.images)
                val expected = if (model == "EQ100") commonLights + "ambient" else commonLights
                assertEquals(model, expected, skin.images.keys.intersect(CarSkin.lightNames.keys))
            }
        } finally {
            repo.deleteTheme(id)
        }
    }

    @Test
    fun importEditAndRedrawAfterLossOfSignal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = ThemeRepository(context)
        val source = repo.cloneTheme(BuiltInPresets.f510sOemClean(), "车模像素验证")
        val id = source.manifest.id
        val export = File.createTempFile("car-", ".zip", context.cacheDir)
        try {
            val set = ByteArrayOutputStream()
            ZipOutputStream(set).use { out ->
                fun add(key: String, bytes: ByteArray) {
                    out.putNextEntry(ZipEntry("$key.png"))
                    out.write(bytes)
                    out.closeEntry()
                }
                add("body", png(Color.BLUE, 0, 80))
                add("tail_close", png(Color.GREEN, 0, 20))
                add("tail_open", png(Color.CYAN, 0, 20))
                add("brake", png(Color.RED, 60, 80))
                add("brake+tail", png(Color.YELLOW, 60, 80))
            }
            val skin = repo.addCarSkin(id, set.toByteArray().inputStream())
            val body = skin.images.getValue("body")
            assertThrows(IllegalArgumentException::class.java) {
                repo.addAsset(id, false, png(Color.RED, 0, 80, height = 30).inputStream(), body)
            }
            val replacement = repo.addAsset(id, false, png(Color.MAGENTA, 0, 20).inputStream(), body)
            val edited = skin.withImage("tail_open", replacement)
            val node = ClusterComponent.CAR.create("car", 1280, 480)
                .copy(x = 240, y = 120, width = 160, height = 160, params = edited.params())
            val pkg = source.copy(widgets = listOf(node, source.scene.nodes.getValue("speed_val")))
            repo.saveTheme(pkg)
            repo.check(pkg)
            repo.exportThemeZip(id, export)
            val copy = export.inputStream().use(repo::importThemeZip)
            try {
                assertEquals(edited.images, copy.scene.nodes.getValue("car").carSkin!!.images)
                assertFalse(File(copy.rootDirPath, skin.images.getValue("tail_open")).exists())
                val renderer = ThemeCanvasRenderer()
                val live = LiveScene(copy)
                val pixels = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(pixels)
                val damage = DirtyRects(1280, 480)
                var now = 0L
                fun step(word: Int?, left: Int, right: Int) {
                    val s = StandardVehicleState(carBodyWord = word ?: 0, powertrainCode = word?.let { 1 })
                    assertTrue(live.update(s, now))
                    renderer.prepareLive(live, s, damage, false)
                    if (now > 0) assertFalse(damage.full)
                    renderer.composeLive(canvas, live, s, damage, true) {}
                    assertEquals(Color.BLACK, pixels.getPixel(320, 140)) // 2:1 image centered in square
                    assertEquals(Color.BLUE, pixels.getPixel(320, 200))
                    assertEquals(left, pixels.getPixel(260, 200))
                    assertEquals(right, pixels.getPixel(380, 200))
                    now += 50
                }
                step(0, Color.GREEN, Color.BLUE)
                step(0x2000, Color.GREEN, Color.RED)
                step(0x2020, Color.MAGENTA, Color.YELLOW)
                renderer.trimMemory()
                step(0x20, Color.MAGENTA, Color.BLUE)
                step(null, Color.BLUE, Color.BLUE)
                step(0, Color.GREEN, Color.BLUE)
                renderer.clearCache()
                pixels.recycle()
            } finally {
                repo.deleteTheme(copy.manifest.id)
            }
        } finally {
            repo.deleteTheme(id)
            export.delete()
        }
    }
}
