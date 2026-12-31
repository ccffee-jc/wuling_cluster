package org.wulingcluster.theme

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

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
    private var nextUs = 0L

    private fun at(ptsUs: Long) = ((ptsUs - fromUs) / speed.toDouble()).toLong()

    /** Drop stale frames before GPU readback. Never slow down the source to meet the FPS cap. */
    fun select(ptsUs: Long, elapsedUs: Long, fps: Int): Long? {
        if (ptsUs < fromUs || ptsUs >= untilUs) return null
        val whenUs = at(ptsUs)
        val rate = fps.coerceIn(1, WallpaperStyle.MAX_FPS)
        val periodUs = (1_000_000L + rate - 1) / rate
        if (whenUs + 1 < nextUs || elapsedUs - whenUs >= periodUs) return null
        // Use exact slots within each second. A rounded 16,667 us period drifts past 60 Hz timestamps.
        val withinSecond = whenUs % 1_000_000L
        val nextSlot = (withinSecond + 1) * rate / 1_000_000L + 1
        nextUs = whenUs - withinSecond + (nextSlot * 1_000_000L + rate - 1) / rate
        return whenUs
    }

    fun rewind() { nextUs = 0L }
}

/** All operations are guarded by the player's lock. No queued frame can be modified by the worker. */
internal class WallpaperHandoff<T : Any> {
    var held: T? = null
        private set
    private var pending: T? = null
    // An overrun followed by a poll releases two frames before the worker asks for
    // another one. Retain both to avoid allocating a bitmap on each dropped frame.
    private val free = ArrayDeque<T>(2)
    var done = false
        private set
    private var failed = false

    fun writable(): T? = free.removeLastOrNull()

    private fun recycle(frame: T) {
        if (free.size < 2) free.addLast(frame)
    }

    fun publish(frame: T) {
        if (done) return
        pending?.let(::recycle)
        pending = frame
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
        if (failure) pending = null
        free.clear()
    }
}

/**
 * Single consumer, latest-frame handoff. Keep a bitmap until the consumer calls frame() again.
 * The only synchronized work is exchanging references. Decoder/GL teardown never blocks a draw.
 */
