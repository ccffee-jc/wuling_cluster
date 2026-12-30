package org.wulingcluster.hub.music.online

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

enum class OnlineMusicPhase { IDLE, LOADING, READY, NOT_FOUND, ERROR }

/** UI status only: permission/source/provider and a short result; never contains credentials. */
data class OnlineMusicStatus(
    val permissionGranted: Boolean = false,
    val usingStandard: Boolean = false,
    val phase: OnlineMusicPhase = OnlineMusicPhase.IDLE,
    val provider: String = "",
    val message: String = "",
    val usingVendor: Boolean = false,
)

/**
 * Reads ordinary Android MediaSessions without requiring a vendor desktop or a shared signature.
 * Third-party, system local and Bluetooth sessions are handled alike; their lyrics/cover are
 * resolved online and cached. Results carry the track generation/key so a slow response for an
 * old song can never overwrite a new one.
 */
class OnlineMusicDataSource(
    context: Context,
    private val engine: OnlineLyricsEngine = OnlineLyricsEngine.production(context.applicationContext.cacheDir),
    private val onLog: (level: String, message: String) -> Unit = { _, _ -> },
) : L31MusicDataSource {
    private val appContext = context.applicationContext
    private val monitor = StandardMediaSessionMonitor(appContext, ::onStandardState, ::onStandardAccess)
    private val vendor = VendorMediaCenterClient(appContext) { state -> onVendorState(state) }
    private val _snapshotFlow = MutableStateFlow(L31MusicSnapshot())
    val snapshotFlow: StateFlow<L31MusicSnapshot> = _snapshotFlow.asStateFlow()
    private val _status = MutableStateFlow(OnlineMusicStatus())
    val status: StateFlow<OnlineMusicStatus> = _status.asStateFlow()

    @Volatile private var cached = L31MusicRenderState()
    @Volatile private var started = false
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private var io: ExecutorService? = null
    private var artIo: ExecutorService? = null
    private var sourceEpoch = 1L
    private var ownVersion = 0L
    private var trackRevision = 0L
    private var seq = 0L
    private var lyricsRevision = 0L
    private var coverRevision = 0L
    private var generation = 0L

    // The remaining fields are touched only on the worker handler thread.
    private var standardState: StandardMediaState? = null
    private var vendorState: VendorMediaState? = null
    private var accessGranted = false
    private var lastPublished: StandardMediaState? = null
    private var selectedKind = SelectedKind.NONE
    private var selectedKey = ""
    private var currentLyrics: List<L31LyricLine> = emptyList()
    private var currentCover: Bitmap? = null
    private var vendorCoverRequestKey = ""
    private var vendorCoverLoadedUrl = ""

    private enum class SelectedKind { NONE, STANDARD, VENDOR }

    override fun snapshotMusic(): L31MusicRenderState = cached

    override fun musicStateVersion(): Long = cached.stateVersion

    fun start() {
        if (started) return
        started = true
        sourceEpoch = SystemClock.elapsedRealtime().takeIf { it > 0L } ?: 1L
        selectedKind = SelectedKind.NONE
        selectedKey = ""
        standardState = null
        vendorState = null
        accessGranted = false
        lastPublished = null
        currentLyrics = emptyList()
        currentCover = null
        vendorCoverRequestKey = ""
        vendorCoverLoadedUrl = ""
        val thread = HandlerThread("ClusterOnlineMusic").apply { start() }
        worker = thread
        val h = Handler(thread.looper)
        handler = h
        io = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ClusterOnlineLyricsIO").apply { isDaemon = true }
        }
        artIo = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ClusterMusicArtworkIO").apply { isDaemon = true }
        }
        vendor.start()
        monitor.start()
        h.post { if (started) evaluateSelection() }
    }

    /** Refresh after listener connect/disconnect or an explicit user request. */
    fun refreshNow() {
        if (!started) return
        monitor.refreshNow()
        vendor.refreshNow()
        handler?.post {
            if (!started) return@post
            evaluateSelection()
        }
    }

    fun stop() {
        if (!started) return
        started = false
        monitor.stop()
        vendor.stop()
        handler?.removeCallbacksAndMessages(null)
        handler = null
        worker?.quitSafely()
        worker = null
        io?.shutdownNow()
        io = null
        artIo?.shutdownNow()
        artIo = null
        generation++
        // 已发布的封面可能仍被最后一帧或预览持有，交由 GC 释放。
        currentCover = null
        currentLyrics = emptyList()
        selectedKind = SelectedKind.NONE
        standardState = null
        vendorState = null
        vendorCoverRequestKey = ""
        vendorCoverLoadedUrl = ""
        cached = L31MusicRenderState(stateVersion = ++ownVersion)
        _snapshotFlow.value = cached.snapshot
        updateStatus(OnlineMusicStatus())
    }

    private fun ExecutorService.submitWhileActive(task: Runnable) {
        try {
            execute(task)
        } catch (e: RejectedExecutionException) {
            // 熄火可能恰好发生在工作线程取出执行器之后。
            if (!isShutdown) throw e
        }
    }

    private fun onStandardAccess(granted: Boolean) {
        handler?.post {
            if (!started) return@post
            accessGranted = granted
            if (!granted) standardState = null
            updateStatus(_status.value.copy(permissionGranted = granted))
            evaluateSelection()
        }
    }

    private fun onStandardState(state: StandardMediaState?) {
        handler?.post {
            if (!started) return@post
            standardState = state.takeIf { accessGranted }
            evaluateSelection()
        }
    }

    private fun onVendorState(state: VendorMediaState?) {
        handler?.post {
            if (!started) return@post
            vendorState = state
            evaluateSelection()
        }
    }

    private fun vendorKey(v: VendorMediaState): String =
        "${v.source}|${TrackMatcher.normalize(v.title)}|${TrackMatcher.normalize(v.artist)}|${v.album}|${v.durationMs}|${v.mediaId}"

    private fun vendorToState(v: VendorMediaState): StandardMediaState {
        val rawSpeed = v.playbackSpeed
        val safeSpeed = if (rawSpeed.isFinite() && rawSpeed > 0f) rawSpeed.coerceIn(0.25f, 3f) else 1f
        return StandardMediaState(
            packageName = "org.wulingcluster.vendor.${v.source.ifBlank { "builtin" }.lowercase()}",
            title = v.title,
            artist = v.artist,
            album = v.album,
            durationMs = v.durationMs.coerceAtLeast(0L),
            mediaId = v.mediaId,
            playbackState = when (v.playbackState) {
                L31MusicSnapshot.PLAYBACK_PLAYING -> L31MusicSnapshot.PLAYBACK_PLAYING
                L31MusicSnapshot.PLAYBACK_PAUSED -> L31MusicSnapshot.PLAYBACK_PAUSED
                else -> L31MusicSnapshot.PLAYBACK_STOPPED
            },
            positionMs = v.positionMs.coerceAtLeast(0L),
            playbackSpeed = safeSpeed,
            capturedElapsedMs = v.positionCapturedElapsedMs,
        )
    }

    private fun evaluateSelection() {
        val s = standardState.takeIf { accessGranted }
        val v = vendorState?.takeIf { preferVendor(s, it) }
        val active = v?.let(::vendorToState) ?: s ?: return publishIdle()
        val kind = if (v != null) SelectedKind.VENDOR else SelectedKind.STANDARD
        val key = when {
            selectedKind == kind && lastPublished?.sameMetadata(active) == true -> selectedKey
            v != null -> vendorKey(v)
            else -> standardKey(active)
        }
        if (selectedKind != kind || selectedKey != key) {
            adoptActive(active, key, kind)
            return
        }
        publishActive(active, sameTrack = true)
        if (v != null) {
            if (v.coverUrl != vendorCoverLoadedUrl && v.coverUrl.isNotBlank()) {
                requestVendorArtwork(v.coverUrl, key, generation)
            } else vendorCoverRequestKey = ""
            if (_status.value.phase == OnlineMusicPhase.NOT_FOUND && v.lyricLine.isNotBlank()) {
                updateStatus(activeStatus(OnlineMusicPhase.READY, "原厂歌词"))
            }
        }
    }

    private fun standardKey(s: StandardMediaState): String {
        val identity = if (s.mediaId.isNotBlank()) s.mediaId else "${s.album}|${s.durationMs}"
        return "${s.packageName}|${TrackMatcher.normalize(s.title)}|${TrackMatcher.normalize(s.artist)}|$identity"
    }

    private fun publishIdle() {
        if (selectedKind == SelectedKind.NONE && !cached.snapshot.hasTrack) return
        if (selectedKind != SelectedKind.NONE) {
            generation++
            retireCurrentCover()
            currentLyrics = emptyList()
            lyricsRevision = 0L
            coverRevision = 0L
            vendorCoverRequestKey = ""
            vendorCoverLoadedUrl = ""
        }
        selectedKind = SelectedKind.NONE
        selectedKey = ""
        ownVersion++
        val idle = L31MusicRenderState(snapshot = L31MusicSnapshot(hasTrack = false), stateVersion = ownVersion)
        cached = idle
        _snapshotFlow.value = idle.snapshot
        updateStatus(OnlineMusicStatus(
            permissionGranted = accessGranted,
            phase = OnlineMusicPhase.IDLE,
        ))
    }

    private fun adoptActive(s: StandardMediaState, key: String, kind: SelectedKind) {
        generation++
        retireCurrentCover()
        lyricsRevision = 0L
        coverRevision = 0L
        vendorCoverRequestKey = ""
        vendorCoverLoadedUrl = ""
        currentLyrics = emptyList()
        selectedKind = kind
        selectedKey = key
        trackRevision++
        seq = 0L
        updateStatus(activeStatus(OnlineMusicPhase.LOADING))
        publishActive(s, sameTrack = false)
        val myGeneration = generation
        if (kind == SelectedKind.VENDOR) {
            val coverUrl = vendorState?.takeIf { it.isActive }?.coverUrl.orEmpty()
            if (coverUrl.isNotBlank()) requestVendorArtwork(coverUrl, key, myGeneration)
        }
        val track = ObservedTrack(
            title = s.title,
            artist = s.artist,
            album = s.album,
            durationMs = s.durationMs,
            mediaId = s.mediaId,
            sourcePackage = s.packageName,
        )
        val executor = io ?: return
        onLog("info", "音乐：开始匹配歌词 ${s.sourcePackageLabel()} ${s.title} / ${s.artist} / ${s.album} / ${s.durationMs}ms / ${s.mediaId}")
        executor.submitWhileActive {
            val outcome = engine.lookup(track)
            handler?.post {
                if (!started || generation != myGeneration || selectedKind == SelectedKind.NONE ||
                    selectedKey != key) return@post
                applyLookupOutcome(outcome, myGeneration)
            }
        }
    }

    /**
     * The built-in media centre exposes its own album-art URL (QQ Music uses y.gtimg.cn).
     * Load that artwork independently of lyric lookup so a lyric miss, slow search or offline
     * lyric provider never leaves the card without the source's official cover.
     */
    private fun requestVendorArtwork(coverUrl: String, key: String, forGeneration: Long) {
        if (coverUrl.isBlank() || selectedKind != SelectedKind.VENDOR) return
        val requestKey = "$forGeneration|$key|$coverUrl"
        if (requestKey == vendorCoverRequestKey) return
        vendorCoverRequestKey = requestKey
        val executor = artIo ?: return
        executor.submitWhileActive {
            val bytes = engine.fetchArtwork(coverUrl)
            handler?.post {
                if (!started || generation != forGeneration || selectedKind != SelectedKind.VENDOR ||
                    selectedKey != key || vendorCoverRequestKey != requestKey ||
                    vendorState?.coverUrl != coverUrl) return@post
                val bitmap = decodeCover(bytes) ?: return@post
                val v = vendorState?.takeIf { it.isActive } ?: run {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    return@post
                }
                retireCurrentCover()
                currentCover = bitmap
                vendorCoverLoadedUrl = coverUrl
                coverRevision++
                publishActive(vendorToState(v), sameTrack = true)
                onLog("ok", "音乐：已加载原厂专辑图")
            }
        }
    }

    private fun publishActive(s: StandardMediaState, sameTrack: Boolean) {
        val vendorLine = if (selectedKind == SelectedKind.VENDOR && currentLyrics.isEmpty())
            vendorState?.lyricLine.orEmpty().trim() else ""
        val previousLine = if (sameTrack && currentLyrics.isEmpty()) cached.lyrics.singleOrNull()?.text.orEmpty() else ""
        if (vendorLine != previousLine) {
            lyricsRevision++
        }
        if (sameTrack && !shouldPublishMusic(lastPublished, s, cached.snapshot, lyricsRevision, coverRevision)) return
        lastPublished = s
        seq++
        ownVersion++
        val snapshot = L31MusicSnapshot(
            sourceEpoch = sourceEpoch,
            trackRevision = trackRevision,
            seq = seq,
            sourcePkg = s.packageName,
            title = s.title,
            artist = s.artist,
            playbackState = s.playbackState,
            positionMs = s.positionMs,
            durationMs = s.durationMs,
            playbackSpeed = s.playbackSpeed,
            positionCapturedElapsedMs = s.capturedElapsedMs,
            coverRevision = coverRevision,
            lyricsRevision = lyricsRevision,
            hasTrack = true,
            bridgeAvailable = true,
            unavailableReason = "",
        )
        val fallbackLyrics = if (currentLyrics.isEmpty() && vendorLine.isNotEmpty()) listOf(L31LyricLine(0L, vendorLine)) else emptyList()
        val render = L31MusicRenderState(
            snapshot = snapshot,
            lyrics = currentLyrics.ifEmpty { fallbackLyrics },
            coverBitmap = currentCover,
            coverRevision = coverRevision,
            stateVersion = ownVersion,
        )
        cached = render
        _snapshotFlow.value = snapshot
    }

    private fun applyLookupOutcome(outcome: LyricsLookupOutcome, myGeneration: Long) {
        if (generation != myGeneration) return
        val s = if (selectedKind == SelectedKind.VENDOR) vendorState?.takeIf { it.isActive }?.let { vendorToState(it) } else standardState
        s ?: return
        when (outcome) {
            is LyricsLookupOutcome.Found -> {
                val result = outcome.result
                currentLyrics = result.lines.map { L31LyricLine(it.timeMs, it.text) }.take(240)
                lyricsRevision++
                val newCover = decodeCover(result.coverBytes)
                if (newCover != null) {
                    val officialApplied = selectedKind == SelectedKind.VENDOR && vendorCoverLoadedUrl.isNotBlank()
                    if (officialApplied) {
                        // The source's own artwork is authoritative; online art only fills gaps.
                        if (!newCover.isRecycled) newCover.recycle()
                    } else {
                        retireCurrentCover()
                        currentCover = newCover
                        coverRevision++
                    }
                }
                publishActive(s, sameTrack = true)
                updateStatus(activeStatus(OnlineMusicPhase.READY, result.provider))
                onLog("ok", "音乐：${result.provider} 已匹配歌词“${result.matchedTitle}” ${currentLyrics.size} 行" +
                    if (outcome.fromCache) "（缓存）" else "")
            }
            LyricsLookupOutcome.NotFound -> {
                val hasVendorLine = selectedKind == SelectedKind.VENDOR && !vendorState?.lyricLine.isNullOrBlank()
                updateStatus(activeStatus(
                    phase = if (hasVendorLine) OnlineMusicPhase.READY else OnlineMusicPhase.NOT_FOUND,
                    provider = if (hasVendorLine) "原厂歌词" else "",
                    message = "未找到匹配歌词",
                ))
                onLog("info", "音乐：未找到匹配歌词 ${s.title}" + if (hasVendorLine) "，使用原厂当前歌词" else "")
            }
            is LyricsLookupOutcome.Failed -> {
                val detail = outcome.reasons.joinToString("；").take(120)
                updateStatus(activeStatus(
                    phase = OnlineMusicPhase.ERROR,
                    message = "歌词服务暂不可用",
                ))
                onLog("warn", "第三方音乐：在线歌词查询失败 $detail")
            }
        }
    }

    private fun activeStatus(
        phase: OnlineMusicPhase, provider: String = "", message: String = "",
    ) = OnlineMusicStatus(
        permissionGranted = accessGranted,
        usingStandard = selectedKind == SelectedKind.STANDARD,
        usingVendor = selectedKind == SelectedKind.VENDOR,
        phase = phase,
        provider = provider,
        message = message,
    )

    private fun updateStatus(status: OnlineMusicStatus) {
        if (_status.value != status) _status.value = status
    }

    private fun retireCurrentCover() {
        val old = currentCover ?: return
        currentCover = null
        val h = handler
        if (h == null) {
            if (!old.isRecycled) old.recycle()
            return
        }
        h.postDelayed({
            if (currentCover !== old && !old.isRecycled) old.recycle()
        }, COVER_RETIRE_DELAY_MS)
    }

    private fun decodeCover(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > MAX_COVER_SIDE * 2 || bounds.outHeight / sample > MAX_COVER_SIDE * 2) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 },
            ) ?: return null
            val largest = maxOf(decoded.width, decoded.height)
            if (largest <= MAX_COVER_SIDE) {
                decoded
            } else {
                val scale = MAX_COVER_SIDE.toFloat() / largest
                val scaled = Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== decoded) decoded.recycle()
                scaled
            }
        }.getOrNull()
    }

    private fun StandardMediaState.sourcePackageLabel(): String = packageName.substringAfterLast('.').take(24)

    companion object {
        private const val COVER_RETIRE_DELAY_MS = 3_000L
        private const val MAX_COVER_SIDE = 256
    }
}
