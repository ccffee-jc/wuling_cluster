package org.wulingcluster.theme

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/** Nominal FPS only selects a readback path. Presentation still follows the source timestamps. */
internal fun WallpaperSampling.canReadYuv(
    nodeFps: Int, sourceFps: Float?, speed: Float, fixed: Boolean, tier: Int,
): Boolean {
    if (!fixed || tier != 0 || !nativeSize || nodeFps < 30) return false
    // Some extractors truncate 30000/1001 to 29. Keep the old high-rate policy for
    // unknown rates and speed changes, including accelerated low-rate clips.
    if (sourceFps == null || !sourceFps.isFinite() || sourceFps <= 0f) return nodeFps >= 45
    if (speed == 1f && sourceFps >= 29f && sourceFps < 31f) return true
    return nodeFps >= 45 && sourceFps * speed >= 45f
}

/** Half-open trim range. The clock starts at the first decoded sample, not when opening the file. */
internal class WallpaperTimeline(startMs: Long, endMs: Long, durationMs: Long, private val speed: Float) {
    init {
        require(startMs in 0 until durationMs && durationMs <= Long.MAX_VALUE / 2000)
        require(endMs == 0L || endMs in startMs + 1..durationMs)
        require(speed in .5f..2f)
    }
    val fromUs = startMs * 1000
    val untilUs = (if (endMs == 0L) durationMs else endMs) * 1000
    val lengthUs = at(untilUs)
    // Worker-owned checkpoint. A failed YUV read must retry the selected frame, while a
    // codec failure between images must not replay the frame already handed to the canvas.
    var seekUs = fromUs
        private set
    private var retryUs = fromUs
    var hasPublished = false
        private set
    private var cadenceOriginUs = -1L
    private val slotToleranceUs = kotlin.math.ceil(1_000.0 / speed).toLong()
    private var nextUs = 0L
    private var publishedNextUs = 0L
    var skipped = VideoDrop.CANCELLED
        private set

    private fun at(ptsUs: Long) = ((ptsUs - fromUs) / speed.toDouble()).toLong()

    /** Drop stale frames before GPU readback. Never slow down the source to meet the FPS cap. */
    fun select(ptsUs: Long, elapsedUs: Long, fps: Int): Long? {
        skipped = VideoDrop.CANCELLED
        if (ptsUs < seekUs || ptsUs >= untilUs) return null
        val whenUs = at(ptsUs)
        val rate = fps.coerceIn(1, WallpaperStyle.MAX_FPS)
        val periodUs = (1_000_000L + rate - 1) / rate
        // Anchor slots to the first in-range image, not to an arbitrary trim offset.
        // A millisecond of source rounding is two milliseconds at half speed.
        // Neither this rounding nor the phase changes the real presentation deadline.
        if (cadenceOriginUs < 0L) cadenceOriginUs = whenUs
        val slotUs = whenUs - cadenceOriginUs + slotToleranceUs
        if (slotUs < nextUs) {
            skipped = VideoDrop.CADENCE
            return null
        }
        val lateToleranceUs = maxOf(periodUs, if (rate >= 45) HIGH_FPS_LATE_TOLERANCE_US else periodUs)
        if (elapsedUs - whenUs >= lateToleranceUs) {
            skipped = VideoDrop.LATE
            return null
        }
        val withinSecond = slotUs % 1_000_000L
        val nextSlot = withinSecond * rate / 1_000_000L + 1
        nextUs = slotUs - withinSecond + (nextSlot * 1_000_000L + rate - 1) / rate
        retryUs = ptsUs
        return whenUs
    }

    fun published(ptsUs: Long) {
        hasPublished = true
        retryUs = ptsUs + 1
        publishedNextUs = nextUs
    }

    fun resume() {
        seekUs = retryUs
        // Retry a failed image but do not reopen a slot that reached the canvas.
        nextUs = publishedNextUs
    }

    // A previous sync sample may be much earlier than the point of failure. Keep original
    // PTS and trim bounds, but do not wait through the already played part a second time.
    fun startUs(nowUs: Long, ptsUs: Long) = if (seekUs > fromUs) nowUs - at(ptsUs) else nowUs

