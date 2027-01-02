package org.wulingcluster.renderer

import android.os.Debug
import android.os.Process
import java.util.concurrent.atomic.AtomicInteger
import org.wulingcluster.theme.WallpaperVideoSample

/** One window of aggregate counters. No vehicle values or images are retained. */
data class RenderStats(
    val cpuPercent: Float = 0f,
    val vehicleHz: Float = 0f,
    val drawFps: Float = 0f,
    val sendFps: Float = 0f,
    val previewFps: Float = 0f,
    val gcCount: Int = 0,
    val drawMs: Float = 0f,
    val convertMs: Float = 0f,
    val encodeMs: Float = 0f,
    val writeMs: Float = 0f,
    val longestWriteMs: Float = 0f,
    val pingCount: Int = 0,
    val restartFrames: Int = 0,
    val patchFrames: Int = 0,
    val partialFrames: Int = 0,
    val candidateStrips: Int = 0,
    val encodedStrips: Int = 0,
    val skippedFrames: Int = 0,
    val windowMs: Long = 0,
    val frameP95Ms: Long = 0,
    val writeP95Ms: Long = 0,
    val framePeakMs: Long = 0,
    val previewPeakMs: Long = 0,
    val heapMiB: Long = 0,
    val retries: Int = 0,
    val encodeFailures: Int = 0,
    val navWaitMs: Long = 0,
    val navOverdueMs: Long = 0,
    val coalesced: Int = 0,
    val navPeakQueued: Int = 0,
    val navOldestMs: Long = 0,
    val replaced: Int = 0,
    val loadTier: Int = 0,
    val confirmation: org.wulingcluster.protocol.ConfirmationStats = org.wulingcluster.protocol.ConfirmationStats(),
    val confirmedHz: Float = 0f,
    val encodes: Int = 0,
    val qualityLimit: Int = 0,
    val sentQuality: Int = 0,
    /** Sent frame only. Positive = Q100 blocks, 0 = no protected areas, -1 = budget fallback. */
    val protectedBlocks: Int = 0,
    val frameLimit: Int = 0,
    val delivery: org.wulingcluster.protocol.DeliveryLatency = org.wulingcluster.protocol.DeliveryLatency(),
    val backend: String = "NONE",
    val stillRefined: Boolean = false,
    val ackP75Ms: Long = 0L,
    val pacingTier: Int = 0,
    val preEncodedFrames: Int = 0,
    val preEncodeOverwrites: Int = 0,
    val fixedDrawFps: Int = 0,
    val thermalLimited: Boolean = false,
    /** Highest active wallpaper cap. Zero means poster, -1 means no active wallpaper. */
    val wallpaperLimit: Int = -1,
    val videoDecodeFps: Float = 0f,
    val videoDrops: Int = 0,
    val encodeFps: Float = 0f,
    val drawDrops: Int = 0,
    /** Valid decoder outputs and losses before the compositor takes a wallpaper image. */
    val wallpaperVideo: WallpaperVideoSample? = null,
    val borrowedFrames: Int = 0,
    val canvasCopies: Int = 0,
    val reusedJpegs: Int = 0,
    val overlayRebuilds: Int = 0,
    val overlayPatches: Int = 0,
    val overlayReuses: Int = 0,
    val overlayUpdateMs: Float = 0f,
    val videoPollDeferrals: Int = 0,
)

/** Mutated on the compositor thread except for the atomic telemetry counter. */
internal class Performance(private val inputs: AtomicInteger, now: Long) {
    private var start = now
    private val work = FrameTimings()
    private val writeTimes = FrameTimings()
    private var attempts = 0
    var previewPeakNs = 0L
    var retries = 0
    var encodeFailures = 0
    var replaced = 0
    var drawDrops = 0
    var borrowedFrames = 0
    var canvasCopies = 0
    private var reusedJpegs = 0
    var preEncodedFrames = 0
    var preEncodeOverwrites = 0
    var overlayRebuilds = 0
    var overlayPatches = 0
    var overlayReuses = 0
    var overlayUpdateNs = 0L
    var videoPollDeferrals = 0
    var loadTier = 0
    var rendered = false
    fun frame(durationNs: Long) = work.record(durationNs)

    val deadline
        get() = start + 1000L

    private var cpu = Process.getElapsedCpuTime()
    private var gc = gcTotal()
    private var draws = 0
    private var encodes = 0
    private var writes = 0
    private var drawNs = 0L
    private var convertNs = 0L
    private var encodeNs = 0L
    private var writeNs = 0L
    private var maxWriteNs = 0L
    var previews = 0
    var pings = 0
    private var restarts = 0
    private var patches = 0
    var partial = 0

