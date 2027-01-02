package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import java.io.ByteArrayOutputStream
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.protocol.Xg10Protocol
import org.wulingcluster.theme.DirtyRects
import org.wulingcluster.theme.PriorityRegions

/** A fixed-rate worker retains a complete JPEG and its input until the next conversion.
 * Never reuse an unprotected fallback, a changed lamp map, or a partially compared image.
 */
internal object FixedJpegComparison {
    fun sameProtection(blocks: Int, previous: ByteArray, current: ByteArray?): Boolean =
        if (current == null) blocks == 0 else blocks > 0 && previous.contentEquals(current)

    // Native reports 0 = untouched, 1 = identical Y/U/V, 2 = changed for each 320 x 16 strip.
    fun identical(strips: ByteArray) = strips.size == 120 && strips.all { it.toInt() == 1 }
}

/** After a large scene change, compress the following frames normally. This only
 * skips comparison work. It never skips a conversion, encoding job or send deadline.
 */
internal class FullFrameComparisonPolicy {
    private var remaining = 0

    fun shouldCompare(): Boolean {
        if (remaining == 0) return true
        remaining--
        return false
    }

    fun observed(strips: ByteArray) {
        if (strips.count { it.toInt() == 2 } > 60) remaining = 7
    }
}

/** Worker-owned encoder. One I420 or NV21 buffer holds the last complete converted frame. */
internal class FrameEncoder(private var bitmap: Bitmap, private val fullRangeJpeg: Boolean = true) {
    private val frameWidth = bitmap.width
    private val frameHeight = bitmap.height

    // A different canvas can never use the old damage list, restart base or refinement.
    fun bindFullFrame(source: Bitmap, full: DirtyRects) {
        check(full.full && source.width == frameWidth && source.height == frameHeight)
        bitmap = source
        hasRefinedPixels = false
        invalidate(full)
    }

    private class JpegBuffer : ByteArrayOutputStream(96 * 1024) {
        val bytes
            get() = buf
    }

    private val jpegMode = NativeYuvConverter.jpegMode()
    private val planar = jpegMode == 1 || jpegMode == 3
    val restartAvailable = jpegMode == 3
    var backend = "NONE"
        private set

    /** Native capacity failure. The controller retries using this size, never stale output. */
    var overBudgetBytes = 0
        private set

    var restart = false
        private set

    var duplicate = false
        private set

    /** Positive = Q100 MCU count, zero = no priority request, -1 = frame-size fallback. */
    var protectedBlocks = 0
        private set

    private val metrics = IntArray(3)
    private val stripFlags = ByteArray(120)
    private val comparison = FullFrameComparisonPolicy()
    private val savedMask = ByteArray(80 * 30)
    private var hasRefinedPixels = false
    private var restartBase = false
    private var previousQuality = 0
    private var turbo: ByteArray? = null
    private var jpeg: JpegBuffer? = null
    private var yuv = ByteArray(0)
    private var fallbackNv21: ByteArray? = null
    private var yuvCurrent = false
    private var cachedWindow: VideoWindow? = null
    private val damage = IntArray(8 * 4)
    private var rectCount = 0
    private var partial = false
    var bytes: ByteArray = ByteArray(0)
        private set

    var length = 0
        private set

    /** Only a complete full-theme conversion can back a scratch-only RGBA canvas. */
    val canUseScratch: Boolean
        get() =
            yuvCurrent &&
                jpegMode != 2 &&
                cachedWindow?.let {
                    it.mode == ClusterOutputMode.FULL_THEME &&
                        it.x == 0 &&
                        it.y == 0 &&
                        it.width == bitmap.width &&
                        it.height == bitmap.height
                } == true

    fun invalidate(next: DirtyRects) {
        // Keep a private copy until encoded. A no-op scene update may reuse DirtyRects
        // while the previous frame is still waiting for START or an active source.
        rectCount = if (next.full) 0 else next.count
        if (rectCount > 0) next.coordinates.copyInto(damage, endIndex = rectCount * 4)
        partial = yuvCurrent && rectCount > 0
        if (!partial) restartBase = false
        yuvCurrent = false
    }

