package org.wulingcluster.navmap.dji

import android.os.Environment
import org.wulingcluster.theme.NavMapLink
import org.wulingcluster.theme.NavMapMarker
import org.wulingcluster.theme.NavMapProjection
import org.wulingcluster.theme.NavMapRoute
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 零 Hook 读取并解析大疆/卓驭 NOHD 目录下的 `NaviPlanningRoute.bin`
 * （`NaviRealTimeData.GlobalRoute`, proto3, proto_id=10030100, check_code=1234）。
 *
 * 仅提取透明叠加地图实际使用的折线、路段名与电子眼/设施点，剔除冗余字段，
 * 并对长度字段做防整型溢出保护与严格头部校验。
 */
internal object DjiGlobalRouteParser {
    const val ROUTE_BIN_REL_PATH = "Android/data/com.dji.autoivi/files/NOHD/NaviPlanningRoute.bin"
    const val EXPECTED_PROTO_ID = 10030100L
    const val EXPECTED_CHECK_CODE = 1234L
    private const val MAX_FILE_BYTES = 2 * 1024 * 1024

    fun defaultRouteFile(): File = File(Environment.getExternalStorageDirectory(), ROUTE_BIN_REL_PATH)

    enum class PollStatus {
        UNCHANGED,
        UPDATED,
        ABSENT,
        UNREADABLE,
        STALE,
        INVALID,
    }

    data class PollResult(
        val status: PollStatus,
        val route: NavMapRoute?,
        val detail: String = "",
    )

