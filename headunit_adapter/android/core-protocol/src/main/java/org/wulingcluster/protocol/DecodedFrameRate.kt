package org.wulingcluster.protocol

/** Guarded by the adapter monitor. HELLO is normally periodic every 2 s, plus immediate page changes. */
internal class DecodedFrameRate {
    private data class Point(val uptimeMs: Long, val frames: Long, val receivedMs: Long)

    private var baseline: Point? = null
    private var latest: Point? = null
    private var rate: Float? = null

    fun reset() {
        baseline = null
        latest = null
        rate = null
    }

    /** Host time is only a freshness check. Repeated HELLOs with a frozen clock cannot renew a rate. */
    fun expire(nowMs: Long): Boolean {
        val start = baseline ?: return false
        if (nowMs - start.receivedMs in 0 until STALE_MS) return false
        val hadRate = rate != null
        reset()
        return hadRate
    }

    fun observe(uptimeMs: Long, decodedFrames: Long, nowMs: Long): Float? {
        expire(nowMs)
        val prev = latest
        // An unsigned 32-bit uptime wrap is valid. A counter rollback starts a new baseline.
        if (prev != null && (decodedFrames < prev.frames || nowMs < prev.receivedMs ||
                ((uptimeMs - prev.uptimeMs) and 0xffff_ffffL) >= STALE_MS)
        ) reset()

        val point = Point(uptimeMs, decodedFrames, nowMs)
        latest = point
        val start = baseline
        if (start != null) {
            val duration = (uptimeMs - start.uptimeMs) and 0xffff_ffffL
            if (duration < MIN_WINDOW_MS) return rate
            rate = if (duration < STALE_MS) (decodedFrames - start.frames) * 1000f / duration else null
        }
        baseline = point
        return rate
    }

    companion object {
        private const val MIN_WINDOW_MS = 500L
        private const val STALE_MS = 5_000L
    }
}
