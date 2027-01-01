package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer

internal fun videoBitmap(reuse: Bitmap?, w: Int, h: Int): Bitmap =
    reuse?.takeIf { it.width == w && it.height == h }
        ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            density = Bitmap.DENSITY_NONE
            setHasAlpha(false)
        }

/** Flexible output has explicit strides. Never guess a vendor-specific buffer's layout. */
internal class WallpaperYuv(
    private val plan: WallpaperSampling,
    private val stats: WallpaperVideoStats?,
) {
    private var bt709 = plan.height >= 720
    private var full = false

    fun formatChanged(format: MediaFormat) {
        fun value(key: String) = if (format.containsKey(key)) format.getInteger(key) else 0
        bt709 = when (value(MediaFormat.KEY_COLOR_STANDARD)) {
            MediaFormat.COLOR_STANDARD_BT709 -> true
            MediaFormat.COLOR_STANDARD_BT601_NTSC, MediaFormat.COLOR_STANDARD_BT601_PAL -> false
            0 -> bt709
            else -> error("unsupported video color standard")
        }
        full = when (value(MediaFormat.KEY_COLOR_RANGE)) {
            MediaFormat.COLOR_RANGE_FULL -> true
            MediaFormat.COLOR_RANGE_LIMITED -> false
            0 -> full
            else -> error("unsupported video color range")
        }
        val transfer = value(MediaFormat.KEY_COLOR_TRANSFER)
        check(transfer == 0 || transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

    fun read(codec: MediaCodec, index: Int, spare: Bitmap?): Bitmap {
        val start = System.nanoTime()
        return checkNotNull(codec.getOutputImage(index)) { "no decoded image" }.use { image ->
            check(image.format == ImageFormat.YUV_420_888)
            val crop = image.cropRect
            check(crop.left == 0 && crop.top == 0 && crop.right == plan.width && crop.bottom == plan.height)
            val (y, u, v) = image.planes
            check(y.pixelStride == 1 && u.pixelStride == v.pixelStride && u.pixelStride in 1..2)
            fun plane(data: ByteBuffer): ByteBuffer {
                check(data.isDirect)
                return if (data.position() == 0 && data.remaining() == data.capacity()) data else data.slice()
            }
            val py = plane(y.buffer)
            val pu = plane(u.buffer)
            val pv = plane(v.buffer)
            val before = System.nanoTime()
            val bitmap = videoBitmap(spare, plan.width, plan.height)
            check(convert(bitmap, py, pu, pv, y.rowStride, u.rowStride, v.rowStride, u.pixelStride,
                plan.gain, bt709, full)) { "unsupported decoded plane layout" }
            stats?.record(before - start, 0, System.nanoTime() - before, "YUV")
            bitmap
        }
    }

    private external fun convert(
        bitmap: Bitmap, y: ByteBuffer, u: ByteBuffer, v: ByteBuffer,
        yStride: Int, uStride: Int, vStride: Int, uvStep: Int,
        gain: Float, bt709: Boolean, fullRange: Boolean,
    ): Boolean

    companion object {
        // The editor and standalone core-theme tests can run without the renderer's JNI library.
        val available by lazy {
            try {
                System.loadLibrary("cluster_yuv")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }
}
