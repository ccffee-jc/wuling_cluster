package org.wulingcluster.hub.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.theme.F410sGlobalRouteData
import org.wulingcluster.theme.F410sNavMapState
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 纯 JVM 可测的 0-Hook 导航兜底决策与编码转换工具。 */
internal object NoHookNavMapFallbackLogic {
    const val MAX_OFF_ROUTE_M = 120.0
    const val MAX_CAMERA_DIST_M = 1500

    fun isLiveSourceFresh(lastLiveElapsedMs: Long, nowElapsedMs: Long, holdMs: Long): Boolean =
        lastLiveElapsedMs > 0L && holdMs > 0L && (nowElapsedMs - lastLiveElapsedMs) in 0L until holdMs

    fun isOffRoute(matched: Boolean, distToRouteM: Double, maxOffRouteM: Double = MAX_OFF_ROUTE_M): Boolean =
        !matched || distToRouteM > maxOffRouteM

    /**
     * 将 `NaviPlanningRoute.bin`（AutoNavi `BreakRuleCameraSubType`）映射为 AutoSDK `CameraType`：
     * - 具体细分类型同时通过 `breakRuleSubTypes` 原样透传给 `NavCameraNotice.resolve()` 展示精确文案；
     * - 未知/无效编号（`<= 0`）返回 `-1`，不猜测具体违法行为。
     */
    fun mapBreakRuleSubTypeToCameraType(subType: Int): Int = when (subType) {
        in Int.MIN_VALUE..0 -> -1
        6, 7, 8, 9 -> 0  // 限速/超速/低速/可变限速
        10 -> 2          // 闯红灯
        18 -> 6          // 非机动车道
        19 -> 4          // 公交车道
        20 -> 5          // 应急车道
        22 -> 10         // 流动测速
        25 -> 8          // 区间测速起点
        26 -> 9          // 区间测速终点
        27 -> 7          // 区间测速
        else -> 3        // 违章大类（细分由 breakRuleSubTypes 精确决定）
    }

    fun formatEtaText(remainSec: Int, nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        if (remainSec <= 0) return ""
        val calNow = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val calEta = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs + remainSec * 1000L }
        val hhmm = String.format(
            Locale.ROOT,
            "%02d:%02d",
            calEta.get(Calendar.HOUR_OF_DAY),
            calEta.get(Calendar.MINUTE),
        )
        val yearDiff = calEta.get(Calendar.YEAR) - calNow.get(Calendar.YEAR)
        val dayDiff = if (yearDiff > 0) 1 else calEta.get(Calendar.DAY_OF_YEAR) - calNow.get(Calendar.DAY_OF_YEAR)
        return if (dayDiff > 0) "次日$hhmm" else hhmm
    }
}

/**
 * 零 Hook `LocationManager` + `NaviPlanningRoute.bin` 采集器（大疆版地图导航）：
 * - 仅在当前激活主题包含 `NAV_MAP` 且处于导航态时启动定位监听，其他主题零定位开销；
 * - 启动前检查运行时定位权限，未授权时安全跳过并回调提示；
 * - 路线文件读取/解析全部在低优先级后台单线程执行，避免阻塞主线程或 IO 线程；
 * - 使用单调时钟 `elapsedRealtime()` 判定定位新鲜度（>15s 视为过期并通知界面移除过期车标）。
 */
