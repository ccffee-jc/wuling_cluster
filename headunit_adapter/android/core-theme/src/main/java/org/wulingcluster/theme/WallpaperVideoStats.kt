package org.wulingcluster.theme

/** Per-window counters and mean wall times on the video worker, not GPU execution times. */
data class WallpaperVideoSample(
    val decoded: Int, val dropped: Int, val late: Int, val cadence: Int,
    val replaced: Int, val cancelled: Int,
    val textureMs: Float, val readbackMs: Float, val copyMs: Float, val path: String,
)

internal enum class VideoDrop { LATE, CADENCE, REPLACED, CANCELLED }

/** Shared by all visible movies and their asynchronously retiring workers. */
internal class WallpaperVideoStats {
    private var decoded = 0
    private val drops = IntArray(VideoDrop.entries.size)
    private var frames = 0
    private var textureNs = 0L
    private var readbackNs = 0L
    private var copyNs = 0L
    private var path = ""

    @Synchronized fun decoded() { decoded++ }
    @Synchronized fun dropped(reason: VideoDrop = VideoDrop.CANCELLED) { drops[reason.ordinal]++ }

    @Synchronized fun record(texture: Long, readback: Long, copy: Long, mode: String) {
        frames++
        textureNs += texture
        readbackNs += readback
        copyNs += copy
        path = if (path.isEmpty() || mode == path) mode else "MIXED"
    }

    @Synchronized fun sample(): WallpaperVideoSample {
        val result = WallpaperVideoSample(
            decoded, drops.sum(), drops[VideoDrop.LATE.ordinal], drops[VideoDrop.CADENCE.ordinal],
            drops[VideoDrop.REPLACED.ordinal], drops[VideoDrop.CANCELLED.ordinal],
            textureNs / 1_000_000f / frames.coerceAtLeast(1),
            readbackNs / 1_000_000f / frames.coerceAtLeast(1),
            copyNs / 1_000_000f / frames.coerceAtLeast(1), path.ifEmpty { "NONE" },
        )
        decoded = 0
        drops.fill(0)
        frames = 0
        textureNs = 0L
        readbackNs = 0L
        copyNs = 0L
        path = ""
        return result
    }

    fun drain(): Pair<Int, Int> = sample().let { it.decoded to it.dropped }
}
