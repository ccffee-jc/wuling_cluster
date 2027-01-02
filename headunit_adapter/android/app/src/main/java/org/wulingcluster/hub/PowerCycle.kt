package org.wulingcluster.hub

import android.content.Intent

/** 只在主线程更新。屏幕熄灭与原厂报告下电是两种不同的事件。 */
internal class PowerCycle(interactive: Boolean, unlockedAtInstall: Boolean = true) {
    enum class Decision { IGNORE, SCREEN_OFF, SLEEP, WAIT_UNLOCK, WAKE, SCREEN_WAKE }

    private var screenArmed = !interactive
    private var waitingUnlock = !unlockedAtInstall
    private var lastWake: Long? = null
    var sleeping = false
        private set

    fun handle(action: String, unlocked: Boolean, elapsed: Long): Decision {
        when (action) {
            Intent.ACTION_SCREEN_OFF -> {
                screenArmed = true
                return Decision.SCREEN_OFF
            }
            Intent.ACTION_SHUTDOWN, HU_STOP, HU_STOP_BEFORE -> {
                if (sleeping) return Decision.IGNORE
                sleeping = true
                screenArmed = true
                lastWake = null
                waitingUnlock = false
                return Decision.SLEEP
            }
            Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                if (!screenArmed && !waitingUnlock) return Decision.IGNORE
            }
            Intent.ACTION_USER_UNLOCKED -> if (!waitingUnlock && !screenArmed) return Decision.IGNORE
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED,
            QUICK_BOOT, HU_BOOT, IPO_BOOT, IPO_PREBOOT -> Unit
            else -> return Decision.IGNORE
        }
        if (!unlocked) {
            waitingUnlock = true
            return Decision.WAIT_UNLOCK
        }
        val screen = action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT
        if (!screen && !sleeping && !waitingUnlock && lastWake?.let { elapsed - it in 0..2_999L } == true)
            return Decision.IGNORE
        sleeping = false
        screenArmed = false
        waitingUnlock = false
        // 亮屏有 1 秒延迟，不能因此错过真正的开机广播及其后台启动时机。
        if (!screen) lastWake = elapsed
        return if (screen) Decision.SCREEN_WAKE else Decision.WAKE
    }

    fun retryAllowed() { lastWake = null }

    fun canStart(enabled: Boolean, unlocked: Boolean) = enabled && unlocked && !sleeping

    fun canRecoverFromListener(enabled: Boolean, unlocked: Boolean, interactive: Boolean) =
        canStart(enabled, unlocked) && interactive

    fun reset() {
        sleeping = false
        waitingUnlock = false
        lastWake = null
        screenArmed = false
    }

    companion object {
        const val QUICK_BOOT = "android.intent.action.QUICKBOOT_POWERON"
        const val HU_BOOT = "android.intent.action.ACTION_BOOT_HU"
        const val IPO_BOOT = "android.intent.action.ACTION_BOOT_IPO"
        const val IPO_PREBOOT = "android.intent.action.ACTION_PREBOOT_IPO"
        const val HU_STOP = "android.intent.action.ACTION_SHUTDOWN_HU"
        const val HU_STOP_BEFORE = "android.intent.action.ACTION_SHUTDOWN_HU_BEFORE"
        val vendorActions = setOf(QUICK_BOOT, HU_BOOT, IPO_BOOT, IPO_PREBOOT, HU_STOP, HU_STOP_BEFORE)
        val retryDelaysMs = listOf(0L, 500L, 1_500L, 3_000L)
    }
}
