package org.wulingcluster.protocol

/** Receiver confirmations are distinct from a successful write to the local socket. */
data class ConfirmationStats(
    val criticalP95Ms: Long = 0,
    val criticalP99Ms: Long = 0,
    val turnP95Ms: Long = 0,
    val turnP99Ms: Long = 0,
    val criticalSamples: Long = 0,
    val turnSamples: Long = 0,
    val latestMs: Long = 0,
    val lastAtMs: Long = 0,
    val total: Long = 0,
    val paced: Boolean = false,
    val outstanding: Int = 0,
    val waitingMs: Long = 0,
    val lastBytes: Int = 0,
    val timeouts: Long = 0,
    val rejects: Long = 0,
    /** A subset of images requests a reply. The count is a sample rate, not decoded FPS. */
    val sampled: Boolean = false,
)
