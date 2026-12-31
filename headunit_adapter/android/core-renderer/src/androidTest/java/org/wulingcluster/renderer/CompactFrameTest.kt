package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.theme.DirtyRects

class CompactFrameTest {
    private val bitmap = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
    private val window = VideoWindow(ClusterOutputMode.FULL_THEME, 0, 0, 1280, 480)
    private val damage = DirtyRects(1280, 480)
    private val stats = Performance(AtomicInteger(), SystemClock.elapsedRealtime())

    @Test
    fun conversionDetectsChromaAndClearsStaleFlags() {
        val cache = ByteArray(1280 * 480 * 3 / 2)
        val flags = ByteArray(120)
        fun patch() {
            assertTrue(
                NativeYuvConverter.bitmapRgbaToNv21(
                    bitmap,
                    0,
                    0,
                    1280,
                    480,
                    cache,
                    damage.coordinates,
                    damage.count,
                    flags,
                )
            )
        }
        bitmap.eraseColor(Color.CYAN)
        assertTrue(NativeYuvConverter.bitmapRgbaToNv21(bitmap, 0, 0, 1280, 480, cache))
        val expected = cache.clone()
        damage.reset(false)
        damage.add(310, 14, 334, 25)
        damage.add(1279, 479, 1280, 480)
        for (offset in intArrayOf(1280 * 15 + 319, 1280 * 480 + 1280 * 8 + 320, cache.lastIndex)) {
            cache[offset] = 0
            patch()
            assertArrayEquals(expected, cache)
            assertEquals(1, flags.count { it.toInt() == 2 })
            patch()
            assertEquals(0, flags.count { it.toInt() == 2 })
            assertEquals(5, flags.count { it.toInt() == 1 })
        }
        assertFalse(
            NativeYuvConverter.bitmapRgbaToNv21(
                bitmap,
                0,
                0,
                1280,
                480,
                cache,
                intArrayOf(0, 0, 1282, 2),
                1,
                flags,
            )
        )
        assertFalse(
            NativeYuvConverter.bitmapRgbaToNv21(
                bitmap,
                0,
                0,
                1280,
                480,
                cache,
                intArrayOf(0, 0, 16, 2),
                1,
                ByteArray(119),
            )
        )
        assertArrayEquals(expected, cache)
    }

    @Test
    fun scratchPixelsNeverLeakIntoTheFrameOrFallback() {
        val encoder = FrameEncoder(bitmap)
        assumeTrue(encoder.restartAvailable)
        fun encode(quality: Int = 78, allow: Boolean = true, probe: Boolean = false): ByteArray {
            assertTrue(encoder.encode(window, quality, stats, allow, probe))
            return encoder.bytes.copyOf(encoder.length)
        }
        try {
            bitmap.eraseColor(Color.BLACK)
            val first = encode(probe = true)
            assertTrue(encoder.canUseScratch)
            assertTrue(encoder.restart)
            damage.reset(false)
            damage.add(64, 32, 128, 48)
            encoder.invalidate(damage)
            // Simulate unclipped overdraw everywhere except the one canonical patch.
            bitmap.eraseColor(Color.RED)
            val canvas = Canvas(bitmap)
            canvas.save()
            canvas.clipRect(64, 32, 128, 48)
            canvas.drawColor(Color.BLACK)
            canvas.restore()
            damage.reset(false) // unrelated input while waiting for session readiness
            assertArrayEquals(first, encode())
            assertTrue(encoder.duplicate)
            encoder.releaseCompression()
            assertTrue(encoder.canUseScratch)
            assertArrayEquals(first, encode())
            assertFalse(encoder.duplicate)
            assertFalse(encode(91).contentEquals(first))
            assertFalse(encoder.duplicate)
            val fallback = encode(quality = 91, allow = false)
            bitmap.eraseColor(Color.BLACK)
            val reference = FrameEncoder(bitmap)
            assertTrue(reference.encode(window, 91, stats, false, false))
            assertArrayEquals(reference.bytes.copyOf(reference.length), fallback)
            damage.add(0, 0, 16, 16)
            encoder.invalidate(damage)
            assertFalse(encoder.canUseScratch)
            encoder.invalidate(damage)
            bitmap.eraseColor(Color.BLUE)
            val rebuilt = encode()
            assertFalse(encoder.duplicate)
            assertArrayEquals(rebuilt, encode(probe = true))
        } finally {
            encoder.releaseCompression()
        }
    }

    @Test
    fun croppedOutputsResizeAndRebuildAfterPreviewOnlyDraws() {
        val encoder = FrameEncoder(bitmap)
        try {
            for (output in
                listOf(
                    window,
                    VideoWindow(ClusterOutputMode.OEM_PIP, 320, 48, 640, 384),
                    VideoWindow(ClusterOutputMode.OEM_PIP, 480, 240, 192, 96),
                    window,
                )) {
                bitmap.eraseColor(Color.CYAN)
                damage.reset(false)
                damage.add(0, 0, 16, 16)
                // Several previews may occur without conversion. The next send must
                // use a complete image even though only the last patch was recorded.
                encoder.invalidate(damage)
                encoder.invalidate(damage)
                assertTrue(encoder.encode(output, 78, stats, false, false))
                assertFalse(encoder.duplicate)
                val decoded = BitmapFactory.decodeByteArray(encoder.bytes, 0, encoder.length)
                assertEquals(output.width, decoded.width)
                assertEquals(output.height, decoded.height)
                val pixel = decoded.getPixel(output.width - 1, output.height - 1)
                assertTrue(
                    Color.red(pixel) < 50 && Color.green(pixel) > 190 && Color.blue(pixel) > 190
                )
                decoded.recycle()
                encoder.releaseCompression()
            }
        } finally {
            encoder.releaseCompression()
        }
    }

    @Test
    fun repeatedDirtyPixelsKeepTheRefinedImageAndReencodeRealChanges() {
        val encoder = FrameEncoder(bitmap)
        val priority = org.wulingcluster.theme.PriorityRegions()
        try {
            bitmap.eraseColor(Color.BLUE)
            assertTrue(encoder.encode(window, 95, stats, false, false, priority, refinement = true))
            if (!encoder.canUseScratch) return
            damage.reset(false)
            damage.add(64, 32, 128, 48)
            encoder.invalidate(damage)
            assertTrue(encoder.unchangedRefinement(window, priority))
            bitmap.eraseColor(Color.RED)
            encoder.invalidate(damage)
            assertFalse(encoder.unchangedRefinement(window, priority))
            assertTrue(encoder.encode(window, 90, stats, false, false, priority))
            val decoded = BitmapFactory.decodeByteArray(encoder.bytes, 0, encoder.length)
            assertTrue(Color.red(decoded.getPixel(90, 40)) > 180)
            assertTrue(Color.blue(decoded.getPixel(300, 40)) > 180)
            decoded.recycle()
        } finally {
            encoder.releaseCompression()
        }
    }
}
