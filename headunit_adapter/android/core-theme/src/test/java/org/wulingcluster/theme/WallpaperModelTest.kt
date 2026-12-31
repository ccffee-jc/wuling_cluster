package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

class WallpaperModelTest {
    @Test fun mixedPlaylistSurvivesExportAndAllMediaAreChecked() {
        val first = WallpaperStyle(asset = "assets/first.png")
        val last = first.copy(asset = "assets/last.jpg", dim = 42)
        val sequence = WallpaperRule("default", first, listOf(video, last), 15)
        val doc = Wallpaper(listOf(sequence))
        val pkg = ThemePackage(manifest, listOf(bg.copy(wallpaper = doc)), tmp.newFolder().absolutePath)
        assertTrue(pkg.assets().containsAll(listOf(first.asset, last.asset, video.asset, video.poster)))
        for (path in pkg.assets()) File(pkg.rootDirPath, path).apply { parentFile?.mkdirs(); writeText(path) }
        val storage = ThemeArchive(tmp.newFolder(), videoDuration = { 3_000L })
        val data = ByteArrayOutputStream()
        storage.exportZip(pkg, data)
        val copy = storage.importZip(data.toByteArray().inputStream())
        assertEquals(doc, copy.widgets.single().wallpaper)
        assertEquals(listOf(first, video, last), copy.widgets.single().wallpaper!!.rules.single().styles)
        assertTrue(File(pkg.rootDirPath, last.asset).delete())
        assertThrows(IllegalArgumentException::class.java) { storage.checkResources(pkg) }
        assertThrows(IllegalArgumentException::class.java) { sequence.copy(intervalSeconds = 0) }
        assertThrows(IllegalArgumentException::class.java) { sequence.copy(additionalStyles = List(20) { first }) }
    }

    @get:Rule val tmp = TemporaryFolder()
    private val video = WallpaperStyle(
        kind = "video", asset = "videos/test.mp4", poster = "assets/poster.jpg",
        color = "#123456", endColor = "#AABBCCDD", fit = "fit", zoom = 3.5f,
        offsetX = -1f, offsetY = .24f, rotation = 270, flipX = true, flipY = true,
        dim = 80, brightness = -5, contrast = 55, saturation = -25, temperature = 95, hue = 325,
        blur = 7, opacity = 85, vignette = 90, overlay = "#991100", overlayOpacity = 32,
        shade = "edges", shadeAmount = 15, startMs = 1_500L, endMs = 3_000L, speed = 1.25f,
        fps = 10, loop = false,
    )
    private val photo = WallpaperStyle(asset = "assets/day.png")
    private val wall = Wallpaper(listOf(WallpaperRule("navigation+night", video), WallpaperRule(style = photo)), false)
    private val bg = ThemeWidget("bg", "背景", WidgetType.BACKGROUND, 0, 0, 1280, 480, wallpaper = wall)
    private val manifest = ThemeManifest("wall", "壁纸")

    @Test fun rulesMatchStockVehicleDataInPriorityOrder() {
        for (id in listOf("F510S", "F510C")) {
            val s = StandardVehicleState(modelId = id)
            val special = WallpaperRule("eco_plus+night", photo)
            val charging = WallpaperRule("charging", video)
            val priority = Wallpaper(listOf(charging, special, WallpaperRule("parked", photo)))
            val sample = s.copy(driveMode = "e", activeLamps = listOf("charging_status"))
            assertEquals(video, priority.resolve(sample, dark = true, navigating = false))
            assertEquals(photo, priority.resolve(sample.copy(gear = "D"), true, false))
            assertNull(priority.resolve(sample.copy(gear = "D", driveMode = "E"), true, false))
            assertNull(priority.resolve(sample.copy(gearValid = false), false, false))
            assertTrue(charging.matches(s.copy(driverAssist = DriverAssistState(0L, 0L, 3)), false, false))
            assertFalse(charging.matches(s.copy(activeLamps = listOf("charging_line")), true, true))
            assertFalse(charging.matches(s.copy(driverAssist = DriverAssistState(0L, 0L, 4)), true, true))
            assertTrue(WallpaperRule("driving").matches(s.copy(gear = "D"), true, true))
            assertTrue(WallpaperRule("sport+day").matches(s.copy(driveMode = "S"), false, false))
            assertTrue(WallpaperRule("normal").matches(s, true, false))
            assertTrue(WallpaperRule("eco").matches(s.copy(driveMode = "E"), true, false))
            assertEquals(video, wall.resolve(s, true, true))
            assertEquals(photo, wall.resolve(s, false, true))
            assertEquals(photo, wall.resolve(s, true, false))
        }
    }

    @Test fun roundTripKeepsAllOptionsWithoutChangingLegacyNodes() {
        val old = bg.copy(wallpaper = null)
        assertFalse(old.toJson().has("wallpaper"))
        assertEquals(old, SceneFormat.decode(SceneFormat.encode(old)))
        val nav = bg.copy(type = WidgetType.INSTRUMENT, component = ClusterComponent.NAV_BACKDROP)
        for (w in listOf(bg, nav)) {
            val restored = SceneFormat.decode(SceneFormat.encode(w))
            assertEquals(w, restored)
            val pkg = ThemePackage(manifest, listOf(restored))
            assertEquals(1, pkg.scene.nodes.size)
            assertTrue(pkg.usesNavigationWidgets)
            assertEquals(setOf("assets/day.png", "assets/poster.jpg"), restored.imagePaths().toSet())
            assertEquals(setOf("videos/test.mp4", "assets/day.png", "assets/poster.jpg"), pkg.assets().toSet())
        }
    }