    /** Called only on the owning worker. Do not drop the canonical pixels while projecting. */
    fun releaseCompression() {
        if (restartAvailable && turbo != null) NativeYuvConverter.releaseRestart()
        if (jpegMode != 0 && turbo != null) NativeYuvConverter.releaseTurbo()
        restartBase = false
        turbo = null
        fallbackNv21 = null
        jpeg = null
        bytes = ByteArray(0)
        length = 0
    }

    private fun convert(window: VideoWindow, track: Boolean, mask: ByteArray?): Boolean {
        if (yuvCurrent && cachedWindow == window) return true
        val incremental =
            partial &&
                cachedWindow == window &&
                window.x == 0 &&
                window.y == 0 &&
                window.width == bitmap.width &&
                window.height == bitmap.height
        val size = window.width * window.height * 3 / 2
        if (yuv.size != size) yuv = ByteArray(size)
        yuvCurrent =
            NativeYuvConverter.bitmapRgbaToYuv420(
                bitmap,
                window.x,
                window.y,
                window.width,
                window.height,
                yuv,
                damage,
                if (incremental) rectCount else 0,
                if (track) stripFlags else null,
                protectColorEdges = window.mode == ClusterOutputMode.FULL_THEME,
                planar = planar,
                priorityMask = mask,
                normalEdgeLimit = 32,
                fullRange = fullRangeJpeg && window.mode == ClusterOutputMode.FULL_THEME,
            )
        cachedWindow = if (yuvCurrent) window else null
        return yuvCurrent
    }

    /** An invalidation need not change the pixels. Compare against the exact
     * refined YUV and protection map before dropping back to the motion tier.
     * Updated YUV also backs the next real encode when a change is found. */
    fun unchangedRefinement(window: VideoWindow, priority: PriorityRegions): Boolean {
        if (!hasRefinedPixels || yuvCurrent || cachedWindow != window ||
            window.width != 1280 || window.height != 480) return false
        val mask = priority.mask
        if (mask == null) {
            if (protectedBlocks != 0) return false
        } else if (protectedBlocks == 0 || !mask.contentEquals(savedMask)) return false
        if (!convert(window, true, mask)) return false
        return stripFlags.none { it.toInt() == 2 }
    }

    /** The scratch RGBA surface may only contain the last patch. Repack the
     * canonical I420 cache on the exceptional system fallback, retaining its layout. */
    private fun androidInput(): ByteArray {
        if (!planar) return yuv
        val out = fallbackNv21?.takeIf { it.size == yuv.size }
            ?: ByteArray(yuv.size).also { fallbackNv21 = it }
        val n = yuv.size / 6
        yuv.copyInto(out, endIndex = 4 * n)
        for (i in 0 until n) {
            out[4 * n + 2 * i] = yuv[5 * n + i]
            out[4 * n + 2 * i + 1] = yuv[4 * n + i]
        }
        return out
    }

