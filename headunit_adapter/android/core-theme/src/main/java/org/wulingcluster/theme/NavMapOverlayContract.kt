package org.wulingcluster.theme

import android.graphics.Bitmap
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 纯数据、零副作用的导航叠加地图契约（`ClusterComponent.NAV_MAP`）：
 * - 不包含文件 I/O、定位监听、网络请求或车型硬编码；
 * - 具体数据来源由外部独立模块（如 `:feature-dji-navmap`）按能力探测结果注入。
 */
data class NavMapMarker(
    val lat: Double,
    val lon: Double,
    val type: Int,
    val value1: Int,
    val linkIdx: Int,
    val routeDistM: Double,
    val isCamera: Boolean,
    val label: String,
    val isSpeedCamera: Boolean,
)

data class NavMapLink(
    val name: String,
    val startPtIdx: Int,
    val endPtIdx: Int,
)

class NavMapRoute(
    val pathId: Long,
    val latLons: DoubleArray,
    val ptPolyDistM: DoubleArray,
    val ptLinkIdx: IntArray,
    val pointCount: Int,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val links: List<NavMapLink>,
    val markers: List<NavMapMarker>,
    val revisionToken: Long = 0L,
)

class NavMapFix(
    val valid: Boolean,
    val gcjLat: Double,
    val gcjLon: Double,
    val speedMps: Float,
    val bearingDeg: Float,
    val hasBearing: Boolean,
    val fixElapsedMs: Long,
) {
    fun isFresh(nowElapsedMs: Long = SystemClock.elapsedRealtime(), maxAgeMs: Long = NavMapOverlayHub.FIX_STALE_MS): Boolean =
        valid && fixElapsedMs > 0L && (nowElapsedMs - fixElapsedMs) in 0L..maxAgeMs
}

class NavMapMatch(
    val matched: Boolean,
    val distToRouteM: Double,
    val segPtIdx: Int,
    val projLat: Double,
    val projLon: Double,
    val lookAheadBearingDeg: Float,
    val linkIdx: Int,
)

class NavMapTileSlice(
    val bitmap: Bitmap,
    val srcLeft: Int,
    val srcTop: Int,
    val srcRight: Int,
    val srcBottom: Int,
)

/** 可选底图瓦片查询接口；未注册或关闭联网时返回 null，渲染器自动退化为纯透明矢量路线。 */
fun interface NavMapTileLookup {
    fun getTile(isDay: Boolean, zoom: Int, x: Int, y: Int): NavMapTileSlice?
}

/** 纯几何与 Web Mercator 投影工具（供渲染器与外部适配模块共用，完全离线可测）。 */
object NavMapProjection {
    const val TILE_PX = 256
    const val MAX_FRAME_TILES = 25
    const val MIN_ZOOM = 10
    const val MAX_ZOOM = 17
    const val EARTH_DEG_LAT_M = 111_320.0
    const val OFF_ROUTE_THRESHOLD_M = 120.0
    const val SNAP_TO_ROUTE_M = 30.0
    private const val GCJ_A = 6378245.0
    private const val GCJ_EE = 0.00669342162296594323

    fun lonToWorldX(lon: Double, z: Int): Double =
        (lon + 180.0) / 360.0 * (TILE_PX * (1 shl z).toDouble())