    @Test fun rejectsMalformedEffectsAndInvalidTargets() {
        fun invalid(action: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { action() }
        invalid { video.copy(speed = 0f) }
        invalid { video.copy(dim = 101) }
        invalid { video.copy(startMs = video.endMs) }
        assertEquals(60, video.copy(fps = 60).fps)
        invalid { video.copy(fps = 61) }
        invalid { photo.copy(offsetY = Float.NaN) }
        invalid { photo.copy(zoom = 6f) }
        invalid { photo.copy(overlay = "#GHI") }
        invalid { photo.copy(asset = "videos/img.mp4") }
        invalid { WallpaperRule("invalid", photo) }
        invalid { Wallpaper(listOf(WallpaperRule(), WallpaperRule("day"))) }
        invalid { Wallpaper(listOf(WallpaperRule("day"), WallpaperRule("day"))) }
        invalid { ThemePackage(manifest, listOf(bg.copy(type = WidgetType.LAMP))).scene }
        invalid { ThemePackage(manifest, listOf(bg.copy(width = 8192))).scene }
        assertEquals(1, ThemePackage(manifest.copy(minRuntime = 4), listOf(bg)).scene.nodes.size)
        for (unsupported in listOf(0, ThemeManifest.SUPPORTED_RUNTIME + 1)) {
            invalid { ThemePackage(manifest.copy(minRuntime = unsupported), listOf(bg)).scene }
        }
    }

    @Test fun rejectsUnreadableExportsAndFutureRuntimeBeforeDowngrade() {
        val root = tmp.newFolder()
        val storage = ThemeArchive(root)
        val dir = File(root, manifest.id)
        val source = ThemePackage(manifest, listOf(bg.copy(wallpaper = null)), dir.absolutePath)
        val current = storage.save(source.copy(manifest = manifest.copy(minRuntime = 4)))
        assertEquals(4, current.manifest.minRuntime)
        assertEquals(10004, current.manifest.minAppVersionCode)
        assertEquals("1.0.4", current.manifest.minAppVersionName)
        val future = source.copy(manifest = manifest.copy(minRuntime = ThemeManifest.SUPPORTED_RUNTIME + 1))
        assertThrows(IllegalArgumentException::class.java) { storage.save(future) }
        assertThrows(IllegalArgumentException::class.java) { storage.exportZip(future, ByteArrayOutputStream()) }
        val oversized = source.copy(widgets = listOf(source.widgets.single().copy(label = "x".repeat(4 * 1024 * 1024))))
        val error = assertThrows(IllegalArgumentException::class.java) {
            storage.exportZip(oversized, ByteArrayOutputStream())
        }
        assertTrue(error.message.orEmpty().contains("layout.json"))
    }

    @Test fun sourceAndVariantIncludePosterAndVideoAndPromoteRuntime() {
        val dir = tmp.newFolder()
        val pkg = ThemePackage(manifest, listOf(bg), dir.absolutePath)
        for (path in pkg.assets()) File(dir, path).apply { parentFile?.mkdirs(); writeText(path) }
        val variantFile = File(dir, "variants/alt.json")
        variantFile.parentFile?.mkdirs()
        variantFile.writeText(pkg.toLayoutJson().put("width", 1280).put("height", 480).toString())
        val main = pkg.copy(manifest = manifest.copy(variants = mapOf("F510C" to "variants/alt.json")),
            widgets = listOf(bg.copy(wallpaper = null)))
        val storage = ThemeArchive(tmp.newFolder(), videoDuration = { 3_000L })
        val bytes = ByteArrayOutputStream()
        storage.exportZip(main, bytes)
        val copy = storage.importZip(bytes.toByteArray().inputStream())
        assertEquals(3, copy.manifest.minRuntime)
        assertEquals(10002, copy.manifest.minAppVersionCode)
        assertEquals("1.0.2", copy.manifest.minAppVersionName)
        assertEquals(bg, copy.variant("F510C").widgets.single())
        assertEquals(pkg.assets().toSet(), copy.variant("F510C").assets().toSet())
        assertEquals(3, storage.save(copy).manifest.minRuntime)
        // 删掉变体不降低导入清单声明的版本下限。原始无壁纸布局仍可声明运行时 2。
        val retained = copy.manifest.copy(variants = emptyMap())
        assertEquals(retained, storage.save(copy.copy(manifest = retained)).manifest)
        val plain = storage.save(copy.copy(manifest = manifest))
        assertEquals(2, plain.manifest.minRuntime)
        assertEquals(1, plain.manifest.minAppVersionCode)
        for (path in pkg.assets()) assertEquals(path, File(copy.rootDirPath, path).readText())
        assertThrows(IllegalArgumentException::class.java) {
            ThemeArchive(tmp.newFolder(), videoDuration = { 2_999L }).checkResources(pkg)
        }
        assertThrows(IllegalArgumentException::class.java) {
            storage.checkResources(pkg.copy(widgets = listOf(bg.copy(wallpaper =
                Wallpaper(listOf(WallpaperRule(style = video.copy(poster = ""))))))))
        }
        File(dir, video.asset).delete()
        assertThrows(IllegalArgumentException::class.java) { storage.checkResources(pkg) }
    }
}
