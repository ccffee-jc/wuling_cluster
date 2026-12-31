package org.wulingcluster.theme

import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 零 Hook 读取并解析原车 `com.sgmw.psmap` 写入的 `NaviPlanningRoute.bin`
 * （`NaviRealTimeData.GlobalRoute`, proto3, proto_id=10030100, check_code=1234）。
 */
object F410sGlobalRouteData {
    const val ROUTE_BIN_PATH = "/sdcard/Android/data/com.dji.autoivi/files/NOHD/NaviPlanningRoute.bin"
    private const val EXPECTED_PROTO_ID = 10030100L
    private const val EXPECTED_CHECK_CODE = 1234L
    private const val MAX_FILE_BYTES = 2 * 1024 * 1024

    const val EARTH_DEG_LAT_M = 111_320.0
    private const val OFF_ROUTE_THRESHOLD_M = 120.0
    private const val ARRIVED_THRESHOLD_M = 30.0
    private const val GCJ_A = 6378245.0
    private const val GCJ_EE = 0.00669342162296594323

    class Marker(
        val lat: Double,
        val lon: Double,
        val type: Int,
        val value1: Int,
        val value2: Int,
        val distanceInLinkM: Int,
        val linkIdx: Int,
        val stepIdx: Int,
        val routeDistM: Double,
        val isCamera: Boolean,
    ) {
        fun label(): String = if (isCamera) cameraTypeLabel(type) else facilityTypeLabel(type)
    }

    class LinkInfo(
        val id: Int,
        val stepIdx: Int,
        val lengthM: Int,
        val roadClass: Int,
        val roadType: Int,
        val linkType: Int,
        val name: String,
        val speedLimit: Int,
        val laneNum: Int,
        val mainAction: Int,
        val assistantAction: Int,
        val hasTrafficLight: Boolean,
        val startPtIdx: Int,
        val endPtIdx: Int,
        val cumStartM: Double,
        val cumEndM: Double,
    )

    class StepInfo(
        val id: Int,
        val lengthM: Int,
        val iconType: Int,
        val mainAction: Int,
        val assistantAction: Int,
        val startLinkIdx: Int,
        val endLinkIdx: Int,
        val startPtIdx: Int,
        val endPtIdx: Int,
        val cumStartM: Double,
        val cumEndM: Double,
        val primaryRoadName: String,
    )

    class TurnNode(
        val ptIndex: Int,
        val stepIdx: Int,
        val iconType: Int,
        val mainAction: Int,
        val assistantAction: Int,
    )

    class RouteSnapshot(
        val pathId: Long,
        val stepCount: Int,
        val linkCount: Int,
        val totalLengthM: Int,
        val latLons: DoubleArray,
        val ptPolyDistM: DoubleArray,
        val ptLinkIdx: IntArray,
        val pointCount: Int,
        val minLat: Double,
        val maxLat: Double,
        val minLon: Double,
        val maxLon: Double,
        val steps: List<StepInfo>,
        val links: List<LinkInfo>,
        val turns: List<TurnNode>,
        val markers: List<Marker>,
        val firstRoadName: String,
        val fileModifiedMs: Long,
        val fileLength: Long,
    )

    class RouteProgress(
        val matched: Boolean,
        val arrived: Boolean,
        val distToRouteM: Double,
        val segPtIdx: Int,
        val projLat: Double,
        val projLon: Double,
        val routeBearingDeg: Float,
        /** 前瞻 35m 弦航向角（避免路口微折线导致车头朝上旋转抖动）。 */
        val lookAheadBearingDeg: Float,
        val stepIdx: Int,
        val linkIdx: Int,
        val currentRoadName: String,
        val currentSpeedLimit: Int,
        val currentRoadClass: Int,
        val nextTurnIcon: Int,
        val distToNextTurnM: Int,
        val nextRoadName: String,
        val traveledDistM: Int,
        val remainingDistM: Int,
        val etaSec: Int,
        val nextCamera: Marker?,
        val nextCameraDistM: Int,
        val nextFacility: Marker?,
        val nextFacilityDistM: Int,
    )

    class Reader {
        private var lastCheckMs = 0L
        private var lastModified = -1L
        private var lastLength = -1L
        @Volatile var current: RouteSnapshot? = null
            private set

        fun reset() {
            lastCheckMs = 0L
            lastModified = -1L
            lastLength = -1L
            current = null
        }

