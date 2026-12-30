package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState

class CarComponentTemplateTest {
    @get:Rule val temp = TemporaryFolder()
    private val car = ClusterComponent.CAR.create("car", 1280, 480)
    private val state = StandardVehicleState(modelId = "F510S", powertrainCode = 1)

    private class Layers(private val nodes: List<ThemeWidget>) {
        private val players = nodes.map { EffectPlayer() }
        fun paths(s: StandardVehicleState): List<String> = nodes.mapIndexedNotNull { i, w ->
            if (w.effects == null) w.asset(s.themeDark)
            else players[i].resolve(w, s, 0L)?.widget?.asset(s.themeDark)
        }
    }

    @Test fun rawLayersRetainEachFileOffsetAndOrderedPredicates() {
        for (model in listOf("F510C", "F510S")) {
            val root = temp.newFolder()
            val theme = ThemePackage(ThemeManifest("local", model), listOf(car), root.path)
            val layers = OriginalCarParts.layout(model)
            val converted = OfficialTemplates.convert(theme, car.id, model)
            val nodes = converted.scene.ordered.filter { it.type == WidgetType.IMAGE }
            assertEquals(if (model == "F510C") 26 else 31, nodes.size)
            assertEquals(layers.map { it.name }, nodes.map { File(it.assetDark).nameWithoutExtension })
            val bits = InstrumentSignals.body.map { it.mask }
            for ((layer, node) in layers.zip(nodes)) {
                val file = root.child(node.assetDark)
                assertTrue(requireNotNull(javaClass.getResourceAsStream(layer.resource(model))).use {
                    it.readBytes().contentEquals(file.readBytes())
                })
                assertTrue(node.x >= car.x && node.y >= car.y && node.x + node.width <= car.x + car.width &&
                    node.y + node.height <= car.y + car.height)
            }
            val visible = Layers(nodes)
            val sample = state.copy(modelId = model)
            for (combo in 0 until (1 shl bits.size)) {
                var word = 0
                for (index in bits.indices) if (combo and (1 shl index) != 0) word = word or bits[index]
                val expected = layers.filter { it.visible(word) }.map { it.name }
                val actual = visible.paths(sample.copy(carBodyWord = word)).map { File(it).nameWithoutExtension }
                assertEquals("$model #$word", expected, actual)
            }
            assertEquals(visible.paths(sample), visible.paths(sample.copy(carBodyWord = 0xffff, vehicleFresh = false)))
        }
    }

    @Test fun croppedCarKeepsItsFullGeometryEvenWhenWiderThanTheCanvasLimit() {
        val source = car.copy(x = -1900, y = -1000, width = 5100, height = 2480)
        val doc = ThemePackage(ThemeManifest("local", "裁切"), listOf(source), temp.newFolder().path)
        val result = OfficialTemplates.convert(doc, car.id, "F510S")
        val root = result.scene.nodes.getValue(car.id)
        assertEquals(doc.manifest, result.manifest)
        assertEquals(source.width, root.width)
        assertEquals(source.height, root.height)
        assertEquals(31, result.widgets.count { it.type == WidgetType.IMAGE })
    }

    @Test fun previewCleansOnlyDisposableAssetsAndKeepsOriginalTree() {
        val root = temp.newFolder()
        val child = ThemeWidget("child", "原有子节点", WidgetType.TEXT, 6, 8, 52, 25, parentId = car.id)
        val original = ThemePackage(ThemeManifest("local", "模板"), listOf(car, child), root.path)
        val file = root.resolve("prior.png").apply { writeText("original") }
        OfficialTemplates.prepare(original, car.id, "F510S").use {
            assertEquals(child, it.layout.scene.nodes[child.id])
            assertTrue(it.layout.assets().all { path -> root.child(path).isFile })
        }
        assertEquals(listOf(file), root.walk().filter { it.isFile }.toList())
        assertEquals("original", file.readText())
        assertEquals(listOf(car, child), original.widgets)
    }

