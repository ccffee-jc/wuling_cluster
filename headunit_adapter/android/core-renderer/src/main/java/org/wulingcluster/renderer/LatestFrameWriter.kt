package org.wulingcluster.renderer

import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.wulingcluster.protocol.Xg10Protocol

/**
 * One compositor producer, one serial sender, two payload slots. A successful receipt can
 * release the wire early. Only the compositor can release the associated byte buffer.
 */
internal class LatestFrameWriter<T : Any>(
    private val send: (T, ByteArray, Int) -> Result,
    private val confirmed: (T) -> Boolean,
    private val wake: () -> Unit,
) {
    constructor(send: (T, ByteArray, Int) -> Result, wake: () -> Unit) : this(send, { false }, wake)

    enum class Result { SENT, STALE, FAILED }
    enum class Offer { ADDED, REPLACED, DRAIN, CLOSED }

    class Completion<T : Any>(
        val ticket: T,
        val result: Result,
        val bytes: ByteArray,
        val length: Int,
        val nanos: Long,
        val finishedNs: Long,
    )

    private class Frame<T : Any>(val ticket: T, val bytes: ByteArray, val length: Int)

    private val lock = ReentrantLock()
    private val buffers = arrayOfNulls<ByteArray>(2)
    private var nextSlot = 0
    @Volatile private var sender: Thread? = null
    private var closed = false
    private var writing = false
    private var pending: Frame<T>? = null
    private var completed: Completion<T>? = null
    // Occupies buffers[nextSlot] when a confirmed predecessor has not been collected yet.
    private var acknowledged: Completion<T>? = null

    /** Also called under the protocol monitor. Never take a lock or touch the adapter here. */
    fun receiptChanged() = LockSupport.unpark(sender)

    /** A write owns its slot through socket completion and receipt collection. */
    val inFlight: Boolean
        get() = lock.withLock { writing || completed != null }

    /** The producer can replace this frame until take() transfers ownership. */
    val hasPending: Boolean
        get() = lock.withLock { pending != null }

    /** Only the staged successor can be replaced. A write in progress, an ACK already
     * published, or a predecessor awaiting collection must not suppress pre-encoding.
     * Like pollWhenSent, the predicate may only read a ticket's published state. */
    fun pendingBehindReceipt(ticket: T, waiting: (T) -> Boolean): Boolean = lock.withLock {
        val prior = completed
        pending?.ticket === ticket && prior?.result == Result.SENT && waiting(prior.ticket)
    }

    val saturated: Boolean
        get() = lock.withLock { acknowledged != null || (pending != null && (writing || completed != null)) }

    // Keep this a single snapshot. take() can move pending to writing between reads.
    val busy: Boolean
        get() = lock.withLock { writing || pending != null || completed != null }

    /** For a polling-only sender the last result always leaves one writable slot. */
    fun offer(ticket: T, bytes: ByteArray, length: Int): Boolean {
        val result = tryOffer(ticket, bytes, length)
        check(result != Offer.DRAIN)
        return result == Offer.REPLACED
    }

    /** DRAIN leaves the input untouched. Collect the predecessor before reusing its slot. */
    fun tryOffer(ticket: T, bytes: ByteArray, length: Int): Offer = lock.withLock {
        if (closed) return Offer.CLOSED
        if (acknowledged != null) return Offer.DRAIN
        require(length in 1..minOf(bytes.size, Xg10Protocol.MAX_JPEG_BYTES))
        val replaced = pending != null
        val buffer = buffers[nextSlot] ?: ByteArray(Xg10Protocol.MAX_JPEG_BYTES).also {
            buffers[nextSlot] = it
        }
        bytes.copyInto(buffer, endIndex = length)
        pending = Frame(ticket, buffer, length)
        if (sender == null) {
            Thread(::runWriter, "ClusterFrameWriter").apply {
                isDaemon = true
                sender = this
                start()
            }
        }
        LockSupport.unpark(sender)
        if (replaced) Offer.REPLACED else Offer.ADDED
    }

    fun cancelPending(): Boolean = lock.withLock {
        val removed = pending != null
        pending = null
        removed
    }

    /** The returned payload is valid until the next offer, even if a new write starts now. */
    fun poll(): Completion<T>? = pollWhenSent { true }

    fun pollWhenSent(readyToRelease: (T) -> Boolean): Completion<T>? =
        pollWhenSent(confirmationFailed = { false }, readyToRelease = readyToRelease)

    /**
     * Both predicates may only inspect local flags. A write and its ACK can complete in
     * either order. A negative ACK must discard the staged frame under this same lock,
     * before take() can see a free slot. The result still describes the socket write.
     * A stale ticket never reached the wire, so its replacement can proceed.
     */
    fun pollWhenSent(
        confirmationFailed: (T) -> Boolean,
        readyToRelease: (T) -> Boolean,
    ): Completion<T>? = lock.withLock {
        acknowledged?.let {
            acknowledged = null
            return it
        }
        val done = completed ?: return null
        when (done.result) {
            Result.SENT -> {
                if (!readyToRelease(done.ticket)) return null
                if (confirmationFailed(done.ticket)) pending = null
            }
            Result.FAILED -> pending = null
            Result.STALE -> Unit
        }
        completed = null
        if (pending != null) LockSupport.unpark(sender)
        done
    }

    /** Never interrupt a packet in progress or wait for socket I/O. */
    fun close() = lock.withLock {
        closed = true
        pending = null
        completed = null
        acknowledged = null
        buffers.fill(null)
        LockSupport.unpark(sender)
    }

    private fun take(): Frame<T>? {
        while (true) {
            lock.withLock {
                if (closed) return null
                val frame = pending
                val prior = completed
                // The policy releases sampled frames on ACK and unsampled frames on write.
                // Failures and stale tickets still require the compositor's decision.
                if (frame != null && (prior == null ||
                        (prior.result == Result.SENT && confirmed(prior.ticket)))) {
                    check(acknowledged == null)
                    acknowledged = prior
                    completed = null
                    pending = null
                    nextSlot = 1 - nextSlot
                    writing = true
                    return frame
                }
            }
            // The permit survives an ACK arriving between the predicate and park().
            LockSupport.park(this)
            Thread.interrupted()
        }
    }

    private fun runWriter() {
        while (true) {
            val frame = take() ?: return
            val start = System.nanoTime()
            val result = try {
                send(frame.ticket, frame.bytes, frame.length)
            } catch (_: Exception) {
                Result.FAILED
            }
            val finish = System.nanoTime()
            lock.withLock {
                writing = false
                if (closed) return
                completed = Completion(frame.ticket, result, frame.bytes, frame.length, finish - start, finish)
            }
            wake()
        }
    }
}
