package org.wulingcluster.renderer

import java.util.concurrent.Executors

/**
 * One compositor producer/consumer. The latest unsubmitted picture remains on the
 * compositor's canvas. No FIFO of old frames and no waiting for JPEG on the draw thread.
 */
internal class SingleFlightEncoder<T : Any>(
    private val wake: () -> Unit,
    private val release: () -> Unit,
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { job ->
        Thread(job, "ClusterJpegEncoder").apply { isDaemon = true }
    }
    private var closed = false
    private var launched = false
    var busy = false
        private set
    @Volatile private var completed: Result<T>? = null

    fun submit(block: () -> T): Boolean {
        if (closed || busy) return false
        busy = true
        try {
            executor.execute {
                completed = runCatching(block)
                wake()
            }
            launched = true
        } catch (t: Throwable) {
            busy = false
            throw t
        }
        return true
    }

    fun poll(): Result<T>? {
        if (closed) return null
        val result = completed ?: return null
        completed = null
        busy = false
        return result
    }

    // JNI resources are thread-local. Tear down after any in-flight conversion finishes.
    override fun close() {
        if (closed) return
        closed = true
        if (launched) executor.execute(release) else release()
        executor.shutdown()
    }
}
