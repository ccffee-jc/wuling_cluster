package org.wulingcluster.hub.theme

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.theme.DYNAMIC_COVER
import org.wulingcluster.theme.DYNAMIC_COVER_AMBIENT
import org.wulingcluster.theme.TargetProfile
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage

/** 整屏音乐 v2.0 随 APK 打包（assets/builtin_themes/music_fullscreen_stage），校验资源完整且可独立解析。 */
class BundledMusicThemeTest {
    private fun assetDir(): File =
        listOf(
                File("src/main/assets/builtin_themes/music_fullscreen_stage"),
                File("app/src/main/assets/builtin_themes/music_fullscreen_stage"),
            )
            .firstOrNull { it.isDirectory }
            ?: error("找不到内置音乐主题资源目录")

    @Test
    fun bundledMusicThemeParsesAndPassesSceneChecks() {
        val dir = assetDir()
        val manifest = ThemeManifest.fromJson(JSONObject(File(dir, "manifest.json").readText()))
        assertEquals("music_fullscreen_stage", manifest.id)
        assertEquals("2.0.0", manifest.version)
        assertEquals("F510C", manifest.modelId)
        assertEquals(1280, manifest.width)
        assertEquals(480, manifest.height)
        assertEquals(2, manifest.schemaVersion)

        val widgets = ThemePackage.parseWidgets(JSONObject(File(dir, "layout.json").readText()), manifest.schemaVersion)
        assertEquals(28, widgets.size)
        assertEquals(DYNAMIC_COVER_AMBIENT, widgets.single { it.id == "bg" }.dynamic)
        assertEquals(DYNAMIC_COVER, widgets.single { it.id == "cover" }.dynamic)

        val imageAssets =
            widgets
                .flatMap { listOf(it.assetDark, it.assetLight) }
                .filter { it.isNotBlank() }
                .distinct()
        assertTrue(imageAssets.isNotEmpty())
        imageAssets.forEach { path -> assertTrue("缺少内置素材 $path", File(dir, path).isFile) }

        val pkg = ThemePackage(manifest, widgets, dir.absolutePath)
        assertTrue(pkg.usesMediaAmbient)
        assertTrue(pkg.usesMediaCover)
        val profile = TargetProfile("music_fullscreen_stage_check", 1280, 480, listOf(0, 1, 2, 4, 5), emptyMap())
        assertTrue(pkg.scene.problems(profile).toString(), pkg.scene.problems(profile).isEmpty())
    }
}
