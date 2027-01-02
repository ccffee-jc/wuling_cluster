package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThemeStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 10, 30, 220, 120,
        binding = "speed_kmh", topSafety = true)
    private val base = ThemePackage(ThemeManifest("aurora", "极光"), listOf(speed))

    private fun zip(pkg: ThemePackage) = ByteArrayOutputStream().also {
        ThemeArchive(tmp.newFolder()).exportZip(pkg, it)
    }.toByteArray().inputStream()

    @Test fun declaredCompatibilityPersistsAcrossImportsAndIdCollisions() {
        val all = listOf("F510S", "F510C", "F410S")
        val m = base.manifest.copy(
            version = "1.2.3", supportedModels = all, minAppVersionCode = 10300,
            minAppVersionName = "1.3.0", thirdPartyNotices = listOf("示例字体许可"),
        )
        val archive = ThemeArchive(tmp.newFolder())
        val first = archive.importZip(zip(base.copy(manifest = m)))
        val copy = archive.importZip(zip(first))
        assertNotEquals(first.manifest.id, copy.manifest.id)
        assertEquals(m, archive.load(File(copy.rootDirPath)).manifest.copy(id = m.id))
        for (model in all + "MULTI_XG10") m.checkCompatibility(model, 10300)
        assertThrows(IllegalArgumentException::class.java) { m.checkCompatibility("F510S", 10299) }
        assertThrows(IllegalArgumentException::class.java) { m.checkCompatibility("FUTURE", 10300) }
    }

    @Test fun legacyAndAdvancedFeaturesGetAppropriateVersionFloors() {
        val legacy = ThemeManifest.fromJson(parseThemeJson("""{"id":"example","name":"示例"}"""))
        assertTrue(legacy.supportedModels.isEmpty())
        legacy.checkCompatibility("F410S", 1)
        assertEquals(1, base.portableManifest().minAppVersionCode)
        val variantsDir = tmp.newFolder()
        val file = File(variantsDir, "variants/s.json")
        file.parentFile!!.mkdirs()
        val wallpaper = Wallpaper(listOf(WallpaperRule(style = WallpaperStyle(kind = "solid"))))
        val bg = ThemeWidget("background", "背景", WidgetType.BACKGROUND, 0, 0, 1280, 480, wallpaper = wallpaper)
        file.writeText(base.copy(widgets = listOf(bg, speed)).toLayoutJson()
            .put("width",1280).put("height",480).toString())
        val pkg = base.copy(
            rootDirPath = variantsDir.absolutePath,
            manifest = base.manifest.copy(variants = mapOf("F510S" to "variants/s.json")),
        )
        val expected = pkg.manifest.copy(minRuntime = 3, minAppVersionCode = 10002, minAppVersionName = "1.0.2")
        assertEquals(expected, ThemeArchive(tmp.newFolder()).importZip(zip(pkg)).manifest)
        for (widget in listOf(
            bg.copy(wallpaper = null, dynamic = DYNAMIC_COVER_AMBIENT),
            bg.copy(wallpaper = null, borderWidth = 1f),
            ClusterComponent.CAR.create("car", 1280, 480),
        )) {
            val manifest = base.copy(widgets = listOf(widget, speed)).portableManifest()
            assertEquals(10002, manifest.minAppVersionCode)
            assertEquals(2, manifest.minRuntime)
        }
    }

    @Test fun legacyLyricLinesRemainCompatibleUnlessUsingNewFeatures() {
        val line = ThemeWidget("line", "歌词", WidgetType.TEXT, 330, 100, 400, 40)
        for (offset in -4..4) {
            val source = LyricBindings.key(offset)
            val doc = base.copy(widgets = listOf(speed, line.copy(binding = source)))
            val restored = ThemeArchive(tmp.newFolder()).importZip(zip(doc))
            assertEquals(source, restored.widgets.last().binding)
            val m = restored.manifest
            val extended = offset !in -1..1
            assertEquals(2, m.schemaVersion)
            assertEquals(if (extended) 5 else 2, m.minRuntime)
            assertEquals(if (extended) 10004 else 1, m.minAppVersionCode)
            m.checkCompatibility("F510S", 10004)
            if (extended) {
                assertEquals("1.0.4", m.minAppVersionName)
                assertThrows(IllegalArgumentException::class.java) { m.checkCompatibility("F510S", 10003) }
            }
        }
        val ellipsis = line.copy(binding = "media_lyric_current", overflow = "ellipsis")
        val restored = ThemeArchive(tmp.newFolder()).importZip(zip(base.copy(widgets = listOf(speed, ellipsis))))
        assertEquals("ellipsis", restored.widgets.last().overflow)
        assertEquals(5, restored.manifest.minRuntime)
        assertEquals(10004, restored.manifest.minAppVersionCode)
    }

    @Test fun detectsDistantLyricsInConditionsVariantsAndRequiredSignals() {
        val line = ThemeWidget("line", "歌词", WidgetType.TEXT, 330, 100, 400, 40)
        val required = base.manifest.copy(requiredSignals = listOf("media.lyric_next_2"))
        assertEquals(5, base.copy(manifest = required).portableManifest().minRuntime)
        val state = StateStyle(listOf("missing:media.lyric_prev_3"), hidden = true)
        val variant = listOf(speed, line.copy(effects = WidgetEffects(states = listOf(state))))
        val dir = tmp.newFolder()
        val file = File(dir, "variants/s.json")
        file.parentFile!!.mkdirs()
        file.writeText(base.copy(widgets = variant).toLayoutJson()
            .put("width", 1280).put("height", 480).toString())
        val archive = ThemeArchive(tmp.newFolder())
        val restored = archive.importZip(zip(base.copy(
            rootDirPath = dir.absolutePath,
            manifest = base.manifest.copy(variants = mapOf("F510S" to "variants/s.json")),
        )))
        assertEquals(5, restored.manifest.minRuntime)
        assertEquals(variant, restored.variant("F510S").widgets)

        // A later Runtime 4 feature must never override a higher floor.
        val hidden = line.copy(visible = false, condition = "has:media.lyric_next_4")
        val fallback = line.copy(id = "alert", binding = "alert.title")
        assertEquals(5, base.copy(widgets = listOf(speed, hidden, fallback)).portableManifest().minRuntime)
    }

    @Test fun storeNeverRelaxesAnArchivesRequirements() {
        val minimum = base.manifest.copy(
            minAppVersionCode = 20000, minAppVersionName = "2.0.0",
            supportedModels = listOf("F510C", "F510S"),
        )
        val merged = minimum.catalogueVersion("2.1.0",listOf("F510C", "F410S"), 1, "")
        assertEquals("2.1.0", merged.version)
        assertEquals(listOf("F510C"), merged.supportedModels)
        assertEquals(20000, merged.minAppVersionCode)
        assertEquals("2.0.0", merged.minAppVersionName)
        assertThrows(IllegalArgumentException::class.java) {
            minimum.catalogueVersion("1.0.0", listOf("F410S"), 1, "")
        }
    }

    @Test fun opaqueNightCoverRequiresAnotherUnobscuredSpeedDisplay() {
        val profile = TargetProfile("F510S", 1280, 480, listOf(0), emptyMap())
        val cover = ThemeWidget("cover", "色块", WidgetType.BACKGROUND, 0, 0, 480, 200,
            topSafety = true, cornerRadius = 0f, condition = "night")
        val invalid = base.copy(widgets = listOf(speed, cover))
        assertEquals(listOf("夜间车速被完全遮挡"), invalid.scene.problems(profile))
        val visible = invalid.copy(widgets = invalid.widgets + speed.copy(id = "second", x = 560))
        assertTrue(visible.scene.problems(profile).isEmpty())
    }

    @Test fun cancelledInstallLeavesLocalLibraryIntact() {
        val root = tmp.newFolder()
        val archive = ThemeArchive(root)
        val installed = archive.importZip(zip(base))
        assertThrows(IllegalArgumentException::class.java) {
            archive.importZip(zip(base), requireV2 = true) {
                val updated = it.manifest.catalogueVersion("1.3.0",listOf("F510C"), 10003, "1.0.3")
                updated.checkCompatibility("F510S", 10003)
                updated
            }
        }
        assertEquals(listOf(installed.manifest.id), root.list()!!.toList())
        assertEquals(installed, archive.load(File(installed.rootDirPath)))
    }

    @Test fun stagedImportOverwriteRequiresVersionChangeAndPreservesId() {
        val root = tmp.newFolder()
        val archive = ThemeArchive(root)
        val first = archive.importZip(zip(base.copy(manifest = base.manifest.copy(version = "1.0.0"))))
        assertEquals("aurora", first.manifest.id)
        assertEquals("五菱车友", first.manifest.author)
        assertEquals("#ccffee", BuiltInPresets.f510sAmapNavVector().manifest.author)
        assertEquals("#ccffee", BuiltInPresets.f510sL31AuroraWing().manifest.author)

        val updatedPkg = base.copy(manifest = base.manifest.copy(name = "极光新版", version = "1.0.0"))
        val staged = archive.stageImportZip(zip(updatedPkg))
        assertTrue(staged.hasIdConflict)
        assertEquals("aurora", staged.existing?.manifest?.id)

        // 相同版本号禁止覆盖，且暂存与旧版均保持完好以便用户改版本号重试
        assertThrows(IllegalArgumentException::class.java) {
            archive.commitStagedImport(staged, overwrite = true, versionOverride = "1.0.0")
        }
        assertEquals("极光", archive.load(File(root, "aurora")).manifest.name)

        // 修改版本号后原子覆盖，保留原 ID 且不产生副本
        val overwritten = archive.commitStagedImport(staged, overwrite = true, versionOverride = "1.0.1")
        assertEquals("aurora", overwritten.manifest.id)
        assertEquals("极光新版", overwritten.manifest.name)
        assertEquals("1.0.1", overwritten.manifest.version)
        assertEquals(listOf("aurora"), root.listFiles()!!.filter { !it.name.startsWith(".") }.map { it.name })

        // 选择新增副本时保留旧版并生成新 ID
        val stagedCopy = archive.stageImportZip(zip(updatedPkg))
        assertTrue(stagedCopy.hasIdConflict)
        val copy = archive.commitStagedImport(stagedCopy, overwrite = false)
        assertNotEquals("aurora", copy.manifest.id)
        assertEquals("1.0.1", archive.load(File(root, "aurora")).manifest.version)

        // 版本号递增工具边界检查
        assertEquals("1.0.1", nextThemeVersion("1.0.0"))
        assertEquals("1.1.0", nextThemeVersion("1.0.9999"))
        assertEquals("1.0.1", nextThemeVersion("invalid"))
    }

    @Test fun packagedThemesRemainPortable() {
        val dir = File("../app/src/main/assets/builtin_themes")
        val archive = ThemeArchive(tmp.newFolder())
        for (id in BuiltInPresets.BUNDLED_THEME_IDS) {
            val original = archive.load(File(dir,id))
            val restored = archive.importZip(zip(original))
            assertNotEquals(id, restored.manifest.id)
            assertEquals(original.widgets, restored.widgets)
            assertEquals(original.assets(), restored.assets())
            assertEquals(id, original.manifest.minRuntime, restored.manifest.minRuntime)
            assertEquals(id, maxOf(10002, original.manifest.minAppVersionCode), restored.manifest.minAppVersionCode)
        }
    }
}
