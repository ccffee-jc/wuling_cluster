package org.wulingcluster.renderer

/** Single-writer delivery state. A failed send or a changed session always needs a real frame. */
internal class FrameSchedule {
    enum class Action {
        FRAME,
        PING,
        WAIT,
    }

    private var sentSession: Int? = null
    private var sentQuality = -1
    private var pending = false
    var revision = 0L
        private set
    var pingAt = Long.MAX_VALUE
        private set

    private var lastChange = Long.MIN_VALUE
    private var attempted = false
    private var pendingChange = 0L
    private var lastRequest: Int? = null
    private var cadenceFps = 0
    private var remainder = 0

    // Advance only on a real draw. Round cumulative time up (60 fps = 17, 17, 16 ms)
    // without catching up after a stall or advancing the phase on an idle wake-up.
    fun nextIntervalMs(fps: Int): Long {
        if (fps != cadenceFps) {
            cadenceFps = fps
            remainder = fps - 1
        }
        val ticks = 1000 + remainder
        remainder = ticks % fps
        return (ticks / fps).toLong()
    }

    fun requestQuality(request: Int, now: Long) {
        if (lastRequest == request) return
        lastRequest = request
        lastChange = now
        attempted = false
    }

    fun changed(now: Long = 0L) {
        pendingChange = now
        revision++
        pending = true
    }

    /** Only a queued image of the latest revision may defer the next wallpaper poll.
     * The limit is measured from the queued draw, so repeated wakeups cannot extend it.
     * The original picture stays ready to send as soon as the ACK releases the wire. */
    fun videoPollDeadline(
        ordinary: Boolean, queuedRevision: Long, queuedVideoAt: Long, now: Long, fps: Int,
    ): Long {
        if (!ordinary || !pending || revision != queuedRevision || queuedVideoAt < 0L ||
            now < queuedVideoAt || (fps != 30 && fps != 60)) return 0L
        val deadline = queuedVideoAt + (2000L + fps - 1) / fps
        return if (now < deadline) deadline else 0L
    }

    /** Refine only confirmed pixels. A slow ACK must not restart the 200 ms delay. */
    fun refineAt(session: Int, target: Int?): Long =
        if (pending || attempted || session != sentSession || target == null || target <= sentQuality)
            Long.MAX_VALUE
        else lastChange + STILL_DELAY_MS

    fun attemptedRefinement() {
        attempted = true
    }

    // ACKs can change the motion tier. Never resend a lower quality version
    // of the same still picture just because its own ACK was relatively slow.
    fun holdRefinedQuality(session: Int, dynamic: Int): Int =
        if (!pending && session == sentSession && attempted) sentQuality else dynamic

    fun canReuseRefinement(session: Int): Boolean =
        pending && attempted && session == sentSession

    /** A byte-identical patch does not renew the receiver's watchdog. */
    fun reuse(session: Int, quality: Int): Boolean {
        if (!pending || session != sentSession || quality != sentQuality) return false
        pending = false
        return true
    }

    fun invalidate() {
        revision++
        pending = false
        sentSession = null
        attempted = false
        lastChange = Long.MIN_VALUE
        pingAt = Long.MAX_VALUE
    }

    fun action(session: Int, quality: Int, now: Long) =
        when {
            pending || sentSession != session || quality != sentQuality -> Action.FRAME
            now >= pingAt -> Action.PING
            else -> Action.WAIT
        }

    /** Every successful write in this epoch changes the receiver's pixels, even if a
     * newer frame is pending. Only the latest submission can satisfy pending work. */
    fun completeFrame(
        ticket: Long, latest: Boolean, session: Int, quality: Int, now: Long,
        baseline: DeliveredJpeg, bytes: ByteArray, length: Int, protectedBlocks: Int = 0,
        recordBaseline: Boolean = true,
    ): Boolean {
        if (recordBaseline) baseline.record(session, quality, bytes, length, protectedBlocks)
        else baseline.clear()
        if (!latest || ticket != revision) return false
        delivered(session, quality, now)
        return true
    }

    fun delivered(session: Int, quality: Int, now: Long) {
        // Only an actual change restarts the timer. A repeated JPEG can reuse
        // its last confirmation and must not push back the original deadline.
        if (pending || lastChange == Long.MIN_VALUE || (sentSession != null && sentSession != session)) {
            lastChange = if (pending) pendingChange else now
            attempted = false
        }
        pending = false
        sentSession = session
        sentQuality = quality
        pingAt = now + 1000L
    }

    private companion object {
        const val STILL_DELAY_MS = 200L
    }
}
