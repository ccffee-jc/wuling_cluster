package org.wulingcluster.hub.ui

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.wulingcluster.theme.WallpaperVideo
import org.wulingcluster.theme.WallpaperVideoInfo

/** Use the media clock. Skipping a frame never shortens the video or shifts a later scene. */
internal class WallpaperCopyTiming(private val durationUs: Long) {
    companion object {
        const val FPS = 30
        private const val SECOND_US = 1_000_000L
    }

    init { require(durationUs in 1..Long.MAX_VALUE / 1000) }

    // Count real video samples instead of trusting a missing or rounded nominal FPS.
    val maxFrames = (durationUs * FPS + SECOND_US - 1) / SECOND_US
    private var startUs = -1L
    private var nextSlot = 0L

    fun select(ptsUs: Long): Long? {
        if (ptsUs < 0) return null
        if (startUs < 0) startUs = ptsUs
        val time = ptsUs - startUs
        if (time !in 0 until durationUs) return null
        // Some MP4 timebases round a 33.333 ms tick to 33 ms.
        val slot = (time + 500L) * FPS / SECOND_US
        if (slot < nextSlot || slot >= maxFrames) return null
        nextSlot = slot + 1
        return slot * SECOND_US / FPS
    }

    // Never stretch a truncated decode to the full container duration. Allow two
    // frame periods for the final sample and timestamp rounding at the loop boundary.
    fun isComplete(expected: Long, queued: Long, decoded: Long, lastWriteUs: Long): Boolean =
        expected > 0 && expected == queued && queued == decoded &&
            lastWriteUs in 0 until durationUs && durationUs - lastWriteUs <= (2 * SECOND_US + FPS - 1) / FPS
}

/** The callback consumes the private temporary copy, or null for an already suitable source. */
internal fun <T> withWallpaperVideoCopy(
    source: File, cache: File, checkCancelled: () -> Unit, consume: (File?) -> T,
): T {
    val info = WallpaperVideo.inspect(source)
    val temp = File.createTempFile("wallpaper-30-", ".mp4", cache)
    try {
        val created = try {
            transcodeIfNeeded(source, info, temp, checkCancelled)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            throw IllegalArgumentException("无法生成 30 帧副本，请关闭优化后导入原视频", e)
        }
        checkCancelled()
        if (!created) return consume(null)
        require(temp.length() in 12L..(16L shl 20)) { "副本超过 16 MiB，请缩短视频或关闭优化" }
        val copy = WallpaperVideo.inspect(temp)
        require(copy.width == info.width && copy.height == info.height && copy.rotation == info.rotation &&
            abs(copy.durationMs - info.durationMs) <= 34L) {
            "副本尺寸或时长校验失败，请关闭优化后导入原视频"
        }
        return consume(temp)
    } finally {
        temp.delete()
    }
}

private fun transcodeIfNeeded(
    source: File, info: WallpaperVideoInfo, destination: File, checkCancelled: () -> Unit,
): Boolean {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source.absolutePath)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == info.mime
        }
        val input = extractor.getTrackFormat(track)
        val durationUs = input.getLong(MediaFormat.KEY_DURATION)
        val timing = WallpaperCopyTiming(durationUs)
        extractor.selectTrack(track)
        var frames = 0L
        while (extractor.sampleTime >= 0) {
            checkCancelled()
            if (extractor.sampleSize > 0L) frames++
            if (!extractor.advance()) break
        }
        if (frames <= timing.maxFrames) return false
        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        // Orientation is preserved by the MP4 container, without rotating the pixels twice.
        input.setInteger(MediaFormat.KEY_ROTATION, 0)
        if (Build.VERSION.SDK_INT >= 29) input.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
        val width = input.getInteger(MediaFormat.KEY_WIDTH)
        val height = input.getInteger(MediaFormat.KEY_HEIGHT)
        val output = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_FRAME_RATE, WallpaperCopyTiming.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Leave space for the MP4 index and codec bitrate variation. Never resize silently.
            val budget = (14L shl 20) * 8 * 1_000_000 / durationUs
            val target = (width * height * WallpaperCopyTiming.FPS / 6).coerceIn(500_000, 12_000_000)
            setInteger(MediaFormat.KEY_BIT_RATE, minOf(target.toLong(), budget).toInt())
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            encoder.configure(output, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            try {
                encoder.start()
                val decoder = MediaCodec.createDecoderByType(info.mime)
                try {
                    decoder.configure(input, surface, null, 0)
                    decoder.start()
                    val muxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    try {
                        muxer.setOrientationHint(info.rotation)
                        encodeTrack(extractor, decoder, encoder, muxer, timing, durationUs, frames, checkCancelled)
                        muxer.stop()
                    } finally {
                        muxer.release()
                    }
                } finally {
                    decoder.release()
                }
            } finally {
                surface.release()
            }
        } finally {
            encoder.release()
        }
        return true
    } finally {
        extractor.release()
    }
}