        fun poll(nowMs: Long): Pair<RouteSnapshot?, Boolean> {
            if (nowMs - lastCheckMs < 2000L) return current to false
            lastCheckMs = nowMs
            val f = File(ROUTE_BIN_PATH)
            if (!f.exists()) {
                val changed = current != null
                lastModified = -1L
                lastLength = -1L
                current = null
                return null to changed
            }
            if (!f.canRead()) return current to false
            val mod = f.lastModified()
            val len = f.length()
            if (mod == lastModified && len == lastLength && current != null) return current to false
            if (len <= 0 || len > MAX_FILE_BYTES) return current to false
            val buf = readAll(f, len.toInt()) ?: return current to false
            return try {
                val snap = parse(buf, mod, len)
                if (snap != null) {
                    current = snap
                    lastModified = mod
                    lastLength = len
                    snap to true
                } else {
                    current to false
                }
            } catch (_: Throwable) {
                current to false
            }
        }
    }

    private fun readAll(f: File, expectedLen: Int): ByteArray? = try {
        FileInputStream(f).use { fis ->
            val buf = ByteArray(expectedLen)
            var off = 0
            while (off < expectedLen) {
                val n = fis.read(buf, off, expectedLen - off)
                if (n < 0) break
                off += n
            }
            if (off == expectedLen) buf else buf.copyOf(off)
        }
    } catch (_: Throwable) {
        null
    }

    private class RawMarker(
        val lat: Double, val lon: Double, val distance: Int,
        val type: Int, val value1: Int, val value2: Int, val isCamera: Boolean,
    )

