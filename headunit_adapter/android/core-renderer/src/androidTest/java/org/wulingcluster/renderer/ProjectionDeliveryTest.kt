package org.wulingcluster.renderer

import android.graphics.BitmapFactory
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.protocol.VehicleAdapter
import org.wulingcluster.protocol.VehicleSample
import org.wulingcluster.protocol.VideoReceipt
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage
import org.wulingcluster.theme.ThemeWidget
import org.wulingcluster.theme.WidgetType

/** Real compositor, worker, native codec and writer. Only the instrument is simulated. */
class ProjectionDeliveryTest {
    private class Event(val jpeg: ByteArray? = null, val receipt: VideoReceipt? = null) {
        val at = SystemClock.elapsedRealtime()

        // An adapter normally receives this callback from core-protocol's socket reader.
        @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
        fun ack() = checkNotNull(receipt).finish(true, 20L)
    }

    private class Receiver : VehicleAdapter {
        val events = LinkedBlockingQueue<Event>()
        val stats = LinkedBlockingQueue<RenderStats>()
        @Volatile var state = StandardVehicleState(gear = "D", speedKmh = 42, allowDisp = true)
        private val link = ClusterLinkSnapshot(
            port10010Connected = true, port10011Connected = true,
            vehicleFresh = true, animDone = true, allowDisp = true, sessionReady = true,
        )

        override fun currentSample() = VehicleSample(state, 1L, SystemClock.elapsedRealtime())
        override fun currentLink() = link
        override fun prepareSession(window: VideoWindow, sample: VehicleSample) = 1
        override fun supportsFrameConfirmation(sample: VehicleSample) = true
        override fun sendConfirmedFrame(
            session: Int, sample: VehicleSample, jpegBytes: ByteArray, length: Int,
            restart: Boolean, receipt: VideoReceipt,
        ) = events.offer(Event(jpegBytes.copyOf(length), receipt))
        override fun keepAlive(session: Int, sample: VehicleSample) = events.offer(Event())
        override fun sendVideoFrame(
            session: Int, sample: VehicleSample, jpegBytes: ByteArray,
            wantAck: Boolean, length: Int, restart: Boolean,
        ) = false
        override fun start() {}
        override fun stop() {}
        override fun setPersistEnabled(enabled: Boolean, playSplashOnRestore: Boolean) {}
        override fun requestGate(enable: Boolean, playSplash: Boolean) {}
        override fun stopSession() {}

        fun next() = checkNotNull(events.poll(3, TimeUnit.SECONDS)) { "Missing frame or PING" }
    }

    private fun withReceiver(lamp: Boolean = false, auto: Boolean = false, test: (Receiver, ClusterCompositorEngine) -> Unit) {
        val receiver = Receiver()
        val video = ExternalVideoManager(1280, 480, {}, { _, _ -> })
        val engine = ClusterCompositorEngine(1280, 480, receiver, video) { receiver.stats.offer(it) }
        try {
            if (auto) engine.fixedDrawFps = 0 // Still refinement is specific to automatic mode.
            engine.showSafetyOverlay = false
            val widgets = mutableListOf(
                ThemeWidget("speed", "Speed", WidgetType.TEXT, 100, 100, 300, 180,
                    binding = "speed_kmh", fontSize = 80f, colorDark = "#FFFFFF", colorLight = "#FFFFFF"),
            )
            if (lamp) {
                receiver.state = receiver.state.copy(activeLamps = listOf("low_beam"))
                widgets.add(ThemeWidget("lamp", "Lamp", WidgetType.LAMP, 800, 160, 96, 96,
                    lampKey = "low_beam"))
            }
            engine.setTheme(ThemePackage(
                ThemeManifest("delivery_test", "Delivery"),
                widgets,
            ))
            test(receiver, engine)
        } finally {
            engine.stop()
            video.release()
        }
    }

