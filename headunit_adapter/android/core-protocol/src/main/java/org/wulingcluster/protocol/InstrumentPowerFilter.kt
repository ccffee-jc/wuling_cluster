package org.wulingcluster.protocol

/**
 * 宝骏原厂的整数 1/8 滤波。每条数值通道独立，以有效车况帧推进，不依赖主题帧率。
 * 即使报文内容不再变化，仍需算到滤波结果等于输入值才能走复用快照的路径。
 */
internal class InstrumentPowerFilter(private val zero: Int) {
    private var accumulator = zero * 8
    var settled: Boolean = false
        private set

    fun sample(raw: Int, reset: Boolean): Int {
        if (reset) accumulator = zero * 8
        accumulator += raw - (accumulator ushr 3)
        val filtered = accumulator ushr 3
        settled = filtered == raw
        return filtered - zero
    }
}
