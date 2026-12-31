package org.wulingcluster.theme

import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState

class SceneTest {
    @get:Rule val tmp = TemporaryFolder()
    private val profile =
        TargetProfile(
            "F510S",
            1280,
            480,
            listOf(0, 1, 2, 4, 5),
            mapOf("turn_left" to "左", "turn_right" to "右"),
        )
    private val pkg = BuiltInPresets.f510sOemClean()
    private val ids = setOf("speed_val", "speed_unit")
    private val s = StandardVehicleState()

    @Test
    fun localCoordinatesUndoGroupingAndDuplication() {
        val grouped = pkg.group(ids, "group")
        ids.forEach { id ->
            val n = grouped.scene.world.getValue(id)
            assertEquals(pkg.scene.world.getValue(id), n.copy(parentId = ""))
        }
        val moved =
            grouped.copy(
                widgets =
                    grouped.widgets.map { if (it.id == "group") it.copy(x = it.x + 100) else it }
            )
        assertEquals(170, moved.scene.world.getValue("speed_val").x)
        val copy = moved.duplicate(setOf("group"))
        assertEquals(grouped.widgets.size + 3, copy.scene.nodes.size)
        assertEquals(170, moved.ungroup("group").scene.world.getValue("speed_val").x)
        assertThrows(IllegalArgumentException::class.java) {
            grouped.reparent(setOf("group"), "speed_val")
        }
    }

    @Test
    fun hitOrderUsesSafetyPassAndConditions() {
        val nodes =
            listOf(
                ThemeWidget("a", "a", WidgetType.TEXT, 0, 0, 100, 100, zIndex = 40),
                ThemeWidget(
                    "b",
                    "b",
                    WidgetType.IMAGE,
                    0,
                    0,
                    100,
                    100,
                    zIndex = 1,
                    topSafety = true,
                    condition = "on:trunk_open",
                ),
                ThemeWidget("c", "c", WidgetType.TEXT, 0, 0, 100, 100, zIndex = 60, pageFilter = 4),
                ThemeWidget("d", "d", WidgetType.VIDEO_SLOT, 0, 0, 100, 100, zIndex = 80),
            )
        val scene = pkg.copy(widgets = nodes).scene
        assertEquals("a", scene.hits(20f, 20f, s).first().id)
        assertEquals(
            "b",
            scene.hits(20f, 20f, s.copy(activeLamps = listOf("trunk_open"))).first().id,
        )
        assertEquals("c", scene.hits(20f, 20f, s.copy(curPage = 4)).first().id)
    }

    @Test
    fun ellipsisIsPortableOnlyForLyricText() {
        val lyric = ThemeWidget("line", "歌词", WidgetType.TEXT, 0, 0, 64, 32, overflow = "ellipsis",
            binding = LyricBindings.key(-4))
        assertEquals(lyric, SceneFormat.decode(SceneFormat.encode(lyric)))
        val oldFormat = SceneFormat.encode(lyric)
        oldFormat.getJSONArray("components").getJSONObject(1).put("source", "media.title")
        assertThrows(IllegalArgumentException::class.java) { SceneFormat.decode(oldFormat) }
        val unrelated = listOf(
            lyric.copy(binding = "media_title"), lyric.copy(binding = ""), lyric.copy(type = WidgetType.IMAGE)
        )
        for (invalid in unrelated) {
            assertThrows(IllegalArgumentException::class.java) { pkg.copy(widgets = listOf(invalid)).scene }
            assertThrows(IllegalArgumentException::class.java) { SceneFormat.encode(invalid) }
        }
    }

    @Test
    fun constraintsAndResize() {
        BuiltInPresets.all().forEach {
            assertTrue(it.scene.problems(profile).toString(), it.scene.problems(profile).isEmpty())
        }
        val smaller = pkg.forDisplay(profile.copy(width = 640, height = 240))
        assertEquals(35, smaller.scene.world.getValue("speed_val").x)
        assertTrue(pkg.scene.problems(profile.copy(height = 600)).isNotEmpty())
        assertTrue(pkg.scene.problems(profile.copy(signals = emptySet())).isNotEmpty())
        assertTrue(
            pkg.copy(widgets = pkg.widgets.filter { it.id != "speed_val" })
                .scene
                .problems(profile)
                .isNotEmpty()
        )
    }

    private fun export(pkg: ThemePackage): ByteArray {
        val stream = ByteArrayOutputStream()
        ThemeArchive(tmp.newFolder()).exportZip(pkg, stream)
        return stream.toByteArray()
    }

    @Test
    fun builtinsCanRoundTripThroughEmptyLibrary() {
        val archive = ThemeArchive(tmp.newFolder())
        for (item in BuiltInPresets.all() + pkg.group(ids, "group")) {
            val loaded = archive.importZip(export(item).inputStream())
            assertEquals(item.widgets, loaded.widgets)
            assertFalse(loaded.manifest.builtIn)
            assertEquals(loaded.widgets, archive.load(File(loaded.rootDirPath)).widgets)
        }
    }

    @Test
    fun rejectsInvalidArchivesAndVersions() {
        val root = tmp.newFolder()
        fun zip(name: String): InputStream {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use {
                it.putNextEntry(ZipEntry(name))
                it.write("invalid".toByteArray())
            }
            return out.toByteArray().inputStream()
        }
        for (path in
            listOf(
                "../escape.png",
                "assets/../../escape.png",
                "/wrong",
                "project.json",
                "unrecognized",
            )) {
            assertThrows(Exception::class.java) { ThemeArchive(root).importZip(zip(path)) }
            assertTrue(root.listFiles()!!.isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ThemePackage.parseWidgets(pkg.toLayoutJson(), 3)
        }
    }

    @Test
    fun localOemMigration() {
        val zip = File("../local_oem_themes/f510s_oem_1to1.wctheme.zip")
        Assume.assumeTrue(zip.exists())
        val a = ThemeArchive(tmp.newFolder())
        val legacy = a.importZip(zip.inputStream())
        assertEquals(81, legacy.widgets.size)
        val b = ThemeArchive(tmp.newFolder())
        val portable = export(legacy)
        val restored = b.importZip(portable.inputStream())
        assertEquals(legacy.widgets, restored.widgets)
        assertEquals(legacy.assets(), restored.assets())
        assertNotEquals(restored.manifest.id, b.importZip(portable.inputStream()).manifest.id)
        for (dark in listOf(true, false)) for (page in profile.pages) {
            val state = s.copy(curPage = page, themeDark = dark)
            fun visible(pkg: ThemePackage) = pkg.scene.ordered.filter { pkg.scene.shown(it, state) }
            assertEquals(visible(legacy), visible(restored))
        }
    }

    @Test
    fun deviceExport() {
        val zip = System.getenv("CLUSTER_TEST_EXPORT")
        Assume.assumeTrue(zip != null)
        val storage = ThemeArchive(tmp.newFolder())
        val imported = storage.importZip(File(zip!!).inputStream())
        assertEquals(81, imported.widgets.size)
        assertEquals(68, imported.assets().size)
        assertEquals("speed_kmh", imported.scene.nodes.getValue("oem_speed").binding)
    }
}