    fun parse(data: ByteArray, modifiedMs: Long, fileLen: Long): RouteSnapshot? {
        var protoId = 0L
        var pathId = 0L
        var checkCode = 0L
        var totalLengthM = 0
        var firstRoadName = ""

        val flatPts = ArrayList<Double>(1024)
        val ptLinkList = ArrayList<Int>(512)
        val steps = ArrayList<StepInfo>(32)
        val links = ArrayList<LinkInfo>(128)
        val turns = ArrayList<TurnNode>(32)
        val markers = ArrayList<Marker>(64)
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY

        var cumRouteM = 0.0
        val root = ProtoCursor(data, 0, data.size)
        while (root.hasNext()) {
            val tag = root.readVarint().toInt()
            val fn = tag ushr 3
            val wt = tag and 7
            when {
                fn == 1 && wt == 0 -> protoId = root.readVarint()
                fn == 2 && wt == 0 -> pathId = root.readVarint()
                fn == 9 && wt == 0 -> checkCode = root.readVarint()
                fn == 6 && wt == 2 -> {
                    val len = root.readVarint().toInt()
                    val end = min(root.pos + len, root.end)
                    if (end < root.pos) break
                    val sc = ProtoCursor(data, root.pos, end)
                    val stepIdx = steps.size
                    var stepId = 0
                    var stepLen = 0
                    var stepIcon = 0
                    var stepMain = 0
                    var stepAssi = 0
                    val stepStartLink = links.size
                    val stepStartPt = flatPts.size / 2
                    val stepCumStart = cumRouteM
                    var stepPrimaryRoad = ""

                    while (sc.hasNext()) {
                        val st = sc.readVarint().toInt()
                        val sfn = st ushr 3
                        val swt = st and 7
                        when {
                            sfn == 1 && swt == 0 -> stepId = sc.readVarint().toInt()
                            sfn == 2 && swt == 0 -> stepLen = max(0, sc.readVarint().toInt())
                            sfn == 3 && swt == 0 -> stepIcon = sc.readVarint().toInt()
                            sfn == 4 && swt == 0 -> stepMain = sc.readVarint().toInt()
                            sfn == 5 && swt == 0 -> stepAssi = sc.readVarint().toInt()
                            sfn == 8 && swt == 2 -> {
                                val llen = sc.readVarint().toInt()
                                val lend = min(sc.pos + llen, sc.end)
                                if (lend < sc.pos) break
                                val lc = ProtoCursor(data, sc.pos, lend)
                                val linkIdx = links.size
                                var linkId = 0
                                var linkLen = 0
                                var roadClass = 255
                                var roadType = 255
                                var linkType = 255
                                var linkName = ""
                                var speedLimit = 0
                                var laneNum = 0
                                var linkMain = 0
                                var linkAssi = 0
                                var hasTl = 0
                                val linkStartPt = flatPts.size / 2
                                val linkCumStart = cumRouteM
                                var linkMarkers: ArrayList<RawMarker>? = null

                                while (lc.hasNext()) {
                                    val lt = lc.readVarint().toInt()
                                    val lfn = lt ushr 3
                                    val lwt = lt and 7
                                    when {
                                        lfn == 1 && lwt == 0 -> linkId = lc.readVarint().toInt()
                                        lfn == 2 && lwt == 0 -> linkLen = max(0, lc.readVarint().toInt())
                                        lfn == 3 && lwt == 0 -> roadClass = lc.readVarint().toInt()
                                        lfn == 4 && lwt == 0 -> roadType = lc.readVarint().toInt()
                                        lfn == 5 && lwt == 0 -> linkType = lc.readVarint().toInt()
                                        lfn == 6 && lwt == 2 -> {
                                            val sl = lc.readVarint().toInt()
                                            if (sl > 0 && lc.pos + sl <= lc.end) {
                                                linkName = String(data, lc.pos, sl, StandardCharsets.UTF_8).trim()
                                            }
                                            lc.pos = min(lc.pos + max(0, sl), lc.end)
                                        }
                                        lfn == 8 && lwt == 0 -> speedLimit = max(0, lc.readVarint().toInt())
                                        lfn == 9 && lwt == 0 -> laneNum = max(0, lc.readVarint().toInt())
                                        lfn == 12 && lwt == 0 -> linkMain = lc.readVarint().toInt()
                                        lfn == 13 && lwt == 0 -> linkAssi = lc.readVarint().toInt()
                                        lfn == 16 && lwt == 0 -> hasTl = lc.readVarint().toInt()
                                        lfn == 17 && lwt == 2 -> {
                                            val plen = lc.readVarint().toInt()
                                            val gp = parseGps(data, lc.pos, min(lc.pos + plen, lc.end))
                                            lc.pos = min(lc.pos + max(0, plen), lc.end)
                                            if (gp != null) {
                                                val lat = gp[0]
                                                val lon = gp[1]
                                                val n = flatPts.size
                                                if (n < 2 || abs(flatPts[n - 2] - lat) > 1e-7 || abs(flatPts[n - 1] - lon) > 1e-7) {
                                                    flatPts.add(lat)
                                                    flatPts.add(lon)
                                                    ptLinkList.add(linkIdx)
                                                    if (lat < minLat) minLat = lat
                                                    if (lat > maxLat) maxLat = lat
                                                    if (lon < minLon) minLon = lon
                                                    if (lon > maxLon) maxLon = lon
                                                }
                                            }
                                        }
                                        (lfn == 19 || lfn == 20) && lwt == 2 -> {
                                            val mlen = lc.readVarint().toInt()
                                            val rm = parseRawMarker(data, lc.pos, min(lc.pos + mlen, lc.end), lfn == 19)
                                            lc.pos = min(lc.pos + max(0, mlen), lc.end)
                                            if (rm != null) {
                                                if (linkMarkers == null) linkMarkers = ArrayList(4)
                                                linkMarkers.add(rm)
                                            }
                                        }
                                        else -> lc.skip(lwt)
                                    }
                                }

                                if (linkName.isNotEmpty()) {
                                    if (firstRoadName.isEmpty()) firstRoadName = linkName
                                    if (stepPrimaryRoad.isEmpty()) stepPrimaryRoad = linkName
                                }
                                val linkEndPt = flatPts.size / 2
                                val linkCumEnd = linkCumStart + linkLen
                                cumRouteM = linkCumEnd
                                links.add(
                                    LinkInfo(
                                        linkId, stepIdx, linkLen, roadClass, roadType, linkType,
                                        linkName, speedLimit, laneNum, linkMain, linkAssi,
                                        hasTl == 1, linkStartPt, linkEndPt, linkCumStart, linkCumEnd,
                                    ),
                                )
                                linkMarkers?.forEach { rm ->
                                    val routeDist = linkCumStart + min(max(0, rm.distance), max(linkLen, rm.distance))
                                    markers.add(
                                        Marker(
                                            rm.lat, rm.lon, rm.type, rm.value1, rm.value2,
                                            rm.distance, linkIdx, stepIdx, routeDist, rm.isCamera,
                                        ),
                                    )
                                }
                                sc.pos = lend
                            }
                            else -> sc.skip(swt)
                        }
                    }

                    val stepEndLink = links.size
                    val stepEndPt = flatPts.size / 2
                    val stepCumEnd = if (cumRouteM > stepCumStart) cumRouteM else stepCumStart + stepLen
                    cumRouteM = stepCumEnd
                    val effLen = if (stepLen > 0) stepLen else (stepCumEnd - stepCumStart).roundToInt()
                    totalLengthM += effLen
                    steps.add(
                        StepInfo(
                            stepId, effLen, stepIcon, stepMain, stepAssi,
                            stepStartLink, stepEndLink, stepStartPt, stepEndPt,
                            stepCumStart, stepCumEnd, stepPrimaryRoad,
                        ),
                    )
                    if (stepIcon > 0 && stepEndPt > 0) {
                        turns.add(TurnNode(stepEndPt - 1, stepIdx, stepIcon, stepMain, stepAssi))
                    }
                    root.pos = end
                }
                else -> root.skip(wt)
            }
        }

        if (protoId != 0L && protoId != EXPECTED_PROTO_ID) return null
        if (checkCode != 0L && checkCode != EXPECTED_CHECK_CODE) return null
        val ptCount = flatPts.size / 2
        if (ptCount < 2) return null

        val arr = DoubleArray(ptCount * 2) { flatPts[it] }
        val ptLinks = IntArray(ptCount) { ptLinkList[it] }
        val polyDist = DoubleArray(ptCount)
        for (i in 1 until ptCount) {
            polyDist[i] = polyDist[i - 1] + approxDistM(
                arr[(i - 1) * 2], arr[(i - 1) * 2 + 1], arr[i * 2], arr[i * 2 + 1],
            )
        }
        if (totalLengthM <= 0) totalLengthM = polyDist[ptCount - 1].roundToInt()

        return RouteSnapshot(
            pathId, steps.size, links.size, totalLengthM,
            arr, polyDist, ptLinks, ptCount,
            minLat, maxLat, minLon, maxLon,
            steps, links, turns, markers, firstRoadName, modifiedMs, fileLen,
        )
    }

