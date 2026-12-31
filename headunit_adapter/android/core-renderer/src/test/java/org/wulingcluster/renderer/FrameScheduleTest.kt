package org.wulingcluster.renderer

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.renderer.FrameSchedule.Action

class FrameScheduleTest {
    @Test
    fun identicalPatchNeverDefersPingOrSkipsRequiredFrames() {
        val s = FrameSchedule()
        s.changed()
        assertFalse(s.reuse(1, 78))
        s.delivered(1, 78, 100)
        s.changed()
        assertEquals(Action.FRAME, s.action(1, 78, 900))
        assertFalse(s.reuse(2, 78))
        assertFalse(s.reuse(1, 92))
        assertTrue(s.reuse(1, 78))
        assertEquals(Action.WAIT, s.action(1, 78, 1099))
        s.changed()
        assertTrue(s.reuse(1, 78))
        assertEquals(Action.PING, s.action(1, 78, 1100))
        s.invalidate()
        s.changed()
        assertFalse(s.reuse(1, 78))
        assertEquals(Action.FRAME, s.action(1, 78, 1200))
    }

    @Test
    fun idlePingRequiresPreviouslyDeliveredCurrentFrame() {
        val s = FrameSchedule()
        assertEquals(Action.FRAME, s.action(1, 78, 3000))
        s.delivered(1, 78, 3000)
        assertEquals(Action.WAIT, s.action(1, 78, 3999))
        assertEquals(Action.PING, s.action(1, 78, 4000))
        s.delivered(1, 78, 4000)
        assertEquals(Action.WAIT, s.action(1, 78, 4010))
        assertEquals(Action.FRAME, s.action(2, 78, 4010))
        assertEquals(Action.FRAME, s.action(1, 65, 4010))
        s.invalidate()
        assertEquals(Long.MAX_VALUE, s.pingAt)
        assertEquals(Action.FRAME, s.action(1, 78, 9000))
    }

    @Test
    fun onlyConfirmedChangesStartTheRefinementClock() {
        val s = FrameSchedule()
        s.requestQuality(0, 1000)
        s.changed(1000)
        assertEquals(Long.MAX_VALUE, s.refineAt(7, 95))
        s.delivered(7, 90, 1050)
        assertEquals(1200L, s.refineAt(7, 95))
        assertEquals(Long.MAX_VALUE, s.refineAt(8, 95))
        assertEquals(Long.MAX_VALUE, s.refineAt(7, null))
        s.changed(1150)
        assertTrue(s.reuse(7, 90))
        assertEquals(1200L, s.refineAt(7, 95))
        s.changed(1170)
        s.delivered(7, 90, 1190)
        assertEquals(1370L, s.refineAt(7, 95))
        s.attemptedRefinement()
        assertEquals(Long.MAX_VALUE, s.refineAt(7, 95))
        s.delivered(7, 95, 1400)
        assertEquals(95, s.holdRefinedQuality(7, 86))
        assertEquals(Action.PING, s.action(7, 95, 2400))
        s.changed(2500)
        assertEquals(86, s.holdRefinedQuality(7, 86))
        s.invalidate()
        assertEquals(Long.MAX_VALUE, s.refineAt(7, 95))
        assertEquals(Action.FRAME, s.action(7, 90, 3000))
    }

    @Test
    fun manualQualityNeverBecomesAnAutomaticStillTarget() {
        val s = FrameSchedule()
        s.requestQuality(0, 1000)
        s.delivered(7, 90, 1000)
        s.attemptedRefinement()
        s.delivered(7, 95, 1200)
        s.requestQuality(60, 1300)
        s.delivered(7, 60, 1340)
        s.requestQuality(0, 1400)
        assertEquals(90, s.holdRefinedQuality(7, 90))
        assertEquals(Action.FRAME, s.action(7, 90, 1400))
        s.delivered(7, 90, 1440)
        s.requestQuality(0, 1550)
        assertEquals(1600L, s.refineAt(7, 95))
    }
}
