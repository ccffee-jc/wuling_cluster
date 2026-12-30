package org.wulingcluster.protocol

/** 仅记录本次上电的停留意愿，不能把断线当成新一次上电。 */
data class OemHold(val instrument: String, val hostMs: Long, val instrumentMs: Long)

interface OemHoldStore {
    var hold: OemHold?
}

/** 只有长期停留的选择能跨进程，计时和按键计数均不跨连接。 */
internal class OemPagePause(private val store: OemHoldStore? = null) {
    private var lastPage = -1
    private var resumeAt = Long.MAX_VALUE
    private var start: VehicleSample? = null
    private var hold = store?.hold
    val active get() = start != null
    val pendingHold get() = !active && hold != null

    private fun save(value: OemHold?) {
        if (hold == value) return
        hold = value
        store?.hold = value
    }

    private fun identity(sample: VehicleSample) = with(sample.state) { "$modelId/$powertrainCode/$swVersion" }

    fun begin(sample: VehicleSample, now: Long, stay: Boolean = false) {
        save(if (stay) OemHold(identity(sample), sample.receivedAtMs, sample.state.uptimeMs) else null)
        start = sample
        lastPage = -1
        resumeAt = Long.MAX_VALUE
        observe(sample, now)
    }

    fun detach(resumeTimerOnReconnect: Boolean = false) {
        // 已开启计时时，短断线后可以重新计时，但不能直接按上电设置抢回屏幕。
        if (hold == null && resumeTimerOnReconnect) {
            start?.let { hold = OemHold(identity(it), it.receivedAtMs, it.state.uptimeMs) }
        }
        start = null
    }

    fun reattach(sample: VehicleSample, now: Long, stay: Boolean): Boolean {
        val saved = hold ?: return false
        val elapsed = sample.receivedAtMs - saved.hostMs
        // 车机与仪表的开机时间不必相同。比较经过的时长，允许仪表 32 位计数回绕。
        val ticks = (sample.state.uptimeMs - saved.instrumentMs) and 0xffffffffL
        if (identity(sample) != saved.instrument || elapsed < 0 || kotlin.math.abs(ticks - elapsed) > 10_000L) {
            cancel()
            return false
        }
        begin(sample, now, stay)
        return true
    }

    fun observe(sample: VehicleSample, now: Long) {
        val first = start ?: return
        val s = sample.state
        if (sample.generation != first.generation && hold != null) {
            // 车况超时后的首帧可能比看门狗先到。
            reattach(sample, now, stay = true)
            return
        }
        if (sample.generation != first.generation || s.modelId != first.state.modelId ||
            s.swVersion != first.state.swVersion || s.powertrainCode != first.state.powertrainCode
        ) {
            cancel()
            return
        }
        // 云朵在页制切换时可能暂时没有有效页。等重新收到有效页再计时。
        if (s.modelId == "EQ100" && s.curPage !in 0..2) {
            lastPage = -1
            resumeAt = Long.MAX_VALUE
            return
        }
        // 收到实际回到原车的车况后再起计，不把关门握手的耗时算进去。
        if (!s.allowDisp && s.dispMode == 0 && s.curPage in 0..15 && s.curPage != lastPage) {
            lastPage = s.curPage
            resumeAt = now + HOLD_MS
        }
    }

    fun due(now: Long) = active && now >= resumeAt

    fun cancel() {
        start = null
        save(null)
    }

    companion object {
        const val HOLD_MS = 5_000L
    }
}

/** 只识别原生手势的证据，不发送关闭命令。控制和车况各自按顺序观测，避免混合两路乱序样本。 */
internal class NativePageBurst {
    private var lastPage = -1
    private val pages = IntArray(5)
    private val ticks = LongArray(5)
    private var count = 0

    fun reset() {
        lastPage = -1
        count = 0
    }

    fun observe(page: Int, tick: Long) {
        if (page !in 0..15) {
            reset()
            return
        }
        if (page == lastPage) return
        if (lastPage >= 0) {
            if (count == pages.size) {
                pages.copyInto(pages, startIndex = 1)
                ticks.copyInto(ticks, startIndex = 1)
                count--
            }
            pages[count] = page
            ticks[count++] = tick
        }
        lastPage = page
    }

    fun matches(page: Int, tick: Long): Boolean {
        if (count != pages.size || lastPage != page) return false
        // 两个端口使用同一仪表毫秒计数，先后到达可能相差一个采样周期。
        if (((ticks.last() - ticks.first()) and 0xffffffffL) > 2_500L ||
            kotlin.math.abs((tick - ticks.last()).toInt().toLong()) > 500L) return false
        var seen = 0
        for (p in pages) seen = seen or (1 shl p)
        return Integer.bitCount(seen) == pages.size
    }
}