    fun computeProgress(
        r: RouteSnapshot,
        egoGcjLat: Double,
        egoGcjLon: Double,
        curSpeedMps: Float,
        smoothedSpeedMps: Float,
        hasMovingSpeed: Boolean,
        gpsBearingDeg: Float = 0f,
        hasGpsBearing: Boolean = false,
        prevSegIdx: Int = -1,
    ): RouteProgress? {
        if (r.pointCount < 2) return null
        val cosLat = max(0.2, cos(Math.toRadians(egoGcjLat)))
        val useHeading = hasGpsBearing && curSpeedMps >= 2.2f
        var bestScore = Double.MAX_VALUE
        var bestDist = Double.MAX_VALUE
        var bestSeg = 0
        var bestT = 0.0
        var bestProjLat = r.latLons[0]
        var bestProjLon = r.latLons[1]

        val segCount = r.pointCount - 1
        // 优先在 prevSegIdx 附近局部窗口匹配，未命中（>18m）再全量扫描
        val winStart = if (prevSegIdx >= 0) max(0, prevSegIdx - 12) else 0
        val winEnd = if (prevSegIdx >= 0) min(segCount, prevSegIdx + 25) else segCount
        for (pass in 0..1) {
            if (pass == 1 && (prevSegIdx < 0 || bestDist <= 18.0)) break
            val startIdx = if (pass == 0) winStart else 0
            val endIdx = if (pass == 0) winEnd else segCount
            for (i in startIdx until endIdx) {
                if (pass == 1 && i in winStart until winEnd) continue
                val ax = (r.latLons[i * 2 + 1] - egoGcjLon) * EARTH_DEG_LAT_M * cosLat
                val ay = (r.latLons[i * 2] - egoGcjLat) * EARTH_DEG_LAT_M
                val bx = (r.latLons[(i + 1) * 2 + 1] - egoGcjLon) * EARTH_DEG_LAT_M * cosLat
                val by = (r.latLons[(i + 1) * 2] - egoGcjLat) * EARTH_DEG_LAT_M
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
                if (prevSegIdx >= 0 && abs(i - prevSegIdx) > 8 && dist < OFF_ROUTE_THRESHOLD_M) {
                    score += 8.0
                }
                if (score < bestScore) {
                    bestScore = score
                    bestDist = dist
                    bestSeg = i
                    bestT = t
                    bestProjLat = r.latLons[i * 2] + t * (r.latLons[(i + 1) * 2] - r.latLons[i * 2])
                    bestProjLon = r.latLons[i * 2 + 1] + t * (r.latLons[(i + 1) * 2 + 1] - r.latLons[i * 2 + 1])
                }
            }
        }

        val distToRoute = bestDist
        val matched = distToRoute <= OFF_ROUTE_THRESHOLD_M
        val routeBearing = bearingDeg(
            r.latLons[bestSeg * 2], r.latLons[bestSeg * 2 + 1],
            r.latLons[(bestSeg + 1) * 2], r.latLons[(bestSeg + 1) * 2 + 1],
        ).toFloat()
        val lookAheadBearing = computeLookAheadBearing(r, bestSeg, bestProjLat, bestProjLon, routeBearing, 35.0)

        // 相邻 Link 共享端点已去重，线段 [bestSeg, bestSeg + 1] 归属终点所在 Link。
        val linkIdx = r.ptLinkIdx[min(bestSeg + 1, r.pointCount - 1)].coerceIn(0, max(0, r.links.size - 1))
        val curLink = r.links.getOrNull(linkIdx)
        val stepIdx = (curLink?.stepIdx ?: 0).coerceIn(0, max(0, r.steps.size - 1))
        val curStep = r.steps.getOrNull(stepIdx)

        val totalPolyLen = r.ptPolyDistM[r.pointCount - 1]
        val segPolyM = r.ptPolyDistM[bestSeg] + bestT * (r.ptPolyDistM[bestSeg + 1] - r.ptPolyDistM[bestSeg])
        val rawProgress = if (curLink != null && curLink.startPtIdx >= 0 && curLink.endPtIdx > curLink.startPtIdx) {
            val lStart = max(0, min(curLink.startPtIdx - 1, r.pointCount - 1))
            val lEnd = max(lStart, min(curLink.endPtIdx - 1, r.pointCount - 1))
            val span = r.ptPolyDistM[lEnd] - r.ptPolyDistM[lStart]
            if (span > 0.5 && curLink.cumEndM > curLink.cumStartM) {
                val frac = ((segPolyM - r.ptPolyDistM[lStart]) / span).coerceIn(0.0, 1.0)
                curLink.cumStartM + frac * (curLink.cumEndM - curLink.cumStartM)
            } else {
                if (totalPolyLen > 0.5) (segPolyM / totalPolyLen) * r.totalLengthM else segPolyM
            }
        } else {
            if (totalPolyLen > 0.5) (segPolyM / totalPolyLen) * r.totalLengthM else segPolyM
        }
        val progressM = rawProgress.coerceIn(0.0, r.totalLengthM.toDouble())
        val traveledM = progressM.roundToInt()
        val remainM = max(0, r.totalLengthM - traveledM)
        val arrived = matched && remainM <= ARRIVED_THRESHOLD_M

        val curRoadName = when {
            !curLink?.name.isNullOrEmpty() -> curLink!!.name
            !curStep?.primaryRoadName.isNullOrEmpty() -> curStep!!.primaryRoadName
            else -> ""
        }
        val nextTurnIcon = curStep?.iconType ?: 0
        val distToTurn = if (curStep != null) max(0, (curStep.cumEndM - progressM).roundToInt()) else remainM
        val nextRoadName = resolveNextRoadName(r, stepIdx)
        val etaSec = estimateEtaSec(r, linkIdx, progressM, curSpeedMps, smoothedSpeedMps, hasMovingSpeed)

        var nextCam: Marker? = null
        var nextCamDist = Int.MAX_VALUE
        var nextFac: Marker? = null
        var nextFacDist = Int.MAX_VALUE
        for (m in r.markers) {
            val ahead = (m.routeDistM - progressM).roundToInt()
            if (ahead < -15 || ahead > remainM + 50) continue
            val clamped = max(0, ahead)
            if (m.isCamera) {
                if (clamped < nextCamDist) {
                    nextCamDist = clamped
                    nextCam = m
                }
            } else {
                if (clamped < nextFacDist) {
                    nextFacDist = clamped
                    nextFac = m
                }
            }
        }

        return RouteProgress(
            matched, arrived, distToRoute, bestSeg, bestProjLat, bestProjLon, routeBearing, lookAheadBearing,
            stepIdx, linkIdx, curRoadName, curLink?.speedLimit ?: 0, curLink?.roadClass ?: 255,
            nextTurnIcon, distToTurn, nextRoadName, traveledM, remainM, etaSec,
            nextCam, if (nextCam != null) nextCamDist else -1,
            nextFac, if (nextFac != null) nextFacDist else -1,
        )
    }

