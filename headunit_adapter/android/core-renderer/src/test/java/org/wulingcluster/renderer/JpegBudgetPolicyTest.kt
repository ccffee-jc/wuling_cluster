package org.wulingcluster.renderer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.protocol.Xg10Protocol

class JpegBudgetPolicyTest {

    @Test
    fun automaticBaseTracksRefinementsButPreservesTheLampOverflowPenalty() {
        val controller = JpegBudgetController()
        assertEquals(90, controller.currentEffectiveQuality())
        controller.syncBaseQuality(95)
        assertEquals(95, controller.currentEffectiveQuality())
        controller.syncBaseQuality(90)
        assertEquals(90, controller.currentEffectiveQuality())
        controller.priorityOverflow(90)
        controller.syncBaseQuality(95)
        assertEquals(78, controller.currentEffectiveQuality())
        val frame = controller.encodeWithLength(90, { 2L }) { 132_142 }
        assertTrue(frame.ok)
        assertEquals(78, frame.qualityUsed)
    }

    @Test
    fun singleRetrySucceedsWhenWithinTimeBudget() {
        val controller = JpegBudgetController(initialBaseQuality = 78)
        val usedQualities = mutableListOf<Int>()

        val outcome = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 15L },
            encodeOnce = { q ->
                usedQualities.add(q)
                if (q > 66) ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 10_000)
                else ByteArray(280_000)
            },
        )

        assertEquals(listOf(78, 66), usedQualities)
        assertNotNull(outcome.bytes)
        assertEquals(280_000, outcome.bytes?.size)
        assertEquals(66, outcome.qualityUsed)
        assertEquals(2, outcome.attempts)
        assertTrue(outcome.retried)
        assertEquals(0, outcome.consecutiveFailures)
        assertEquals(66, controller.currentEffectiveQuality())
        assertEquals(0, controller.currentSafeStreak())

        // 下一帧直接沿用保守质量 66
        var nextQuality = -1
        val next = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 10L },
            encodeOnce = { q ->
                nextQuality = q
                ByteArray(260_000)
            },
        )
        assertEquals(66, nextQuality)
        assertNotNull(next.bytes)
        assertEquals(1, next.attempts)
        assertFalse(next.retried)
        assertEquals(1, controller.currentSafeStreak())
    }

    @Test
    fun noRetryWhenFrameElapsedReachesBudget() {
        val controller = JpegBudgetController(initialBaseQuality = 78)
        val usedQualities = mutableListOf<Int>()

        val outcome = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 28L },
            encodeOnce = { q ->
                usedQualities.add(q)
                ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 2048)
            },
        )

        assertEquals(listOf(78), usedQualities)
        assertNull(outcome.bytes)
        assertEquals(1, outcome.attempts)
        assertFalse(outcome.retried)
        assertEquals(1, outcome.consecutiveFailures)
        // 即使本帧因超时未重编，下一帧仍先切到保守质量
        assertEquals(66, controller.currentEffectiveQuality())
    }

    @Test
    fun conservativeQualityPersistsAndRecoversAfter15SafeFrames() {
        val controller = JpegBudgetController(initialBaseQuality = 78)

        // 先触发一次降质 78 -> 66
        val drop = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 10L },
            encodeOnce = { q ->
                if (q == 78) ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 1) else ByteArray(250_000)
            },
        )
        assertEquals(66, drop.qualityUsed)
        assertEquals(66, controller.currentEffectiveQuality())

        // 连续 10 帧 <= 300_000，保持 66
        repeat(10) {
            val out = controller.encodeFrame(
                targetQuality = 78,
                elapsedMsProvider = { 10L },
                encodeOnce = { ByteArray(290_000) },
            )
            assertEquals(66, out.qualityUsed)
        }
        assertEquals(10, controller.currentSafeStreak())

        // 插入 1 帧 320_000（未超限但超过 300_000 安全线），恢复计数清零
        val mid = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 10L },
            encodeOnce = { ByteArray(320_000) },
        )
        assertNotNull(mid.bytes)
        assertEquals(66, mid.qualityUsed)
        assertEquals(0, controller.currentSafeStreak())

        // 重新连续 14 帧 <= 300_000，仍维持 66
        repeat(14) {
            val out = controller.encodeFrame(
                targetQuality = 78,
                elapsedMsProvider = { 10L },
                encodeOnce = { ByteArray(300_000) },
            )
            assertEquals(66, out.qualityUsed)
        }
        assertEquals(66, controller.currentEffectiveQuality())

        // 第 15 帧以 66 编码，成功后抬升 +4 至 70
        val step1 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 10L },
            encodeOnce = { ByteArray(300_000) },
        )
        assertEquals(66, step1.qualityUsed)
        assertEquals(70, controller.currentEffectiveQuality())
        assertEquals(0, controller.currentSafeStreak())

        // 再经 15 帧升至 74，再经 15 帧升至 78（上限）
        repeat(15) {
            val out = controller.encodeFrame(78, { 10L }) { ByteArray(250_000) }
            assertEquals(70, out.qualityUsed)
        }
        assertEquals(74, controller.currentEffectiveQuality())

        repeat(15) {
            val out = controller.encodeFrame(78, { 10L }) { ByteArray(250_000) }
            assertEquals(74, out.qualityUsed)
        }
        assertEquals(78, controller.currentEffectiveQuality())

        // 到达目标质量后不再继续上升
        repeat(20) {
            val out = controller.encodeFrame(78, { 10L }) { ByteArray(250_000) }
            assertEquals(78, out.qualityUsed)
        }
        assertEquals(78, controller.currentEffectiveQuality())
    }

    @Test
    fun consecutiveOverflowsPreserveFailureCount() {
        val controller = JpegBudgetController(initialBaseQuality = 78)

        // 第 1 帧：预算内降质重编仍超限（78 -> 66）
        val f1 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 12L },
            encodeOnce = { ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 100) },
        )
        assertNull(f1.bytes)
        assertEquals(2, f1.attempts)
        assertTrue(f1.retried)
        assertEquals(1, f1.consecutiveFailures)
        assertEquals(66, controller.currentEffectiveQuality())

        // 第 2 帧：超时不重编（66 -> 54）
        val f2 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 35L },
            encodeOnce = { ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 100) },
        )
        assertNull(f2.bytes)
        assertEquals(1, f2.attempts)
        assertFalse(f2.retried)
        assertEquals(2, f2.consecutiveFailures)
        assertEquals(54, controller.currentEffectiveQuality())

        // 第三帧重编仍超限，丢帧但保留保守画质。
        val f3 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 8L },
            encodeOnce = { ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 100) },
        )
        assertNull(f3.bytes)
        assertEquals(2, f3.attempts)
        assertTrue(f3.retried)
        assertEquals(3, f3.consecutiveFailures)
        assertEquals(50, controller.currentEffectiveQuality())
    }

    @Test
    fun encodeExceptionsCountAndSuccessResetsStreak() {
        val controller = JpegBudgetController(initialBaseQuality = 80)

        val e1 = controller.encodeFrame(80, { 5L }) { throw IllegalStateException("boom-1") }
        val e2 = controller.encodeFrame(80, { 5L }) { null }
        assertEquals(1, e1.consecutiveFailures)
        assertEquals(2, e2.consecutiveFailures)

        val ok = controller.encodeFrame(80, { 5L }) { ByteArray(200_000) }
        assertNotNull(ok.bytes)
        assertEquals(0, ok.consecutiveFailures)

        val f1 = controller.encodeFrame(80, { 5L }) { throw RuntimeException("boom-2") }
        val f2 = controller.encodeFrame(80, { 5L }) { ByteArray(8) } // 小于 16 字节无效帧
        val f3 = controller.encodeFrame(80, { 5L }) { null }
        assertEquals(1, f1.consecutiveFailures)
        assertEquals(2, f2.consecutiveFailures)
        assertEquals(3, f3.consecutiveFailures)
    }

    @Test
    fun minimumQualityFloorSkipsRedundantSameQualityRetry() {
        val controller = JpegBudgetController(initialBaseQuality = 50)
        val calls = mutableListOf<Int>()

        val outcome = controller.encodeFrame(
            targetQuality = 50,
            elapsedMsProvider = { 5L },
            encodeOnce = { q ->
                calls.add(q)
                ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 1)
            },
        )

        assertEquals(listOf(50), calls)
        assertNull(outcome.bytes)
        assertEquals(1, outcome.attempts)
        assertFalse(outcome.retried)
        assertEquals(50, controller.currentEffectiveQuality())
    }

    @Test
    fun resetFailureStreakKeepsConservativeQuality() {
        val controller = JpegBudgetController(initialBaseQuality = 78)
        repeat(3) {
            controller.encodeFrame(78, { 5L }) { ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 1) }
        }
        assertEquals(3, controller.currentConsecutiveFailures())
        val conservative = controller.currentEffectiveQuality()
        assertTrue(conservative < 78)

        controller.resetFailureStreak()
        assertEquals(0, controller.currentConsecutiveFailures())
        assertEquals(conservative, controller.currentEffectiveQuality())
    }

    @Test
    fun baseQualityAdjustmentRespectsConservativeMode() {
        val controller = JpegBudgetController(initialBaseQuality = 78)
        // 降质到 66
        controller.encodeFrame(78, { 5L }) { q ->
            if (q == 78) ByteArray(Xg10Protocol.MAX_JPEG_BYTES + 1) else ByteArray(240_000)
        }
        assertEquals(66, controller.currentEffectiveQuality())

        // 用户上调目标到 90：不立即跳升，仅更新恢复上限
        controller.syncBaseQuality(90)
        assertEquals(90, controller.currentBaseQuality())
        assertEquals(66, controller.currentEffectiveQuality())

        // 用户下调目标到 60：低于保守质量时立即生效
        controller.syncBaseQuality(60)
        assertEquals(60, controller.currentBaseQuality())
        assertEquals(60, controller.currentEffectiveQuality())
    }

    @Test
    fun strictExclusiveMaxBytesEnforcesNavAndDefaultBoundaries() {
        assertEquals(393_216, Xg10Protocol.MAX_JPEG_BYTES)
        assertEquals(393_217, JpegBudgetController.DEFAULT_MAX_BYTES_EXCLUSIVE)
        assertEquals(384_000, ClusterCompositorEngine.NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE)

        // 导航严格上限 384_000 独占：383_999 通过，384_000 超限
        val navController = JpegBudgetController(initialBaseQuality = 78)
        val ok383999 = navController.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 10L },
            maxBytesExclusive = ClusterCompositorEngine.NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE,
            encodeOnce = { ByteArray(383_999) },
        )
        assertNotNull(ok383999.bytes)
        assertEquals(383_999, ok383999.bytes?.size)
        assertEquals(1, ok383999.attempts)
        assertFalse(ok383999.retried)
        assertEquals(0, ok383999.consecutiveFailures)

        val retryAt384000 = navController.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 27L },
            maxBytesExclusive = ClusterCompositorEngine.NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE,
            encodeOnce = { q -> if (q == 78) ByteArray(384_000) else ByteArray(383_999) },
        )
        assertNotNull(retryAt384000.bytes)
        assertEquals(383_999, retryAt384000.bytes?.size)
        assertEquals(2, retryAt384000.attempts)
        assertTrue(retryAt384000.retried)
        assertEquals(66, retryAt384000.qualityUsed)

        // 非导航默认上限 393_217 独占：393_215 / 393_216 通过，393_217 超限
        val defaultController = JpegBudgetController(initialBaseQuality = 78)
        val ok393215 = defaultController.encodeFrame(78, { 10L }) { ByteArray(393_215) }
        assertNotNull(ok393215.bytes)
        assertEquals(1, ok393215.attempts)
        assertFalse(ok393215.retried)

        val ok393216 = defaultController.encodeFrame(78, { 10L }) { ByteArray(393_216) }
        assertNotNull(ok393216.bytes)
        assertEquals(1, ok393216.attempts)
        assertFalse(ok393216.retried)

        val over393217 = defaultController.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 28L },
            encodeOnce = { ByteArray(393_217) },
        )
        assertNull(over393217.bytes)
        assertEquals(1, over393217.attempts)
        assertFalse(over393217.retried)
        assertEquals(1, over393217.consecutiveFailures)
    }

    @Test
    fun retryTimeBudget27_28_29MsBoundaryUnderStrictNavLimit() {
        val controller = JpegBudgetController(initialBaseQuality = 78)
        val navLimit = ClusterCompositorEngine.NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE

        // 第 1 帧：27ms < 28ms 允许重编一次，重编仍 384_000 则计失败 1 次（78 -> 66）
        val f1 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 27L },
            maxBytesExclusive = navLimit,
            encodeOnce = { ByteArray(384_000) },
        )
        assertNull(f1.bytes)
        assertEquals(2, f1.attempts)
        assertTrue(f1.retried)
        assertEquals(1, f1.consecutiveFailures)
        assertEquals(66, controller.currentEffectiveQuality())

        // 第 2 帧：28ms == 28ms 拒绝重编，计失败 2 次（66 -> 54）
        val f2 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 28L },
            maxBytesExclusive = navLimit,
            encodeOnce = { ByteArray(384_000) },
        )
        assertNull(f2.bytes)
        assertEquals(1, f2.attempts)
        assertFalse(f2.retried)
        assertEquals(2, f2.consecutiveFailures)
        assertEquals(54, controller.currentEffectiveQuality())

        // 已超过本帧时间预算。
        val f3 = controller.encodeFrame(
            targetQuality = 78,
            elapsedMsProvider = { 29L },
            maxBytesExclusive = navLimit,
            encodeOnce = { ByteArray(384_000) },
        )
        assertNull(f3.bytes)
        assertEquals(1, f3.attempts)
        assertFalse(f3.retried)
        assertEquals(3, f3.consecutiveFailures)
        assertEquals(50, controller.currentEffectiveQuality())
    }
}
