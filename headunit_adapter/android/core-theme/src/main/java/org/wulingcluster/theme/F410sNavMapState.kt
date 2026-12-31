package org.wulingcluster.theme

import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 0-Hook 实时地图共享状态池（由 `app` 层 `NoHookNavMapTracker` 更新，供 `F410sNavMapArtwork` 读取）。
 */
object F410sNavMapState {
    const val MODE_HEADING_UP = 0
    const val MODE_NORTH_UP = 1
    const val MODE_OVERVIEW = 2

    const val FIX_STALE_MS = 15_000L

    class Fix(
        val valid: Boolean,
        val gcjLat: Double,
        val gcjLon: Double,
        val speedMps: Float,
        val smoothedSpeedMps: Float,
        val hasMovingSpeed: Boolean,
        val bearingDeg: Float,
        val hasBearing: Boolean,
        val providerLabel: String,
        val fixElapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        fun isFresh(nowElapsedMs: Long = SystemClock.elapsedRealtime(), maxAgeMs: Long = FIX_STALE_MS): Boolean =
            valid && fixElapsedMs > 0L && (nowElapsedMs - fixElapsedMs) in 0L..maxAgeMs
    }

    private val seq = AtomicLong(0L)

    @Volatile var version: Long = 0L
        private set
    @Volatile var route: F410sGlobalRouteData.RouteSnapshot? = null
        private set
    @Volatile var fix: Fix? = null
        private set
    @Volatile var mode: Int = MODE_HEADING_UP
        private set
    @Volatile var tileCacheDir: File? = null
    @Volatile var onInvalidate: (() -> Unit)? = null
    @Volatile var onRelease: (() -> Unit)? = null

    fun updateRoute(next: F410sGlobalRouteData.RouteSnapshot?) {
        route = next
        notifyChanged()
    }

    fun updateFix(next: Fix) {
        fix = next
        notifyChanged()
    }

    fun setMode(nextMode: Int) {
        val clamped = nextMode.coerceIn(MODE_HEADING_UP, MODE_OVERVIEW)
        if (mode != clamped) {
            mode = clamped
            notifyChanged()
        }
    }

    fun releaseResources() {
        onRelease?.invoke()
    }

    fun clear() {
        route = null
        fix = null
        onRelease?.invoke()
        notifyChanged()
    }

    fun notifyChanged() {
        version = seq.incrementAndGet()
        onInvalidate?.invoke()
    }
}