    private fun resolveNextRoadName(r: RouteSnapshot, curStepIdx: Int): String {
        if (r.steps.isEmpty()) return ""
        if (curStepIdx >= r.steps.size - 1) return "目的地"
        var s = curStepIdx + 1
        while (s < r.steps.size && s <= curStepIdx + 3) {
            val si = r.steps[s]
            if (si.primaryRoadName.isNotEmpty()) return si.primaryRoadName
            if (si.iconType == 15) return "目的地"
            s++
        }
        val next = r.steps[curStepIdx + 1]
        return if (next.iconType == 12 || next.iconType == 18) "环岛出口" else ""
    }

    private fun estimateEtaSec(
        r: RouteSnapshot,
        curLinkIdx: Int,
        progressM: Double,
        curSpeedMps: Float,
        smoothedSpeedMps: Float,
        hasMovingSpeed: Boolean,
    ): Int {
        if (r.links.isEmpty()) {
            val rem = max(0.0, r.totalLengthM - progressM)
            val spd = if (hasMovingSpeed) max(4.0, smoothedSpeedMps.toDouble()) else 10.0
            return (rem / spd).roundToInt()
        }
        var totalSec = 0.0
        val liveSpd = if (hasMovingSpeed) {
            (if (smoothedSpeedMps > 1.5f) smoothedSpeedMps else curSpeedMps).toDouble().coerceIn(3.5, 36.0)
        } else {
            -1.0
        }
        for (i in curLinkIdx until r.links.size) {
            val lk = r.links[i]
            val remInLink = if (i == curLinkIdx) max(0.0, lk.cumEndM - progressM) else max(0.0, lk.lengthM.toDouble())
            if (remInLink <= 0.0) continue
            val typical = typicalSpeedMps(lk.roadClass, lk.speedLimit)
            val eff = if (liveSpd > 0.0) 0.45 * liveSpd + 0.55 * typical else typical
            totalSec += remInLink / max(2.5, eff)
            if (lk.hasTrafficLight) totalSec += 12.0
        }
        return max(0L, totalSec.roundToLong()).toInt()
    }