    var skipped = 0
    private var candidates = 0
    private var encoded = 0

    fun restart(patch: Boolean, considered: Int, changed: Int) {
        candidates += considered
        encoded += changed
        restarts++
        if (patch) patches++
    }

    private fun gcTotal() = Debug.getRuntimeStat("art.gc.gc-count")?.toIntOrNull() ?: 0

    fun draw(nanos: Long) {
        rendered = true
        draws++
        drawNs += nanos
    }

    fun reusedJpeg(convert: Long) {
        reusedJpegs++
        convertNs += convert
    }

    fun encode(convert: Long, encode: Long) {
        rendered = true
        encodes++
        convertNs += convert
        encodeNs += encode
    }

    // Merge the encoder worker's private counters without counting a compositor draw.
    fun collectEncoding(source: Performance) {
        encodes += source.encodes
        reusedJpegs += source.reusedJpegs
        source.reusedJpegs = 0
        convertNs += source.convertNs
        encodeNs += source.encodeNs
        source.encodes = 0
        source.convertNs = 0
        source.encodeNs = 0
    }

    fun write(nanos: Long, success: Boolean) {
        // An unsuccessful write can be the longest stall. Only successes contribute to fps.
        attempts++
        writeTimes.record(nanos)
        if (success) writes++
        writeNs += nanos
        maxWriteNs = maxOf(maxWriteNs, nanos)
    }

    fun sample(now: Long): RenderStats {
        val nextCpu = Process.getElapsedCpuTime()
        val nextGc = gcTotal()
        val perSecond = 1000f / (now - start).coerceAtLeast(1)
        val result =
            RenderStats(
                (nextCpu - cpu) * perSecond / 10f,
                inputs.getAndSet(0) * perSecond,
                draws * perSecond,
                writes * perSecond,
                previews * perSecond,
                (nextGc - gc).coerceAtLeast(0),
                drawNs / 1e6f / draws.coerceAtLeast(1),
                convertNs / 1e6f / (encodes + reusedJpegs).coerceAtLeast(1),
                encodeNs / 1e6f / encodes.coerceAtLeast(1),
                writeNs / 1e6f / attempts.coerceAtLeast(1),
                maxWriteNs / 1e6f,
                pings,
                restarts,
                patches,
                partial,
                candidates,
                encoded,
                skipped,
                windowMs = now - start,
                encodes = encodes,
                encodeFps = encodes * perSecond,
                drawDrops = drawDrops,
                borrowedFrames = borrowedFrames,
                canvasCopies = canvasCopies,
                reusedJpegs = reusedJpegs,
                overlayRebuilds = overlayRebuilds,
                overlayPatches = overlayPatches,
                overlayReuses = overlayReuses,
                overlayUpdateMs = overlayUpdateNs / 1e6f / (overlayRebuilds + overlayPatches).coerceAtLeast(1),
                videoPollDeferrals = videoPollDeferrals,
                frameP95Ms = work.p95(),
                writeP95Ms = writeTimes.p95(),
                framePeakMs = work.peak,
                previewPeakMs = previewPeakNs / 1_000_000L,
                heapMiB = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1_048_576 },
                retries = retries,
                encodeFailures = encodeFailures,
                replaced = replaced,
                loadTier = loadTier,
                preEncodedFrames = preEncodedFrames,
                preEncodeOverwrites = preEncodeOverwrites,
            )
        cpu = nextCpu
        gc = nextGc
        start = now
        work.clear()
        writeTimes.clear()
        attempts = 0
        previewPeakNs = 0L
        retries = 0
        encodeFailures = 0
        replaced = 0
        drawDrops = 0
        borrowedFrames = 0
        canvasCopies = 0
        reusedJpegs = 0
        preEncodedFrames = 0
        preEncodeOverwrites = 0
        overlayRebuilds = 0
        overlayPatches = 0
        overlayReuses = 0
        overlayUpdateNs = 0L
        videoPollDeferrals = 0
        draws = 0
        encodes = 0
        writes = 0
        previews = 0
        pings = 0
        restarts = 0
        patches = 0
        partial = 0
        candidates = 0
        encoded = 0
        skipped = 0
        drawNs = 0
        convertNs = 0
        encodeNs = 0
        writeNs = 0
        maxWriteNs = 0
        return result
    }
}