    /** Returned bytes remain owned by this encoder and must be consumed synchronously. */
    fun encode(
        window: VideoWindow,
        quality: Int,
        stats: Performance,
        allowRestart: Boolean,
        probe: Boolean,
        priority: PriorityRegions = PriorityRegions(),
        maxBytesExclusive: Int = JpegBudgetController.DEFAULT_MAX_BYTES_EXCLUSIVE,
        refinement: Boolean = false,
        compareFixed: Boolean = false,
    ): Boolean {
        val start = System.nanoTime()
        hasRefinedPixels = false
        val savedLength = length
        length = 0
        overBudgetBytes = 0
        duplicate = false
        if (maxBytesExclusive <= 1) return false
        val capacity = minOf(Xg10Protocol.MAX_JPEG_BYTES, maxBytesExclusive - 1)
        val mask = if (window.mode == ClusterOutputMode.FULL_THEME &&
            window.x == 0 && window.y == 0 && window.width == 1280 && window.height == 480
        ) priority.mask else null
        // Only the asynchronous, full-canvas path owns both the previous YUV and its JPEG.
        // A hit skips compression, never session, revision or delivery checks. No timer or queue
        // threshold can defer a changing frame. Comparison is fused with the normal conversion.
        if (compareFixed && !allowRestart && !refinement && !restart && jpegMode != 2 &&
            !yuvCurrent && rectCount == 0 && cachedWindow == window &&
            window.mode == ClusterOutputMode.FULL_THEME && window.x == 0 && window.y == 0 &&
            window.width == 1280 && window.height == 480 && savedLength in 1..capacity &&
            previousQuality == quality && FixedJpegComparison.sameProtection(protectedBlocks, savedMask, mask) &&
            comparison.shouldCompare()
        ) {
            if (!convert(window, true, mask)) return false
            if (FixedJpegComparison.identical(stripFlags)) {
                length = savedLength
                duplicate = true
                stats.reusedJpeg(System.nanoTime() - start)
                return true
            }
            comparison.observed(stripFlags)
        }
        backend = "NONE"
        restart = false
        protectedBlocks = 0
        val useRestart =
            mask == null && restartAvailable &&
                allowRestart &&
                window.mode == ClusterOutputMode.FULL_THEME &&
                window.width == 1280 &&
                window.height == 480 &&
                window.x == 0 &&
                window.y == 0 &&
                (probe || rectCount > 0)
        val patch =
            useRestart &&
                !probe &&
                restartBase &&
                previousQuality == quality &&
                cachedWindow == window &&
                partial &&
                !yuvCurrent
        restartBase = false
        previousQuality = quality
        if ((mask != null || jpegMode != 2) && !convert(window, patch, mask)) return false
        val converted = System.nanoTime()
        if (mask != null) {
            // All regions must share one JPEG header. Never splice restart segments
            // from a previous, differently quantized picture into this frame.
            val output = turbo ?: ByteArray(Xg10Protocol.MAX_JPEG_BYTES).also { turbo = it }
            length = NativeYuvConverter.encodePriority(yuv, mask, quality, output,
                capacity, planar)
            if (length > 0) {
                bytes = output
                backend = "PRIORITY"
                protectedBlocks = priority.count
            } else {
                protectedBlocks = -1
                if (refinement) return false
            }
            // On overflow keep the ordinary, budget-controlled full-frame path below.
            // A partial JPEG must never be sent, even for a critical lamp update.
        }
        // The optional direct-RGBA Turbo build always produces full-range JPEG.
        // Go through our NV21 conversion for legacy full-screen color in that build.
        val legacyRgba = jpegMode == 2 && !fullRangeJpeg && window.mode == ClusterOutputMode.FULL_THEME
        if (length <= 0 && jpegMode != 0 && !legacyRgba) {
            val output = turbo ?: ByteArray(Xg10Protocol.MAX_JPEG_BYTES).also { turbo = it }
            if (useRestart) {
                length =
                    NativeYuvConverter.encodeRestart(
                        yuv,
                        quality,
                        if (patch) stripFlags else null,
                        output,
                        metrics,
                        capacity,
                    )
                restart = length > 0
                restartBase = restart
                if (restart) {
                    backend = "RESTART"
                    duplicate = patch && metrics[2] != 0
                    stats.restart(patch, metrics[0], metrics[1])
                }
            }
            if (length <= 0) {
                length =
                    NativeYuvConverter.encodeTurbo(
                        bitmap,
                        yuv,
                        window.x,
                        window.y,
                        window.width,
                        window.height,
                        quality,
                        output,
                        capacity,
                    )
                if (length > 0) backend = "TURBO"
                if (length < 0) {
                    overBudgetBytes = -length
                    length = 0
                    stats.encode(converted - start, System.nanoTime() - converted)
                    return false
                }
            }
            if (length > 0) bytes = output
        }
        if (length <= 0) {
            if (!convert(window, false, mask)) return false
            val buffer = jpeg ?: JpegBuffer().also { jpeg = it }
            buffer.reset()
            val image = YuvImage(androidInput(), ImageFormat.NV21, window.width, window.height, null)
            if (!image.compressToJpeg(Rect(0, 0, window.width, window.height), quality, buffer))
                return false
            if (buffer.size() > capacity) {
                overBudgetBytes = buffer.size()
                stats.encode(converted - start, System.nanoTime() - converted)
                return false
            }
            backend = "ANDROID"
            bytes = buffer.bytes
            length = buffer.size()
        }
        if (refinement || compareFixed) {
            mask?.copyInto(savedMask)
            hasRefinedPixels = refinement
        }
        stats.encode(converted - start, System.nanoTime() - converted)
        return true
    }
}