    fun rewind() {
        seekUs = fromUs
        retryUs = fromUs
        hasPublished = false
        cadenceOriginUs = -1L
        nextUs = 0L
        publishedNextUs = 0L
    }

    internal companion object {
        const val HIGH_FPS_LATE_TOLERANCE_US = 45_000L
    }
}

/** All operations are guarded by the player's lock. No queued frame can be modified by the worker. */
internal class WallpaperHandoff<T : Any>(private val stats: WallpaperVideoStats? = null) {
    var held: T? = null
        private set
    private var pending: T? = null
    // An overrun followed by a poll releases two frames before the worker asks for
    // another one. Retain both to avoid allocating a bitmap on each dropped frame.
    private val free = ArrayDeque<T>(2)
    var done = false
        private set
    var failed = false
        private set

    fun writable(): T? = free.removeLastOrNull()

    private fun recycle(frame: T) {
        if (free.size < 2) free.addLast(frame)
    }

    fun publish(frame: T) {
        if (done) return
        pending?.let {
            stats?.dropped(VideoDrop.REPLACED)
            recycle(it)
        }
        pending = frame
    }

    fun discardPending() {
        if (pending != null) stats?.dropped()
        pending = null
    }

    fun poll(): T? {
        if (failed) held = null
        if (pending != null) {
            if (!done) held?.let(::recycle)
            held = pending
            pending = null
        }
        return held
    }

    fun finish(failure: Boolean) {
        done = true
        failed = failure
        if (failure) discardPending()
        free.clear()
    }
}

/**
 * Single consumer, latest-frame handoff. Keep a bitmap until the consumer calls frame() again.
 * The only synchronized work is exchanging references. Decoder/GL teardown never blocks a draw.
 */
