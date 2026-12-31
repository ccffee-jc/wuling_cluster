package org.wulingcluster.renderer

/** Compositor-owned. Only successful, matched video ACKs enter the window. */
internal class ReceiverPacing {
    private var session: Int? = null
    private val samples = LongArray(WINDOW)
    private val sorted = LongArray(WINDOW)
    private var count = 0
    private var cursor = 0
    private var slow = 0
    private var fast = 0
    private var rateIndex = 0
    private var rateStreak = 0
    private var detailReady = false

    var tier = 0
        private set
    var ackP75Ms = 0L
        private set

    fun bind(id: Int?) {
        if (session == id) return
        session = id
        count = 0
        cursor = 0
        tier = 0
        ackP75Ms = 0L
        slow = 0
        fast = 0
        rateIndex = 0
        rateStreak = 0
        detailReady = false
    }

    fun fps(request: Int): Int = minOf(request, if (tier == 0) highRates[rateIndex] else fpsCaps[tier])
    fun quality(request: Int): Int =
        minOf(request, if (tier == 0) JpegBudgetController.MAX_QUALITY else dynamicQuality[tier])

    /** Motion never promotes to a still frame just because one ACK arrived quickly.
     * Keep manual requests as ceilings, including small UI scenes at the 25 fps tier. */
    fun targetQuality(request: Int, lightweight: Boolean): Int = when {
        request == ClusterCompositorEngine.AUTO_JPEG_QUALITY -> dynamicQuality[tier]
        lightweight && tier == 1 -> minOf(request, REDUCED_STILL_QUALITY)
        else -> quality(request)
    }

    /** Caller checks visual stability, video layers and the encoder's failure state. */
    fun stillTargetQuality(request: Int): Int? {
        if (request != ClusterCompositorEngine.AUTO_JPEG_QUALITY || !detailReady) return null
        return when (tier) {
            0 -> JpegBudgetController.MAX_QUALITY
            1 -> REDUCED_STILL_QUALITY
            else -> null
        }
    }

    fun confirmed(id: Int, elapsedMs: Long, bytes: Int = 0, quality: Int = 0) {
        if (session != id || elapsedMs < 0L) return
        samples[cursor] = elapsedMs
        cursor = (cursor + 1) % WINDOW
        count = minOf(count + 1, WINDOW)
        samples.copyInto(sorted, endIndex = count)
        sorted.sort(0, count)
        ackP75Ms = sorted[(count * 75 - 1) / 100]

        // With fewer than four samples P75 is the maximum. One delayed first ACK
        // could otherwise count as several consecutive slow observations.
        if (count >= 4) {
            slow = if (tier < slowMs.size && ackP75Ms >= slowMs[tier]) slow + 1 else 0
            fast = if (tier > 0 && ackP75Ms <= recoverMs[tier]) fast + 1 else 0
            val recoverySamples = if (ackP75Ms <= recoverMs[tier] - 8) 4 else 8
            if (slow >= 2) {
                tier++
                slow = 0
            } else if (fast >= recoverySamples) {
                tier--
                fast = 0
            }
            adjustHighRate()
        }

        // A parked static page may only send one frame. Its first receipt can
        // authorize a single refinement, even when the base JPEG exceeds 64 KiB.
        detailReady = tier <= 1 && quality >= dynamicQuality[tier] &&
            bytes in 1..MAX_DETAIL_BYTES && elapsedMs < slowMs[1] && ackP75Ms < slowMs[1]
    }

    // Adjust cadence independently of JPEG quality. The low-rate congestion tiers
    // retain precedence, even if a burst would have skipped several high-rate steps.
    private fun adjustHighRate() {
        if (tier > 0) {
            rateIndex = highRates.lastIndex
            rateStreak = 0
            return
        }
        when {
            rateIndex < highRates.lastIndex && ackP75Ms >= downMs[rateIndex] -> {
                rateStreak = maxOf(0, rateStreak) + 1
                if (rateStreak >= 2) {
                    rateIndex++
                    rateStreak = 0
                }
            }
            rateIndex > 0 && ackP75Ms <= upMs[rateIndex - 1] -> {
                rateStreak = minOf(0, rateStreak) - 1
                if (rateStreak <= -2) {
                    rateIndex--
                    rateStreak = 0
                }
            }
            else -> rateStreak = 0
        }
    }

    companion object {
        private const val WINDOW = 16
        private val highRates = intArrayOf(ClusterCompositorEngine.MAX_DYNAMIC_FPS, 50, 45, 40, 35, 30)
        // Keep the producer slightly ahead of the measured receiver. Separated
        // entry/exit thresholds prevent adjacent rates oscillating on 1 ms jitter.
        private val downMs = longArrayOf(20, 23, 26, 29, 34)
        private val upMs = longArrayOf(17, 20, 23, 26, 30)
        const val MAX_DETAIL_BYTES = 160 * 1024
        private const val REDUCED_STILL_QUALITY = 92
        private val fpsCaps = intArrayOf(ClusterCompositorEngine.MAX_DYNAMIC_FPS, 25, 20, 15, 10)
        private val dynamicQuality = intArrayOf(JpegBudgetController.DEFAULT_QUALITY, 86, 82, 78, 72)
        private val slowMs = longArrayOf(48, 68, 100, 160)
        private val recoverMs = longArrayOf(0, 38, 52, 75, 115)
    }
}
