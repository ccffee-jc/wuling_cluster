package org.wulingcluster.renderer

/**
 * One compositor, one asynchronous JPEG reader. The writer owns both buffers except
 * for the borrowed pixels. Only the compositor swaps buffers. A release racing with
 * writable() can at most cause one unnecessary swap, never a write into a live job.
 */
internal class FrameLease<T : Any>(spare: T) {
    var spare: T = spare
        private set
    @Volatile private var reading: T? = null

    fun borrow(frame: T) {
        check(reading == null && frame !== spare)
        reading = frame
    }

    fun release() { reading = null }

    fun writable(current: T): T {
        if (current !== reading) return current
        val target = spare
        spare = current
        return target
    }
}
