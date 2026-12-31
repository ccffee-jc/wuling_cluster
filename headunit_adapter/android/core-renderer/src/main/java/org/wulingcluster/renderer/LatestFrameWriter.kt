package org.wulingcluster.renderer

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.wulingcluster.protocol.Xg10Protocol

/**
 * One compositor producer, one serial sender. The slot being written remains reserved
 * until the compositor takes its result, so an unobserved failure cannot start another send.
 */
internal class LatestFrameWriter<T : Any>(
    private val send: (T, ByteArray, Int) -> Result,
    private val wake: () -> Unit,
) {
    enum class Result { SENT, STALE, FAILED }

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
    private val ready = lock.newCondition()
    private val buffers = arrayOfNulls<ByteArray>(2)
    private var nextSlot = 0
    private var started = false
    private var closed = false
    private var writing = false
    private var pending: Frame<T>? = null
    private var completed: Completion<T>? = null

    /** A write owns its slot through socket completion and receipt collection. */
    val inFlight: Boolean
        get() = lock.withLock { writing || completed != null }

    /** The producer can replace this frame until take() transfers ownership. */
    val hasPending: Boolean
        get() = lock.withLock { pending != null }

    val saturated: Boolean
        get() = lock.withLock { pending != null && (writing || completed != null) }

    // Keep this a single snapshot. take() can move pending to writing between reads.
    val busy: Boolean
        get() = lock.withLock { writing || pending != null || completed != null }

    /** Copy the encoder's borrowed range. True means an older unsent ticket was replaced. */
    fun offer(ticket: T, bytes: ByteArray, length: Int): Boolean = lock.withLock {
        if (closed) return false
        require(length in 1..minOf(bytes.size, Xg10Protocol.MAX_JPEG_BYTES))
        val replaced = pending != null
        val buffer = buffers[nextSlot] ?: ByteArray(Xg10Protocol.MAX_JPEG_BYTES).also {
            buffers[nextSlot] = it
        }
        bytes.copyInto(buffer, endIndex = length)
        pending = Frame(ticket, buffer, length)
        if (!started) {
            started = true
            Thread(::runWriter, "ClusterFrameWriter").apply {
                isDaemon = true
                start()
            }
        }
        ready.signal()
        replaced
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
        ready.signal()
        done
    }

    /** Never interrupt a packet in progress or wait for socket I/O. */
    fun close() = lock.withLock {
        closed = true
        pending = null
        completed = null
        buffers.fill(null)
        ready.signal()
    }

    private fun take(): Frame<T>? = lock.withLock {
        while (!closed && (pending == null || completed != null)) ready.awaitUninterruptibly()
        if (closed) return null
        val frame = checkNotNull(pending)
        pending = null
        nextSlot = 1 - nextSlot
        writing = true
        frame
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
