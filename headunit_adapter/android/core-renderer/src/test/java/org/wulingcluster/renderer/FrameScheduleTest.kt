package org.wulingcluster.renderer

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.protocol.VehicleSample
import org.wulingcluster.renderer.FrameSchedule.Action
import org.wulingcluster.sdk.StandardVehicleState

class FrameScheduleTest {
    @Test
    fun skippingOneVideoPollNeverConsumesTheNextDrawSlotOrDelaysCriticalAdmission() {
        val car = StandardVehicleState(gear = "P", gearValid = true, vehicleFresh = true)
        val staged = VehicleSample(car, 1, 100)
        val edges = listOf(
            car.copy(activeLamps = listOf("turn_left")),
            car.copy(faultPopupId = 74),
            car.copy(adasPopupId = 1),
            car.copy(tireAlert = intArrayOf(1, 0, 0, 0)),
            car.copy(gear = "R"),
        )
        for (rate in listOf(30, 60)) {
            val cadence = DrawCadence()
            val delivery = FrameSchedule()
            delivery.changed(100)
            val next = cadence.afterDraw(100, rate)
            val retry = delivery.videoPollDeadline(true, delivery.revision, 100, next, rate)
            // No cadence advance on deferral. A lamp arriving before the retry can
            // draw right away, and the queued sample no longer passes wire validation.
            val now = next + 1
            assertTrue(now < retry)
            for (edge in edges) {
                val sample = VehicleSample(edge, 1, now)
                assertFalse(CriticalFrames.current(staged, sample))
                assertTrue(CriticalFrames.admission(now, next, next, staged, sample) <= now)
            }
            assertFalse(CriticalFrames.current(staged, VehicleSample(car, 2, now)))
            assertTrue(CriticalFrames.current(staged, VehicleSample(car.copy(frameSequence = 2), 1, now)))
            assertEquals(retry, cadence.afterDraw(now, rate))
        }
    }

    @Test
    fun aWaitingVideoSlotHasOneBoundedDeadlineAndNeverConsumesTheLastUpdate() {
        val schedule = FrameSchedule()
        schedule.changed(100)
        val staged = schedule.revision
        fun deadline(now: Long, fps: Int = 60) =
            schedule.videoPollDeadline(true, staged, 100, now, fps)
        assertEquals(134L, deadline(117))
        assertEquals(134L, deadline(133))
        assertEquals(0L, deadline(134))
        assertEquals(167L, deadline(134, 30))
        assertEquals(0L, deadline(167, 30))
        assertEquals(Action.FRAME, schedule.action(7, 86, 135))
        assertTrue(schedule.completeFrame(staged, true, 7, 86, 135, DeliveredJpeg(), ByteArray(16), 16))
        assertEquals(0L, deadline(135, 30))
        // The held decoder frame is a new change even after playback has stopped.
        schedule.changed(136)
        assertEquals(Action.FRAME, schedule.action(7, 86, 136))
        assertEquals(0L, deadline(136, 30))
    }

    @Test
    fun nonVideoFramesSafetyChangesAndRetiredSessionsNeverDefer() {
        val s = FrameSchedule()
        s.changed(100)
        val staged = s.revision
        assertEquals(0L, s.videoPollDeadline(false, staged, 100, 117, 60))
        assertEquals(0L, s.videoPollDeadline(true, staged, -1, 117, 60))
        assertEquals(0L, s.videoPollDeadline(true, staged, 100, 99, 60))
        assertEquals(0L, s.videoPollDeadline(true, staged, 100, 117, 0))
        s.changed(118)
        assertEquals(0L, s.videoPollDeadline(true, staged, 100, 118, 60))
        s.invalidate()
        assertEquals(0L, s.videoPollDeadline(true, staged, 100, 119, 60))
        assertEquals(Action.FRAME, s.action(8, 86, 119))
    }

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
