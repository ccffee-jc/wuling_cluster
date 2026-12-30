package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

/** Use real APK artwork and the production archive codec, isolated from the user's theme library. */
class CarConversionDeviceTest {
    private val car = ClusterComponent.CAR.create("car", 1280, 480)
    private val speed = ThemeWidget(
        "speed", "车速", WidgetType.TEXT, 60, 180, 160, 80, binding = "speed_kmh", topSafety = true,
    )
    private val words = intArrayOf(0, 0x01, 0x101, 0x121, 0x2121, 0x21, 0x20, 0x500, 0x2500,
        0x2700, 0x220, 0x9020, 0x9040, 0x0c0, 0x2000, 0x2020, 0x272f, 0xb7ef, 0)

    @Test fun f510cEditableLayersSurviveSharing() = roundTrip("F510C")
    @Test fun f510sEditableLayersSurviveSharing() = roundTrip("F510S")

    @Test fun arbitraryAspectRatiosPreserveTheWheelContactAndOverlappingLights() {
        for (model in listOf("F510S", "F510C")) fixture(model) { _, doc ->
            val out = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "car-fidelity")
            out.mkdirs()
            for ((width, height) in listOf(200 to 272, 156 to 212, 301 to 197, 102 to 318, 400 to 544)) {
                val element = car.copy(x = 451, y = 73, width = width, height = height)
                val before = doc.copy(manifest = doc.manifest.copy(height = 660), widgets = listOf(element))
                val after = OfficialTemplates.convert(before, car.id, model)
                val a = Bitmap.createBitmap(1280, 660, Bitmap.Config.ARGB_8888)
                val b = Bitmap.createBitmap(1280, 660, Bitmap.Config.ARGB_8888)
                val stock = ThemeCanvasRenderer()
                val expanded = ThemeCanvasRenderer()
                val src = Canvas(a)
                val dst = Canvas(b)
                try {
                    for ((index, word) in words.withIndex()) {
                        val state = StandardVehicleState(modelId = model, carBodyWord = word, vehicleFresh = true,
                            powertrainCode = 1, themeDark = index % 2 == 0)
                        a.eraseColor(Color.TRANSPARENT)
                        b.eraseColor(Color.TRANSPARENT)
                        stock.preview(src, before, state, elapsedMs = 3000)
                        expanded.preview(dst, after, state, elapsedMs = 3000)
                        val identical = a.sameAs(b)
                        if (!identical || width == 200 && word in listOf(0x500, 0x2500, 0x20, 0xb7ef)) {
                            val pair = Bitmap.createBitmap(width * 2, height, Bitmap.Config.ARGB_8888)
                            val sample = Canvas(pair)
                            sample.drawColor(0xFF223248.toInt())
                            sample.drawBitmap(a, -element.x.toFloat(), -element.y.toFloat(), null)
                            sample.drawBitmap(b, (width - element.x).toFloat(), -element.y.toFloat(), null)
                            File(out, "${model}_${width}_${word.toString(16)}.png").outputStream().use {
                                pair.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            pair.recycle()
                        }
                        if (!identical) {
                            var diff = 0
                            var first = ""
                            for (y in 0 until minOf(660 - element.y, height)) for (x in 0 until width) {
                                val orig = a.getPixel(element.x + x, element.y + y)
                                val edit = b.getPixel(element.x + x, element.y + y)
                                if (orig != edit && diff++ == 0) first = "at ($x,$y) ${orig.toUInt().toString(16)} vs ${edit.toUInt().toString(16)}"
                            }
                            assertTrue("$model ${width}×$height bitset $word: $diff pixels $first", identical)
                        }
                    }
                } finally {
                    stock.clearCache()
                    expanded.clearCache()
                    a.recycle()
                    b.recycle()
                }
            }
        }
    }

    @Test fun editingOnlyTheHighBrakeLightSurvivesSharingWithoutChangingOtherStates() {
        for (model in listOf("F510S", "F510C")) fixture(model) { archive, doc ->
            val converted = OfficialTemplates.convert(doc, car.id, model)
            val lamp = converted.widgets.single { it.assetDark.endsWith("/NomCarBrakeH.png") }
            val edited = lamp.copy(x = lamp.x - 8, y = lamp.y - 12, width = lamp.width + 16, height = lamp.height + 5)
            val changed = converted.copy(widgets = converted.widgets.map { if (it.id == lamp.id) edited else it })
            val bytes = ByteArrayOutputStream()
            archive.exportZip(archive.save(changed), bytes)
            val imported = archive.importZip(bytes.toByteArray().inputStream())
            assertTrue(imported.componentRoots.isEmpty())
            assertEquals(edited, imported.scene.nodes.getValue(lamp.id))
            val before = frames(converted, live = false)
            val after = frames(imported, live = true)
            for ((i, word) in words.withIndex()) {
                val on = word and (NavCarSignals.BRAKE or NavCarSignals.TAIL) == NavCarSignals.BRAKE
                val diffs = before[i].indices.filter { before[i][it] != after[i][it] }
                assertEquals("$model word=$word", on, diffs.isNotEmpty())
                assertTrue(diffs.all { pixel ->
                    val x = pixel % car.width
                    val y = pixel / car.width
                    listOf(lamp, edited).any { x in it.x until it.x + it.width && y in it.y until it.y + it.height }
                })
            }
        }
    }

