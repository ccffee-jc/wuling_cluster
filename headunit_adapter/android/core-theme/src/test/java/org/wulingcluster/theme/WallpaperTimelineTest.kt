package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WallpaperTimelineTest {
    @Test
    fun highFpsToleratesShortDecoderBurstJitter() {
        val timeline = WallpaperTimeline(startMs = 0L, endMs = 0L, durationMs = 10_000L, speed = 1f)
        // First frame at 0 us
        assertEquals(0L, timeline.select(ptsUs = 0L, elapsedUs = 0L, fps = 60))
        // Frame at 16,667 us arrives after a 35 ms decoder burst (18.3 ms late, < 45 ms high-fps tolerance)
        assertNotNull(timeline.select(ptsUs = 16_667L, elapsedUs = 35_000L, fps = 60))
        // Frame arriving >= 45 ms late is still dropped as LATE to avoid falling behind wall-clock
        assertNull(timeline.select(ptsUs = 33_333L, elapsedUs = 80_000L, fps = 60))
        assertEquals(VideoDrop.LATE, timeline.skipped)
    }

    @Test
    fun standardFpsKeepsStrictOnePeriodLateThreshold() {
        val timeline = WallpaperTimeline(startMs = 0L, endMs = 0L, durationMs = 10_000L, speed = 1f)
        assertEquals(0L, timeline.select(ptsUs = 0L, elapsedUs = 0L, fps = 30))
        // 30 fps period is 33,334 us; 34 ms late should be dropped as LATE
        assertNull(timeline.select(ptsUs = 33_334L, elapsedUs = 68_000L, fps = 30))
        assertEquals(VideoDrop.LATE, timeline.skipped)
    }
}
