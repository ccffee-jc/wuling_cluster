package org.wulingcluster.renderer

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveRenderLoadTest {
    private val load = AdaptiveRenderLoad()

    @Test
    fun roadAndWallpaperRespondToSustainedPressureAndRecoverOneTierAtATime() {
        val busy = RenderStats(cpuPercent = 85f)
        val clear = RenderStats(cpuPercent = 65f)
        fun checkTier(tier: Int, roadMs: Long, wallpaperFps: Int) {
            assertEquals(tier, load.tier)
            assertEquals(roadMs, load.roadMs)
            assertEquals(wallpaperFps, load.wallpaperFps(0, 30, false, 0, false))
            assertEquals(7, load.wallpaperFps(0, 7, false, 0, false))
        }

        repeat(2) { load.observe(busy) }
        checkTier(0, 50, 30)
        load.observe(busy)
        checkTier(1, 80, 15)
        repeat(3) { load.observe(busy) }
        checkTier(2, 125, 8)
        repeat(9) { load.observe(clear) }
        checkTier(2, 125, 8)
        load.observe(clear)
        checkTier(1, 80, 15)
        repeat(10) { load.observe(clear) }
        checkTier(0, 50, 30)
    }

    @Test
    fun stallsOverrideTheWallpaperLimitAndHoldPosterForTenSeconds() {
        val stalled = RenderStats(longestWriteMs = 120f)
        repeat(2) {
            load.observe(stalled)
            assertEquals(5, load.wallpaperFps(0, 30, false, 0, false))
        }
        load.observe(stalled)
        assertEquals(0, load.wallpaperFps(100, 30, false, 0, false))
        assertEquals("sustained-write", load.wallpaperReason)
        load.observe(RenderStats())
        assertEquals(0, load.wallpaperFps(10_099, 30, false, 0, false))
        assertEquals(15, load.wallpaperFps(10_100, 30, false, 0, false))
    }

    @Test
    fun jpegBudgetAndSendBackoffOverrideNormalCadence() {
        assertEquals(8, load.wallpaperFps(0, 30, false, 0, true))
        assertEquals(8, load.wallpaperFps(0, 30, false, 1, false))
        assertEquals(0, load.wallpaperFps(0, 30, false, 2, false))
        assertEquals("encode-failed", load.wallpaperReason)
        assertEquals(0, load.wallpaperFps(10_000, 30, true, 0, false))
        assertEquals("send-backoff", load.wallpaperReason)
    }
}
