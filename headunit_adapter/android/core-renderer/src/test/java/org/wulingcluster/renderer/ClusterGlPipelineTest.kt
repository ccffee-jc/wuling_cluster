package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.LayerSpec
import org.wulingcluster.sdk.VideoChannel

class ClusterGlPipelineTest {

    @Test
    fun computeNdcBoundsMapsFullscreenAndSubRectCorrectly() {
        val full = GlGeometry.computeNdcBounds(0, 0, 1280, 480, 1280, 480)
        assertEquals(-1f, full[0], 1e-5f) // left
        assertEquals(1f, full[1], 1e-5f)  // top
        assertEquals(1f, full[2], 1e-5f)  // right
        assertEquals(-1f, full[3], 1e-5f) // bottom

        // Right-half Sentry side-mirror window (640, 0, 640x240) -> NDC x=[0, 1], y=[0, 1]
        val sub = GlGeometry.computeNdcBounds(640, 0, 640, 240, 1280, 480)
        assertEquals(0f, sub[0], 1e-5f)
        assertEquals(1f, sub[1], 1e-5f)
        assertEquals(1f, sub[2], 1e-5f)
        assertEquals(0f, sub[3], 1e-5f)
    }

    @Test
    fun writeTexturedQuadOrdersTriangleStripTlTrBlBr() {
        val buf = FloatArray(16)
        GlGeometry.writeTexturedQuad(
            dst = buf,
            left = -1f, top = 1f, right = 1f, bottom = -1f,
            tlU = 0.1f, tlV = 0.9f,
            trU = 0.8f, trV = 0.9f,
            blU = 0.1f, blV = 0.2f,
            brU = 0.8f, brV = 0.2f,
        )
        // TL
        assertEquals(-1f, buf[0], 1e-5f)
        assertEquals(1f, buf[1], 1e-5f)
        assertEquals(0.1f, buf[2], 1e-5f)
        assertEquals(0.9f, buf[3], 1e-5f)
        // TR
        assertEquals(1f, buf[4], 1e-5f)
        assertEquals(1f, buf[5], 1e-5f)
        assertEquals(0.8f, buf[6], 1e-5f)
        assertEquals(0.9f, buf[7], 1e-5f)
        // BL
        assertEquals(-1f, buf[8], 1e-5f)
        assertEquals(-1f, buf[9], 1e-5f)
        assertEquals(0.1f, buf[10], 1e-5f)
        assertEquals(0.2f, buf[11], 1e-5f)
        // BR
        assertEquals(1f, buf[12], 1e-5f)
        assertEquals(-1f, buf[13], 1e-5f)
        assertEquals(0.8f, buf[14], 1e-5f)
        assertEquals(0.2f, buf[15], 1e-5f)
    }

    @Test
    fun surfaceAvcCodecSelectorReturnsNullSafelyOnPlainJvm() {
        // Must swallow unmocked MediaCodecList safely on JVM.
        assertNull(GlCodecSelector.selectSurfaceAvcEncoder())
    }

    @Test
    fun clusterGlPipelineConstructionIsSafeOnPlainJvm() {
        // Must not invoke unmocked android.graphics.Bitmap/EGL14/SystemClock on JVM construction.
        val pipeline = ClusterGlPipeline<String>(1280, 480) {}
        assertTrue(pipeline.surfaceEncoderAvailable)
        assertFalse(pipeline.busy)
        assertFalse(pipeline.hasCompleted)
        // Attempting to acquire a GPU surface on JVM without EGL fails gracefully and flips unavailable.
        val slot = pipeline.createExternalSurface(320, 240) {}
        assertNull(slot)
        assertFalse(pipeline.surfaceEncoderAvailable)
        assertNull(pipeline.wallpaperSink.acquireSurface(1280, 480,
            org.wulingcluster.theme.GpuWallpaperQuad(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f, 1f)))
        pipeline.close()
        assertFalse(pipeline.surfaceEncoderAvailable)
    }
}