    private fun typicalSpeedMps(roadClass: Int, speedLimitKmh: Int): Double {
        if (speedLimitKmh in 20..130) return (speedLimitKmh * 0.72) / 3.6
        return when (roadClass) {
            0 -> 85.0 / 3.6
            6 -> 60.0 / 3.6
            1 -> 50.0 / 3.6
            2 -> 45.0 / 3.6
            3 -> 40.0 / 3.6
            4, 7 -> 35.0 / 3.6
            8 -> 28.0 / 3.6
            9 -> 25.0 / 3.6
            10 -> 18.0 / 3.6
            else -> 36.0 / 3.6
        }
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

    /** 最短弧角度差（返回 [-180, 180]）。 */
    fun bearingDiffDeg(fromDeg: Float, toDeg: Float): Float {
        var diff = toDeg - fromDeg
        while (diff > 180f) diff -= 360f
        while (diff < -180f) diff += 360f
        return diff
    }

    private fun computeLookAheadBearing(
        r: RouteSnapshot,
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
        while (i < r.pointCount) {
            val nLat = r.latLons[i * 2]
            val nLon = r.latLons[i * 2 + 1]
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

    fun formatDist(m: Int): String =
        if (m >= 1000) String.format(Locale.ROOT, "%.1fkm", m / 1000f) else "${max(0, m)}m"

    fun formatDuration(sec: Int): String {
        val mins = (max(0, sec) + 30) / 60
        return when {
            mins < 1 -> "<1分"
            mins < 60 -> "${mins}分"
            else -> {
                val h = mins / 60
                val m = mins % 60
                if (m > 0) "${h}时${m}分" else "${h}时"
            }
        }
    }

    fun formatEtaClock(remainSec: Int, nowMs: Long = System.currentTimeMillis()): String {
        if (remainSec <= 0) return ""
        val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
        val calEta = Calendar.getInstance().apply { timeInMillis = nowMs + remainSec * 1000L }
        val hhmm = String.format(Locale.ROOT, "%02d:%02d", calEta.get(Calendar.HOUR_OF_DAY), calEta.get(Calendar.MINUTE))
        val dayDiff = if (calEta.get(Calendar.YEAR) > calNow.get(Calendar.YEAR)) 1
        else calEta.get(Calendar.DAY_OF_YEAR) - calNow.get(Calendar.DAY_OF_YEAR)
        return if (dayDiff > 0) "次日$hhmm" else hhmm
    }

    fun stepIconGlyph(iconType: Int): String = when (iconType) {
        2 -> "↰"
        3 -> "↱"
        4, 65 -> "↖"
        5, 66 -> "↗"
        6 -> "↙"
        7 -> "↘"
        8 -> "↺"
        10 -> "◆"
        11, 17, 21, 22, 23, 24, 25, 26, 27, 28, 19 -> "↻"
        12, 18 -> "↗"
        13 -> "P"
        14 -> "¥"
        15 -> "⚑"
        16 -> "∩"
        64 -> "⚡"
        else -> "↑"
    }

    fun stepIconLabel(iconType: Int): String = when (iconType) {
        2 -> "左转"
        3 -> "右转"
        4 -> "左前方"
        5 -> "右前方"
        6 -> "左后方"
        7 -> "右后方"
        8 -> "掉头"
        9 -> "直行"
        10 -> "途经点"
        11, 17 -> "进入环岛"
        12, 18 -> "驶出环岛"
        13 -> "服务区"
        14 -> "收费站"
        15 -> "目的地"
        16 -> "隧道"
        19 -> "右掉头"
        20 -> "顺行"
        21, 25 -> "环岛左转"
        22, 26 -> "环岛右转"
        23, 27 -> "环岛直行"
        24, 28 -> "环岛掉头"
        64 -> "充电站"
        65 -> "靠左"
        66 -> "靠右"
        else -> if (iconType > 0) "前方" else ""
    }

    fun isSpeedCamera(cameraType: Int): Boolean =
        cameraType == 6 || cameraType == 7 || cameraType == 8 || cameraType == 9 ||
            cameraType == 22 || cameraType == 25 || cameraType == 26 || cameraType == 27

    fun cameraTypeLabel(type: Int): String = when (type) {
        1 -> "违规用灯"
        2 -> "未系安全带"
        3 -> "不按导向"
        4 -> "违规过路口"
        5 -> "开车打手机"
        6 -> "分道限速"
        7 -> "超速抓拍"
        8 -> "低速抓拍"
        9 -> "可变限速"
        10 -> "闯红灯"
        11 -> "尾号限行"
        12 -> "环保限行"
        13 -> "禁令标志"
        14 -> "压禁标线"
        15 -> "礼让行人"
        16 -> "逆行抓拍"
        17 -> "违停抓拍"
        18 -> "非机动道"
        19 -> "公交车道"
        20 -> "应急车道"
        21 -> "禁鸣喇叭"
        22 -> "流动测速"
        23 -> "路口让车"
        24 -> "铁路道口"
        25 -> "区间测速起"
        26 -> "区间测速终"
        27 -> "区间测速"
        28 -> "车距抓拍"
        29 -> "HOV车道"
        30 -> "压线抓拍"
        99 -> "ETC"
        100 -> "违章拍照"
        101 -> "监控"
        else -> "电子眼($type)"
    }

    fun facilityTypeLabel(type: Int): String = when (type) {
        1 -> "左侧合流"
        2 -> "右侧合流"
        3 -> "急转弯"
        4 -> "反向弯路"
        5 -> "连续弯路"
        6 -> "事故多发"
        7 -> "注意落石"
        8 -> "铁路道口"
        9 -> "路面易滑"
        10 -> "限速牌"
        11 -> "最低限速"
        12 -> "村庄"
        13 -> "左侧变窄"
        14 -> "右侧变窄"
        15 -> "两侧变窄"
        16 -> "横风区"
        17 -> "前方学校"
        18 -> "禁止超车"
        19 -> "窄桥"
        20 -> "左右绕行"
        21 -> "左侧绕行"
        22 -> "右侧绕行"
        23 -> "左傍山险路"
        24 -> "右傍山险路"
        25 -> "上陡坡"
        26 -> "下陡坡"
        27 -> "过水路面"
        28 -> "路面不平"
        29 -> "慢行"
        30 -> "注意危险"
        31 -> "人行横道"
        46 -> "左急弯"
        47 -> "右急弯"
        48 -> "左落石"
        49 -> "右落石"
        50 -> "铁道路口"
        51 -> "有人道口"
        52 -> "无人道口"
        81 -> "限高"
        82 -> "限宽"
        83 -> "限重"
        89 -> "服务区"
        90 -> "收费站"
        91 -> "检查站"
        92 -> "公交道"
        else -> "设施($type)"
    }

    fun roadClassLabel(rc: Int): String = when (rc) {
        0 -> "高速"
        1 -> "国道"
        2 -> "省道"
        3 -> "县道"
        4 -> "乡道"
        5 -> "县乡路"
        6 -> "快速路"
        7 -> "主干道"
        8 -> "次干道"
        9 -> "普通路"
        10 -> "非导航"
        else -> ""
    }

    private fun parseGps(data: ByteArray, start: Int, end: Int): DoubleArray? {
        val c = ProtoCursor(data, start, end)
        var lat = Double.NaN
        var lon = Double.NaN
        while (c.hasNext()) {
            val tag = c.readVarint().toInt()
            val fn = tag ushr 3
            val wt = tag and 7
            when {
                fn == 1 && wt == 1 -> lat = c.readDouble()
                fn == 2 && wt == 1 -> lon = c.readDouble()
                fn == 1 && wt == 5 -> lat = c.readFloat().toDouble()
                fn == 2 && wt == 5 -> lon = c.readFloat().toDouble()
                else -> c.skip(wt)
            }
        }
        if (lat.isNaN() || lon.isNaN() || lat < 3.0 || lat > 55.0 || lon < 70.0 || lon > 136.0) return null
        return doubleArrayOf(lat, lon)
    }

    private fun parseRawMarker(data: ByteArray, start: Int, end: Int, isCamera: Boolean): RawMarker? {
        val c = ProtoCursor(data, start, end)
        var dist = 0
        var type = 0
        var v1 = 0
        var v2 = 0
        var gp: DoubleArray? = null
        while (c.hasNext()) {
            val tag = c.readVarint().toInt()
            val fn = tag ushr 3
            val wt = tag and 7
            when {
                fn == 1 && wt == 0 -> dist = max(0, c.readVarint().toInt())
                fn == 2 && wt == 0 -> type = c.readVarint().toInt()
                fn == 3 && wt == 0 -> v1 = c.readVarint().toInt()
                fn == 4 && wt == 0 -> v2 = c.readVarint().toInt()
                fn == 5 && wt == 2 -> {
                    val plen = c.readVarint().toInt()
                    gp = parseGps(data, c.pos, min(c.pos + plen, c.end))
                    c.pos = min(c.pos + max(0, plen), c.end)
                }
                else -> c.skip(wt)
            }
        }
        val coord = gp ?: return null
        return RawMarker(coord[0], coord[1], dist, type, v1, v2, isCamera)
    }

    private class ProtoCursor(private val buf: ByteArray, var pos: Int, val end: Int) {
        fun hasNext(): Boolean = pos < end

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < end && shift < 64) {
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun readFloat(): Float {
            if (pos + 4 > end) { pos = end; return 0f }
            val bits = (buf[pos].toInt() and 0xFF) or
                ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                ((buf[pos + 2].toInt() and 0xFF) shl 16) or
                ((buf[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return java.lang.Float.intBitsToFloat(bits)
        }

        fun readDouble(): Double {
            if (pos + 8 > end) { pos = end; return 0.0 }
            val bits = (buf[pos].toLong() and 0xFFL) or
                ((buf[pos + 1].toLong() and 0xFFL) shl 8) or
                ((buf[pos + 2].toLong() and 0xFFL) shl 16) or
                ((buf[pos + 3].toLong() and 0xFFL) shl 24) or
                ((buf[pos + 4].toLong() and 0xFFL) shl 32) or
                ((buf[pos + 5].toLong() and 0xFFL) shl 40) or
                ((buf[pos + 6].toLong() and 0xFFL) shl 48) or
                ((buf[pos + 7].toLong() and 0xFFL) shl 56)
            pos += 8
            return java.lang.Double.longBitsToDouble(bits)
        }

        fun skip(wt: Int) {
            when (wt) {
                0 -> readVarint()
                1 -> pos = min(pos + 8, end)
                2 -> {
                    val ln = readVarint().toInt()
                    pos = min(pos + max(0, ln), end)
                }
                5 -> pos = min(pos + 4, end)
                else -> pos = end
            }
        }
    }
}
