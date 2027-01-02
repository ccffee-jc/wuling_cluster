package org.wulingcluster.hub

import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.hub.PowerCycle.Decision

class PowerCycleTest {
    @Test fun listenerRecoveryRequiresEnabledUnlockedAwakeAndInteractive() {
        val cycle = PowerCycle(interactive = true, unlockedAtInstall = true)
        assertTrue(cycle.canRecoverFromListener(enabled = true, unlocked = true, interactive = true))
        assertFalse(cycle.canRecoverFromListener(enabled = false, unlocked = true, interactive = true))
        assertFalse(cycle.canRecoverFromListener(enabled = true, unlocked = false, interactive = true))
        assertFalse(cycle.canRecoverFromListener(enabled = true, unlocked = true, interactive = false))

        // 进入休眠态后，即使屏幕瞬间仍显示亮屏也必须阻止补拉
        assertEquals(Decision.SLEEP, cycle.handle(PowerCycle.HU_STOP_BEFORE, unlocked = true, elapsed = 1_000L))
        assertFalse(cycle.canRecoverFromListener(enabled = true, unlocked = true, interactive = true))

        // 唤醒后恢复允许
        assertEquals(Decision.WAKE, cycle.handle(PowerCycle.HU_BOOT, unlocked = true, elapsed = 20_000L))
        assertTrue(cycle.canRecoverFromListener(enabled = true, unlocked = true, interactive = true))
    }

    @Test fun screenWakeDoesNotSuppressExplicitBootBroadcast() {
        val cycle = PowerCycle(interactive = false, unlockedAtInstall = true)
        assertEquals(Decision.SCREEN_WAKE, cycle.handle(Intent.ACTION_SCREEN_ON, unlocked = true, elapsed = 5_000L))
        assertEquals(Decision.WAKE, cycle.handle(PowerCycle.HU_BOOT, unlocked = true, elapsed = 5_300L))
        // 3 秒内重复的同源非亮屏开机广播仍应去重
        assertEquals(Decision.IGNORE, cycle.handle(Intent.ACTION_BOOT_COMPLETED, unlocked = true, elapsed = 6_000L))
    }
}