    @Test
    fun bothOemLayoutsPreserveAllDoorAndLampCombinations() {
        val bits = InstrumentSignals.body.map { it.mask }
        val frame = ThemeWidget("frame", "车模", WidgetType.IMAGE, 0, 0, car.width, car.height)
        for (model in listOf("F510C", "F510S")) {
            val slots = carTemplateLayers(model)
            val skin = CarSkin.of(slots.keys.associateWith { "assets/$it.png" })
            val images = CarComponentTemplate.layers(skin, frame, builtIn = true)
            assertEquals(14, images.size)
            assertEquals(images.size, images.distinctBy { it.id }.size)
            val view = Layers(images)
            val sample = state.copy(modelId = model)
            for (combo in 0 until (1 shl bits.size)) {
                var word = 0
                for (i in bits.indices) if (combo and (1 shl i) != 0) word = word or bits[i]
                val snapshot = sample.copy(carBodyWord = word, themeDark = combo % 2 == 0)
                val expected = buildList { skin.forEachImage(snapshot) { add(it) } }
                assertEquals("$model $word", expected, view.paths(snapshot))
            }
            val closed = buildList { skin.forEachImage(sample) { add(it) } }
            assertEquals(closed, view.paths(sample.copy(powertrainCode = null)))
        }
    }

    @Test
    fun editingAndSharingRetainConditionalAssetsAndInvalidFrameBehavior() {
        val dir = temp.newFolder()
        val keys = listOf(
            "body", "body+tail", "tail_close", "tail_open", "front_left_open", "turn_left",
            "turn_left+tail", "turn_left+front_left", "turn_left+front_left+tail",
            "brake+tail", "brake+front_left",
        )
        val skin = CarSkin.of(keys.associateWith { "assets/$it.png" })
        dir.child("assets").mkdirs()
        skin.paths.forEach { dir.child(it).writeText(it) }
        val source = car.copy(params = skin.params())
        val images = CarComponentTemplate.children(dir, source, "F410S")
        assertTrue(images.all { it.type == WidgetType.IMAGE && it.component == null && it.zIndex == 0 })
        assertEquals(4, images.single { it.id == "turn_left" }.effects!!.states.size)
        val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 300, 0, 120, 60,
            topSafety = true, binding = "speed_kmh")
        val pkg = ThemePackage(ThemeManifest("test_car", "可编辑车模"), images + speed, dir.path)
        val archive = ThemeArchive(temp.newFolder())
        val stream = ByteArrayOutputStream()
        archive.exportZip(pkg, stream)
        val copy = archive.importZip(stream.toByteArray().inputStream())
        assertEquals(skin.paths.toSet(), copy.assets().toSet())
        assertTrue(copy.scene.problems(TargetProfile("F410S", 1280, 480, listOf(0), emptyMap())).isEmpty())
        val layers = Layers(copy.widgets.filter { it.type == WidgetType.IMAGE })
        fun selected(word: Int) = layers.paths(state.copy(modelId = "F410S", carBodyWord = word))
            .map { it.substringAfter('/').substringBefore('.') }
        assertEquals(listOf("body", "tail_close", "turn_left"), selected(0x100))
        assertEquals(listOf("body", "front_left_open", "tail_close", "turn_left+front_left"), selected(0x101))
        assertEquals(listOf("body+tail", "tail_open", "turn_left+tail"), selected(0x120))
        assertEquals(listOf("body+tail", "front_left_open", "tail_open", "turn_left+front_left+tail",
            "brake+front_left"), selected(0x2125))
        assertEquals(listOf("body+tail", "front_left_open", "tail_open"), selected(0x21))
        assertEquals(listOf("assets/body.png"), layers.paths(state.copy(powertrainCode = null)))
        assertEquals(listOf("assets/body.png"), layers.paths(state.copy(vehicleFresh = false, carBodyWord = 0xffff)))
        assertEquals(listOf("body", "tail_close"), selected(0))
    }

    @Test
    fun unsupportedNativeModelAndMissingSkinLeaveNoFiles() {
        val dir = temp.newFolder()
        val missingBody = car.copy(params = CarSkin.of(emptyMap()).params())
        val missingFile = car.copy(params = CarSkin.of(mapOf("body" to "assets/body.png")).params())
        for (source in listOf(car, missingBody, missingFile)) {
            assertThrows(IllegalArgumentException::class.java) {
                CarComponentTemplate.children(dir, source, "F410S")
            }
        }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
}
