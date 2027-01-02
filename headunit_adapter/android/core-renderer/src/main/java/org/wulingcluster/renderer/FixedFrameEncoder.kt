package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.theme.DirtyRects
import org.wulingcluster.theme.PriorityRegions

/** Borrow completed pixels until encode finishes. The small Q100 mask is always snapshotted. */
internal class FixedFrameEncoder<T : Any>(width: Int, height: Int, fullRangeJpeg: Boolean, wake: () -> Unit) : AutoCloseable {
    class Encoded<T>(
        val tag: T,
        val budget: JpegBudgetController,
        val outcome: JpegBudgetController.LengthEncodeOutcome,
        val encoder: FrameEncoder,
    )

    private val lease = FrameLease(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
    fun writable(current: Bitmap): Bitmap = lease.writable(current)
    private val priority = PriorityRegions()
    private val full = DirtyRects(width, height)
    private val metrics = Performance(AtomicInteger(), SystemClock.elapsedRealtime())
    private val encoder = FrameEncoder(lease.spare, fullRangeJpeg)
    private val jobs = SingleFlightEncoder<Encoded<T>>(wake) {
        encoder.releaseCompression()
        lease.spare.recycle()
    }
    val busy get() = jobs.busy

    fun submit(
        tag: T, source: Bitmap, mask: PriorityRegions, window: VideoWindow,
        target: Int, maxBytes: Int, controller: JpegBudgetController, startNs: Long,
    ) {
        check(!busy)
        priority.copyFrom(mask)
        val budget = controller.snapshot()
        lease.borrow(source)
        try {
            check(jobs.submit {
                try {
                    encoder.bindFullFrame(source, full)
                    val outcome = budget.encodeWithLength(
                        target, { (System.nanoTime() - startNs) / 1_000_000L }, maxBytes,
                    ) { q ->
                        if (encoder.encode(window, q, metrics, false, false, priority, maxBytes,
                                compareFixed = true)) encoder.length
                        else encoder.overBudgetBytes.takeIf { it > 0 } ?: -1
                    }
                    if (outcome.ok && encoder.protectedBlocks < 0) budget.priorityOverflow(outcome.qualityUsed)
                    Encoded(tag, budget, outcome, encoder)
                } finally {
                    lease.release()
                }
            })
        } catch (failure: Throwable) {
            lease.release()
            throw failure
        }
    }

    fun poll(stats: Performance): Result<Encoded<T>>? {
        val result = jobs.poll() ?: return null
        stats.collectEncoding(metrics)
        return result
    }

    override fun close() = jobs.close()
}
