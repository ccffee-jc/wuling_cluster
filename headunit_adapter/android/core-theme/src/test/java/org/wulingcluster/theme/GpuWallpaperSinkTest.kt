package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class GpuWallpaperSinkTest {

    @Test
    fun wallpaperSamplingToGpuQuadMatchesIdentityAndDimGain() {
        val info = WallpaperVideoInfo(
            mime = "video/avc",
            width = 1280,
            height = 480,
            rotation = 0,
            durationMs = 5_000L,
        )
        val style = WallpaperStyle(
            kind = "video",
            fit = "crop",
            opacity = 100,
            dim = 20,
        )
        val sampling = WallpaperSampling(info, WallpaperProjection(style, 1280, 480))
        val quad = sampling.toGpuQuad()
        // Top-left (0,0) -> (0, 1); Bottom-right (1,1) -> (1, 0) for unrotated SurfaceTexture.
        assertEquals(0f, quad.tlU, 1e-4f)
        assertEquals(1f, quad.tlV, 1e-4f)
        assertEquals(1f, quad.trU, 1e-4f)
        assertEquals(1f, quad.trV, 1e-4f)
        assertEquals(0f, quad.blU, 1e-4f)
        assertEquals(0f, quad.blV, 1e-4f)
        assertEquals(1f, quad.brU, 1e-4f)
        assertEquals(0f, quad.brV, 1e-4f)
        assertEquals(sampling.gain, quad.gain, 1e-5f)
        assertEquals(0.8f, quad.gain, 0.01f)
    }

    @Test
    fun wallpaperSamplingToGpuQuadHandlesRotation90And180() {
        val info90 = WallpaperVideoInfo(mime = "video/avc", width = 480, height = 1280, rotation = 90, durationMs = 5_000L)
        val quad90 = WallpaperSampling(info90, null).toGpuQuad()
        assertEquals(0f, quad90.tlU, 1e-4f)
        assertEquals(0f, quad90.tlV, 1e-4f)
        assertEquals(0f, quad90.trU, 1e-4f)
        assertEquals(1f, quad90.trV, 1e-4f)
        assertEquals(1f, quad90.blU, 1e-4f)
        assertEquals(0f, quad90.blV, 1e-4f)
        assertEquals(1f, quad90.brU, 1e-4f)
        assertEquals(1f, quad90.brV, 1e-4f)

        val info180 = WallpaperVideoInfo(mime = "video/avc", width = 1280, height = 480, rotation = 180, durationMs = 5_000L)
        val quad180 = WallpaperSampling(info180, null).toGpuQuad()
        assertEquals(1f, quad180.tlU, 1e-4f)
        assertEquals(0f, quad180.tlV, 1e-4f)
        assertEquals(0f, quad180.brU, 1e-4f)
        assertEquals(1f, quad180.brV, 1e-4f)
    }
}
