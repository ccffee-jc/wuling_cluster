package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test

class VideoOverlayGridTest {
    @Test fun cachedLampsDoNotOverwriteOtherLayersOrUnchangedScanlines() {
        val hud = PriorityGrid()
        val output = PriorityGrid()
        val dirty = DirtyRects(1280, 480)
        hud.begin(dirty)
        hud.mark(0, 0, 16, 4)
        hud.mark(0, 12, 16, 16)
        output.begin(dirty)
        output.mark(0, 4, 16, 8)
        output.mark(16, 0, 32, 16)
        output.mergeFrom(hud)
        output.mergeFrom(hud)
        assertEquals(2, output.count)
        assertEquals(0xcf, output.blocks[0].toInt() and 255)

        // Erase only the bottom half of a single MCU on both surfaces.
        dirty.reset(false)
        dirty.add(0, 8, 16, 16)
        hud.begin(dirty)
        output.begin(dirty)
        hud.mark(0, 8, 16, 10)
        output.mergeFrom(hud)
        assertEquals(0x1f, output.blocks[0].toInt() and 255)
        assertEquals(2, output.count)
        assertEquals(0x13, hud.blocks[0].toInt() and 255)

        dirty.reset(true)
        output.begin(dirty)
        output.mergeFrom(hud)
        assertArrayEquals(hud.blocks, output.blocks)
        assertEquals(1, output.count)
        hud.begin(dirty)
        output.begin(dirty)
        output.mergeFrom(hud)
        assertEquals(0, output.count)
    }

    @Test fun movieInvalidationDoesNotEraseTheOverlayDamage() {
        val hud = DirtyRects(1280, 480)
        val output = DirtyRects(1280, 480)
        output.reset(false)
        output.add(123, 19, 137, 50)
        hud.copyFrom(output)
        output.add(0, 0, 1280, 480)
        assertTrue(output.full)
        assertFalse(hud.full)
        assertEquals(1, hud.count)
        assertTrue(hud.contains(112, 18, 144, 50))
        hud.copyFrom(output)
        assertTrue(hud.full)
        assertEquals(0, hud.count)
    }
}
