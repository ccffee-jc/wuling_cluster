package org.wulingcluster.renderer

/** Compositor-thread cadence for optional work only. Never gate telemetry or safety changes. */
internal class AdaptiveRenderLoad {
    private var level = 0
    val tier: Int get() = level

    private var motionStep = 0
    private var slowDraws = 0
    private var fastDraws = 0
    val roadMs: Long get() = motionIntervals[motionStep]
    val musicMs: Long get() = interval(250, 500, 1000)
    val ambientMs: Long get() = interval(100, 250, 1000)
    val previewMs: Long get() = interval(100, 200, 500)
    // In fixed projection, the car display has priority over the duplicate local Surface.
    // Standalone previews keep their existing cadence.
    fun previewIntervalMs(fixedRate: Int) =
        if (fixedRate > 0) interval(150, 300, 500) else previewMs

    val motionMs: Long get() = minOf(roadMs, 100L)

    private fun interval(normal: Long, reduced: Long, minimal: Long) = when (tier) {
        0 -> normal
        1 -> reduced
        else -> minimal
    }

    // CPU can exceed 100% on this multithreaded process while the receiver is healthy.
    // Reduce readback resolution and cadence first. A poster is reserved for delivery
    // failures or sustained stalls, so ordinary load cannot restart a movie every 3 s.
    private var posterUntil = 0L
    private var stalledWindows = 0
    private var pressure: String? = null
    private var holdReason = ""
    var wallpaperReason = "normal"
        private set

    fun wallpaperFps(
        now: Long, ceiling: Int, inBackoff: Boolean, failures: Int, qualityReduced: Boolean,
        fixed: Boolean = false,
    ): Int {
        // Slow receipts alone must not suppress a fixed-rate movie. Hard failures still hold.
        if (fixed && holdReason.startsWith("sustained-")) posterUntil = 0L
        if (inBackoff || failures >= 2 || (!fixed && stalledWindows >= 3)) {
            posterUntil = now + 10_000L
            holdReason = when {
                inBackoff -> "send-backoff"
                failures >= 2 -> "encode-failed"
                else -> "sustained-$pressure"
            }
        }
        wallpaperReason = when {
            now < posterUntil -> holdReason
            fixed -> "fixed"
            failures > 0 || qualityReduced -> "jpeg-budget"
            tier > 0 || stalledWindows > 0 -> pressure ?: "recovery"
            else -> "normal"
        }
        return when {
            now < posterUntil -> 0
            fixed -> ceiling
            stalledWindows > 0 -> minOf(ceiling, 5)
            tier >= 2 || failures > 0 || qualityReduced -> minOf(ceiling, 8)
            tier == 1 -> minOf(ceiling, 15)
            else -> ceiling
        }
    }

    private var busyWindows = 0
    private var clearWindows = 0
    private var lastAcks = -1L
    private var lastFailures = -1L

    /** One observation per statistics window. A single stall never skips a tier. */
    fun observe(s: RenderStats): Int {
        val d = s.delivery
        // ACK percentiles span 128 samples. A static counter, including one after reconnect,
        // gives no evidence about this window. Socket failures can survive a reconnect.
        val slowAck = lastAcks >= 0 && d.ackSamples > lastAcks && d.ackP95Ms >= 150
        val failed = lastFailures >= 0 && d.sendFailures > lastFailures
        lastAcks = d.ackSamples
        lastFailures = d.sendFailures

        // Use sustained frame cost, not the requested frame rate, to shed optional work.
        // Process CPU is expressed in units of one core. Reduce decorative polling only.
        // Unlike a rolling ACK percentile, the latest receipt is evidence of a
        // current stall. Ignore stale samples and rebased counters after reconnect.
        val stalled = when {
            failed -> "send"
            slowAck && s.confirmation.latestMs >= 200 -> "ack"
            s.longestWriteMs >= 120f -> "write"
            s.frameP95Ms >= 120 -> "frame"
            else -> null
        }
        stalledWindows = if (stalled == null) 0 else minOf(stalledWindows + 1, 3)
        // At high requested rates, a sustained 25–35 ms draw is already over budget.
        // Ignore small scheduling jitter and do not penalize an idle or low-rate scene.
        val overBudget = s.frameP95Ms >= 40 || (s.frameLimit > 30 && s.drawFps >= 5f &&
            s.frameP95Ms >= 1000L / s.frameLimit + 3L)
        pressure = stalled ?: when {
            s.encodeFailures > 0 -> "encode"
            s.retries >= 2 -> "retry"
            slowAck -> "ack"
            s.longestWriteMs >= 50f -> "write"
            overBudget -> "frame"
            s.previewPeakMs >= 24 -> "preview"
            s.gcCount >= 4 -> "gc"
            s.cpuPercent >= 85f -> "cpu"
            else -> null
        }
        val busy = pressure != null
        val clear = !busy && s.cpuPercent <= 65f && s.frameP95Ms <= 28 && s.longestWriteMs <= 30f &&
            s.previewPeakMs <= 16 && s.gcCount <= 2

        busyWindows = if (busy && tier < 2) busyWindows + 1 else 0
        clearWindows = if (clear && tier > 0) clearWindows + 1 else 0
        if (busyWindows >= 3) {
            level++
            busyWindows = 0
        } else if (clearWindows >= 4) {
            level--
            clearWindows = 0
        }
        adjustMotion(s.frameP95Ms, overBudget)
        return tier
    }

    // The first three busy windows shed preview, ambient and wallpaper work. CPU or
    // preview pressure alone says nothing about how fast the compositor can draw.
    // Let the receiver independently constrain output when only ACKs are slow.
    private fun adjustMotion(drawMs: Long, overBudget: Boolean) {
        slowDraws = if (overBudget) minOf(4, slowDraws + 1) else 0
        val headroom = motionStep > 0 && (drawMs <= motionIntervals[motionStep - 1] - 3 ||
            (!overBudget && drawMs <= 28))
        fastDraws = if (headroom && stalledWindows == 0) minOf(2, fastDraws + 1) else 0
        when {
            stalledWindows >= 3 -> motionStep = motionIntervals.lastIndex
            slowDraws >= 4 && drawMs > roadMs && motionStep < motionIntervals.lastIndex -> motionStep++
            fastDraws >= 2 -> {
                motionStep--
                if (!overBudget && drawMs <= 28 && motionStep > 0) motionStep--
            }
        }
    }

    private companion object {
        val motionIntervals = longArrayOf(
            ClusterCompositorEngine.MIN_DYNAMIC_INTERVAL_MS, 22, 25, 33, 40, 50, 67, 80, 100,
            ClusterCompositorEngine.NAV_ROAD_DEGRADED_INTERVAL_MS,
        )
    }
}
