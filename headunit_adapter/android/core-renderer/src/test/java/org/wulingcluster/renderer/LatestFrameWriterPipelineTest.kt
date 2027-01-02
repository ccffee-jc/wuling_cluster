package org.wulingcluster.renderer

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.renderer.LatestFrameWriter.Result

class LatestFrameWriterPipelineTest {
    private class Ticket(val id: Int) {
        var accepted: Boolean? = null
    }

    private class Write(val ticket: Ticket, val buffer: ByteArray, val size: Int)

    // Block the socket write and the receiver's acknowledgement independently.
    private class Pipeline : AutoCloseable {
        val writes = LinkedBlockingQueue<Write>()
        private val results = LinkedBlockingQueue<Result>()
        private val completed = Semaphore(0)
        val writer = LatestFrameWriter<Ticket>(
            send = { ticket, bytes, size ->
                writes.add(Write(ticket, bytes, size))
                results.take()
            },
            wake = { completed.release() },
        )

        fun offer(ticket: Ticket, replaces: Boolean = false) {
            val input = ByteArray(16 + ticket.id) { ticket.id.toByte() }
            assertEquals(replaces, writer.offer(ticket, input, input.size))
            input.fill(0) // The encoder reuses its scratch buffer immediately.
        }

        fun next(ticket: Ticket): Write {
            val write = checkNotNull(writes.poll(3, TimeUnit.SECONDS))
            assertSame(ticket, write.ticket)
            assertEquals(16 + ticket.id, write.size)
            assertTrue(writer.inFlight)
            assertTrue(writer.busy)
            assertFalse(writer.hasPending)
            assertFalse(writer.saturated)
            return write
        }

        fun finish(result: Result = Result.SENT) {
            results.add(result)
            assertTrue(completed.tryAcquire(3, TimeUnit.SECONDS))
        }

        fun collect() = writer.pollWhenSent(
            confirmationFailed = { it.accepted == false },
            readyToRelease = { it.accepted != null },
        )

        override fun close() {
            writer.close()
            results.offer(Result.FAILED)
        }
    }

    @Test
    fun onlyAnExactPendingJpegBehindAnUnansweredWriteAppliesBackpressure() = Pipeline().use { p ->
        val first = Ticket(1)
        val staged = Ticket(2)
        fun blocked(ticket: Ticket) = p.writer.pendingBehindReceipt(ticket) { it.accepted == null }
        p.offer(first)
        p.next(first)
        assertFalse(blocked(first))
        p.offer(staged)
        assertFalse(blocked(staged)) // Still writing. No known ACK wait yet.
        p.finish()
        assertTrue(blocked(staged))
        assertFalse(blocked(Ticket(2)))
        val safety = Ticket(3)
        p.offer(safety, replaces = true)
        assertFalse(blocked(staged))
        assertTrue(blocked(safety))
        first.accepted = true
        assertFalse(blocked(safety)) // ACK arrived before the compositor drained the result.
        assertSame(first, p.collect()?.ticket)
        p.next(safety)
        assertFalse(blocked(safety))
        p.finish()
        assertSame(safety, p.writer.poll()?.ticket)
    }

    @Test
    fun replacementsNeverModifyTheWritingOrUnacknowledgedSlot() = Pipeline().use { p ->
        val first = Ticket(1)
        val latest = Ticket(5)
        p.offer(first)
        val a = p.next(first)
        p.offer(Ticket(2))
        p.offer(Ticket(3), replaces = true)
        assertTrue(p.writer.hasPending)
        assertTrue(p.writer.saturated)
        assertNull(p.collect())
        p.finish()
        assertNull(p.collect())
        assertTrue(p.writer.inFlight)
        p.offer(Ticket(4), replaces = true)
        p.offer(latest, replaces = true)
        assertTrue(p.writes.isEmpty())
        first.accepted = true
        val done = checkNotNull(p.collect())
        val b = p.next(latest)
        assertNotSame(a.buffer, b.buffer)
        assertSame(a.buffer, done.bytes)
        assertArrayEquals(ByteArray(17) { 1 }, done.bytes.copyOf(done.length))
        assertArrayEquals(ByteArray(21) { 5 }, b.buffer.copyOf(b.size))

        val third = Ticket(6)
        p.offer(third)
        latest.accepted = true // ACK precedes local socket completion.
        assertNull(p.collect())
        p.finish()
        assertSame(latest, p.collect()?.ticket)
        assertSame(a.buffer, p.next(third).buffer)
        assertArrayEquals(ByteArray(21) { 5 }, b.buffer.copyOf(b.size))
        p.finish()
        assertSame(third, p.writer.poll()?.ticket)
        assertFalse(p.writer.busy)
    }

    @Test
    fun negativeAckDiscardsStagedFrameBeforeReleasingTheWriter() = Pipeline().use { p ->
        val first = Ticket(1)
        p.offer(first)
        p.next(first)
        p.finish()
        p.offer(Ticket(2))
        assertNull(p.collect())
        first.accepted = false
        assertEquals(Result.SENT, p.collect()?.result)
        assertFalse(p.writer.busy)
        assertFalse(p.writer.hasPending)
        assertTrue(p.writes.isEmpty())

        val retry = Ticket(3)
        p.offer(retry)
        p.next(retry)
        p.finish()
        assertSame(retry, p.writer.pollWhenSent { true }?.ticket)
    }

    @Test
    fun socketFailureDoesNotWaitForAckAndDiscardsStagedFrame() = Pipeline().use { p ->
        val first = Ticket(1)
        p.offer(first)
        p.next(first)
        p.offer(Ticket(2))
        p.finish(Result.FAILED)
        assertEquals(Result.FAILED, p.collect()?.result)
        assertFalse(p.writer.busy)
        assertTrue(p.writes.isEmpty())
    }

    @Test
    fun staleBeforeWriteLetsNewerCriticalFrameProceedWithoutWaitingForAck() = Pipeline().use { p ->
        val first = Ticket(1)
        val latest = Ticket(2)
        p.offer(first)
        p.next(first)
        p.offer(latest)
        p.finish(Result.STALE)
        assertEquals(Result.STALE, p.collect()?.result)
        p.next(latest)
        p.finish()
        assertSame(latest, p.writer.poll()?.ticket)
    }

    @Test
    fun resetCancelsOnlyTheQueuedSlotWhileTheOldWriteDrains() = Pipeline().use { p ->
        val first = Ticket(1)
        p.offer(first)
        p.next(first)
        p.offer(Ticket(2))
        assertTrue(p.writer.cancelPending())
        assertFalse(p.writer.cancelPending())
        assertFalse(p.writer.hasPending)
        assertTrue(p.writer.inFlight)
        p.finish()
        assertNull(p.collect())
        first.accepted = true
        assertSame(first, p.collect()?.ticket)
        assertFalse(p.writer.busy)
        assertTrue(p.writes.isEmpty())
    }
}
