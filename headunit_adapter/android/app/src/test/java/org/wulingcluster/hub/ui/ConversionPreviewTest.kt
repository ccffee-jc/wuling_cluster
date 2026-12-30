package org.wulingcluster.hub.ui

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.theme.*

class ConversionPreviewTest {
    @Test fun isolatedSceneKeepsChildRulesOrderAndItsOwnAssetDirectory() {
        val target = ClusterComponent.MUSIC.create("music", 1280, 480)
            .copy(x = 20, y = 60, parentId = "parent", anchor = 4, visible = false,
                pageFilter = 2, condition = "night")
        val outer = ThemeWidget("parent", "背景", WidgetType.GROUP, 0, 0, 880, 400, visible = false)
        val child = ThemeWidget("subtitle", "字幕", WidgetType.TEXT, 4, 13, 240, 30,
            parentId = target.id, condition = "media:playing")
        val original = ThemePackage(ThemeManifest("builtin", "测试"), listOf(child, outer, target), "/test/preview")
        val left = original.comparisonScene(target.id)
        val right = OfficialTemplates.convert(original, target.id, "F510S").copy(rootDirPath = "/test/tmp")
            .comparisonScene(target.id)
        assertEquals(listOf(child.id, target.id), left.widgets.map { it.id })
        assertEquals("/test/preview", left.rootDirPath)
        assertEquals("/test/tmp", right.rootDirPath)
        for (doc in listOf(left, right)) {
            assertEquals(target.width, doc.manifest.width)
            assertEquals(target.height, doc.manifest.height)
            val root = doc.scene.world.getValue(target.id)
            assertTrue(root.visible)
            assertEquals(0, root.x)
            assertEquals(0, root.y)
            assertEquals(-1, root.pageFilter)
            assertEquals("", root.condition)
            assertEquals(child, doc.scene.nodes[child.id])
            assertFalse("parent" in doc.scene.nodes)
        }
        assertFalse(original.scene.nodes.getValue(target.id).visible)
    }

    @Test fun noReflowOnNormalCanvasAndBoundedSamplingForLargeControls() {
        assertEquals(1280 to 480, conversionSize(1280, 480))
        assertEquals(210 to 8, conversionSize(210, 8))
        for ((w, h) in listOf(8192 to 8192, 1 to 8192, 4096 to 2160, 1 to 1)) {
            val (x, y) = conversionSize(w, h)
            assertTrue(x in 1..1280 && y in 1..1280 && x * y <= 614400)
        }
    }

    @Test fun heatComparesArgbAndDistinguishesMissingContentFromIdenticalContent() {
        val heat = IntArray(3)
        val diff = ConversionDifference()
        diff.row(intArrayOf(0,1,0), intArrayOf(0,0,0), heat)
        assertEquals(0, diff.changed)
        assertFalse(diff.beforeVisible || diff.afterVisible)
        assertTrue(diff.summary(3, 1).contains("没有内容"))
        diff.row(intArrayOf(-1,-1,0), intArrayOf(0,0,0), heat)
        assertTrue(diff.beforeVisible && !diff.afterVisible)
        assertEquals(2, diff.changed)
        assertNotEquals(heat[0], heat[2])
        assertTrue(diff.summary(3, 2).contains("转换后没有可见内容"))
        diff.row(intArrayOf(-1,-1,-1), intArrayOf(-1,-2,0x77ffffff), heat)
        assertEquals(4, diff.changed)
        assertTrue(diff.afterVisible)
        assertTrue(diff.summary(3, 3).contains("44.44%"))
    }
}
