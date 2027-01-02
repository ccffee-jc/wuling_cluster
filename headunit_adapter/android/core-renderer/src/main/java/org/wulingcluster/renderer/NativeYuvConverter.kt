package org.wulingcluster.renderer

import android.graphics.Bitmap

object NativeYuvConverter {
    init {
        System.loadLibrary("cluster_yuv")
    }

    /**
     * 0 = Android, 1 = experimental YUV, 2 = experimental direct RGBA, 3 = cached restart segments.
     */
    external fun jpegMode(): Int

    /** Baseline 4:2:0, Q100 for nonzero MCUs and the scheduled quality elsewhere. */
    external fun encodePriority(
        yuv: ByteArray,
        mask: ByteArray,
        quality: Int,
        output: ByteArray,
        capacity: Int,
        planar: Boolean,
    ): Int

    /** metrics receives the candidate count, recompressed count and identical JPEG flag. */
    external fun encodeRestart(
        i420: ByteArray,
        quality: Int,
        stripFlags: ByteArray?,
        output: ByteArray,
        metrics: IntArray,
        capacity: Int,
    ): Int

    external fun releaseRestart()

    external fun releaseTurbo()

    external fun encodeTurbo(
        bitmap: Bitmap,
        i420: ByteArray,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        quality: Int,
        output: ByteArray,
        capacity: Int,
    ): Int

    fun bitmapRgbaToNv21(
        bitmap: Bitmap,
        cropX: Int,
        cropY: Int,
        cropW: Int,
        cropH: Int,
        outNv21: ByteArray,
        damage: IntArray? = null,
        rectCount: Int = 0,
        stripFlags: ByteArray? = null,
        protectColorEdges: Boolean = false,
    ): Boolean = bitmapRgbaToYuv420(bitmap, cropX, cropY, cropW, cropH, outNv21,
        damage, rectCount, stripFlags, protectColorEdges, false, null, 128, false)

    /** Writes planar Y/Cb/Cr or NV21, updating only the supplied damage rectangles. */
    external fun bitmapRgbaToYuv420(
        bitmap: Bitmap,
        cropX: Int,
        cropY: Int,
        cropW: Int,
        cropH: Int,
        outYuv: ByteArray,
        damage: IntArray?,
        rectCount: Int,
        stripFlags: ByteArray?,
        protectColorEdges: Boolean,
        planar: Boolean,
        priorityMask: ByteArray?,
        normalEdgeLimit: Int,
        fullRange: Boolean,
    ): Boolean
}