internal class NoHookNavMapTracker(
    private val context: Context,
    private val ioHandler: Handler,
    private val onChanged: () -> Unit = {},
    private val onLog: (level: String, message: String) -> Unit = { _, _ -> },
    private val hasLiveGuide: () -> Boolean = { false },
    private val hasLiveCamera: () -> Boolean = { false },
    private val onNavEvent: (ParsedNavEvent) -> Unit = {},
) : LocationListener {
    private val appContext = context.applicationContext
    private val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val routeReader = F410sGlobalRouteData.Reader()
    private val routeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wc_navmap_route").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val routePollInFlight = AtomicBoolean(false)

    @Volatile private var started = false
    @Volatile private var navigating = false
    @Volatile private var locationListening = false
    @Volatile private var lastFixWasFresh = false
    @Volatile private var closed = false
    @Volatile private var loggedMissingPerm = false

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
    private var lastAcceptedElapsedMs = 0L
    private var lastAcceptedAccuracyM = Float.MAX_VALUE
    private var lastGuideSig = ""
    private var lastGuideEmitElapsedMs = 0L
    private var lastCameraSig = ""
    private var lastCameraActive = false
    private var lastCameraEmitElapsedMs = 0L
    @Volatile private var fallbackGuideActive = false

    private val routePollRunnable = object : Runnable {
        override fun run() {
            if (!started || closed) return
            if (navigating) {
                scheduleAsyncRoutePoll(forceReset = false)
                val fix = F410sNavMapState.fix
                val nowFresh = fix != null && fix.isFresh(SystemClock.elapsedRealtime())
                if (lastFixWasFresh && !nowFresh) {
                    lastFixWasFresh = false
                    resetFallbackState()
                    F410sNavMapState.notifyChanged()
                    onChanged()
                } else if (nowFresh) {
                    maybeEmitRouteFallback()
                }
            }
            ioHandler.postDelayed(this, ROUTE_POLL_MS)
        }
    }

    fun hasLocationPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            appContext.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 同步原厂导航状态：退出导航立即清线、停定位并释放瓦片内存；开始导航异步重载路线。 */
    fun setNavigating(active: Boolean) {
        val prev = navigating
        navigating = active
        if (!active) {
            stopLocationUpdates()
            resetFallbackState()
            routeExecutor.execute { routeReader.reset() }
            if (F410sNavMapState.route != null) {
                F410sNavMapState.updateRoute(null)
                onChanged()
            }
            F410sNavMapState.releaseResources()
        } else if (started && !closed) {
            ensureLocationUpdates()
            if (!prev) {
                scheduleAsyncRoutePoll(forceReset = true)
            }
        }
    }

    /** 运行时定位权限被授予后调用，立即补开监听。 */
    fun onPermissionGranted() {
        loggedMissingPerm = false
        if (started && navigating && !closed) {
            ensureLocationUpdates()
        }
    }

    fun start() {
        if (started || closed) return
        started = true
        F410sNavMapState.tileCacheDir = File(appContext.cacheDir, "nav_map_tiles")
        F410sNavMapState.onInvalidate = onChanged

        if (navigating) {
            ensureLocationUpdates()
            scheduleAsyncRoutePoll(forceReset = true)
        } else {
            routeExecutor.execute { routeReader.reset() }
            F410sNavMapState.updateRoute(null)
        }
        onChanged()
        ioHandler.postDelayed(routePollRunnable, ROUTE_POLL_MS)
    }

    fun stop() {
        if (!started && !locationListening) return
        started = false
        ioHandler.removeCallbacks(routePollRunnable)
        stopLocationUpdates()
        resetFallbackState()
        F410sNavMapState.onInvalidate = null
        F410sNavMapState.clear()
        if (!closed) {
            closed = true
            routeExecutor.shutdownNow()
        }
    }

    private fun ensureLocationUpdates() {
        if (locationListening || closed) return
        val manager = lm ?: return
        if (!hasLocationPermission()) {
            if (!loggedMissingPerm) {
                loggedMissingPerm = true
                onLog("warn", "大疆版地图导航未授予定位权限，暂不启动位置监听")
            }
            return
        }
        locationListening = true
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
        onLog("info", "大疆版地图导航定位已按需启动（provider=$any, seeded=${F410sNavMapState.fix != null}）")
    }

    private fun stopLocationUpdates() {
        if (!locationListening) return
        locationListening = false
        val manager = lm ?: return
        runCatching { manager.removeUpdates(this) }
    }

    private fun scheduleAsyncRoutePoll(forceReset: Boolean) {
        if (closed) return
        if (!forceReset && !routePollInFlight.compareAndSet(false, true)) return
        if (forceReset) routePollInFlight.set(true)
        routeExecutor.execute {
            try {
                if (closed || !started || !navigating) return@execute
                if (forceReset) routeReader.reset()
                val (snap, changed) = routeReader.poll(System.currentTimeMillis())
                if (closed || !started || !navigating) return@execute
                if (forceReset || changed) {
                    F410sNavMapState.updateRoute(snap)
                    maybeEmitRouteFallback()
                    onChanged()
                }
            } finally {
                routePollInFlight.set(false)
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!started || !navigating || closed || !isUsable(location)) return
        acceptLocation(location, false)
        maybeEmitRouteFallback()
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
        val elapsedNow = SystemClock.elapsedRealtime()
        // 缓存 seed 若本身已经超过新鲜度窗口，则直接丢弃，避免冷启动画出旧车位
        if (isSeed && locTime > 0L && (wallNow - locTime) > F410sNavMapState.FIX_STALE_MS) {
            return
        }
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
            else -> loc.provider ?: "定位"
        }
        val label = if (isSeed) "${baseLabel}缓存" else baseLabel

        val fix = synchronized(lock) {
            if (!isSeed && locTime > 0L && locTime <= lastAcceptedLocTimeMs) {
                return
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
            lastAcceptedElapsedMs = elapsedNow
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
                fixElapsedMs = elapsedNow,
            )
        }
        lastFixWasFresh = true
        F410sNavMapState.updateFix(fix)
    }

    private fun resetFallbackState() {
        synchronized(lock) {
            lastGuideSig = ""
            lastGuideEmitElapsedMs = 0L
            lastCameraSig = ""
            lastCameraActive = false
            lastCameraEmitElapsedMs = 0L
            fallbackGuideActive = false
        }
    }

    /**
     * 0-Hook 导航指引兜底：
     * 仅当近期未收到实时高德/HUD `GuideUpdate` 或 `CameraUpdate` 时，
     * 将 `NaviPlanningRoute.bin` 计算出的转向箭头、下一路口、段剩距、剩余里程、估算 ETA、限速与静态电子眼
     * 推入官方 `NAVIGATION` 状态机，确保无 Root/无 HUD 用户也能显示完整基础导航指引。
     */
    private fun maybeEmitRouteFallback() {
        if (!started || !navigating || closed) return
        val liveGuide = hasLiveGuide()
        val liveCamera = hasLiveCamera()
        if (liveGuide && fallbackGuideActive) {
            fallbackGuideActive = false
            onLog("info", "已检测到实时导航源，0-Hook 路线兜底让位")
        }
        if (liveGuide && liveCamera) return
        val route = F410sNavMapState.route ?: return
        val fix = F410sNavMapState.fix ?: return
        val elapsedNow = SystemClock.elapsedRealtime()
        if (!fix.isFresh(elapsedNow)) return

        val progress = F410sGlobalRouteData.computeProgress(
            route,
            fix.gcjLat,
            fix.gcjLon,
            fix.speedMps,
            fix.smoothedSpeedMps,
            fix.hasMovingSpeed,
            fix.bearingDeg,
            fix.hasBearing,
            -1,
        ) ?: return
        // 偏离路线超过 120m 时停止推送静态兜底，避免显示过期转向
        if (NoHookNavMapFallbackLogic.isOffRoute(progress.matched, progress.distToRouteM)) return

        val nowWallMs = System.currentTimeMillis()
        if (!liveGuide) {
            val sig = buildString {
                append(progress.stepIdx).append('|')
                append(progress.nextTurnIcon).append('|')
                append(progress.nextRoadName).append('|')
                append(progress.distToNextTurnM / 10).append('|')
                append(progress.remainingDistM / 50).append('|')
                append(progress.currentSpeedLimit).append('|')
                append(if (progress.arrived) 1 else 0)
            }
            val shouldEmit = synchronized(lock) {
                if (sig != lastGuideSig || (elapsedNow - lastGuideEmitElapsedMs) >= FALLBACK_EMIT_INTERVAL_MS) {
                    lastGuideSig = sig
                    lastGuideEmitElapsedMs = elapsedNow
                    true
                } else false
            }
            if (shouldEmit) {
                if (!fallbackGuideActive) {
                    fallbackGuideActive = true
                    onLog("info", "0-Hook 路线兜底已接管导航指引（source=NaviPlanningRoute.bin）")
                }
                val guide = NavGuideData(
                    curRoadName = progress.currentRoadName,
                    nextRoadName = progress.nextRoadName,
                    turnIcon = progress.nextTurnIcon,
                    segRemainDis = progress.distToNextTurnM.coerceAtLeast(0),
                    routeRemainDis = progress.remainingDistM.coerceAtLeast(0),
                    routeRemainTime = progress.etaSec.coerceAtLeast(0),
                    etaText = NoHookNavMapFallbackLogic.formatEtaText(progress.etaSec, nowWallMs),
                    limitedSpeed = progress.currentSpeedLimit.coerceAtLeast(0),
                    source = NavChannelSource.BROADCAST,
                )
                onNavEvent(
                    ParsedNavEvent.GuideUpdate(
                        source = NavChannelSource.BROADCAST,
                        protocolId = PROTO_NOHOOK_ROUTE_GUIDE,
                        guide = guide,
                        isNavigationPacket = true,
                        hasTurnFields = progress.nextTurnIcon > 0,
                        hasRoundabout = false,
                        hasNextRoad = progress.nextRoadName.isNotEmpty(),
                        hasSegmentDistance = progress.distToNextTurnM > 0,
                    ),
                )
            }
        }

        if (!liveCamera) {
            val cam = progress.nextCamera
            val dist = progress.nextCameraDistM
            if (cam != null && dist in 1..NoHookNavMapFallbackLogic.MAX_CAMERA_DIST_M) {
                val mappedType = NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(cam.type)
                val limit = cam.value1.coerceAtLeast(0)
                val sig = "$mappedType|${cam.type}|$limit|${dist / 10}"
                val shouldEmit = synchronized(lock) {
                    if (sig != lastCameraSig || !lastCameraActive ||
                        (elapsedNow - lastCameraEmitElapsedMs) >= FALLBACK_EMIT_INTERVAL_MS
                    ) {
                        lastCameraSig = sig
                        lastCameraActive = true
                        lastCameraEmitElapsedMs = elapsedNow
                        true
                    } else false
                }
                if (shouldEmit) {
                    onNavEvent(
                        ParsedNavEvent.CameraUpdate(
                            source = NavChannelSource.BROADCAST,
                            protocolId = PROTO_NOHOOK_ROUTE_CAMERA,
                            camera = NavCameraAlertData(
                                active = true,
                                cameraType = mappedType,
                                distanceMeters = dist,
                                limitSpeed = limit,
                                source = NavChannelSource.BROADCAST,
                                cameraName = cam.label(),
                                breakRuleSubTypes = if (cam.type > 0) listOf(cam.type) else emptyList(),
                            ),
                        ),
                    )
                }
            } else {
                val needClear = synchronized(lock) {
                    if (lastCameraActive) {
                        lastCameraActive = false
                        lastCameraSig = ""
                        lastCameraEmitElapsedMs = elapsedNow
                        true
                    } else false
                }
                if (needClear) {
                    onNavEvent(
                        ParsedNavEvent.CameraUpdate(
                            source = NavChannelSource.BROADCAST,
                            protocolId = PROTO_NOHOOK_ROUTE_CAMERA,
                            camera = NavCameraAlertData(
                                active = false,
                                source = NavChannelSource.BROADCAST,
                            ),
                        ),
                    )
                }
            }
        }
    }

    private fun smoothBearing(curDeg: Float, targetDeg: Float, alpha: Float): Float {
        var diff = targetDeg - curDeg
        while (diff > 180f) diff -= 360f
        while (diff < -180f) diff += 360f
        return F410sGlobalRouteData.normalizeBearing((curDeg + alpha * diff).toDouble()).toFloat()
    }

    companion object {
        const val PROTO_NOHOOK_ROUTE_GUIDE = 1941201
        const val PROTO_NOHOOK_ROUTE_CAMERA = 1941202
        private const val ROUTE_POLL_MS = 2000L
        private const val FALLBACK_EMIT_INTERVAL_MS = 1000L
    }
}