    private fun assertFrame(event: Event, quality: Int) {
        val bytes = checkNotNull(event.jpeg) { "Unexpected PING" }
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(1280, bitmap.width)
            assertEquals(480, bitmap.height)
        } finally {
            bitmap.recycle()
        }
        // Standard JPEG luma DC quantization (16 at Q50). No protected widgets here.
        val dqt = (0 until bytes.size - 5).first { bytes[it] == 0xff.toByte() && bytes[it + 1] == 0xdb.toByte() }
        assertEquals(0, bytes[dqt + 4].toInt())
        val scale = 200 - 2 * quality
        intArrayOf(16, 11, 12, 14, 12, 10, 16, 14).forEachIndexed { i, step ->
            assertEquals((step * scale + 50) / 100, bytes[dqt + 5 + i].toInt() and 255)
        }
    }

    @Test
    fun stationaryPixelsRefineOnceThenPingWhileInDrive() = withReceiver(auto = true) { receiver, engine ->
        val start = SystemClock.elapsedRealtime()
        engine.start()
        val first = receiver.next()
        assertFrame(first, 90)
        first.ack()
        val refined = receiver.next()
        assertFrame(refined, 95)
        assertTrue("Refined before 200 ms", refined.at >= start + 200L)
        refined.ack()
        val ping = receiver.next()
        assertNull("Repeated JPEG after refinement", ping.jpeg)
        assertTrue("Expected 1 Hz keepalive", ping.at - refined.at in 950L..1800L)
        val saved = checkNotNull(engine.captureLatestDeliveredJpeg())
        assertEquals(95, saved.quality)
        assertArrayEquals(refined.jpeg, saved.bytes)
    }

    @Test
    fun refinementPreservesActualLampPixels() = withReceiver(lamp = true, auto = true) { receiver, engine ->
        fun lampPixels(event: Event): IntArray {
            val bytes = checkNotNull(event.jpeg)
            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            val pixels = IntArray(96 * 96)
            bitmap.getPixels(pixels, 0, 96, 800, 160, 96, 96)
            bitmap.recycle()
            assertTrue("Missing lamp image", pixels.any { it != pixels.first() })
            return pixels
        }
        engine.start()
        val first = receiver.next()
        first.ack()
        val refined = receiver.next()
        refined.ack()
        assertArrayEquals(lampPixels(first), lampPixels(refined))
        val saved = checkNotNull(engine.captureLatestDeliveredJpeg())
        assertEquals(95, saved.quality)
        assertTrue(saved.protectedBlocks > 0)
        assertArrayEquals(refined.jpeg, saved.bytes)
    }

    @Test
    fun noSecondTransmissionUntilFirstReceipt() = withReceiver { receiver, engine ->
        engine.start()
        val first = receiver.next()
        receiver.state = receiver.state.copy(speedKmh = 58)
        engine.onVehicleSample()
        assertNull(receiver.events.poll(300, TimeUnit.MILLISECONDS))
        first.ack()
        val second = receiver.next()
        assertFrame(second, 90)
        assertFalse(checkNotNull(first.jpeg).contentEquals(second.jpeg))
        second.ack()
    }

    @Test
    fun manualToAutoRestartsStillTimerAndMotionCancelsRefinement() = withReceiver(auto = true) { receiver, engine ->
        engine.start()
        receiver.next().ack()
        val firstStill = receiver.next()
        assertFrame(firstStill, 95)
        firstStill.ack()
        engine.jpegQuality = 60
        val manual = receiver.next()
        assertFrame(manual, 60)
        manual.ack()
        assertNull(receiver.events.poll(300, TimeUnit.MILLISECONDS))
        engine.jpegQuality = ClusterCompositorEngine.AUTO_JPEG_QUALITY
        val automatic = receiver.next()
        assertFrame(automatic, 90)
        automatic.ack()
        val still = receiver.next()
        assertFrame(still, 95)
        still.ack()
        receiver.state = receiver.state.copy(speedKmh = 63)
        engine.onVehicleSample()
        val moving = receiver.next()
        assertFrame(moving, 90)
        moving.ack()
    }

    @Test
    fun lampEdgeReplacesAlreadyStagedFrameBeforeAck() = withReceiver(lamp = true) { receiver, engine ->
        engine.start()
        val first = receiver.next()
        receiver.state = receiver.state.copy(speedKmh = 56)
        engine.onVehicleSample()
        val staged = checkNotNull(receiver.stats.poll(3, TimeUnit.SECONDS))
        assertEquals(1, staged.preEncodedFrames)
        assertTrue(receiver.events.isEmpty())
        receiver.state = receiver.state.copy(activeLamps = emptyList())
        engine.onVehicleSample()
        val override = checkNotNull(receiver.stats.poll(3, TimeUnit.SECONDS))
        assertEquals(1, override.preEncodeOverwrites)
        assertTrue(receiver.events.isEmpty())
        first.ack()
        val latest = receiver.next()
        // The discarded ticket still had a protected lamp. Only the final image
        // should have the normal Q90 tables with the lamp removed.
        assertFrame(latest, 90)
        latest.ack()
    }
}