    fun latToWorldY(lat: Double, z: Int): Double {
        val clamped = lat.coerceIn(-85.05112878, 85.05112878)
        val rad = Math.toRadians(clamped)
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / Math.PI) *
            0.5 * (TILE_PX * (1 shl z).toDouble())
    }

    fun approxDistM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val cosLat = max(0.2, cos(Math.toRadians((lat1 + lat2) * 0.5)))
        return hypot((lon2 - lon1) * EARTH_DEG_LAT_M * cosLat, (lat2 - lat1) * EARTH_DEG_LAT_M)
    }

    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val cosLat = max(0.2, cos(Math.toRadians((lat1 + lat2) * 0.5)))
        val dx = (lon2 - lon1) * EARTH_DEG_LAT_M * cosLat
        val dy = (lat2 - lat1) * EARTH_DEG_LAT_M
        if (abs(dx) < 1e-6 && abs(dy) < 1e-6) return 0.0
        return normalizeBearing(Math.toDegrees(atan2(dx, dy)))
    }

    fun normalizeBearing(deg: Double): Double {
        var d = deg % 360.0
        if (d < 0.0) d += 360.0
        return d
    }

    /** 最短弧角度差，返回 [-180, 180]。 */
    fun bearingDiffDeg(fromDeg: Float, toDeg: Float): Float {
        var diff = toDeg - fromDeg
        while (diff > 180f) diff -= 360f
        while (diff < -180f) diff += 360f
        return diff
    }

    fun wgs84ToGcj02(wgsLat: Double, wgsLon: Double): DoubleArray {
        if (wgsLon < 72.004 || wgsLon > 137.8347 || wgsLat < 0.8293 || wgsLat > 55.8271) {
            return doubleArrayOf(wgsLat, wgsLon)
        }
        var dLat = transformLat(wgsLon - 105.0, wgsLat - 35.0)
        var dLon = transformLon(wgsLon - 105.0, wgsLat - 35.0)
        val radLat = wgsLat / 180.0 * Math.PI
        var magic = sin(radLat)
        magic = 1.0 - GCJ_EE * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((GCJ_A * (1.0 - GCJ_EE)) / (magic * sqrtMagic) * Math.PI)
        dLon = (dLon * 180.0) / (GCJ_A / sqrtMagic * cos(radLat) * Math.PI)
        return doubleArrayOf(wgsLat + dLat, wgsLon + dLon)
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * Math.PI) + 40.0 * sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * Math.PI) + 320.0 * sin(y * Math.PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLon(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * Math.PI) + 40.0 * sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * Math.PI) + 300.0 * sin(x / 30.0 * Math.PI)) * 2.0 / 3.0
        return ret
    }

    /** 仅计算绘制叠加地图所需的投影位置、前瞻 35m 弦航向与当前路段索引。 */
    fun matchRoute(
        route: NavMapRoute,
        egoGcjLat: Double,
        egoGcjLon: Double,
        curSpeedMps: Float,
        gpsBearingDeg: Float = 0f,
        hasGpsBearing: Boolean = false,
        prevSegIdx: Int = -1,
    ): NavMapMatch? {
        if (route.pointCount < 2) return null
        val cosLat = max(0.2, cos(Math.toRadians(egoGcjLat)))
        val useHeading = hasGpsBearing && curSpeedMps >= 2.2f
        val segCount = route.pointCount - 1
        val clampedPrev = if (prevSegIdx in 0 until segCount) prevSegIdx else -1

        var bestScore = Double.MAX_VALUE
        var bestDist = Double.MAX_VALUE
        var bestSeg = 0
        var bestProjLat = route.latLons[0]
        var bestProjLon = route.latLons[1]

        val winStart = if (clampedPrev >= 0) max(0, clampedPrev - 12) else 0
        val winEnd = if (clampedPrev >= 0) min(segCount, clampedPrev + 25) else segCount
        for (pass in 0..1) {
            if (pass == 1 && (clampedPrev < 0 || bestDist <= 18.0)) break
            val startIdx = if (pass == 0) winStart else 0
            val endIdx = if (pass == 0) winEnd else segCount
            for (i in startIdx until endIdx) {
                if (pass == 1 && i in winStart until winEnd) continue
                val ax = (route.latLons[i * 2 + 1] - egoGcjLon) * EARTH_DEG_LAT_M * cosLat
                val ay = (route.latLons[i * 2] - egoGcjLat) * EARTH_DEG_LAT_M
                val bx = (route.latLons[(i + 1) * 2 + 1] - egoGcjLon) * EARTH_DEG_LAT_M * cosLat
                val by = (route.latLons[(i + 1) * 2] - egoGcjLat) * EARTH_DEG_LAT_M
                val dx = bx - ax
                val dy = by - ay
                val segLen2 = dx * dx + dy * dy
                var t = if (segLen2 > 1e-6) -(ax * dx + ay * dy) / segLen2 else 0.0
                if (t < 0.0) t = 0.0 else if (t > 1.0) t = 1.0
                val px = ax + t * dx
                val py = ay + t * dy
                val dist = sqrt(px * px + py * py)
                var score = dist
                if (useHeading && segLen2 > 1.0) {
                    val segBrg = normalizeBearing(Math.toDegrees(atan2(dx, dy))).toFloat()
                    val diff = abs(bearingDiffDeg(gpsBearingDeg, segBrg))
                    if (diff > 100f) score += 28.0
                    else if (diff > 60f) score += ((diff - 60f) / 40f) * 18.0
                }
                if (clampedPrev >= 0 && abs(i - clampedPrev) > 8 && dist < OFF_ROUTE_THRESHOLD_M) {
                    score += 8.0
                }
                if (score < bestScore) {
                    bestScore = score
                    bestDist = dist
                    bestSeg = i
                    bestProjLat = route.latLons[i * 2] + t * (route.latLons[(i + 1) * 2] - route.latLons[i * 2])
                    bestProjLon = route.latLons[i * 2 + 1] + t * (route.latLons[(i + 1) * 2 + 1] - route.latLons[i * 2 + 1])
                }
            }
        }

        val matched = bestDist <= OFF_ROUTE_THRESHOLD_M
        val routeBearing = bearingDeg(
            route.latLons[bestSeg * 2], route.latLons[bestSeg * 2 + 1],
            route.latLons[(bestSeg + 1) * 2], route.latLons[(bestSeg + 1) * 2 + 1],
        ).toFloat()
        val lookAheadBearing = computeLookAheadBearing(route, bestSeg, bestProjLat, bestProjLon, routeBearing, 35.0)
        val linkIdx = if (route.links.isEmpty()) 0
        else route.ptLinkIdx[min(bestSeg + 1, route.pointCount - 1)].coerceIn(0, route.links.size - 1)

        return NavMapMatch(
            matched = matched,
            distToRouteM = bestDist,
            segPtIdx = bestSeg,
            projLat = bestProjLat,
            projLon = bestProjLon,
            lookAheadBearingDeg = lookAheadBearing,
            linkIdx = linkIdx,
        )
    }

    private fun computeLookAheadBearing(
        route: NavMapRoute,
        segIdx: Int,
        projLat: Double,
        projLon: Double,
        fallbackDeg: Float,
        lookAheadM: Double,
    ): Float {
        var prevLat = projLat
        var prevLon = projLon
        var accM = 0.0
        var i = segIdx + 1
        while (i < route.pointCount) {
            val nLat = route.latLons[i * 2]
            val nLon = route.latLons[i * 2 + 1]
            val d = approxDistM(prevLat, prevLon, nLat, nLon)
            if (accM + d >= lookAheadM) {
                val frac = if (d > 0.1) ((lookAheadM - accM) / d).coerceIn(0.0, 1.0) else 1.0
                val tLat = prevLat + frac * (nLat - prevLat)
                val tLon = prevLon + frac * (nLon - prevLon)
                return if (approxDistM(projLat, projLon, tLat, tLon) >= 2.0) {
                    bearingDeg(projLat, projLon, tLat, tLon).toFloat()
                } else {
                    fallbackDeg
                }
            }
            accM += d
            prevLat = nLat
            prevLon = nLon
            i++
        }
        return if (approxDistM(projLat, projLon, prevLat, prevLon) >= 2.0) {
            bearingDeg(projLat, projLon, prevLat, prevLon).toFloat()
        } else {
            fallbackDeg
        }
    }
}

