package org.wulingcluster.theme

import android.graphics.Bitmap
import java.io.File

internal data class WallpaperFrame(val pixels: Bitmap, val revision: Long)

/** Hold fractional milliseconds across polls; skip missed slots instead of catching up in bursts. */
internal class WallpaperCadence {
    private var nextTicks = 0L
    private var fps = 0
    private var retries = 0
    private var retryPending = false
    private var restartedAt = 0L
    var due = 0L
        private set

    fun shouldPoll(now: Long, rate: Int, fixed: Boolean): Boolean {
        if (due == Long.MAX_VALUE) return false
        if (retryPending) return now >= due
        // Fixed mode has a drawing clock. Never reject a ready frame just because
        // the decoder and drawing clocks rounded a fractional millisecond differently.
        return fixed || now >= due || rate != fps
    }

    fun advance(
        now: Long, rate: Int, finished: Boolean, failed: Boolean = false, fixed: Boolean = false,
        hasFrame: Boolean = false,
    ) {
        if (failed) {
            retryPending = true
            due = retryDelays.getOrNull(retries++)?.let { now + it } ?: Long.MAX_VALUE
            return
        }
        if (retryPending) {
            restartedAt = now
            retryPending = false
            fps = 0
        } else if (retries > 0 && hasFrame && now - restartedAt >= 5_000L) {
            retries = 0
        }
        // An early wake may consume a new frame but does not count as another timer tick.
        if (fixed && !finished && rate == fps && now < due) return
        val ticks = now * rate
        if (rate != fps || ticks - nextTicks >= 500L) nextTicks = ticks
        fps = rate
        nextTicks += 1000L
        due = if (finished) Long.MAX_VALUE else (nextTicks + rate - 1) / rate
    }

    private companion object {
        val retryDelays = longArrayOf(500L, 2_000L, 8_000L)
    }
}

/**
 * One lease per visible movie. Closed leases detach immediately, the decoder releases
 * MediaCodec on its own worker. The deadline is independent of safety and vehicle updates.
 */
class WallpaperPlayback(private val onFrameReady: (() -> Unit)? = null) : AutoCloseable {
    private class Lease(val style: WallpaperStyle, val file: File, widget: ThemeWidget, stats: WallpaperVideoStats) {
        val player = WallpaperPlayer(WallpaperProjection(style, widget.width, widget.height), stats)
        val cadence = WallpaperCadence()
    }

    private val stats = WallpaperVideoStats()
    private val players = mutableMapOf<String, Lease>()
    private var owner: LiveScene? = null
    var next = Long.MAX_VALUE
        private set

    var hasVideo = false
        private set
    // Highest active source cap, including the theme's requested FPS.
    var currentLimit = -1
        private set

    /** Counts since the previous sample. A frame can be decoded and later dropped in different windows. */
    fun drainVideoStats(): WallpaperVideoSample = stats.sample()

    fun update(
        scene: LiveScene?, now: Long, limit: Int, defer: Boolean = false, tier: Int = 0,
        fixed: Boolean = false, gpuSink: GpuWallpaperSink? = null,
    ): Boolean {
        if (scene !== owner) close()
        hasVideo = false
        currentLimit = -1
        if (scene == null || scene.wallpapers.isEmpty()) return closeMovies()
        owner = scene
        if (limit <= 0) {
            hasVideo = scene.wallpapers.values.any { it.kind == "video" && it.opacity > 0 && it.asset.isNotEmpty() }
            if (hasVideo) currentLimit = 0
            return closeMovies()
        }
        next = Long.MAX_VALUE
        var changed = false
        val gpuEligibleId = if (gpuSink != null && tier == 0) scene.gpuWallpaperEligibleId() else null
        val iterator = players.iterator()
        while (iterator.hasNext()) {
            val (id, lease) = iterator.next()
            if (scene.wallpapers[id] !== lease.style) {
                lease.player.close()
                iterator.remove()
                val removedCpu = scene.videoFrames.remove(id) != null
                val removedGpu = scene.gpuVideoFrames.remove(id) != null
                if (removedCpu || removedGpu) {
                    scene.wallpaperChanged(id)
                    changed = true
                }
            }
        }
        for ((id, style) in scene.wallpapers) {
            if (style.kind != "video" || style.opacity == 0 || style.asset.isEmpty() ||
                scene.theme.rootDirPath.isEmpty()) continue
            hasVideo = true
            // Bound concurrent hardware decoders even if an imported theme stacks videos.
            if (id !in players && players.size >= 2) continue
            val lease = players.getOrPut(id) {
                Lease(style, File(scene.theme.rootDirPath).child(style.asset), scene.theme.scene.world.getValue(id), stats)
            }
            val p = lease.player
            p.gpuSink = if (id == gpuEligibleId) gpuSink else null
            val fps = minOf(style.fps, limit)
            currentLimit = maxOf(currentLimit, fps)
            val cadence = lease.cadence
            if (cadence.shouldPoll(now, fps, fixed)) {
                if (defer) {
                    // Sample the vehicle first. Do not start a full-screen redraw for a lamp edge.
                    val delay = if (fixed) minOf(33, 1000 / limit) else 33
                    next = minOf(next, now + delay)
                    continue
                }
                val old = scene.videoFrames[id]
                val oldGpuRev = scene.gpuVideoFrames[id]
                val image = p.frame(
                    lease.file, style.startMs, style.endMs, style.speed, style.loop, fps, tier,
                    if (fixed || p.gpuSink != null) onFrameReady else null,
                )
                if (p.gpuFramePublished && p.gpuSink != null) {
                    val rev = p.gpuRevision
                    val cpuCleared = scene.videoFrames.remove(id) != null
                    if (oldGpuRev != rev || cpuCleared) {
                        scene.gpuVideoFrames[id] = rev
                        scene.wallpaperChanged(id)
                        changed = true
                    }
                    cadence.advance(now, fps, p.finished, p.failed, fixed, hasFrame = true)
                } else {
                    val gpuCleared = scene.gpuVideoFrames.remove(id) != null
                    if (gpuCleared || image !== old?.pixels || (image != null && old?.revision != p.revision)) {
                        if (image == null) scene.videoFrames.remove(id)
                        else scene.videoFrames[id] = WallpaperFrame(image, p.revision)
                        scene.wallpaperChanged(id)
                        changed = true
                    }
                    cadence.advance(now, fps, p.finished, p.failed, fixed, hasFrame = image != null)
                }
                if (p.failed) p.close()
            }
            next = minOf(next, cadence.due)
        }
        return changed
    }

    private fun closeMovies(): Boolean {
        next = Long.MAX_VALUE
        if (players.isEmpty()) return false
        val scene = owner
        var changed = false
        for ((id, lease) in players) {
            lease.player.gpuSink = null
            lease.player.close()
            val removedCpu = scene?.videoFrames?.remove(id) != null
            val removedGpu = scene?.gpuVideoFrames?.remove(id) != null
            if (removedCpu || removedGpu) {
                scene?.wallpaperChanged(id)
                changed = true
            }
        }
        players.clear()
        return changed
    }

    override fun close() {
        closeMovies()
        hasVideo = false
        currentLimit = -1
        owner = null
    }
}
