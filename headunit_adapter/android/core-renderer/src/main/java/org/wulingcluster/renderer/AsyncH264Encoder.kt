package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.protocol.Xg10Protocol

/**
 * True 2-thread pipelined H.264 hardware encoder (Input feeder + independent Output drainer)
 * with FrameLease zero-copy bitmap borrowing and strict session-start IDR enforcement.
 *
 * Keeping up to 2 frames in flight inside OMX.MTK.VIDEO.ENCODER.AVC decouples RGB->I420
 * conversion and compositing from MediaCodec's 12-14 ms single-frame round-trip latency,
 * dropping effective per-frame encode time to ~2.5-4 ms while preserving strict frame order
 * and guaranteeing that a fresh H.264 session NEVER receives a P-frame before its first IDR.
 */
internal class AsyncH264Encoder<T : Any>(
    width: Int,
    height: Int,
    private val fullRange: Boolean = true,
    private val wake: () -> Unit,
    private val bitrateBps: Int = H264FrameEncoder.DEFAULT_BITRATE_BPS,
    private val frameRate: Int = H264FrameEncoder.DEFAULT_FRAME_RATE,
) : AutoCloseable {

    class Encoded<T>(
        val tag: T,
        val bytes: ByteArray,
        val length: Int,
        val backend: String,
    )

    private class InFlight<T>(
        val tag: T,
        val session: Int,
        val convertNs: Long,
        val queuedAtNs: Long,
    )

    private val lease = FrameLease(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
    fun writable(current: Bitmap): Bitmap = lease.writable(current)

    private val queueLock = ReentrantLock()
    private val inFlight = ArrayDeque<InFlight<T>>(4)
    private var outputWorking = 0
    private val completed = ArrayDeque<Result<Encoded<T>>>(4)
    private val payloadPool = ArrayDeque<ByteArray>(3)

    private val metricsLock = Any()
    private val metrics = Performance(AtomicInteger(), SystemClock.elapsedRealtime())

    private val keyFrameRequested = AtomicBoolean(true)
    private val forceReconfigure = AtomicBoolean(false)
    @Volatile private var closed = false
    @Volatile private var inputSubmitting = false

    // Owned by the input worker thread except during explicit join() in tearDownCodec().
    private var codec: MediaCodec? = null
    private var outputThread: Thread? = null
    @Volatile private var outputStop = false
    private var codecName = "NONE"
    private var backend = "H264"
    @Suppress("DEPRECATION")
    private var colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
    private var configuredW = 0
    private var configuredH = 0
    private var inputStride = 0
    private var inputSliceHeight = 0
    private var i420 = ByteArray(0)
    private var nv12Scratch = ByteArray(0)
    private var ptsUs = 0L
    private var lastSubmittedSession = -1

    // Owned by the output drainer thread.
    private var cachedSpsPps: ByteArray? = null
    private var loggedFirstConfig = false
    private var lastEmittedSession = -1
    private var nonKeyDropStreak = 0

    private val inputJobs = SingleFlightEncoder<Unit>(wake) {
        tearDownCodec()
        lease.spare.recycle()
    }

    /** True when the input thread is active or the 2-frame pipeline is full. */
    val busy: Boolean
        get() {
            inputJobs.poll()
            return inputSubmitting || inputJobs.busy || queueLock.withLock {
                inFlight.size + outputWorking + completed.size >= MAX_PIPELINE_DEPTH
            }
        }

    val hasCompleted: Boolean
        get() = queueLock.withLock { completed.isNotEmpty() }

    fun requestKeyFrame() {
        keyFrameRequested.set(true)
        val c = codec ?: return
        runCatching {
            val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
            c.setParameters(params)
        }
    }

    fun trySubmit(tag: T, source: Bitmap, window: VideoWindow, session: Int): Boolean {
        if (closed || busy) return false
        inputSubmitting = true
        lease.borrow(source)
        try {
            val accepted = inputJobs.submit {
                try {
                    feedFrame(tag, source, window, session)
                } catch (t: Throwable) {
                    Log.w(TAG, "H.264 input worker exception: ${t.message}")
                    forceReconfigure.set(true)
                    enqueueResult(Result.failure(t))
                } finally {
                    lease.release()
                    inputSubmitting = false
                }
            }
            if (!accepted) {
                lease.release()
                inputSubmitting = false
                return false
            }
            return true
        } catch (failure: Throwable) {
            lease.release()
            inputSubmitting = false
            throw failure
        }
    }

    /**
     * Only called when LatestFrameWriter has a free pending slot so encoded H.264 frames are
     * never overwritten. Caller may reuse the returned Encoded.bytes only until the next offer.
     */
    fun poll(stats: Performance): Result<Encoded<T>>? {
        // Consume any completed SingleFlight input marker silently (actual payloads arrive via completed deque).
        inputJobs.poll()
        val item = queueLock.withLock { completed.pollFirst() } ?: return null
        synchronized(metricsLock) {
            stats.collectEncoding(metrics)
        }
        return item
    }

    fun recyclePayload(buf: ByteArray) {
        if (buf.size < Xg10Protocol.MAX_H264_BYTES) return
        queueLock.withLock {
            if (payloadPool.size < 3) payloadPool.addLast(buf)
        }
    }

    private fun acquirePayload(minSize: Int): ByteArray {
        val pooled = queueLock.withLock { payloadPool.pollFirst() }
        return if (pooled != null && pooled.size >= minSize) pooled
        else ByteArray(maxOf(minSize, Xg10Protocol.MAX_H264_BYTES))
    }

    private fun enqueueResult(res: Result<Encoded<T>>) {
        queueLock.withLock {
            if (closed) return
            completed.addLast(res)
        }
        wake()
    }

    private fun feedFrame(tag: T, bitmap: Bitmap, window: VideoWindow, session: Int) {
        val w = window.width
        val h = window.height
        if (w <= 0 || h <= 0 || (w and 15) != 0 || (h and 15) != 0 || w > 1280 || h > 480) {
            enqueueResult(Result.failure(IllegalArgumentException("Invalid H.264 dimensions ${w}x${h}")))
            return
        }

        // Convert RGBA -> planar I420 while previous frame is still encoding on MTK hardware!
        val ySize = w * h
        val uvSize = ySize / 4
        val neededI420 = ySize + uvSize * 2
        if (i420.size != neededI420) i420 = ByteArray(neededI420)

        val tConv0 = System.nanoTime()
        val converted = NativeYuvConverter.bitmapRgbaToYuv420(
            bitmap = bitmap,
            cropX = window.x,
            cropY = window.y,
            cropW = w,
            cropH = h,
            outYuv = i420,
            damage = null,
            rectCount = 0,
            stripFlags = null,
            protectColorEdges = true,
            planar = true,
            priorityMask = null,
            normalEdgeLimit = 32,
            fullRange = fullRange,
        )
        val convertNs = System.nanoTime() - tConv0
        if (!converted) {
            enqueueResult(Result.failure(IllegalStateException("RGBA->I420 conversion failed")))
            return
        }

        val sessionChanged = lastSubmittedSession != -1 && session != lastSubmittedSession
        val needReconf = codec == null || configuredW != w || configuredH != h ||
            sessionChanged || forceReconfigure.getAndSet(false)
        if (needReconf) {
            if (!reconfigure(w, h)) {
                enqueueResult(Result.failure(IllegalStateException("H.264 MediaCodec configure failed")))
                return
            }
        }
        val activeCodec = codec ?: run {
            enqueueResult(Result.failure(IllegalStateException("H.264 MediaCodec unavailable")))
            return
        }
        lastSubmittedSession = session

        if (keyFrameRequested.get()) {
            runCatching {
                val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
                activeCodec.setParameters(params)
            }
        }

        val inIdx = activeCodec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIdx < 0) {
            Log.w(TAG, "H.264 input buffer timeout, forcing reset")
            forceReconfigure.set(true)
            enqueueResult(Result.failure(IllegalStateException("MediaCodec input buffer busy")))
            return
        }
        val (queuedBytes, scratch) = H264FrameEncoder.fillCodecInputBuffer(
            activeCodec, inIdx, i420, nv12Scratch, w, h, inputStride, inputSliceHeight, colorFormat,
        )
        nv12Scratch = scratch
        if (queuedBytes <= 0) {
            activeCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
            enqueueResult(Result.failure(IllegalStateException("Failed to fill H.264 input buffer")))
            return
        }

        val nowNs = System.nanoTime()
        val pts = ptsUs
        ptsUs += 1_000_000L / frameRate.coerceAtLeast(1)

        queueLock.withLock {
            inFlight.addLast(InFlight(tag, session, convertNs, nowNs))
        }
        try {
            activeCodec.queueInputBuffer(inIdx, 0, queuedBytes, pts, 0)
        } catch (e: Exception) {
            queueLock.withLock { inFlight.pollLast() }
            forceReconfigure.set(true)
            enqueueResult(Result.failure(e))
        }
    }

    private fun runOutputDrain(c: MediaCodec, activeBackend: String) {
        val info = MediaCodec.BufferInfo()
        var lastEmitNs = System.nanoTime()
        while (!outputStop && !closed) {
            val outIdx = try {
                c.dequeueOutputBuffer(info, OUTPUT_POLL_TIMEOUT_US)
            } catch (e: Exception) {
                if (!outputStop && !closed) {
                    Log.w(TAG, "H.264 output drain exception: ${e.message}")
                    forceReconfigure.set(true)
                    wake()
                }
                return
            }
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    H264FrameEncoder.extractCsd(c.outputFormat)?.let { cfg ->
                        cachedSpsPps = cfg
                        if (!loggedFirstConfig) {
                            loggedFirstConfig = true
                            Log.i(TAG, "Codec $codecName format CSD (${cfg.size} B): ${H264FrameEncoder.hexPrefix(cfg, 24)}")
                        }
                    }
                }
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                outIdx >= 0 -> {
                    var releaseCalled = false
                    try {
                        val ob = c.getOutputBuffer(outIdx) ?: continue
                        val sz = info.size
                        if (sz <= 0) continue
                        ob.position(info.offset)
                        ob.limit(info.offset + sz)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            val cfg = ByteArray(sz)
                            ob.get(cfg)
                            cachedSpsPps = cfg
                            if (!loggedFirstConfig) {
                                loggedFirstConfig = true
                                Log.i(TAG, "Codec $codecName emitted SPS/PPS (${cfg.size} B): ${H264FrameEncoder.hexPrefix(cfg, 24)}")
                            }
                            continue
                        }

                        val meta = queueLock.withLock {
                            val m = inFlight.pollFirst()
                            if (m != null) outputWorking++
                            m
                        } ?: continue
                        var handedOff = false
                        try {
                            val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val needIdr = meta.session != lastEmittedSession || keyFrameRequested.get()
                            if (needIdr && !isKey) {
                                nonKeyDropStreak++
                                Log.w(TAG, "Dropped non-IDR P-frame while IDR required (streak=$nonKeyDropStreak, sess=${meta.session})")
                                runCatching {
                                    val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
                                    c.setParameters(params)
                                }
                                if (nonKeyDropStreak >= 2) {
                                    forceReconfigure.set(true)
                                }
                                continue
                            }

                            val prefix = if (isKey) cachedSpsPps else null
                            val frameHasSps = isKey && H264FrameEncoder.startsWithSps(ob, info.offset, sz)
                            val prepend = if (prefix != null && !frameHasSps) prefix else null
                            val total = (prepend?.size ?: 0) + sz
                            if (total > Xg10Protocol.MAX_H264_BYTES) {
                                Log.w(TAG, "H.264 frame exceeds 128 KiB RX cap ($total B), dropping & requesting IDR")
                                keyFrameRequested.set(true)
                                continue
                            }

                            val dstBuf = acquirePayload(total)
                            var dst = 0
                            if (prepend != null) {
                                System.arraycopy(prepend, 0, dstBuf, 0, prepend.size)
                                dst = prepend.size
                            }
                            ob.position(info.offset)
                            ob.get(dstBuf, dst, sz)
                            c.releaseOutputBuffer(outIdx, false)
                            releaseCalled = true

                            if (isKey) {
                                keyFrameRequested.set(false)
                                nonKeyDropStreak = 0
                                lastEmittedSession = meta.session
                            }
                            val emitNs = System.nanoTime()
                            val encodeNs = minOf(emitNs - meta.queuedAtNs, emitNs - lastEmitNs).coerceAtLeast(0L)
                            lastEmitNs = emitNs
                            synchronized(metricsLock) {
                                metrics.encode(meta.convertNs, encodeNs)
                            }
                            queueLock.withLock {
                                outputWorking = (outputWorking - 1).coerceAtLeast(0)
                                handedOff = true
                                if (!closed) completed.addLast(Result.success(Encoded(meta.tag, dstBuf, total, activeBackend)))
                            }
                            wake()
                        } finally {
                            if (!handedOff) {
                                queueLock.withLock { outputWorking = (outputWorking - 1).coerceAtLeast(0) }
                                wake()
                            }
                        }
                    } finally {
                        if (!releaseCalled) runCatching { c.releaseOutputBuffer(outIdx, false) }
                    }
                }
            }
        }
    }

    private fun reconfigure(w: Int, h: Int): Boolean {
        tearDownCodec()
        val chosen = H264FrameEncoder.selectAvcEncoder() ?: run {
            Log.e(TAG, "No video/avc encoder available")
            return false
        }
        val name = chosen.name
        val fmt = chosen.colorFormat
        for ((prof, lvl, realtime) in H264FrameEncoder.profileAttempts()) {
            var c: MediaCodec? = null
            try {
                c = MediaCodec.createByCodecName(name)
                val mf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, fmt)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
                    setInteger(
                        MediaFormat.KEY_COLOR_RANGE,
                        if (fullRange) MediaFormat.COLOR_RANGE_FULL else MediaFormat.COLOR_RANGE_LIMITED,
                    )
                    if (realtime) {
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, frameRate)
                    }
                    if (prof != null) setInteger(MediaFormat.KEY_PROFILE, prof)
                    if (lvl != null) setInteger(MediaFormat.KEY_LEVEL, lvl)
                }
                c.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
                val inFmt = runCatching { c.inputFormat }.getOrNull()
                inputStride = inFmt?.takeIf { it.containsKey(MediaFormat.KEY_STRIDE) }
                    ?.getInteger(MediaFormat.KEY_STRIDE) ?: w
                inputSliceHeight = inFmt?.takeIf { it.containsKey(MediaFormat.KEY_SLICE_HEIGHT) }
                    ?.getInteger(MediaFormat.KEY_SLICE_HEIGHT) ?: h
                codec = c
                codecName = name
                colorFormat = fmt
                configuredW = w
                configuredH = h
                cachedSpsPps = null
                ptsUs = 0L
                keyFrameRequested.set(true)
                nonKeyDropStreak = 0
                lastEmittedSession = -1
                loggedFirstConfig = false
                backend = H264FrameEncoder.backendLabel(name)
                outputStop = false
                val startedCodec = c
                val startedBackend = backend
                outputThread = Thread({ runOutputDrain(startedCodec, startedBackend) }, "ClusterH264Out").apply {
                    isDaemon = true
                    start()
                }
                Log.i(
                    TAG,
                    "Configured pipelined $name ($backend) ${w}x${h}@${frameRate}fps ${bitrateBps / 1000}kbps " +
                        "colorFmt=$fmt stride=$inputStride sliceH=$inputSliceHeight prof=$prof lvl=$lvl rt=$realtime",
                )
                return true
            } catch (e: Exception) {
                runCatching { c?.release() }
                Log.d(TAG, "Configure attempt failed ($name prof=$prof lvl=$lvl rt=$realtime): ${e.message}")
            }
        }
        return false
    }

    private fun tearDownCodec() {
        outputStop = true
        val t = outputThread
        outputThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(250L) }
        }
        val c = codec
        codec = null
        configuredW = 0
        configuredH = 0
        cachedSpsPps = null
        lastSubmittedSession = -1
        lastEmittedSession = -1
        queueLock.withLock {
            inFlight.clear()
            outputWorking = 0
        }
        if (c != null) {
            runCatching { c.stop() }
            runCatching { c.release() }
        }
    }

    override fun close() {
        closed = true
        outputStop = true
        queueLock.withLock {
            completed.clear()
            payloadPool.clear()
        }
        inputJobs.close()
    }

    companion object {
        private const val TAG = "ClusterH264Enc"
        private const val I_FRAME_INTERVAL_SEC = 2
        private const val INPUT_TIMEOUT_US = 25_000L
        private const val OUTPUT_POLL_TIMEOUT_US = 10_000L
        private const val MAX_PIPELINE_DEPTH = 2
    }
}
