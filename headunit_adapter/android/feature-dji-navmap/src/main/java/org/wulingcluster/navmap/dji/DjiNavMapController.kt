package org.wulingcluster.navmap.dji

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.theme.NavMapFix
import org.wulingcluster.theme.NavMapOverlayHub
import org.wulingcluster.theme.NavMapProjection
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 大疆/卓驭 NOHD 透明叠加地图独立控制器（完全隔离在 `:feature-dji-navmap` 内）：
 * - 不做车型硬编码，按车机是否安装且启用 `com.dji.autoivi` 判定支持状态；
 * - 两段式懒激活：
 *   1. 仅当 `com.dji.autoivi` 可用、当前主题含 `NAV_MAP`、主导航处于非第三方高德导航态时，才在后台单线程轮询路线文件；
 *   2. 仅当实际解析出有效路线后，才请求定位权限、启动 `LocationManager` 与可选在线瓦片提供者；
 * - 单向数据流：绝不向主导航状态机反向注入 `GuideUpdate`/`CameraUpdate`；
 * - 统一 `stateLock` 保护全部启停与关闭路径，杜绝孤儿监听、重复刷新和 `RejectedExecutionException`。
 */
class DjiNavMapController(
    context: Context,
    private val onOverlayChanged: () -> Unit,
    private val onPermissionNeededChanged: (Boolean) -> Unit = {},
    private val onLog: (level: String, message: String) -> Unit = { _, _ -> },
    initialOnlineTilesEnabled: Boolean = true,
) : LocationListener {
    private val appContext = context.applicationContext
    private val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val pkgAvailability = DjiNavMapEligibility.androidPackageAvailability(appContext)
    private val routeReader = DjiGlobalRouteParser.RouteFileReader()
    private val tileCacheDir = File(appContext.cacheDir, "nav_map_tiles")

    private val stateLock = Any()
    private val locLock = Any()
    private val pollInFlight = AtomicBoolean(false)

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var routeExecutor: java.util.concurrent.ExecutorService? = null
    private var tileProvider: AmapKeyedTileProvider? = null

    private var closed = false
    private var bridgeRunning = false
    private var themeUsesNavMap = false
    private var navAllowsRoute = false
    private var pollingActive = false
    private var locationListening = false
    private var djiAppAvailable: Boolean? = null
    private var onlineTilesEnabled = initialOnlineTilesEnabled
    private var lastPermissionNeeded = false
    private var lastFixWasFresh = false
    private var loggedMissingPerm = false
    private var lastReadError = ""

    // 定位平滑与去重状态（均由 locLock 保护，退出导航时全部复位）
    private var hasPrevCoord = false
    private var prevLat = 0.0
    private var prevLon = 0.0
    private var bearingDeg = 0f
    private var hasBearing = false
    private var lastGpsLocTimeMs = 0L
    private var lastPassiveLocTimeMs = 0L
    private var lastAcceptedElapsedMs = 0L
    private var lastAcceptedAccuracyM = Float.MAX_VALUE

    private val pollTick = object : Runnable {
        override fun run() {
            val handler = synchronized(stateLock) {
                if (closed || !pollingActive) return
                scheduleRoutePollLocked(forceReset = false)
                workerHandler
            } ?: return
            val fix = NavMapOverlayHub.fix
            val nowFresh = fix != null && fix.isFresh(SystemClock.elapsedRealtime())
            if (lastFixWasFresh && !nowFresh) {
                lastFixWasFresh = false
                NavMapOverlayHub.updateFix(null)
            }
            handler.postDelayed(this, ROUTE_POLL_MS)
        }
    }

    /** 检查当前车机是否安装了已启用的 `com.dji.autoivi`（刷新缓存）。 */
    fun refreshAppAvailability(): Boolean {
        val available = DjiNavMapEligibility.isDjiAppAvailable(pkgAvailability)
        synchronized(stateLock) { djiAppAvailable = available }
        return available
    }

    fun isSupported(): Boolean {
        synchronized(stateLock) { djiAppAvailable }?.let { return it }
        return refreshAppAvailability()
    }

    fun hasLocationPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            appContext.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun setOnlineTilesEnabled(enabled: Boolean) {
        val provider: AmapKeyedTileProvider?
        synchronized(stateLock) {
            if (onlineTilesEnabled == enabled) return
            onlineTilesEnabled = enabled
            provider = tileProvider
            if (!enabled) {
                NavMapOverlayHub.setTileLookup(null)
                tileProvider = null
            } else if (pollingActive && NavMapOverlayHub.route != null) {
                ensureTileProviderLocked()
            }
        }
        if (!enabled) {
            provider?.shutdown()
        }
    }

    fun setThemeUsesNavMap(uses: Boolean) {
        val available = if (uses) refreshAppAvailability() else isSupported()
        synchronized(stateLock) {
            if (closed) return
            themeUsesNavMap = uses
            djiAppAvailable = available
            reconcileLocked()
        }
    }

    fun setBridgeRunning(running: Boolean) {
        synchronized(stateLock) {
            if (closed) return
            bridgeRunning = running
            if (!running) navAllowsRoute = false
            reconcileLocked()
        }
    }

    fun onNavSnapshot(snapshot: ClusterNavSnapshot) {
        val allowed = DjiNavMapEligibility.shouldConsumeRouteForSnapshot(snapshot)
        synchronized(stateLock) {
            if (closed) return
            if (navAllowsRoute == allowed) return
            navAllowsRoute = allowed
            reconcileLocked()
        }
    }

    fun onLocationPermissionResult() {
        val granted = hasLocationPermission()
        synchronized(stateLock) {
            if (closed) return
            if (granted) {
                loggedMissingPerm = false
                if (pollingActive && NavMapOverlayHub.route != null) {
                    ensureLocationUpdatesLocked()
                }
            }
            updatePermissionNeededLocked()
        }
    }

    fun release() {
        val oldThread: HandlerThread?
        val oldExec: java.util.concurrent.ExecutorService?
        val oldTiles: AmapKeyedTileProvider?
        synchronized(stateLock) {
            if (closed) return
            closed = true
            pollingActive = false
            bridgeRunning = false
            navAllowsRoute = false
            workerHandler?.removeCallbacks(pollTick)
            stopLocationUpdatesLocked()
            oldThread = workerThread
            workerThread = null
            workerHandler = null
            oldExec = routeExecutor
            routeExecutor = null
            oldTiles = tileProvider
            tileProvider = null
            NavMapOverlayHub.onInvalidate = null
            NavMapOverlayHub.clear()
            resetLocationState()
            lastFixWasFresh = false
            emitPermissionNeededLocked(false)
        }
        oldTiles?.shutdown()
        oldExec?.shutdownNow()
        oldThread?.quitSafely()
    }

    fun statusSummary(): String = synchronized(stateLock) {
        val supported = djiAppAvailable ?: false
        val hasRoute = NavMapOverlayHub.route != null
        val freshFix = NavMapOverlayHub.fix?.isFresh(SystemClock.elapsedRealtime()) == true
        "djiNavMap(supported=$supported,theme=$themeUsesNavMap,polling=$pollingActive," +
            "route=$hasRoute,fix=$freshFix,perm=${hasLocationPermission()},tiles=$onlineTilesEnabled" +
            (if (lastReadError.isNotEmpty()) ",err=$lastReadError" else "") + ")"
    }

    private fun reconcileLocked() {
        val shouldPoll = !closed && bridgeRunning && themeUsesNavMap && navAllowsRoute && (djiAppAvailable == true)
        if (shouldPoll && !pollingActive) {
            startPollingLocked()
        } else if (!shouldPoll && pollingActive) {
            stopPollingLocked()
        } else {
            updatePermissionNeededLocked()
        }
    }

    private fun startPollingLocked() {
        pollingActive = true
        lastReadError = ""
        if (workerThread == null) {
            val t = HandlerThread("wc_navmap_ctrl").apply { start() }
            workerThread = t
            workerHandler = Handler(t.looper)
        }
        if (routeExecutor == null) {
            routeExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "wc_navmap_route").apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY - 1
                }
            }
        }
        NavMapOverlayHub.onInvalidate = onOverlayChanged
        scheduleRoutePollLocked(forceReset = true)
        workerHandler?.removeCallbacks(pollTick)
        workerHandler?.postDelayed(pollTick, ROUTE_POLL_MS)
        updatePermissionNeededLocked()
    }

    private fun stopPollingLocked() {
        pollingActive = false
        workerHandler?.removeCallbacks(pollTick)
        stopLocationUpdatesLocked()
        resetLocationState()
        lastFixWasFresh = false
        lastReadError = ""
        val oldTiles = tileProvider
        tileProvider = null
        NavMapOverlayHub.clear()
        oldTiles?.shutdown()
        submitRouteTaskLocked { routeReader.reset() }
        updatePermissionNeededLocked()
    }

    private fun submitRouteTaskLocked(task: () -> Unit): Boolean {
        val exec = routeExecutor ?: return false
        if (closed) return false
        return try {
            exec.execute(task)
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun scheduleRoutePollLocked(forceReset: Boolean) {
        if (closed || !pollingActive) return
        if (!forceReset && !pollInFlight.compareAndSet(false, true)) return
        if (forceReset) pollInFlight.set(true)
        val ok = submitRouteTaskLocked {
            try {
                val active = synchronized(stateLock) { !closed && pollingActive }
                if (!active) return@submitRouteTaskLocked
                if (forceReset) routeReader.reset()
                val res = routeReader.poll(System.currentTimeMillis())
                onRoutePollResult(res, forceReset)
            } finally {
                pollInFlight.set(false)
            }
        }
        if (!ok) {
            pollInFlight.set(false)
        }
    }

    private fun onRoutePollResult(res: DjiGlobalRouteParser.PollResult, forceReset: Boolean) {
        var oldTiles: AmapKeyedTileProvider? = null
        synchronized(stateLock) {
            if (closed || !pollingActive) return
            when (res.status) {
                DjiGlobalRouteParser.PollStatus.UNREADABLE,
                DjiGlobalRouteParser.PollStatus.INVALID -> {
                    if (res.detail.isNotEmpty() && res.detail != lastReadError) {
                        lastReadError = res.detail
                        onLog("warn", "大疆版地图导航：${res.detail}")
                    }
                    return
                }
                else -> lastReadError = ""
            }
            if (forceReset || res.status == DjiGlobalRouteParser.PollStatus.UPDATED) {
                val nextRoute = res.route
                if (nextRoute != null) {
                    // 第二段懒激活：实际解析出有效路线后，才开启瓦片提供者、定位监听与权限请求
                    if (onlineTilesEnabled) ensureTileProviderLocked()
                    ensureLocationUpdatesLocked()
                } else {
                    stopLocationUpdatesLocked()
                    resetLocationState()
                    lastFixWasFresh = false
                    oldTiles = tileProvider
                    tileProvider = null
                    NavMapOverlayHub.setTileLookup(null)
                }
                NavMapOverlayHub.updateRoute(nextRoute)
                updatePermissionNeededLocked()
            } else if (NavMapOverlayHub.route != null && !locationListening && hasLocationPermission()) {
                ensureLocationUpdatesLocked()
            }
        }
        oldTiles?.shutdown()
    }

    private fun ensureTileProviderLocked() {
        if (!onlineTilesEnabled || closed || tileProvider != null) return
        val provider = AmapKeyedTileProvider(
            cacheDir = tileCacheDir,
            onTileLoaded = { NavMapOverlayHub.notifyChanged() },
            initialOnlineEnabled = true,
        )
        tileProvider = provider
        NavMapOverlayHub.setTileLookup(provider)
    }

    private fun ensureLocationUpdatesLocked() {
        if (locationListening || closed || !pollingActive) return
        val manager = lm ?: return
        val looper = workerHandler?.looper ?: return
        if (!hasLocationPermission()) {
            if (!loggedMissingPerm) {
                loggedMissingPerm = true
                onLog("warn", "大疆版地图导航未授予定位权限，当前以路线概览模式显示")
            }
            return
        }
        val seed = readLastKnownLocation(manager, LocationManager.GPS_PROVIDER)
            ?: readLastKnownLocation(manager, LocationManager.PASSIVE_PROVIDER)
        if (seed != null && isUsable(seed)) acceptLocation(seed, isSeed = true)

        var registeredAny = false
        if (requestUpdatesSafely(manager, LocationManager.PASSIVE_PROVIDER, 500L, looper)) {
            registeredAny = true
        }
        if (requestUpdatesSafely(manager, LocationManager.GPS_PROVIDER, 1000L, looper)) {
            registeredAny = true
        }
        locationListening = registeredAny
        if (registeredAny) {
            onLog("info", "大疆版地图导航定位已按需启动（seeded=${NavMapOverlayHub.fix != null}）")
        } else {
            onLog("warn", "大疆版地图导航定位注册失败，等待下次路线轮询重试")
        }
    }

    private fun readLastKnownLocation(manager: LocationManager, provider: String): Location? = try {
        manager.getLastKnownLocation(provider)
    } catch (_: SecurityException) {
        null
    } catch (_: Throwable) {
        null
    }

    private fun requestUpdatesSafely(
        manager: LocationManager,
        provider: String,
        minTimeMs: Long,
        looper: android.os.Looper,
    ): Boolean = try {
        manager.requestLocationUpdates(provider, minTimeMs, 0f, this, looper)
        true
    } catch (_: SecurityException) {
        false
    } catch (_: Throwable) {
        false
    }

    private fun stopLocationUpdatesLocked() {
        if (!locationListening) return
        locationListening = false
        val manager = lm ?: return
        runCatching { manager.removeUpdates(this) }
    }

    private fun updatePermissionNeededLocked() {
        // 仅当 com.dji.autoivi 可用、主题含 NAV_MAP、处于导航态且已加载到有效路线，仍缺少定位权限时才请求授权
        val needed = !closed && pollingActive && NavMapOverlayHub.route != null && !hasLocationPermission()
        emitPermissionNeededLocked(needed)
    }

    private fun emitPermissionNeededLocked(needed: Boolean) {
        if (lastPermissionNeeded != needed) {
            lastPermissionNeeded = needed
            onPermissionNeededChanged(needed)
        }
    }

    private fun resetLocationState() {
        synchronized(locLock) {
            hasPrevCoord = false
            prevLat = 0.0
            prevLon = 0.0
            bearingDeg = 0f
            hasBearing = false
            lastGpsLocTimeMs = 0L
            lastPassiveLocTimeMs = 0L
            lastAcceptedElapsedMs = 0L
            lastAcceptedAccuracyM = Float.MAX_VALUE
        }
    }

    override fun onLocationChanged(location: Location) {
        val active = synchronized(stateLock) { !closed && pollingActive }
        if (!active || !isUsable(location)) return
        acceptLocation(location, isSeed = false)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun isUsable(loc: Location): Boolean {
        val lat = loc.latitude
        val lon = loc.longitude
        if (lat.isNaN() || lon.isNaN()) return false
        if (abs(lat) < 0.1 && abs(lon) < 0.1) return false
        return lat in -90.0..90.0 && lon in -180.0..180.0
    }

    private fun acceptLocation(loc: Location, isSeed: Boolean) {
        val elapsedNow = SystemClock.elapsedRealtime()
        val locElapsedMs = if (loc.elapsedRealtimeNanos > 0L) {
            (loc.elapsedRealtimeNanos / 1_000_000L).coerceAtMost(elapsedNow)
        } else {
            elapsedNow
        }
        val ageMs = elapsedNow - locElapsedMs
        if (ageMs < 0L || ageMs > NavMapOverlayHub.FIX_STALE_MS) return

        val locTime = loc.time
        val isGps = loc.provider == LocationManager.GPS_PROVIDER
        val acc = if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
        val gcj = NavMapProjection.wgs84ToGcj02(loc.latitude, loc.longitude)
        val gLat = gcj[0]
        val gLon = gcj[1]
        val spd = if (loc.hasSpeed()) loc.speed.coerceAtLeast(0f) else 0f
        val hasBrg = loc.hasBearing()
        val rawBrg = if (hasBrg) NavMapProjection.normalizeBearing(loc.bearing.toDouble()).toFloat() else 0f

        val fix = synchronized(locLock) {
            // GPS 与 PASSIVE 分开按时间去重，避免低精度网络被动点抢先占位挤掉同刻 GPS
            if (!isSeed && locTime > 0L) {
                if (isGps) {
                    if (locTime <= lastGpsLocTimeMs) return
                } else {
                    if (locTime <= lastPassiveLocTimeMs || locTime <= lastGpsLocTimeMs) return
                }
            }
            if (!isSeed && acc > 45f && lastAcceptedAccuracyM <= 20f && (elapsedNow - lastAcceptedElapsedMs) < 8_000L) {
                return
            }

            var updatedBrg = false
            if (hasBrg && (spd >= 2.2f || !hasBearing)) {
                bearingDeg = if (hasBearing) smoothBearing(bearingDeg, rawBrg, 0.35f) else rawBrg
                hasBearing = true
                updatedBrg = true
            }
            if (!updatedBrg && hasPrevCoord) {
                val moved = NavMapProjection.approxDistM(prevLat, prevLon, gLat, gLon)
                if (moved >= 4.0) {
                    val course = NavMapProjection.bearingDeg(prevLat, prevLon, gLat, gLon).toFloat()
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
            if (locTime > 0L) {
                if (isGps) lastGpsLocTimeMs = locTime else lastPassiveLocTimeMs = locTime
            }
            lastAcceptedElapsedMs = elapsedNow
            lastAcceptedAccuracyM = acc
            NavMapFix(
                valid = true,
                gcjLat = gLat,
                gcjLon = gLon,
                speedMps = spd,
                bearingDeg = bearingDeg,
                hasBearing = hasBearing,
                fixElapsedMs = locElapsedMs,
            )
        }
        lastFixWasFresh = true
        // 仅通过 Hub 触发一次刷新，避免双重回调
        NavMapOverlayHub.updateFix(fix)
    }

    private fun smoothBearing(curDeg: Float, targetDeg: Float, alpha: Float): Float {
        val diff = NavMapProjection.bearingDiffDeg(curDeg, targetDeg)
        return NavMapProjection.normalizeBearing((curDeg + alpha * diff).toDouble()).toFloat()
    }

    companion object {
        private const val ROUTE_POLL_MS = 2000L
    }
}
