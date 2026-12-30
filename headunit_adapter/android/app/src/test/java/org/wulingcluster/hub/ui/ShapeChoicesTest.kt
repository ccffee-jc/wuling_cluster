package org.wulingcluster.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.theme.EffectShape
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage

class ShapeChoicesTest {
    @Test
    fun allShapeChoicesAreUnlockedAndFitSmallComponentCanvases() {
        assertEquals(EffectShape.entries.size, shapeChoices.size)
        for ((key, name) in shapeChoices) {
            val node = createShape(key, 48, 40)
            assertTrue(node.isShapeNode)
            assertFalse(node.locked)
            assertEquals(name, node.label)
            assertTrue(node.width > 0 && node.height > 0)
            assertTrue(node.x >= 0 && node.y >= 0 && node.x + node.width <= 48 && node.y + node.height <= 40)
            val theme = ThemePackage(ThemeManifest("test", "测试", width = 48, height = 40), listOf(node))
            assertEquals(node, theme.scene.nodes[node.id])
        }
    }
}