class WallpaperPlayer internal constructor(
    private val projection: WallpaperProjection?,
    private val stats: WallpaperVideoStats? = null,
) : AutoCloseable {
    constructor() : this(null)

    // The source stays on this serial worker. Only prepared pixels reach a live canvas.
    private var raw: Bitmap? = null
    private class Movie(
        val file: File, val startMs: Long, val endMs: Long, val speed: Float, val loop: Boolean,
        @Volatile var fps: Int, @Volatile var lastPoll: Long, @Volatile var tier: Int,
        stats: WallpaperVideoStats?,
    ) {
        val frames = WallpaperHandoff<Bitmap>(stats)
        @Volatile var onFrameReady: (() -> Unit)? = null
    }

    private val lock = Any()
    @Volatile private var requested: Movie? = null
    @Volatile var gpuSink: GpuWallpaperSink? = null
    private var running = false
    var finished = false
        private set
    internal var failed = false
        private set
    var revision = 0L
        private set
    @Volatile var gpuFramePublished = false
        private set
    @Volatile var gpuRevision = 0L
        private set

    /** Null means show the configured static poster. Pass the *current* load-limited FPS. */
    fun frame(
        file: File, startMs: Long, endMs: Long, speed: Float, loop: Boolean, fps: Int, tier: Int = 0,
        onFrameReady: (() -> Unit)? = null,
    ): Bitmap? {
        if (fps <= 0) {
            close()
            return null
        }
        val now = SystemClock.elapsedRealtime()
        var launch = false
        val result = synchronized(lock) {
            var m = requested
            if (m == null || m.file != file || m.startMs != startMs || m.endMs != endMs ||
                m.speed != speed || m.loop != loop
            ) {
                if (m?.frames?.held != null) revision++
                m?.frames?.discardPending()
                m = Movie(file, startMs, endMs, speed, loop, fps, now, tier, stats)
                requested = m
                if (!running) {
                    running = true
                    launch = true
                }
            }
            m.lastPoll = now
            m.fps = fps
            m.tier = tier
            m.onFrameReady = onFrameReady
            val previous = m.frames.held
            val image = m.frames.poll()
            if (image !== previous) revision++
            finished = m.frames.done
            failed = m.frames.failed
            image
        }
        if (launch) thread(name = "WallpaperDecoder", isDaemon = true) { worker() }
        return result
    }

    override fun close() {
        synchronized(lock) {
            if (requested?.frames?.held != null) revision++
            requested?.frames?.discardPending()
            requested = null
            finished = false
            failed = false
            gpuFramePublished = false
        }
    }

    private fun applyWorkerPriority(highFps: Boolean) {
        try {
            Process.setThreadPriority(
                if (highFps) Process.THREAD_PRIORITY_DEFAULT else Process.THREAD_PRIORITY_BACKGROUND,
            )
        } catch (_: SecurityException) {
            // Some head units restrict priority changes. Leave this worker at its inherited priority.
        }
    }

    private fun worker() {
        var highFpsPriority = false
        applyWorkerPriority(false)
        while (true) {
            val movie = synchronized(lock) {
                val m = requested
                if (m == null || m.frames.done) {
                    running = false
                    return
                }
                m
            }
            val wantHigh = movie.fps >= 45
            if (wantHigh != highFpsPriority) {
                highFpsPriority = wantHigh
                applyWorkerPriority(wantHigh)
            }
            var failed = false
            try {
                decode(movie)
            } catch (e: Exception) {
                failed = true
                if (requested === movie) Log.w("Wallpaper", "视频不可用，恢复静态封面", e)
            } catch (e: OutOfMemoryError) {
                failed = true
                Log.w("Wallpaper", "视频内存不足，恢复静态封面")
            } finally {
                raw = null
                val onReady = synchronized(lock) {
                    movie.frames.finish(failed)
                    if (requested === movie) movie.onFrameReady else null
                }
                onReady?.invoke()
            }
        }
    }

    /** An invisible page can stop polling without waiting for a lifecycle callback. */
    private fun active(movie: Movie): Boolean {
        if (requested !== movie) return false
        if (SystemClock.elapsedRealtime() - movie.lastPoll <= 1500L) return true
        return synchronized(lock) {
            if (requested === movie && SystemClock.elapsedRealtime() - movie.lastPoll > 1500L) {
                movie.frames.discardPending()
                requested = null
            }
            requested === movie
        }
    }

    private fun decode(m: Movie) = WallpaperVideo.open(m.file) { extractor, format, info ->
        val timeline = WallpaperTimeline(m.startMs, m.endMs, info.durationMs, m.speed)
        if (!active(m)) return@open
        val highFps = m.fps >= 45 || (projection?.style?.fps ?: 0) >= 45
        // The GL crop/rotation is explicit so the same frame and poster have the same orientation.
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        format.setInteger(MediaFormat.KEY_PRIORITY, if (highFps) 0 else 1)
        if (highFps) format.setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(m.fps, 60))
        val preferred = if (Build.VERSION.SDK_INT >= 29) {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { codec ->
                !codec.isEncoder && codec.isHardwareAccelerated && info.mime in codec.supportedTypes &&
                    codec.getCapabilitiesForType(info.mime).isFormatSupported(format)
            }?.name
        } else null
        val sampling = WallpaperSampling(info, projection)
        val track = extractor.sampleTrackIndex
        val sourceFps = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
            runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                .recoverCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
        } else null
        var allowYuv = true
        var allowGpu = true
        fun wantGpu(): GpuWallpaperSink? = if (allowGpu && sampling.direct && m.tier == 0) gpuSink else null
        fun wantYuv() = allowYuv && wantGpu() == null && sampling.canReadYuv(
            projection?.style?.fps ?: 0, sourceFps, m.speed, fixed = m.onFrameReady != null, tier = m.tier,
        ) && WallpaperYuv.available
        var boundaryUs = Long.MIN_VALUE
        var initial = true
        while (active(m)) {
            val activeGpu = wantGpu()
            val yuv = if (activeGpu == null && wantYuv()) WallpaperYuv(sampling, stats) else null
            try {
                val wantRealtime = m.fps >= 45 || (projection?.style?.fps ?: 0) >= 45
                // Never carry a ByteBuffer color-format request into a Surface decoder.
                val input = if (initial && yuv == null) format else extractor.getTrackFormat(track).apply {
                    setInteger(MediaFormat.KEY_ROTATION, 0)
                    setInteger(MediaFormat.KEY_PRIORITY, if (wantRealtime) 0 else 1)
                    if (wantRealtime) setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(m.fps, 60))
                }
                if (yuv != null) {
                    input.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                    yuv.formatChanged(input)
                }
                if (!initial || timeline.seekUs > 0L) {
                    extractor.seekTo(timeline.seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                }
                initial = false
                val gpuSurface = if (activeGpu != null) {
                    activeGpu.acquireSurface(sampling.width, sampling.height, sampling.toGpuQuad())
                } else null
                if (activeGpu != null && gpuSurface == null) {
                    allowGpu = false
                    gpuFramePublished = false
                    continue
                }
                val output = if (yuv == null && gpuSurface == null) WallpaperVideoSurface(sampling, stats) else null
                try {
                    output.use { sink ->
                        val surface = gpuSurface ?: sink?.create()
                        val codec = if (preferred != null) MediaCodec.createByCodecName(preferred)
                            else MediaCodec.createDecoderByType(info.mime)
                        try {
                            if (yuv != null) {
                                val hardware = if (Build.VERSION.SDK_INT >= 29) codec.codecInfo.isHardwareAccelerated
                                else !codec.name.startsWith("OMX.google.", ignoreCase = true) &&
                                    !codec.name.startsWith("c2.android.", ignoreCase = true)
                                check(hardware) { "software video decoder" }
                            }
                            try {
                                codec.configure(input, surface, null, 0)
                            } catch (e: Exception) {
                                if (!wantRealtime) throw e
                                // Fallback cleanly if a vendor decoder rejects KEY_OPERATING_RATE.
                                val fallback = extractor.getTrackFormat(track).apply {
                                    setInteger(MediaFormat.KEY_ROTATION, 0)
                                    setInteger(MediaFormat.KEY_PRIORITY, 1)
                                    if (yuv != null) {
                                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                                    }
                                }
                                codec.configure(fallback, surface, null, 0)
                            }
                            codec.start()
                            while (active(m)) {
                                val result = playClip(
                                    m, extractor, codec, sink, yuv, activeGpu, ::wantGpu,
                                    timeline, sampling.direct, boundaryUs,
                                )
                                boundaryUs = result.boundaryUs
                                if (!active(m)) return@open
                                if (result.modeSwitched) {
                                    timeline.resume()
                                    break
                                }
                                if (!m.loop) return@open
                                timeline.rewind()
                                // Reconfigure only at a loop boundary, not on every load-tier change.
                                if ((wantGpu() != null) != (activeGpu != null) || wantYuv() != (yuv != null)) break
                                codec.flush()
                                extractor.seekTo(timeline.fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                            }
                        } finally {
                            codec.release()
                        }
                    }
                } finally {
                    if (activeGpu != null) {
                        gpuFramePublished = false
                        activeGpu.releaseSurface()
                    }
                }
                continue
            } catch (e: Exception) {
                if (activeGpu != null && e !is InterruptedException) {
                    Log.w("Wallpaper", "视频 GPU 直通不可用，切回常规解码继续播放", e)
                    allowGpu = false
                    gpuFramePublished = false
                    timeline.resume()
                    continue
                }
                if (yuv == null || e is InterruptedException) throw e
                Log.w("Wallpaper", "视频像素平面不可用，切到纹理继续播放", e)
            } catch (e: UnsatisfiedLinkError) {
                if (yuv == null) throw e
                Log.w("Wallpaper", "视频转换库不可用，切到纹理继续播放", e)
            }
            allowYuv = false
            timeline.resume()
        }
    }

    private fun waitUntil(movie: Movie, dueUs: Long): Boolean {
        while (active(movie)) {
            val remaining = dueUs - System.nanoTime() / 1000L
            if (remaining <= 0) return true
            Thread.sleep((remaining / 1000L).coerceIn(1L, 20L))
        }
        return false
    }

    private data class ClipResult(val boundaryUs: Long, val modeSwitched: Boolean = false)

    private fun playClip(
        m: Movie, extractor: MediaExtractor, codec: MediaCodec, sink: WallpaperVideoSurface?,
        yuv: WallpaperYuv?, activeGpu: GpuWallpaperSink?, wantGpu: () -> GpuWallpaperSink?,
        clock: WallpaperTimeline, direct: Boolean, boundaryUs: Long,
    ): ClipResult {
        var inputDone = false
        var startedUs = Long.MIN_VALUE
        var lastOutputMs = SystemClock.elapsedRealtime()
        val info = MediaCodec.BufferInfo()
        var highFpsPriority = m.fps >= 45
        applyWorkerPriority(highFpsPriority)
        while (active(m)) {
            if (wantGpu() !== activeGpu) {
                return ClipResult(System.nanoTime() / 1000L, modeSwitched = true)
            }
            val wantHigh = m.fps >= 45
            if (wantHigh != highFpsPriority) {
                highFpsPriority = wantHigh
                applyWorkerPriority(wantHigh)
            }
            var queued = 0
            while (!inputDone && queued < 4) {
                val index = codec.dequeueInputBuffer(0)
                if (index < 0) break
                val input = checkNotNull(codec.getInputBuffer(index))
                input.clear()
                val size = extractor.readSampleData(input, 0)
                if (size < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
                queued++
            }
            val output = codec.dequeueOutputBuffer(info, 4_000L)
            if (output < 0) {
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) yuv?.formatChanged(codec.outputFormat)
                check(SystemClock.elapsedRealtime() - lastOutputMs < 2500L) { "视频解码超时" }
                continue
            }
            val pts = info.presentationTimeUs
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val valid = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            if (valid) stats?.decoded()
            if (valid && pts >= clock.seekUs && pts < clock.untilUs && startedUs == Long.MIN_VALUE) {
                // The first frame of the following pass may already be decoded. Publish
                // it at the boundary; a slow seek never triggers a burst of catch-up frames.
                startedUs = clock.startUs(maxOf(boundaryUs, System.nanoTime() / 1000L), pts)
            }
            val due = if (valid && startedUs != Long.MIN_VALUE)
                clock.select(pts, System.nanoTime() / 1000L - startedUs, m.fps) else null
            var published = false
            try {
                if (due != null && waitUntil(m, startedUs + due)) {
                    if (activeGpu != null) {
                        // Zero-copy GPU Surface direct path: release directly to SurfaceTexture!
                        codec.releaseOutputBuffer(output, true)
                        activeGpu.onFramePublished(pts)
                        val onReady = synchronized(lock) {
                            if (requested !== m) return ClipResult(Long.MIN_VALUE)
                            gpuFramePublished = true
                            gpuRevision++
                            published = true
                            m.onFrameReady
                        }
                        clock.published(pts)
                        onReady?.invoke()
                    } else {
                        val spare = synchronized(lock) { m.frames.writable() }
                        val tier = m.tier
                        val pixels = if (yuv != null) {
                            try {
                                yuv.read(codec, output, spare)
                            } finally {
                                codec.releaseOutputBuffer(output, false)
                            }
                        } else {
                            codec.releaseOutputBuffer(output, true)
                            checkNotNull(sink)
                            if (direct) sink.read(spare, tier) else {
                                val source = sink.read(raw, tier)
                                raw = source
                                checkNotNull(projection).invoke(source, spare, tier)
                            }
                        }
                        val onReady = synchronized(lock) {
                            if (requested !== m) return ClipResult(Long.MIN_VALUE)
                            m.frames.publish(pixels)
                            published = true
                            m.onFrameReady
                        }
                        clock.published(pts)
                        onReady?.invoke()
                    }
                } else codec.releaseOutputBuffer(output, false)
            } finally {
                if (valid && !published) {
                    val reason = if (startedUs != Long.MIN_VALUE && due == null) clock.skipped else VideoDrop.CANCELLED
                    stats?.dropped(reason)
                }
            }
            if (eos || (valid && pts >= clock.untilUs)) break
            lastOutputMs = SystemClock.elapsedRealtime()
        }
        if (!active(m)) return ClipResult(Long.MIN_VALUE)
        // A YUV decoder can fail after publishing the last image. Keep that image if
        // the resumed Surface decoder reaches the end without another visible sample.
        if (startedUs == Long.MIN_VALUE && clock.hasPublished) return ClipResult(System.nanoTime() / 1000L)
        check(startedUs != Long.MIN_VALUE) { "视频截取范围内没有画面" }
        val end = startedUs + clock.lengthUs
        // Use the final frame's display time to flush, seek and prime the same codec.
        if (!m.loop) waitUntil(m, end)
        return ClipResult(end)
    }
}
