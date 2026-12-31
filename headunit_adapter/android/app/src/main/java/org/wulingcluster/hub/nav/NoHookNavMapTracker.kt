package org.wulingcluster.hub.nav

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.wulingcluster.theme.F410sGlobalRouteData
import org.wulingcluster.theme.F410sNavMapState
import java.io.File

/**
 * 零 Hook `LocationManager` + `NaviPlanningRoute.bin` 采集器：
 * 直接驱动 `F410sNavMapState`（供 `ClusterComponent.NAV_MAP` 渲染到 1280×480 小仪表）。
 * 完全不依赖 LSPosed / `F410SCruiseHud`。
 */
internal class NoHookNavMapTracker(
    private val context: Context,
    private val ioHandler: Handler,
    private val onChanged: () -> Unit = {},
    private val onLog: (level: String, message: String) -> Unit = { _, _ -> },
) : LocationListener {
    private val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val routeReader = F410sGlobalRouteData.Reader()

    @Volatile private var started = false
    @Volatile private var navigating = false
    private val lock = Any()
    private var hasPrevCoord = false
    private var prevLat = 0.0
    private var prevLon = 0.0
    private var smoothedSpeedMps = 0f
    private var hasMovingSpeed = false
    private var bearingDeg = 0f
    private var hasBearing = false
    private var lastAcceptedLocTimeMs = 0L
    private var lastAcceptedWallMs = 0L
    private var lastAcceptedAccuracyM = Float.MAX_VALUE

    private val routePollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            if (navigating) {
                val (snap, changed) = routeReader.poll(System.currentTimeMillis())
                if (changed) {
                    F410sNavMapState.updateRoute(snap)
                    onChanged()
                }
            }
            ioHandler.postDelayed(this, ROUTE_POLL_MS)
        }
    }

    /** 同步原厂导航状态：退出导航立即清除残留折线，开始导航立即重载路线文件。 */
    fun setNavigating(active: Boolean) {
        val prev = navigating
        navigating = active
        if (!active) {
            routeReader.reset()
            if (F410sNavMapState.route != null) {
                F410sNavMapState.updateRoute(null)
                onChanged()
            }
        } else if (!prev && started) {
            routeReader.reset()
            val (snap, _) = routeReader.poll(System.currentTimeMillis())
            F410sNavMapState.updateRoute(snap)
            onChanged()
        }
    }

    fun start() {
        if (started) return
        started = true
        F410sNavMapState.tileCacheDir = File(context.applicationContext.cacheDir, "nav_map_tiles")
        F410sNavMapState.onInvalidate = onChanged

        val manager = lm
        if (manager != null) {
            val seed = runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
                ?: runCatching { manager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
            if (seed != null && isUsable(seed)) acceptLocation(seed, true)

            var any = false
            runCatching {
                manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 500L, 0f, this, ioHandler.looper)
                any = true
            }
            runCatching {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, ioHandler.looper)
                any = true
            }
            onLog("info", "0-Hook 实时地图定位已启动（provider=$any, seeded=${F410sNavMapState.fix != null}）")
        }

        // 仅在导航激活态读取路线文件，避免启动时加载上次行程残留的 NaviPlanningRoute.bin。
        if (navigating) {
            val (snap, _) = routeReader.poll(System.currentTimeMillis())
            F410sNavMapState.updateRoute(snap)
        } else {
            routeReader.reset()
            F410sNavMapState.updateRoute(null)
        }
        onChanged()
        ioHandler.postDelayed(routePollRunnable, ROUTE_POLL_MS)
    }

    fun stop() {
        if (!started) return
        started = false
        ioHandler.removeCallbacks(routePollRunnable)
        F410sNavMapState.onInvalidate = null
        val manager = lm
        if (manager != null) {
            runCatching { manager.removeUpdates(this) }
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!started || !isUsable(location)) return
        acceptLocation(location, false)
        onChanged()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun isUsable(loc: Location): Boolean {
        val lat = loc.latitude
        val lon = loc.longitude
        if (lat.isNaN() || lon.isNaN()) return false
        if (kotlin.math.abs(lat) < 0.1 && kotlin.math.abs(lon) < 0.1) return false
        return lat in -90.0..90.0 && lon in -180.0..180.0
    }

    private fun acceptLocation(loc: Location, isSeed: Boolean) {
        val locTime = loc.time
        val wallNow = System.currentTimeMillis()
        val acc = if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
        val gcj = F410sGlobalRouteData.wgs84ToGcj02(loc.latitude, loc.longitude)
        val gLat = gcj[0]
        val gLon = gcj[1]
        val spd = if (loc.hasSpeed()) loc.speed.coerceAtLeast(0f) else 0f
        val hasBrg = loc.hasBearing()
        val rawBrg = if (hasBrg) F410sGlobalRouteData.normalizeBearing(loc.bearing.toDouble()).toFloat() else 0f
        val baseLabel = when (loc.provider) {
            LocationManager.GPS_PROVIDER -> "GPS"
            LocationManager.PASSIVE_PROVIDER -> "被动"
            else -> "定位"
        }
        val label = if (isSeed) "${baseLabel}缓存" else baseLabel

        val fix = synchronized(lock) {
            // 去重 GPS + PASSIVE 双回调同一时刻的定位帧
            if (!isSeed && locTime > 0L && locTime <= lastAcceptedLocTimeMs) {
                return
            }
            // 若近期已有高精度定位，拒绝 >45m 的低精度跳点
            if (!isSeed && acc > 45f && lastAcceptedAccuracyM <= 20f && (wallNow - lastAcceptedWallMs) < 8_000L) {
                return
            }
            var updatedBrg = false
            if (hasBrg && (spd >= 2.2f || !hasBearing)) {
                bearingDeg = if (hasBearing) smoothBearing(bearingDeg, rawBrg, 0.35f) else rawBrg
                hasBearing = true
                updatedBrg = true
            }
            if (!updatedBrg && hasPrevCoord) {
                val moved = F410sGlobalRouteData.approxDistM(prevLat, prevLon, gLat, gLon)
                if (moved >= 4.0) {
                    val course = F410sGlobalRouteData.bearingDeg(prevLat, prevLon, gLat, gLon).toFloat()
                    bearingDeg = if (hasBearing) smoothBearing(bearingDeg, course, 0.35f) else course
                    hasBearing = true
                    prevLat = gLat
                    prevLon = gLon
                }
            } else {
                prevLat = gLat
                prevLon = gLon
                hasPrevCoord = true
            }
            if (spd >= 1.5f) {
                smoothedSpeedMps = if (hasMovingSpeed) 0.7f * smoothedSpeedMps + 0.3f * spd else spd
                hasMovingSpeed = true
            }
            if (locTime > 0L) lastAcceptedLocTimeMs = locTime
            lastAcceptedWallMs = wallNow
            lastAcceptedAccuracyM = acc
            F410sNavMapState.Fix(
                valid = true,
                gcjLat = gLat,
                gcjLon = gLon,
                speedMps = spd,
                smoothedSpeedMps = smoothedSpeedMps,
                hasMovingSpeed = hasMovingSpeed,
                bearingDeg = bearingDeg,
                hasBearing = hasBearing,
                providerLabel = label,
            )
        }
        F410sNavMapState.updateFix(fix)
    }

    private fun smoothBearing(curDeg: Float, targetDeg: Float, alpha: Float): Float {
        var diff = targetDeg - curDeg
        while (diff > 180f) diff -= 360f
        while (diff < -180f) diff += 360f
        return F410sGlobalRouteData.normalizeBearing((curDeg + alpha * diff).toDouble()).toFloat()
    }

    companion object {
        private const val ROUTE_POLL_MS = 2000L
    }
}