/**
 * 纯内存共享状态桥：由外部适配模块写入，由 `LiveScene` / `NavMapOverlayArtwork` 只读消费。
 * 不负责任何磁盘、线程或网络资源生命周期。
 */
object NavMapOverlayHub {
    const val MODE_HEADING_UP = 0
    const val MODE_NORTH_UP = 1
    const val MODE_OVERVIEW = 2
    const val FIX_STALE_MS = 15_000L

    private val seq = AtomicLong(0L)

    @Volatile var version: Long = 0L
        private set
    @Volatile var route: NavMapRoute? = null
        private set
    @Volatile var fix: NavMapFix? = null
        private set
    @Volatile var mode: Int = MODE_HEADING_UP
        private set
    @Volatile var tileLookup: NavMapTileLookup? = null
        private set
    @Volatile var onInvalidate: (() -> Unit)? = null

    fun updateRoute(next: NavMapRoute?) {
        route = next
        notifyChanged()
    }

    fun updateFix(next: NavMapFix?) {
        fix = next
        notifyChanged()
    }

    fun setTileLookup(lookup: NavMapTileLookup?) {
        if (tileLookup !== lookup) {
            tileLookup = lookup
            notifyChanged()
        }
    }

    fun setMode(nextMode: Int) {
        val clamped = nextMode.coerceIn(MODE_HEADING_UP, MODE_OVERVIEW)
        if (mode != clamped) {
            mode = clamped
            notifyChanged()
        }
    }

    fun clear() {
        val hadData = route != null || fix != null || tileLookup != null
        route = null
        fix = null
        tileLookup = null
        if (hadData) notifyChanged()
    }

    fun notifyChanged() {
        version = seq.incrementAndGet()
        onInvalidate?.invoke()
    }
}