    @Test fun f410sRetainsItsSignalDrivenVectorCar() = fixture("F410S") { archive, doc ->
        val dir = File(doc.rootDirPath)
        val before = dir.walk().toSet()
        assertThrows(IllegalArgumentException::class.java) { OfficialTemplates.convert(doc, car.id, "F410S") }
        assertEquals(before, dir.walk().toSet())
        val original = archive.load(dir)
        assertEquals(ClusterComponent.CAR, original.scene.nodes.getValue(car.id).component)
        assertTrue(original.componentRoots.isEmpty())
        frames(original, live = false)
    }

    private fun fixture(model: String, run: (ThemeArchive, ThemePackage) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = Files.createTempDirectory(cache.toPath(), "car-materialization-").toFile()
        val previous = BindingFrame.current
        try {
            val archive = ThemeArchive(root)
            val doc = ThemePackage(
                ThemeManifest("car_test", "车模", modelId = model), listOf(car, speed),
                File(root, "car_test").path,
            )
            run(archive, archive.save(doc))
        } finally {
            BindingFrame.current = previous
            root.deleteRecursively()
        }
    }

    private fun roundTrip(model: String) = fixture(model) { archive, doc ->
        val converted = OfficialTemplates.convert(doc, car.id, model)
        archive.save(converted)
        val local = archive.load(File(doc.rootDirPath))
        assertEquals(setOf(car.id), local.componentRoots)
        assertEquals(WidgetType.GROUP, local.scene.nodes.getValue(car.id).type)
        val parts = local.widgets.filter { it.parentId == car.id }
        val expected = OriginalCarParts.layout(model)
        assertEquals(OriginalCarParts.SHADOW, parts.first().visual)
        val images = parts.drop(1)
        assertEquals(expected.size, images.size)
        assertTrue(images.all { it.type == WidgetType.IMAGE })
        assertEquals(expected.map { it.name }, images.map { File(it.assetDark).nameWithoutExtension })
        val reference = frames(local, live = false)
        val native = frames(doc, live = false)
        val delta = native.indices.map { i -> native[i].indices.count { native[i][it] != reference[i][it] } }
        assertTrue("$model original vs converted pixel counts $delta", delta.all { it == 0 })
        val bytes = ByteArrayOutputStream()
        archive.exportZip(local, bytes)
        val imported = archive.importZip(bytes.toByteArray().inputStream())
        assertFalse(imported.rootDirPath == local.rootDirPath)
        assertTrue(File(local.rootDirPath).deleteRecursively())
        val received = imported.forDisplay(TargetProfile(model, 1280, 480, listOf(0), emptyMap()))
        assertTrue(received.componentRoots.isEmpty())
        assertTrue(received.componentDesign.isEmpty())
        assertEquals(4, received.manifest.minRuntime)
        assertEquals(expected.map { it.name }.toSet(), received.assets().map { File(it).nameWithoutExtension }.toSet())
        for (path in received.assets()) {
            val file = File(received.rootDirPath, path)
            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path)) { "无法解码 $path" }
            bitmap.recycle()
        }
        val actual = frames(received, live = true)
        for (i in words.indices) assertArrayEquals("$model body=${words[i]}", reference[i], actual[i])
    }

    private fun frames(doc: ThemePackage, live: Boolean): List<IntArray> {
        val pixels = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pixels)
        val renderer = ThemeCanvasRenderer()
        val scene = if (live) LiveScene(doc) else null
        val damage = DirtyRects(1280, 480)
        val model = doc.manifest.modelId
        return try {
            val frames = words.mapIndexed { i, word ->
                val sample = StandardVehicleState(
                    modelId = model, carBodyWord = word, powertrainCode = 1, vehicleFresh = true,
                )
                val time = 1000L + i * 50L
                if (scene == null) {
                    pixels.eraseColor(Color.BLACK)
                    renderer.preview(canvas, doc, sample, elapsedMs = time)
                } else {
                    assertTrue("$model missing update for body=$word", scene.update(sample, time))
                    renderer.prepareLive(scene, sample, damage, false)
                    renderer.composeLive(canvas, scene, sample, damage, true) {}
                }
                IntArray(car.width * car.height).also {
                    pixels.getPixels(it, 0, car.width, car.x, car.y, car.width, car.height)
                }
            }
            assertTrue("$model empty body", frames.first().count { it != Color.BLACK } > 500)
            for (i in 1..frames.lastIndex) {
                assertFalse("$model unchanged body=${words[i]}", frames[i - 1].contentEquals(frames[i]))
            }
            assertArrayEquals("$model residual door or lamp pixels", frames.first(), frames.last())
            frames
        } finally {
            renderer.clearCache()
            pixels.recycle()
        }
    }
}
