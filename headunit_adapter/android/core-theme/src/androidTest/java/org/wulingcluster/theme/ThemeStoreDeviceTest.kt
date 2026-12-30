package org.wulingcluster.theme

import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class ThemeStoreDeviceTest {
    @Test fun publishAndInstallUseIndependentSnapshots() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = TargetProfile("F410S", 1280, 480, listOf(0, 1, 2, 4, 5), emptyMap())
        val repo = ThemeRepository(context, profile)
        val before = repo.getActiveThemeId()
        val draft = ThemePackage(
            ThemeManifest("sample", "示例", modelId = "F510C", supportedModels = listOf("F510C")),
            listOf(
                ThemeWidget("bg", "背景", WidgetType.BACKGROUND, 0, 0, 1280, 480,
                    zIndex = 0, colorDark = "#0E1526", colorLight = "#E9EFF5"),
                ThemeWidget("speed", "车速", WidgetType.TEXT, 480, 120, 320, 180,
                    fontSize = 114f, topSafety = true, binding = "speed_kmh"),
            ),
        )
        val local = repo.cloneTheme(draft, "本地原件")
        val id = local.manifest.id
        val out = File.createTempFile("store-", ".wctheme.zip", context.cacheDir)
        try {
            val models = listOf("F510S", "F510C", "F410S", "EQ100")
            val publication = repo.storeManifest(id).copy(
                supportedModels = models, version = "1.0.2", name = "分享版", author = "测试用户",
            )
            val (day, night) = repo.exportForStore(id, out, publication)
            ZipFile(out).use { zip ->
                val text = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
                val published = ThemeManifest.fromJson(parseThemeJson(text))
                assertEquals("MULTI_XG10", published.modelId)
                assertEquals(models, published.supportedModels)
            }
            assertFalse(day.contentEquals(night))
            for (data in listOf(day, night)) {
                val image = BitmapFactory.decodeByteArray(data, 0, data.size)!!
                assertEquals(1280, image.width)
                assertEquals(480, image.height)
                image.recycle()
            }
            val copy = out.inputStream().use {
                repo.importFromStore(it, "1.0.2", models, 1, "", "F410S")
            }
            try {
                assertNotEquals(id, copy.manifest.id)
                assertEquals("分享版", copy.manifest.name)
                assertEquals(models, copy.manifest.supportedModels)
                assertEquals("1.0.2", copy.manifest.version)
                assertEquals(local, repo.getTheme(id))
                assertEquals(before, repo.getActiveThemeId())
            } finally {
                repo.deleteTheme(copy.manifest.id)
            }
        } finally {
            repo.deleteTheme(id)
            out.delete()
        }
    }
}
