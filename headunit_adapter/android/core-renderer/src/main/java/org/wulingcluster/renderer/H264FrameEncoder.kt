package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import java.nio.ByteBuffer
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.protocol.Xg10Protocol

/**
 * Hardware-accelerated H.264 Annex-B encoder for F510S V1.19 RAM overlay (mod_h264.wmod).
 *
 * Targets Constrained Baseline (CAVLC, progressive, no B-frames) using OMX.MTK.VIDEO.ENCODER.AVC
 * on the headunit, reusing NativeYuvConverter's NEON RGBA->I420 conversion.
 */
internal class H264FrameEncoder(
    private val fullRange: Boolean = true,
    private val bitrateBps: Int = DEFAULT_BITRATE_BPS,
    private val frameRate: Int = DEFAULT_FRAME_RATE,
) : AutoCloseable {
    companion object {
        private const val TAG = "ClusterH264Enc"
        const val DEFAULT_BITRATE_BPS = 12_000_000
        const val DEFAULT_FRAME_RATE = 60
        private const val I_FRAME_INTERVAL_SEC = 2
        private const val INPUT_TIMEOUT_US = 15_000L
        private const val OUTPUT_POLL_TIMEOUT_US = 10_000L
        private const val FIRST_FRAME_DEADLINE_NS = 120_000_000L
        private const val NORMAL_FRAME_DEADLINE_NS = 45_000_000L

        internal data class AvcChoice(val name: String, val colorFormat: Int)
        internal data class ConfigAttempt(val prof: Int?, val lvl: Int?, val realtime: Boolean)

        internal fun selectAvcEncoder(): AvcChoice? {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val candidates = list.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
            }
            val ordered = candidates.sortedBy { info ->
                val n = info.name
                when {
                    n.equals("OMX.MTK.VIDEO.ENCODER.AVC", ignoreCase = true) -> 0
                    !n.startsWith("OMX.google.", ignoreCase = true) && !n.startsWith("c2.android.", ignoreCase = true) -> 1
                    else -> 2
                }
            }
            val preferredFormats = intArrayOf(
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            for (info in ordered) {
                val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
                for (pf in preferredFormats) {
                    if (caps.colorFormats.contains(pf)) return AvcChoice(info.name, pf)
                }
            }
            return null
        }

        internal fun backendLabel(name: String): String = when {
            name.contains("MTK", ignoreCase = true) -> "H264-MTK"
            name.contains("google", ignoreCase = true) || name.contains("c2.android", ignoreCase = true) -> "H264-SW"
            else -> "H264-HW"
        }

        internal fun profileAttempts(): List<ConfigAttempt> = listOf(
            ConfigAttempt(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.CodecProfileLevel.AVCLevel4, true),
            ConfigAttempt(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.CodecProfileLevel.AVCLevel4, false),
            ConfigAttempt(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.CodecProfileLevel.AVCLevel32, true),
            ConfigAttempt(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.CodecProfileLevel.AVCLevel31, false),
            ConfigAttempt(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, null, false),
            ConfigAttempt(null, null, false),
        )

        internal fun startsWithSps(bb: ByteBuffer, off: Int, len: Int): Boolean {
            if (len < 5) return false
            val b0 = bb.get(off).toInt() and 0xFF
            val b1 = bb.get(off + 1).toInt() and 0xFF
            val b2 = bb.get(off + 2).toInt() and 0xFF
            val b3 = bb.get(off + 3).toInt() and 0xFF
            val ntype = when {
                b0 == 0 && b1 == 0 && b2 == 1 -> b3 and 0x1F
                b0 == 0 && b1 == 0 && b2 == 0 && b3 == 1 -> (bb.get(off + 4).toInt() and 0x1F)
                else -> -1
            }
            return ntype == 7
        }

        internal fun hexPrefix(data: ByteArray, max: Int): String =
            data.take(max).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

        internal fun extractCsd(fmt: MediaFormat): ByteArray? {
            val csd0 = fmt.getByteBuffer("csd-0")
            val csd1 = fmt.getByteBuffer("csd-1")
            if (csd0 == null && csd1 == null) return null
            val b0 = csd0?.let { bb -> ByteArray(bb.remaining()).also { bb.duplicate().get(it) } } ?: ByteArray(0)
            val b1 = csd1?.let { bb -> ByteArray(bb.remaining()).also { bb.duplicate().get(it) } } ?: ByteArray(0)
            return if (b0.isNotEmpty() || b1.isNotEmpty()) b0 + b1 else null
        }

        @Suppress("DEPRECATION")
        internal fun fillCodecInputBuffer(
            c: MediaCodec,
            index: Int,
            i420: ByteArray,
            nv12Scratch: ByteArray,
            w: Int,
            h: Int,
            inputStride: Int,
            inputSliceHeight: Int,
            colorFormat: Int,
        ): Pair<Int, ByteArray> {
            val ySize = w * h
            val uvPlane = ySize / 4
            val buf = c.getInputBuffer(index) ?: return -1 to nv12Scratch
            buf.clear()
            val stride = inputStride.takeIf { it >= w } ?: w
            val sliceH = inputSliceHeight.takeIf { it >= h } ?: h
            val isSemiPlanar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar ||
                colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420PackedSemiPlanar

            if (!isSemiPlanar && stride == w && sliceH == h) {
                buf.put(i420, 0, ySize + uvPlane * 2)
                return (ySize + uvPlane * 2) to nv12Scratch
            }

            var scratch = nv12Scratch
            if (isSemiPlanar && stride == w && sliceH == h) {
                val needed = ySize + uvPlane * 2
                if (scratch.size != needed) scratch = ByteArray(needed)
                System.arraycopy(i420, 0, scratch, 0, ySize)
                val uOff = ySize
                val vOff = ySize + uvPlane
                var dst = ySize
                for (i in 0 until uvPlane) {
                    scratch[dst++] = i420[uOff + i]
                    scratch[dst++] = i420[vOff + i]
                }
                buf.put(scratch, 0, needed)
                return needed to scratch
            }

            val total = stride * sliceH * 3 / 2
            if (buf.capacity() < total) {
                val img = runCatching { c.getInputImage(index) }.getOrNull()
                if (img != null) {
                    try {
                        writeImagePlanes(img, i420, w, h)
                        return (ySize + uvPlane * 2) to scratch
                    } finally {
                        img.close()
                    }
                }
                return -1 to scratch
            }
            for (row in 0 until h) {
                buf.position(row * stride)
                buf.put(i420, row * w, w)
            }
            val uvStart = stride * sliceH
            val halfH = h / 2
            val halfW = w / 2
            val halfStride = stride / 2
            val uSrc = ySize
            val vSrc = ySize + uvPlane
            if (isSemiPlanar) {
                if (scratch.size < w) scratch = ByteArray(w)
                for (row in 0 until halfH) {
                    val uRow = uSrc + row * halfW
                    val vRow = vSrc + row * halfW
                    var k = 0
                    for (col in 0 until halfW) {
                        scratch[k++] = i420[uRow + col]
                        scratch[k++] = i420[vRow + col]
                    }
                    buf.position(uvStart + row * stride)
                    buf.put(scratch, 0, w)
                }
            } else {
                val vStart = uvStart + halfStride * (sliceH / 2)
                for (row in 0 until halfH) {
                    buf.position(uvStart + row * halfStride)
                    buf.put(i420, uSrc + row * halfW, halfW)
                    buf.position(vStart + row * halfStride)
                    buf.put(i420, vSrc + row * halfW, halfW)
                }
            }
            buf.position(0)
            return total to scratch
        }

        private fun writeImagePlanes(img: android.media.Image, i420: ByteArray, w: Int, h: Int) {
            val planes = img.planes
            val ySize = w * h
            val uvPlane = ySize / 4
            val yBuf = planes[0].buffer
            val yRowStride = planes[0].rowStride
            for (row in 0 until h) {
                yBuf.position(row * yRowStride)
                yBuf.put(i420, row * w, w)
            }
            val uBuf = planes[1].buffer
            val vBuf = planes[2].buffer
            val uRowStride = planes[1].rowStride
            val vRowStride = planes[2].rowStride
            val uPixStride = planes[1].pixelStride
            val vPixStride = planes[2].pixelStride
            val halfH = h / 2
            val halfW = w / 2
            for (row in 0 until halfH) {
                val uSrc = ySize + row * halfW
                val vSrc = ySize + uvPlane + row * halfW
                if (uPixStride == 1 && vPixStride == 1) {
                    uBuf.position(row * uRowStride)
                    uBuf.put(i420, uSrc, halfW)
                    vBuf.position(row * vRowStride)
                    vBuf.put(i420, vSrc, halfW)
                } else {
                    var uPos = row * uRowStride
                    var vPos = row * vRowStride
                    for (col in 0 until halfW) {
                        uBuf.put(uPos, i420[uSrc + col])
                        vBuf.put(vPos, i420[vSrc + col])
                        uPos += uPixStride
                        vPos += vPixStride
                    }
                }
            }
        }
    }

    private var codec: MediaCodec? = null
    private var codecName: String = "NONE"
    @Suppress("DEPRECATION")
    private var colorFormat: Int = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
    private var configuredW = 0
    private var configuredH = 0
    private var inputStride = 0
    private var inputSliceHeight = 0
    private var i420 = ByteArray(0)
    private var nv12Scratch = ByteArray(0)
    private var cachedSpsPps: ByteArray? = null
    private var ptsUs = 0L
    private var pendingKeyFrame = true
    private var awaitingFirstFrame = true
    private var loggedFirstConfig = false
    private var outBuf = ByteArray(Xg10Protocol.MAX_H264_BYTES)

    var bytes: ByteArray = outBuf
        private set
    var length: Int = 0
        private set
    var backend: String = "H264"
        private set
    var lastSession: Int = -1

    fun requestKeyFrame() {
        pendingKeyFrame = true
        val c = codec ?: return
        runCatching {
            val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
            c.setParameters(params)
        }
    }

    fun encode(
        bitmap: Bitmap,
        window: VideoWindow,
        stats: Performance,
        session: Int,
        forceKeyFrame: Boolean = false,
    ): Boolean {
        val w = window.width
        val h = window.height
        if (w <= 0 || h <= 0 || (w and 15) != 0 || (h and 15) != 0 || w > 1280 || h > 480) {
            length = 0
            return false
        }
        val mustBeKey = forceKeyFrame || session != lastSession || pendingKeyFrame
        if (codec == null || configuredW != w || configuredH != h || (session != lastSession && lastSession != -1)) {
            if (!reconfigure(w, h)) {
                length = 0
                return false
            }
        }
        val activeCodec = codec ?: return false
        if (mustBeKey) {
            runCatching {
                val params = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
                activeCodec.setParameters(params)
            }
        }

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
            length = 0
            return false
        }

        val tEnc0 = System.nanoTime()
        try {
            val inIdx = activeCodec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (inIdx < 0) {
                drainOutput(activeCodec, mustBeKey)
                val retryIdx = activeCodec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (retryIdx < 0) {
                    length = 0
                    return false
                }
                val (queuedBytes, scratch) = fillCodecInputBuffer(
                    activeCodec, retryIdx, i420, nv12Scratch, w, h, inputStride, inputSliceHeight, colorFormat,
                )
                nv12Scratch = scratch
                if (queuedBytes <= 0) return false
                activeCodec.queueInputBuffer(retryIdx, 0, queuedBytes, ptsUs, 0)
            } else {
                val (queuedBytes, scratch) = fillCodecInputBuffer(
                    activeCodec, inIdx, i420, nv12Scratch, w, h, inputStride, inputSliceHeight, colorFormat,
                )
                nv12Scratch = scratch
                if (queuedBytes <= 0) return false
                activeCodec.queueInputBuffer(inIdx, 0, queuedBytes, ptsUs, 0)
            }
            ptsUs += 1_000_000L / frameRate.coerceAtLeast(1)

            val gotFrame = drainOutput(activeCodec, mustBeKey)
            if (gotFrame) {
                lastSession = session
                pendingKeyFrame = false
                stats.encode(convertNs, System.nanoTime() - tEnc0)
            } else if (mustBeKey) {
                // Force clean codec reset on next frame if vendor ignored REQUEST_SYNC_FRAME
                close()
            }
            return gotFrame
        } catch (e: Exception) {
            Log.w(TAG, "H.264 encode exception, resetting codec: ${e.message}")
            close()
            length = 0
            return false
        }
    }

    private fun drainOutput(c: MediaCodec, requireKey: Boolean): Boolean {
        val info = MediaCodec.BufferInfo()
        val deadlineNs = System.nanoTime() +
            if (awaitingFirstFrame) FIRST_FRAME_DEADLINE_NS else NORMAL_FRAME_DEADLINE_NS
        while (true) {
            val remainingUs = ((deadlineNs - System.nanoTime()) / 1_000L).coerceAtLeast(0L)
            val timeout = minOf(OUTPUT_POLL_TIMEOUT_US, remainingUs)
            val outIdx = c.dequeueOutputBuffer(info, timeout)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    extractCsd(c.outputFormat)?.let { cfg ->
                        cachedSpsPps = cfg
                        if (!loggedFirstConfig) {
                            loggedFirstConfig = true
                            Log.i(TAG, "Codec $codecName format CSD (${cfg.size} B): ${hexPrefix(cfg, 24)}")
                        }
                    }
                }
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (System.nanoTime() >= deadlineNs) return false
                }
                outIdx >= 0 -> {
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
                                Log.i(TAG, "Codec $codecName emitted SPS/PPS (${cfg.size} B): ${hexPrefix(cfg, 24)}")
                            }
                            continue
                        }
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        if (requireKey && !isKey) {
                            Log.w(TAG, "Dropped non-IDR frame while IDR required (sync path)")
                            length = 0
                            return false
                        }
                        val prefix = if (isKey) cachedSpsPps else null
                        val frameHasSps = isKey && startsWithSps(ob, info.offset, sz)
                        val prepend = if (prefix != null && !frameHasSps) prefix else null
                        val total = (prepend?.size ?: 0) + sz
                        if (total > Xg10Protocol.MAX_H264_BYTES) {
                            Log.w(TAG, "H.264 frame exceeds 128 KiB RX cap ($total B), dropping & requesting IDR")
                            pendingKeyFrame = true
                            length = 0
                            return false
                        }
                        if (outBuf.size < total) outBuf = ByteArray(total)
                        var dst = 0
                        if (prepend != null) {
                            System.arraycopy(prepend, 0, outBuf, 0, prepend.size)
                            dst = prepend.size
                        }
                        ob.position(info.offset)
                        ob.get(outBuf, dst, sz)
                        bytes = outBuf
                        length = total
                        awaitingFirstFrame = false
                        return true
                    } finally {
                        c.releaseOutputBuffer(outIdx, false)
                    }
                }
            }
            if (System.nanoTime() >= deadlineNs) return false
        }
    }

    private fun reconfigure(w: Int, h: Int): Boolean {
        close()
        val chosen = selectAvcEncoder() ?: run {
            Log.e(TAG, "No video/avc encoder available")
            return false
        }
        val name = chosen.name
        val fmt = chosen.colorFormat
        for ((prof, lvl, realtime) in profileAttempts()) {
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
                pendingKeyFrame = true
                awaitingFirstFrame = true
                loggedFirstConfig = false
                backend = backendLabel(name)
                Log.i(
                    TAG,
                    "Configured $name ($backend) ${w}x${h}@${frameRate}fps ${bitrateBps / 1000}kbps " +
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

    override fun close() {
        val c = codec
        codec = null
        configuredW = 0
        configuredH = 0
        cachedSpsPps = null
        lastSession = -1
        if (c != null) {
            runCatching { c.stop() }
            runCatching { c.release() }
        }
    }
}
