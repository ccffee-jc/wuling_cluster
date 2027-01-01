package org.wulingcluster.protocol

/** Published once, before send, and completed by the protocol reader. Acknowledgements and
 * local write completions may arrive in either order. The callback may only wake the worker. */
class VideoReceipt(
    val sampled: Boolean = false,
    val forceAck: Boolean = false,
    private val wake: () -> Unit,
) {
    enum class State { WAITING, WRITTEN, CONFIRMED, FAILED }
    @Volatile var state = State.WAITING
        private set
    var elapsedMs = 0L
        private set

    /** An unsampled socket write releases the writer but is never a successful ACK. */
    internal fun written() {
        if (state != State.WAITING) return
        state = State.WRITTEN
        wake()
    }

    internal fun finish(accepted: Boolean, elapsed: Long) {
        if (state != State.WAITING) return
        elapsedMs = elapsed.coerceAtLeast(0L)
        state = if (accepted) State.CONFIRMED else State.FAILED
        wake()
    }
}

/** The receiver decodes TCP images in order. Allow one ordinary write without waiting,
 * then require a matching reply before the next pair. Keep its sequence for unsolicited
 * decode failures. No queue of pixels or waits on the protocol reader. */
internal class VideoAckGate {
    private class Pending(
        val key: Int, val connection: Int, val session: Int, val generation: Long,
        val started: Long, val receipt: VideoReceipt,
    )
    private var pending: Pending? = null
    private var unsampled: Pending? = null
    val needsSample get() = unsampled != null
    private var sampled = false
    private var lastBytes = 0
    private var timeouts = 0L
    private var rejects = 0L
    var paced = false
        private set
    val busy get() = pending != null

    fun reserve(connection: Int, session: Int, generation: Long, seq: Int, now: Long,
                length: Int, receipt: VideoReceipt, requireAck: Boolean = true): Boolean {
        if (pending != null || receipt.state != VideoReceipt.State.WAITING) return false
        if (!requireAck && (!receipt.sampled || receipt.forceAck || unsampled != null)) return false
        val frame = Pending(seq, connection, session, generation, now, receipt)
        if (requireAck) pending = frame else unsampled = frame
        paced = true
        sampled = receipt.sampled
        lastBytes = length
        return true
    }

    fun acknowledge(connection: Int, session: Int, generation: Long, seq: Int, now: Long, ok: Boolean): Boolean {
        // Firmware reports errors even for an image sent without FLAG_WANT_ACK.
        val skipped = unsampled
        if (!ok && skipped != null && seq == skipped.key && connection == skipped.connection &&
            session == skipped.session && generation == skipped.generation) {
            unsampled = null
            rejects++
            skipped.receipt.finish(false, now - skipped.started)
            return true
        }
        val frame = pending ?: return false
        if (connection != frame.connection || session != frame.session ||
            generation != frame.generation || seq != frame.key) return false
        pending = null
        unsampled = null
        if (!ok) rejects++
        frame.receipt.finish(ok, now - frame.started)
        return true
    }

    fun failed(seq: Int) {
        unsampled?.takeIf { it.key == seq }?.let {
            unsampled = null
            it.receipt.finish(false, 0)
            return
        }
        val frame = pending ?: return
        if (frame.key != seq) return
        pending = null
        frame.receipt.finish(false, 0)
    }

    fun expire(now: Long): Boolean {
        val frame = pending ?: return false
        if (now - frame.started < TIMEOUT_MS) return false
        timeouts++
        pending = null
        frame.receipt.finish(false, now - frame.started)
        return true
    }

    fun reset() {
        val previous = pending
        val skipped = unsampled
        unsampled = null
        sampled = false
        pending = null
        paced = false
        lastBytes = 0
        previous?.receipt?.finish(false, 0L)
        skipped?.receipt?.finish(false, 0L)
    }

    fun describe(stats: ConfirmationStats, now: Long): ConfirmationStats =
        stats.copy(paced = paced && !sampled, sampled = sampled, outstanding = if (busy) 1 else 0,
            waitingMs = pending?.let { (now - it.started).coerceAtLeast(0L) } ?: 0L,
            lastBytes = lastBytes, timeouts = timeouts, rejects = rejects)

    companion object {
        // Independent of the 1s write timer. Leave room for STOP before the 3s watchdog.
        const val TIMEOUT_MS = 2200L
    }
}
