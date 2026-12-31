package org.wulingcluster.renderer

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveRenderLoadTest {
    private val load = AdaptiveRenderLoad()

    @Test
    fun highRateRenderPressureIsMeasuredAgainstBudgetAndAnIsolatedSlowFrameDoesNotLatch() {
        val active = RenderStats(frameLimit = 60, drawFps = 30f, frameP95Ms = 28)
        repeat(20) {
            load.observe(active)
            load.observe(active.copy(frameP95Ms = 12))
            assertEquals(16L, load.roadMs)
        }
        repeat(3) { load.observe(active) }
        assertEquals(200L, load.previewMs)
        assertEquals(16L, load.roadMs)
        for (expected in listOf(22L, 25L, 33L)) {
            load.observe(active)
            assertEquals(expected, load.roadMs)
        }
        repeat(30) { load.observe(active) }
        assertEquals(33L, load.roadMs)
        repeat(8) { load.observe(active.copy(frameLimit = 30)) }
        assertEquals(16L, load.roadMs)
        assertEquals(0, load.tier)
    }

    @Test
    fun cpuPressureReducesPreviewAndDecorationsBeforeTouchingRoadOrMotion() {
        val busy = RenderStats(cpuPercent = 85f)
        val clear = RenderStats(cpuPercent = 65f)
        fun checkTier(tier: Int, wallpaperFps: Int) {
            assertEquals(tier, load.tier)
            assertEquals(16L, load.roadMs)
            assertEquals(16L, load.motionMs)
            assertEquals(listOf(100L, 200L, 500L)[tier], load.previewMs)
            assertEquals(listOf(100L, 250L, 1000L)[tier], load.ambientMs)
            assertEquals(wallpaperFps, load.wallpaperFps(0, 60, false, 0, false))
            assertEquals(minOf(wallpaperFps, 30), load.wallpaperFps(0, 30, false, 0, false))
            assertEquals(7, load.wallpaperFps(0, 7, false, 0, false))
        }

        repeat(2) { load.observe(busy) }
        checkTier(0, 60)
        load.observe(busy)
        checkTier(1, 15)
        repeat(3) { load.observe(busy) }
        checkTier(2, 8)
        repeat(3) { load.observe(clear) }
        checkTier(2, 8)
        load.observe(clear)
        checkTier(1, 15)
        repeat(4) { load.observe(clear) }
        checkTier(0, 60)
    }

    @Test
    fun sustainedDrawCostGraduallyLimitsMotionAndStableHeadroomRestoresIt() {
        fun draw(ms: Long, expected: Long) {
            load.observe(RenderStats(frameP95Ms = ms))
            assertEquals(expected, load.roadMs)
            assertEquals(expected, load.motionMs)
        }
        repeat(3) { draw(55, 16) }
        assertEquals(200L, load.previewMs)
        for (interval in listOf(22L, 25L, 33L, 40L, 50L, 67L)) draw(55, interval)
        repeat(10) { draw(55, 67) }
        // One good window and small variations around a step boundary must not flap.
        draw(15, 67)
        repeat(5) { draw(49, 67) }
        for (interval in listOf(67L, 40L, 25L, 16L)) draw(15, interval)
        repeat(15) { draw(15, 16) }
        assertEquals(0, load.tier)
    }

    @Test
    fun stallsOverrideTheWallpaperLimitAndHoldPosterForTenSeconds() {
        val stalled = RenderStats(longestWriteMs = 120f)
        repeat(2) {
            load.observe(stalled)
            assertEquals(16L, load.roadMs)
            assertEquals(5, load.wallpaperFps(0, 30, false, 0, false))
        }
        load.observe(stalled)
        assertEquals(125L, load.roadMs)
        assertEquals(100L, load.motionMs)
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
