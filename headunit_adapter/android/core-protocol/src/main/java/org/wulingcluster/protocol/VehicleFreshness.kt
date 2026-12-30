package org.wulingcluster.protocol

import org.wulingcluster.sdk.StandardVehicleState
import kotlin.math.abs

/** Guarded by the adapter monitor. Valid frames arrive at least once per second. */
internal class VehicleFreshness {
    private var generation = 0L
    private var latest: VehicleSample? = null
    private var lastTick: Long? = null

    fun advances(tick: Long): Boolean {
        val previous = lastTick ?: return true
        // Uptime is a wrapping unsigned 32-bit counter. Replayed frames must not renew the lease.
        return ((tick - previous) and 0xffffffffL) in 1L..0x7fffffffL
    }

    fun reset(keepTick: Boolean = false) {
        generation++
        latest = null
        if (!keepTick) lastTick = null
    }

    fun publish(state: StandardVehicleState, now: Long) {
        if (!advances(state.uptimeMs)) return
        if (current(now) == null) generation++
        lastTick = state.uptimeMs
        latest = VehicleSample(state, generation, now)
    }

    fun current(now: Long): VehicleSample? = latest?.takeIf { accepts(it, now) }

    fun accepts(sample: VehicleSample, now: Long) =
        sample.generation == generation && now - sample.receivedAtMs in 0 until TIMEOUT_MS

    companion object {
        const val TIMEOUT_MS = 1800L
    }
}

/** 只跨车况连接保留时钟基准，不把旧车况当作当前显示数据。由适配器锁保护。 */
internal class InstrumentPowerCycle {
    private var generation = -1L
    private var hostMs = 0L
    private var tick = 0L

    fun observe(sample: VehicleSample, helloTick: Long): Boolean {
        val current = sample.state.uptimeMs
        // 两路独立 TCP 报文可能先后到达。等控制和车况时钟一致再判断，以免使用旧连接的首帧。
        if (current == 0L || helloTick == 0L ||
            abs((current - helloTick).toInt().toLong()) > VehicleFreshness.TIMEOUT_MS
        ) return false
        val elapsed = sample.receivedAtMs - hostMs
        val ticks = (current - tick) and 0xffff_ffffL
        // 休眠可能仅暂停仪表时钟。要求计数明确倒退、新起点落在离线期，且排除 32 位自然回绕。
        val rebooted = generation >= 0 && sample.generation != generation &&
            tick - current > VehicleFreshness.TIMEOUT_MS &&
            elapsed >= 0L && current <= elapsed + VehicleFreshness.TIMEOUT_MS &&
            abs(ticks - elapsed) > 10_000L
        generation = sample.generation
        hostMs = sample.receivedAtMs
        tick = current
        return rebooted
    }
}