    class RouteFileReader(
        private val file: File = defaultRouteFile(),
    ) {
        private var lastModified = -1L
        private var lastLength = -1L
        @Volatile var current: NavMapRoute? = null
            private set

        fun reset() {
            lastModified = -1L
            lastLength = -1L
            current = null
        }

        fun poll(nowWallMs: Long = System.currentTimeMillis()): PollResult {
            if (!file.exists()) {
                val changed = current != null
                reset()
                return PollResult(if (changed) PollStatus.UPDATED else PollStatus.ABSENT, null)
            }
            if (!file.canRead()) {
                return PollResult(PollStatus.UNREADABLE, current, "路线文件无读取权限: ${file.absolutePath}")
            }
            val mod = file.lastModified()
            val len = file.length()
            if (!DjiNavMapEligibility.isRouteFileFresh(mod, nowWallMs)) {
                val changed = current != null
                reset()
                return PollResult(if (changed) PollStatus.UPDATED else PollStatus.STALE, null, "路线文件已过期")
            }
            if (mod == lastModified && len == lastLength && current != null) {
                return PollResult(PollStatus.UNCHANGED, current)
            }
            if (len <= 0L || len > MAX_FILE_BYTES) {
                return PollResult(PollStatus.INVALID, current, "路线文件大小异常: $len")
            }
            val buf = readAll(file, len.toInt())
                ?: return PollResult(PollStatus.UNREADABLE, current, "读取路线文件失败")
            val parsed = try {
                parse(buf, mod, len)
            } catch (_: Throwable) {
                null
            }
            return if (parsed != null) {
                current = parsed
                lastModified = mod
                lastLength = len
                PollResult(PollStatus.UPDATED, parsed)
            } else {
                PollResult(PollStatus.INVALID, current, "路线文件解析校验未通过")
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
        val lat: Double,
        val lon: Double,
        val distance: Int,
        val type: Int,
        val value1: Int,
        val isCamera: Boolean,
    )

    fun parse(data: ByteArray, modifiedMs: Long = 0L, fileLen: Long = data.size.toLong()): NavMapRoute? {
        if (data.isEmpty() || data.size > MAX_FILE_BYTES) return null
        var protoId = 0L
        var pathId = 0L
        var checkCode = 0L

        val flatPts = ArrayList<Double>(1024)
        val ptLinkList = ArrayList<Int>(512)
        val links = ArrayList<NavMapLink>(128)
        val markers = ArrayList<NavMapMarker>(64)
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY

        var cumRouteM = 0.0
        val root = ProtoCursor(data, 0, data.size)
        while (root.hasNext()) {
            val tag = root.readVarint()
            if (tag <= 0L) break
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when {
                fn == 1 && wt == 0 -> protoId = root.readVarint()
                fn == 2 && wt == 0 -> pathId = root.readVarint()
                fn == 9 && wt == 0 -> checkCode = root.readVarint()
                fn == 6 && wt == 2 -> {
                    val end = root.readDelimitedEnd() ?: break
                    val sc = ProtoCursor(data, root.pos, end)
                    var stepLen = 0
                    val stepCumStart = cumRouteM

                    while (sc.hasNext()) {
                        val st = sc.readVarint()
                        if (st <= 0L) break
                        val sfn = (st ushr 3).toInt()
                        val swt = (st and 7L).toInt()
                        when {
                            sfn == 2 && swt == 0 -> stepLen = max(0, sc.readVarint().toInt())
                            sfn == 8 && swt == 2 -> {
                                val lend = sc.readDelimitedEnd() ?: break
                                val lc = ProtoCursor(data, sc.pos, lend)
                                val linkIdx = links.size
                                var linkLen = 0
                                var linkName = ""
                                val linkStartPt = flatPts.size / 2
                                val linkCumStart = cumRouteM
                                var linkMarkers: ArrayList<RawMarker>? = null

                                while (lc.hasNext()) {
                                    val lt = lc.readVarint()
                                    if (lt <= 0L) break
                                    val lfn = (lt ushr 3).toInt()
                                    val lwt = (lt and 7L).toInt()
                                    when {
                                        lfn == 2 && lwt == 0 -> linkLen = max(0, lc.readVarint().toInt())
                                        lfn == 6 && lwt == 2 -> {
                                            val send = lc.readDelimitedEnd() ?: break
                                            val sl = send - lc.pos
                                            if (sl > 0) {
                                                linkName = String(data, lc.pos, sl, StandardCharsets.UTF_8).trim()
                                            }
                                            lc.pos = send
                                        }
                                        lfn == 17 && lwt == 2 -> {
                                            val pend = lc.readDelimitedEnd() ?: break
                                            val gp = parseGps(data, lc.pos, pend)
                                            lc.pos = pend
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
                                            val mend = lc.readDelimitedEnd() ?: break
                                            val rm = parseRawMarker(data, lc.pos, mend, lfn == 19)
                                            lc.pos = mend
                                            if (rm != null) {
                                                if (linkMarkers == null) linkMarkers = ArrayList(4)
                                                linkMarkers.add(rm)
                                            }
                                        }
                                        else -> lc.skip(lwt)
                                    }
                                }

                                val linkEndPt = flatPts.size / 2
                                val linkCumEnd = linkCumStart + linkLen
                                cumRouteM = linkCumEnd
                                links.add(NavMapLink(linkName, linkStartPt, linkEndPt))
                                linkMarkers?.forEach { rm ->
                                    val clampedDist = if (linkLen > 0) rm.distance.coerceIn(0, linkLen) else max(0, rm.distance)
                                    val routeDist = linkCumStart + clampedDist
                                    markers.add(
                                        NavMapMarker(
                                            lat = rm.lat,
                                            lon = rm.lon,
                                            type = rm.type,
                                            value1 = rm.value1,
                                            linkIdx = linkIdx,
                                            routeDistM = routeDist,
                                            isCamera = rm.isCamera,
                                            label = if (rm.isCamera) cameraTypeLabel(rm.type) else facilityTypeLabel(rm.type),
                                            isSpeedCamera = rm.isCamera && isSpeedCamera(rm.type),
                                        ),
                                    )
                                }
                                sc.pos = lend
                            }
                            else -> sc.skip(swt)
                        }
                    }

                    val stepCumEnd = if (cumRouteM > stepCumStart) cumRouteM else stepCumStart + stepLen
                    cumRouteM = stepCumEnd
                    root.pos = end
                }
                else -> root.skip(wt)
            }
        }

        // 严格头部校验：拒绝截断文件或非 GlobalRoute 协议数据
        if (protoId != EXPECTED_PROTO_ID || checkCode != EXPECTED_CHECK_CODE) return null
        val ptCount = flatPts.size / 2
        if (ptCount < 2) return null

        val arr = DoubleArray(ptCount * 2) { flatPts[it] }
        val ptLinks = IntArray(ptCount) { ptLinkList[it] }
        val polyDist = DoubleArray(ptCount)
        for (i in 1 until ptCount) {
            polyDist[i] = polyDist[i - 1] + NavMapProjection.approxDistM(
                arr[(i - 1) * 2], arr[(i - 1) * 2 + 1], arr[i * 2], arr[i * 2 + 1],
            )
        }
        val revToken = (modifiedMs shl 16) xor fileLen xor pathId

        return NavMapRoute(
            pathId = pathId,
            latLons = arr,
            ptPolyDistM = polyDist,
            ptLinkIdx = ptLinks,
            pointCount = ptCount,
            minLat = minLat,
            maxLat = maxLat,
            minLon = minLon,
            maxLon = maxLon,
            links = links,
            markers = markers,
            revisionToken = revToken,
        )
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

    private fun parseGps(data: ByteArray, start: Int, end: Int): DoubleArray? {
        val c = ProtoCursor(data, start, end)
        var lat = Double.NaN
        var lon = Double.NaN
        while (c.hasNext()) {
            val tag = c.readVarint()
            if (tag <= 0L) break
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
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
        var gp: DoubleArray? = null
        while (c.hasNext()) {
            val tag = c.readVarint()
            if (tag <= 0L) break
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when {
                fn == 1 && wt == 0 -> dist = max(0, c.readVarint().toInt())
                fn == 2 && wt == 0 -> type = c.readVarint().toInt()
                fn == 3 && wt == 0 -> v1 = c.readVarint().toInt()
                fn == 5 && wt == 2 -> {
                    val pend = c.readDelimitedEnd() ?: break
                    gp = parseGps(data, c.pos, pend)
                    c.pos = pend
                }
                else -> c.skip(wt)
            }
        }
        val coord = gp ?: return null
        return RawMarker(coord[0], coord[1], dist, type, v1, isCamera)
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

        /** 防整型溢出读取 length-delimited 结束位置；非法负长度或超界返回 null。 */
        fun readDelimitedEnd(): Int? {
            val len = readVarint()
            if (len < 0L || len > (end - pos).toLong()) {
                pos = end
                return null
            }
            return pos + len.toInt()
        }

        fun readFloat(): Float {
            if (end - pos < 4) {
                pos = end
                return 0f
            }
            val bits = (buf[pos].toInt() and 0xFF) or
                ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                ((buf[pos + 2].toInt() and 0xFF) shl 16) or
                ((buf[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return java.lang.Float.intBitsToFloat(bits)
        }

        fun readDouble(): Double {
            if (end - pos < 8) {
                pos = end
                return 0.0
            }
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
                1 -> pos = min(end, pos + min(8, end - pos))
                2 -> {
                    val target = readDelimitedEnd()
                    pos = target ?: end
                }
                5 -> pos = min(end, pos + min(4, end - pos))
                else -> pos = end
            }
        }
    }
}