private fun encodeTrack(
    source: MediaExtractor, decoder: MediaCodec, encoder: MediaCodec, muxer: MediaMuxer,
    timing: WallpaperCopyTiming, durationUs: Long, sourceFrames: Long, checkCancelled: () -> Unit,
) {
    val decoded = MediaCodec.BufferInfo()
    val encoded = MediaCodec.BufferInfo()
    // Baseline AVC has no B frames. Bind output to the selected presentation slots even
    // on codecs that rewrite Surface timestamps. A missing frame invalidates the copy.
    val times = ArrayDeque<Long>()
    var track = -1
    var inputDone = false
    var decoderDone = false
    var queuedFrames = 0L
    var decodedFrames = 0L
    var lastWriteUs = -1L
    var lastProgress = SystemClock.elapsedRealtime()
    var bytes = 0L
    val eos = MediaCodec.BUFFER_FLAG_END_OF_STREAM
    val config = MediaCodec.BUFFER_FLAG_CODEC_CONFIG
    while (true) {
        checkCancelled()
        check(SystemClock.elapsedRealtime() - lastProgress < 10_000L)
        // Drain compressed output before offering another decoder frame to the Surface.
        val out = encoder.dequeueOutputBuffer(encoded, if (decoderDone) 5_000L else 0L)
        if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            track = muxer.addTrack(encoder.outputFormat)
            muxer.start()
        } else if (out >= 0) {
            val done = encoded.flags and eos != 0
            try {
                if (encoded.size > 0 && encoded.flags and config == 0) {
                    check(track >= 0 && times.isNotEmpty())
                    bytes += encoded.size
                    check(bytes <= (16L shl 20))
                    lastWriteUs = times.removeFirst()
                    encoded.presentationTimeUs = lastWriteUs
                    encoded.flags = encoded.flags and eos.inv()
                    muxer.writeSampleData(track, checkNotNull(encoder.getOutputBuffer(out)), encoded)
                    lastProgress = SystemClock.elapsedRealtime()
                }
            } finally {
                encoder.releaseOutputBuffer(out, false)
            }
            if (done) {
                check(track >= 0 && inputDone && decoderDone && times.isEmpty())
                check(timing.isComplete(sourceFrames, queuedFrames, decodedFrames, lastWriteUs))
                // Explicit last sample duration keeps a short final frame and loop boundary intact.
                encoded.set(0, 0, durationUs, eos)
                muxer.writeSampleData(track, ByteBuffer.allocateDirect(1), encoded)
                return
            }
            continue
        }
        if (decoderDone) continue
        if (!inputDone) {
            val index = decoder.dequeueInputBuffer(0L)
            if (index >= 0) {
                val input = checkNotNull(decoder.getInputBuffer(index))
                input.clear()
                val size = source.readSampleData(input, 0)
                if (size < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0L, eos)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(index, 0, size, source.sampleTime, 0)
                    if (size > 0) queuedFrames++
                    source.advance()
                }
            }
        }
        val index = decoder.dequeueOutputBuffer(decoded, 2_000L)
        if (index < 0) continue
        val selected = if (decoded.size > 0 && decoded.flags and config == 0) {
            decodedFrames++
            timing.select(decoded.presentationTimeUs)
        } else null
        if (selected != null) times.addLast(selected)
        decoder.releaseOutputBuffer(index, selected != null)
        if (decoded.flags and eos != 0) {
            decoderDone = true
            encoder.signalEndOfInputStream()
        }
    }
}
