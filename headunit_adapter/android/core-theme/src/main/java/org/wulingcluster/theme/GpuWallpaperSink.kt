package org.wulingcluster.theme

import android.view.Surface

/**
 * Precomputed 4-corner SurfaceTexture UVs (top-left, top-right, bottom-left, bottom-right)
 * and brightness gain matching [WallpaperSampling] crop/stretch/rotation/dim rules.
 */
data class GpuWallpaperQuad(
    val tlU: Float,
    val tlV: Float,
    val trU: Float,
    val trV: Float,
    val blU: Float,
    val blV: Float,
    val brU: Float,
    val brV: Float,
    val gain: Float,
)

/**
 * Optional zero-copy GPU Surface sink for fullscreen opaque video wallpapers.
 *
 * When attached (H.264 GPU pipeline active), [WallpaperPlayer] configures its hardware
 * MediaCodec decoder to render directly into the Surface returned by [acquireSurface],
 * completely eliminating glReadPixels / CPU YUV readback and software Canvas blits.
 */
interface GpuWallpaperSink {
    fun acquireSurface(width: Int, height: Int, quad: GpuWallpaperQuad): Surface?

    fun onFramePublished(ptsUs: Long)

    fun releaseSurface()
}