class WallpaperPlayer internal constructor(
    private val projection: WallpaperProjection?,
) : AutoCloseable {
    constructor() : this(null)

    // The source stays on this serial worker. Only prepared pixels reach a live canvas.
    private var raw: Bitmap? = null
    private class Movie(
        val file: File, val startMs: Long, val endMs: Long, val speed: Float, val loop: Boolean,
        @Volatile var fps: Int, @Volatile var lastPoll: Long, @Volatile var tier: Int,
    ) {
        val frames = WallpaperHandoff<Bitmap>()
    }

    private val lock = Any()
    @Volatile private var requested: Movie? = null
    private var running = false
    var finished = false
        private set
    var revision = 0L
        private set

    /** Null means show the configured static poster. Pass the *current* load-limited FPS. */
    fun frame(file: File, startMs: Long, endMs: Long, speed: Float, loop: Boolean, fps: Int, tier: Int = 0): Bitmap? {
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
                m = Movie(file, startMs, endMs, speed, loop, fps, now, tier)
                requested = m
                if (!running) {
                    running = true
                    launch = true
                }
            }
            m.lastPoll = now
            m.fps = fps
            m.tier = tier
            val previous = m.frames.held
            val image = m.frames.poll()
            if (image !== previous) revision++
            finished = m.frames.done
            image
        }
        if (launch) thread(name = "WallpaperDecoder", isDaemon = true) { worker() }
        return result
    }

    override fun close() {
        synchronized(lock) {
            if (requested?.frames?.held != null) revision++
            requested = null
            finished = false
        }
    }

    private fun worker() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        } catch (_: SecurityException) {
            // Some head units restrict priority changes. Leave this worker at its inherited priority.
        }
        while (true) {
            val movie = synchronized(lock) {
                val m = requested
                if (m == null || m.frames.done) {
                    running = false
                    return
                }
                m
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
                synchronized(lock) {
                    movie.frames.finish(failed)
                }
            }
        }
    }

    /** An invisible page can stop polling without waiting for a lifecycle callback. */
    private fun active(movie: Movie): Boolean {
        if (requested !== movie) return false
        if (SystemClock.elapsedRealtime() - movie.lastPoll <= 1500L) return true
        return synchronized(lock) {
            if (requested === movie && SystemClock.elapsedRealtime() - movie.lastPoll > 1500L) requested = null
            requested === movie
        }
    }

    private fun decode(m: Movie) = WallpaperVideo.open(m.file) { extractor, format, info ->
        val timeline = WallpaperTimeline(m.startMs, m.endMs, info.durationMs, m.speed)
        if (!active(m)) return@open
        // The GL crop/rotation is explicit so the same frame and poster have the same orientation.
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        format.setInteger(MediaFormat.KEY_PRIORITY, 1)
        val preferred = if (Build.VERSION.SDK_INT >= 29) {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { codec ->
                !codec.isEncoder && codec.isHardwareAccelerated && info.mime in codec.supportedTypes &&
                    codec.getCapabilitiesForType(info.mime).isFormatSupported(format)
            }?.name
        } else null
        val sampling = WallpaperSampling(info, projection)
        WallpaperVideoSurface(sampling).use { sink ->
            val surface = sink.create()
            val codec = if (preferred != null) MediaCodec.createByCodecName(preferred)
                else MediaCodec.createDecoderByType(info.mime)
            try {
                codec.configure(format, surface, null, 0)
                codec.start()
                if (timeline.fromUs > 0L) extractor.seekTo(timeline.fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                var boundaryUs = Long.MIN_VALUE
                while (active(m)) {
                    boundaryUs = playClip(m, extractor, codec, sink, timeline, sampling.direct, boundaryUs)
                    if (!active(m) || !m.loop) break
                    codec.flush()
                    extractor.seekTo(timeline.fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    timeline.rewind()
                }
            } finally {
                codec.release()
            }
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

    private fun playClip(
        m: Movie, extractor: MediaExtractor, codec: MediaCodec, sink: WallpaperVideoSurface,
        clock: WallpaperTimeline, direct: Boolean, boundaryUs: Long,
    ): Long {
        var inputDone = false
        var startedUs = Long.MIN_VALUE
        var lastOutputMs = SystemClock.elapsedRealtime()
        val info = MediaCodec.BufferInfo()
        while (active(m)) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(0)
                if (index >= 0) {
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
                }
            }
            val output = codec.dequeueOutputBuffer(info, 4_000L)
            if (output < 0) {
                check(SystemClock.elapsedRealtime() - lastOutputMs < 2500L) { "视频解码超时" }
                continue
            }
            val pts = info.presentationTimeUs
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val valid = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            if (valid && pts >= clock.fromUs && pts < clock.untilUs && startedUs == Long.MIN_VALUE) {
                // The first frame of the following pass may already be decoded. Publish
                // it at the boundary; a slow seek never triggers a burst of catch-up frames.
                startedUs = maxOf(boundaryUs, System.nanoTime() / 1000L)
            }
            val due = if (valid && startedUs != Long.MIN_VALUE)
                clock.select(pts, System.nanoTime() / 1000L - startedUs, m.fps) else null
            if (due != null && waitUntil(m, startedUs + due)) {
                codec.releaseOutputBuffer(output, true)
                val spare = synchronized(lock) { m.frames.writable() }
                val tier = m.tier
                val pixels = if (direct) sink.read(spare, tier) else {
                    val source = sink.read(raw, tier)
                    raw = source
                    checkNotNull(projection).invoke(source, spare, tier)
                }
                synchronized(lock) {
                    if (requested !== m) return Long.MIN_VALUE
                    m.frames.publish(pixels)
                }
            } else codec.releaseOutputBuffer(output, false)
            if (eos || (valid && pts >= clock.untilUs)) break
            lastOutputMs = SystemClock.elapsedRealtime()
        }
        if (!active(m)) return Long.MIN_VALUE
        check(startedUs != Long.MIN_VALUE) { "视频截取范围内没有画面" }
        val end = startedUs + clock.lengthUs
        // Use the final frame's display time to flush, seek and prime the same codec.
        if (!m.loop) waitUntil(m, end)
        return end
    }
}
