package org.wulingcluster.renderer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiverPacingTest {
    private val auto = ClusterCompositorEngine.AUTO_JPEG_QUALITY
    private val pacing = ReceiverPacing().apply { bind(11) }

    private fun receipt(ms: Long, bytes: Int = 132_142, quality: Int = 90) =
        pacing.confirmed(11, ms, bytes, quality)

    @Test
    fun oneStartupStallAndIntermittentJitterCannotLowerTheCeiling() {
        receipt(230)
        repeat(20) { receipt(41) }
        assertEquals(41L, pacing.ackP75Ms)
        assertEquals(30, pacing.fps(30))
        assertEquals(23, pacing.fps(23))
        repeat(4) { receipt(160) }
        assertEquals(41L, pacing.ackP75Ms)
        assertEquals(0, pacing.tier)
        receipt(160)
        assertEquals(160L, pacing.ackP75Ms)
        assertEquals(0, pacing.tier)
        receipt(160)
        assertEquals(1, pacing.tier)
    }

    @Test
    fun slowWindowsReduceOneTierAtATimeAndCannotExceedTheLastTier() {
        repeat(4) { receipt(160) }
        for ((tier, fps, quality) in listOf(
            Triple(1, 25, 86), Triple(2, 20, 82), Triple(3, 15, 78), Triple(4, 10, 72)
        )) {
            assertEquals(tier - 1, pacing.tier)
            receipt(160)
            assertEquals(tier, pacing.tier)
            assertEquals(fps, pacing.fps(30))
            assertEquals(quality, pacing.targetQuality(auto, true))
            assertEquals(quality, pacing.targetQuality(auto, false))
            assertEquals(65, pacing.targetQuality(65, true))
            assertNull(pacing.stillTargetQuality(auto))
            receipt(160)
        }
        repeat(32) { receipt(200) }
        assertEquals(4, pacing.tier)
        assertEquals(10, pacing.fps(30))
    }

    @Test
    fun exactBoundariesAndHysteresisUseP75RatherThanTheLastReceipt() {
        repeat(16) { receipt(47) }
        assertEquals(0, pacing.tier)
        repeat(5) { receipt(48) }
        assertEquals(0, pacing.tier)
        receipt(48)
        assertEquals(1, pacing.tier)
        repeat(20) { receipt(39) }
        assertEquals(1, pacing.tier)
        repeat(11) { receipt(38) }
        assertEquals(39L, pacing.ackP75Ms)
        repeat(7) { receipt(38) }
        assertEquals(38L, pacing.ackP75Ms)
        assertEquals(1, pacing.tier)
        receipt(38)
        assertEquals(0, pacing.tier)
    }

    @Test
    fun refinementUsesRealSizeAndAckWithoutChangingTheDynamicTarget() {
        assertNull(pacing.stillTargetQuality(auto))
        receipt(42, 160 * 1024)
        assertEquals(95, pacing.stillTargetQuality(auto))
        assertEquals(90, pacing.targetQuality(auto, true))
        assertEquals(90, pacing.targetQuality(auto, false))
        assertEquals(95, pacing.targetQuality(95, false))
        assertNull(pacing.stillTargetQuality(80))
        receipt(42, 160 * 1024 + 1)
        assertNull(pacing.stillTargetQuality(auto))
        receipt(42, 0)
        assertNull(pacing.stillTargetQuality(auto))
        receipt(42, quality = 78)
        assertNull(pacing.stillTargetQuality(auto))
        receipt(42)
        assertEquals(95, pacing.stillTargetQuality(auto))
        receipt(68)
        assertNull(pacing.stillTargetQuality(auto))
        repeat(16) { receipt(48, quality = 86) }
        assertEquals(1, pacing.tier)
        assertEquals(92, pacing.stillTargetQuality(auto))
        repeat(16) { receipt(68) }
        assertEquals(2, pacing.tier)
        assertNull(pacing.stillTargetQuality(auto))
    }

    @Test
    fun bindingANewSessionDropsHistoryAndIgnoresLateReceipts() {
        repeat(16) { receipt(60) }
        pacing.bind(11)
        assertEquals(1, pacing.tier)
        assertEquals(92, pacing.stillTargetQuality(auto))
        pacing.bind(12)
        repeat(8) { receipt(160) }
        assertEquals(0L, pacing.ackP75Ms)
        assertEquals(0, pacing.tier)
        assertNull(pacing.stillTargetQuality(auto))
        pacing.confirmed(12, 39, 132_142, 90)
        assertEquals(39L, pacing.ackP75Ms)
        assertEquals(95, pacing.stillTargetQuality(auto))
        pacing.bind(null)
        pacing.confirmed(12, 10, 100_000, 90)
        assertNull(pacing.stillTargetQuality(auto))
    }
}
