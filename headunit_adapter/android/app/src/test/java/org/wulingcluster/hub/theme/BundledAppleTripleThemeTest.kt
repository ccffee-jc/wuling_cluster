package org.wulingcluster.hub.theme

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.theme.ClusterComponent
import org.wulingcluster.theme.DYNAMIC_COVER
import org.wulingcluster.theme.DYNAMIC_COVER_AMBIENT
import org.wulingcluster.theme.TargetProfile
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage

/** Apple 三栏仪表随 APK 打包（assets/builtin_themes/apple_triple_cluster），校验资源完整且可独立解析。 */
class BundledAppleTripleThemeTest {
    private fun assetDir(): File =
        listOf(
                File("src/main/assets/builtin_themes/apple_triple_cluster"),
                File("app/src/main/assets/builtin_themes/apple_triple_cluster"),
            )
            .firstOrNull { it.isDirectory }
            ?: error("找不到内置 Apple 三栏主题资源目录")

    @Test
    fun bundledAppleTripleThemeParsesAndPassesSceneChecks() {
        val dir = assetDir()
        val manifest = ThemeManifest.fromJson(JSONObject(File(dir, "manifest.json").readText()))
        assertEquals("apple_triple_cluster", manifest.id)
        assertEquals("1.0.2", manifest.version)
        assertEquals("F510C", manifest.modelId)
        assertEquals(1280, manifest.width)
        assertEquals(480, manifest.height)
        assertEquals(2, manifest.schemaVersion)
        assertEquals(4, manifest.minRuntime)
        assertEquals(10004, manifest.minAppVersionCode)

        val widgets = ThemePackage.parseWidgets(JSONObject(File(dir, "layout.json").readText()), manifest.schemaVersion)
        assertEquals(84, widgets.size)
        val byId = widgets.associateBy { it.id }
        assertEquals(ClusterComponent.CAR, byId.getValue("tpms_car").component)
        assertEquals("fuel_gauge_percent", byId.getValue("f_fuel_bar").binding)
        assertEquals(DYNAMIC_COVER_AMBIENT, byId.getValue("bg").dynamic)
        assertEquals(DYNAMIC_COVER, byId.getValue("cover").dynamic)
        assertEquals("fonts/BarlowCondensed-SemiBold.ttf", byId.getValue("speed_val").fontPath)
        assertEquals("nav.card", byId.getValue("map_card").visual)
        assertTrue(byId.getValue("map_card").paramsValue.bool("showTrafficLight", false))
        assertEquals(setOf(0, 1, 2, 4), widgets.filter { it.pageFilter >= 0 }.map { it.pageFilter }.toSet())

        val assets = JSONObject(File(dir, "resources.json").readText()).getJSONArray("resources")
        for (i in 0 until assets.length()) {
            val path = assets.getJSONObject(i).getString("path")
            assertTrue("缺少内置资源 $path", File(dir, path).isFile)
        }

        val pkg = ThemePackage(manifest, widgets, dir.absolutePath)
        assertTrue(pkg.usesMediaAmbient)
        assertTrue(pkg.usesMediaCover)
        val profile = TargetProfile("apple_triple_cluster_check", 1280, 480, listOf(0, 1, 2, 4, 5), emptyMap())
        assertTrue(pkg.scene.problems(profile).toString(), pkg.scene.problems(profile).isEmpty())
    }
}
