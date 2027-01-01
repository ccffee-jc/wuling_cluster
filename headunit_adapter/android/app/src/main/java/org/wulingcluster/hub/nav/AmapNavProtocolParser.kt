package org.wulingcluster.hub.nav

import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverRoad
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavRouteOverviewData
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import java.util.Collections
import kotlin.math.abs

/** 键-值抽象，隔离 Android Bundle，便于纯 JVM 单测。 */
interface NavExtraReader {
    fun getString(key: String): String?
    fun getInt(key: String): Int?
    fun getLong(key: String): Long?
    fun getDouble(key: String): Double?
    fun getBoolean(key: String): Boolean?
    fun contains(key: String): Boolean
    fun getValue(key: String): Any? = getString(key)
}

/** 基于 Map 的纯 Kotlin 键值读取器，兼用于单测与低可信广播安全拷贝。 */
class MapNavExtraReader(private val values: Map<String, Any?>) : NavExtraReader {
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun getValue(key: String): Any? = values[key]

    override fun getString(key: String): String? = when (val v = values[key]) {
        is String -> v
        is Number -> v.toString()
        is Boolean -> v.toString()
        else -> null
    }

    override fun getInt(key: String): Int? = when (val v = values[key]) {
        is Int -> v
        is Long -> v.toInt()
        is Short -> v.toInt()
        is Byte -> v.toInt()
        is Float -> if (v.isFinite()) v.toInt() else null
        is Double -> if (v.isFinite()) v.toInt() else null
        is Boolean -> if (v) 1 else 0
        is String -> v.trim().let { s ->
            s.toIntOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
        }
        else -> null
    }

    override fun getLong(key: String): Long? = when (val v = values[key]) {
        is Long -> v
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Byte -> v.toLong()
        is Float -> if (v.isFinite()) v.toLong() else null
        is Double -> if (v.isFinite()) v.toLong() else null
        is Boolean -> if (v) 1L else 0L
        is String -> v.trim().let { s ->
            s.toLongOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
        }
        else -> null
    }

    override fun getDouble(key: String): Double? = when (val v = values[key]) {
        is Double -> if (v.isFinite()) v else null
        is Float -> if (v.isFinite()) v.toDouble() else null
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    override fun getBoolean(key: String): Boolean? = when (val v = values[key]) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> when (v.trim().lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
        else -> null
    }
}

enum class NavStateKind {
    NAV_START,
    NAV_STOP,
    CRUISE_START,
    CRUISE_STOP,
    AUTO_STATUS, // 9.5 AIDL 独立码表，不套用 EXTRA_STATE 的启停枚举
    OTHER,
}

sealed interface ParsedNavEvent {
    val source: NavChannelSource
    val protocolId: Int
    val oemBroadcast: Boolean get() = false

    data class GuideUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val guide: NavGuideData,
        val location: NavLocationData? = null,
        val camera: NavCameraAlertData? = null,
        val isNavigationPacket: Boolean = true,
        val guideType: Int = -1,
        // icon/newIcon 是同一条指令的两种编码。只允许整组缺失时短暂补全，绝不跨包拼接。
        val hasTurnFields: Boolean = guide.turnIcon > 0 || guide.newTurnIcon > 0 || guide.roundAboutNum > 0,
        val hasRoundabout: Boolean = guide.roundAboutNum > 0,
        val hasNextRoad: Boolean = true,
        val hasSegmentDistance: Boolean = true,
        override val oemBroadcast: Boolean = false,
        // PSMap 附加回调只补充当前引导，不续期，也不能启动导航。
        val partialGuide: Boolean = false,
    ) : ParsedNavEvent

    data class StateUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val rawState: Int,
        val kind: NavStateKind,
        val isSimulation: Boolean = false,
        val curRoadName: String = "",
        val location: NavLocationData? = null,
        override val oemBroadcast: Boolean = false,
        val crossMapFlag: Int? = null,
    ) : ParsedNavEvent

    data class LanesUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val lanes: NavLaneData,
        val singleDirAdvisedMask: Int = 0,
        val hasNaviLaneSignature: Boolean = false,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class ManeuverVectorUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val maneuver: NavManeuverVectorData,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class TmcUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val tmc: NavTmcData,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class RouteOverviewUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val overview: NavRouteOverviewData,
        val initialTmc: NavTmcData? = null,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class TrafficLightUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val light: NavTrafficLightData,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class CameraUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val camera: NavCameraAlertData,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class SafetyFacilityUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val safety: NavSafetyAlertData,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class LocationUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val location: NavLocationData,
        val curRoadName: String = "",
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class RoadNameUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val curRoadName: String,
        override val oemBroadcast: Boolean = false,
    ) : ParsedNavEvent

    data class UnhandledPacket(
        override val source: NavChannelSource,
        override val protocolId: Int,
    ) : ParsedNavEvent
}

/**
 * 高德车机版 9.5 官方协议双通道（AIDL JSON + 标准广播）纯解析器。
 * 不依赖 Android Binder/Context，仅依赖 org.json.JSONObject 与 NavExtraReader。
 */
object AmapNavProtocolParser {

    const val MAX_JSON_LENGTH = 256 * 1024
    const val MAX_VECTOR_POINTS = 64
    const val UNKNOWN_LANE_ICON = -1
    private const val MAX_MANEUVER_ROADS = 32
    private const val MAX_LANES = 16
    private const val MAX_TRAFFIC_LIGHTS = 8
    private const val MAX_RAW_TRAFFIC_LIGHTS = 64

    /** 高德 80189 及广播红绿灯扩展的已知原始灯态集合：-1=黄灯/过渡、0=无（显式灭灯）、1=红、2/3/5/6=黄、4=绿。 */
    private val KNOWN_RAW_LIGHT_STATUSES = -1..6
    private const val INVALID_LIGHT_FIELD = Int.MIN_VALUE

    /** 高德 80189 实测黄灯/过渡态原始 status：黄灯期间出现，dir=0，redLightCountDownSeconds 为黄灯余秒。 */
    private const val RAW_STATUS_TRANSITION = -1
    private const val MAX_TMC_ITEMS = 64
    private const val MAX_STREET_NAMES = 32
    private const val MAX_STRING_LEN = 128
    private const val MAX_STREET_LEN = 64

    // AIDL 协议号
    const val PROTO_ROUTE_OVERVIEW = 30005
    const val PROTO_STATE = 30200
    const val PROTO_LOC_ALT = 30201
    const val PROTO_GUIDE = 30407
    const val PROTO_LANES = 30424
    const val PROTO_SAFETY_FACILITY = 30425
    const val PROTO_MANEUVER_VECTOR = 30426
    const val PROTO_TMC = 30435
    const val PROTO_OPEN_TMC = 30436
    const val PROTO_CUR_ROAD = 80057
    const val PROTO_LOCATION = 80063
    const val PROTO_CAMERA = 80105
    const val PROTO_TRAFFIC_LIGHT = 80189

    // 标准广播 KEY_TYPE
    const val BC_GUIDE = 10001
    const val BC_STATE = 10019
    const val BC_CUR_ROAD = 10056
    const val BC_CRUISE_INFO = 10065
    const val BC_LOCATION = 12110
    const val BC_LANES = 13011
    const val BC_TRAFFIC_LIGHT = 13012
    const val BC_CAMERA = 13019
    const val BC_EXT_CONFIG = 60021
    const val BC_ROUTE_OR_TMC = 60073

    const val ACTION_AMAP_BROADCAST = "AUTONAVI_STANDARD_BROADCAST_SEND"
    const val KEY_TYPE = "KEY_TYPE"

    fun parseAidlJson(
        rawJson: String,
        source: NavChannelSource = NavChannelSource.AIDL,
        depth: Int = 0,
    ): ParsedNavEvent? {
        if (depth > 1 || rawJson.isBlank() || rawJson.length > MAX_JSON_LENGTH) return null
        if (source == NavChannelSource.BROADCAST && !boundedJson(rawJson)) return null
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val protocolId = if (source == NavChannelSource.BROADCAST) root.protocolId() ?: return null
        else optIntFlex(root, "protocolId", "protocol_id", "requestProtocolId").takeIf { it > 0 } ?: return null
        return parseJsonProtocol(root, source, protocolId)
    }

    private fun JSONObject.hasProtocolId() = has("protocolId") || has("protocol_id") || has("requestProtocolId")

    private fun JSONObject.protocolId() =
        (strictInt("protocolId") ?: strictInt("protocol_id") ?: strictInt("requestProtocolId"))?.takeIf { it > 0 }

    private fun parseJsonProtocol(root: JSONObject, source: NavChannelSource, protocolId: Int): ParsedNavEvent {
        val dataObj = extractDataObject(root) ?: run {
            if (source == NavChannelSource.BROADCAST && root.has("data")) {
                return ParsedNavEvent.UnhandledPacket(source, protocolId)
            }
            root
        }
        return when (protocolId) {
            PROTO_GUIDE -> parseAidlGuide(dataObj, source, protocolId)
            PROTO_STATE -> parseAidlState(root, dataObj, source, protocolId)
            PROTO_LANES -> parseAidlLanes(dataObj, source, protocolId)
            PROTO_MANEUVER_VECTOR -> parseAidlManeuverVector(dataObj, source, protocolId)
            PROTO_TMC -> parseAidlTmc(dataObj, source, protocolId)
            PROTO_ROUTE_OVERVIEW -> parseAidlRouteOverview(dataObj, source, protocolId)
            PROTO_TRAFFIC_LIGHT -> parseAidlTrafficLight(dataObj, source, protocolId)
            PROTO_CAMERA -> parseAidlCamera(dataObj, source, protocolId)
            PROTO_SAFETY_FACILITY -> parseAidlSafetyFacility(dataObj, source, protocolId)
            PROTO_LOCATION, PROTO_LOC_ALT -> parseAidlLocation(dataObj, source, protocolId)
            PROTO_CUR_ROAD -> roadEvent(source, protocolId, dataObj.currentRoad())
            else -> ParsedNavEvent.UnhandledPacket(source = source, protocolId = protocolId)
        }
    }

    fun parseBroadcast(
        reader: NavExtraReader,
        source: NavChannelSource = NavChannelSource.BROADCAST,
    ): ParsedNavEvent? {
        val keyType = reader.getDouble(KEY_TYPE).exactInt() ?: return null
        if (keyType <= 0) return null
        val raw = reader.getValue("DATA_JSON") as? String
        val body = raw?.let { broadcastObject(it, keyType) }
        val fields = BroadcastFields(reader, body)
        val event = when (keyType) {
            BC_GUIDE -> parseBroadcastGuide(fields, source, keyType)
            BC_STATE -> parseBroadcastState(fields, source, keyType)
            BC_TRAFFIC_LIGHT -> if (isBroadcastLanePayload(fields)) {
                parseBroadcastLanes(fields, source, keyType)
            } else {
                parseBroadcastTrafficLight(fields.lightFields(), source, keyType)
            }
            BC_LANES -> parseBroadcastLanes(fields, source, keyType)
            BC_CUR_ROAD -> roadEvent(source, keyType, fields.currentRoad())
            BC_ROUTE_OR_TMC -> parseBroadcastRouteOrTmc(fields, source, keyType)
            BC_LOCATION, BC_CRUISE_INFO -> parseBroadcastLocation(fields, source, keyType)
            BC_CAMERA -> parseBroadcastCamera(fields, source, keyType)
            BC_EXT_CONFIG -> parseBroadcastExt(fields, source, keyType)
            // 若外层本身就是已知 JSON 协议号，按该编号分派；不接受任意内层协议改写 KEY_TYPE。
            PROTO_GUIDE, PROTO_STATE, PROTO_LANES, PROTO_MANEUVER_VECTOR, PROTO_TMC, PROTO_ROUTE_OVERVIEW,
            PROTO_TRAFFIC_LIGHT, PROTO_CAMERA, PROTO_SAFETY_FACILITY, PROTO_LOCATION, PROTO_LOC_ALT, PROTO_CUR_ROAD -> {
                when {
                    body != null && (!body.hasProtocolId() || body.protocolId() == keyType) ->
                        parseJsonProtocol(body, source, keyType)
                    raw != null -> ParsedNavEvent.UnhandledPacket(source, keyType)
                    keyType == PROTO_STATE -> parseBroadcastState(fields, source, keyType)
                    keyType == PROTO_GUIDE && (fields.contains("CUR_ROAD_NAME") || fields.contains("NEXT_ROAD_NAME") ||
                        fields.contains("SEG_REMAIN_DIS") || fields.contains("ROUTE_REMAIN_DIS")) ->
                        parseBroadcastGuide(fields, source, keyType)
                    else -> ParsedNavEvent.UnhandledPacket(source, keyType)
                }
            }
            else -> ParsedNavEvent.UnhandledPacket(source, keyType)
        }
        // DATA_JSON 附件沿用封装引导的来源。旧版 60021/EXT_DATA 也用于官方高德的灯组交叉确认。
        if (source != NavChannelSource.BROADCAST || body == null) return event
        return when (event) {
            is ParsedNavEvent.LanesUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.ManeuverVectorUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.TmcUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.RouteOverviewUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.TrafficLightUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.CameraUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.SafetyFacilityUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.LocationUpdate -> event.copy(oemBroadcast = true)
            is ParsedNavEvent.RoadNameUpdate -> event.copy(oemBroadcast = true)
            else -> event
        }
    }

    private fun extractDataObject(root: JSONObject): JSONObject? {
        val raw = root.opt("data") ?: return null
        return when (raw) {
            is JSONObject -> raw
            is String -> raw.takeIf { boundedJson(it, MAX_JSON_LENGTH) }
                ?.let { str -> runCatching { JSONObject(str) }.getOrNull() }
            else -> null
        }
    }

    private fun parseAidlGuide(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.GuideUpdate {
        val curRoad = d.currentRoad()
        val nextRoad = optCleanString(d, "nextRoadName")
        val nextNextRoad = optCleanString(d, "nextNextRoadName")
        val icon = optIntFlex(d, "icon").coerceAtLeast(0)
        val newIcon = optIntFlex(d, "newIcon").coerceAtLeast(0)
        val nextNextIcon = optIntFlex(d, "nextNextTurnIcon").coerceAtLeast(0)
        val segRemainDis = optIntFlex(d, "segRemainDis").coerceAtLeast(0)
        val segRemainTime = optIntFlex(d, "segRemainTime").coerceAtLeast(0)
        val nextSegRemainDis = optIntFlex(d, "nextSegRemainDis").coerceAtLeast(0)
        val routeRemainDis = optIntFlex(d, "routeRemainDis").coerceAtLeast(0)
        val routeRemainTime = optIntFlex(d, "routeRemainTime").coerceAtLeast(0)
        val routeAllDis = optIntFlex(d, "routeAllDis").coerceAtLeast(0)
        // 高德 9.5 官方字段拼写为 nextRoadProgressPrecent，同时兼容正确拼写
        val progress = optIntFlex(d, "nextRoadProgressPrecent", "nextRoadProgressPercent").coerceIn(0, 100)

        val guide = NavGuideData(
            curRoadName = curRoad,
            nextRoadName = nextRoad,
            nextNextRoadName = nextNextRoad,
            turnIcon = icon,
            newTurnIcon = newIcon,
            nextNextTurnIcon = nextNextIcon,
            roundAboutNum = optIntFlex(d, "roundAboutNum").coerceAtLeast(0),
            roundAllNum = optIntFlex(d, "roundAllNum").coerceAtLeast(0),
            roundaboutOutAngle = optIntFlex(d, "roundaboutOutAngle").coerceAtLeast(0),
            segRemainDis = segRemainDis,
            segRemainTime = segRemainTime,
            nextSegRemainDis = nextSegRemainDis,
            nextRoadProgressPercent = progress,
            routeRemainDis = routeRemainDis,
            routeRemainTime = routeRemainTime,
            routeAllDis = routeAllDis,
            etaText = optCleanString(d, "etaText"),
            routeRemainTrafficLightNum = optIntFlex(d, "routeRemainTrafficLightNum").coerceAtLeast(0),
            exitNameInfo = optCleanString(d, "exitNameInfo"),
            exitDirectionInfo = optCleanString(d, "exitDirectionInfo"),
            sapaName = optCleanString(d, "sapaName"),
            sapaDist = optIntFlex(d, "sapaDist").coerceAtLeast(0),
            sapaType = optIntFlex(d, "sapaType").coerceAtLeast(0),
            endPoiName = optCleanString(d, "endPOIName", "endPoiName"),
            limitedSpeed = optIntFlex(d, "limitedSpeed").coerceAtLeast(0),
            roadType = optIntFlex(d, "roadType").coerceAtLeast(0),
            routeAllTime = d.strictInt("routeAllTime")?.takeIf { it >= 0 },
            nextSegRemainTime = d.strictInt("nextSegRemainTime")?.takeIf { it >= 0 },
            curSegNum = d.strictInt("curSegNum")?.takeIf { it >= 0 },
            mapSpeed = d.strictInt("curSpeed")?.takeIf { it >= 0 },
            roadSpeedRaw = d.strictInt("curRoadSpeed")?.takeIf { it >= 0 },
            source = source,
        )

        val lat = optDoubleFlex(d, "carLatitude")
        val lon = optDoubleFlex(d, "carLongitude")
        val bearing = normalizeBearing(optDoubleFlex(d, "carDirection") ?: 0.0)
        val speed = (optDoubleFlex(d, "curSpeed") ?: 0.0).coerceAtLeast(0.0).toFloat()
        val location = if (isValidLatLon(lat, lon)) {
            NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = bearing,
                speedKmh = speed,
                source = source,
            )
        } else {
            null
        }

        val camera = readCamera(source, json = d)

        val guideType = optIntFlex(d, "type", defaultValue = -1)
        val isNavPacket = guideType != 2 &&
            (segRemainDis > 0 || routeRemainDis > 0 || nextRoad.isNotEmpty())
        return ParsedNavEvent.GuideUpdate(
            source = source,
            protocolId = protocolId,
            guide = guide,
            location = location,
            camera = camera,
            isNavigationPacket = isNavPacket,
            guideType = guideType,
            hasTurnFields = d.has("icon") || d.has("newIcon"),
            hasRoundabout = d.has("roundAboutNum"),
            hasNextRoad = d.has("nextRoadName"),
            hasSegmentDistance = d.has("segRemainDis"),
            oemBroadcast = source == NavChannelSource.BROADCAST,
        )
    }

    private fun parseAidlState(
        root: JSONObject,
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val rawState = if (source == NavChannelSource.BROADCAST) {
            d.strictInt("EXTRA_STATE") ?: d.strictInt("state") ?: d.strictInt("extraState") ?: Int.MIN_VALUE
        } else optIntFlex(d, "EXTRA_STATE", "state", "extraState", defaultValue = Int.MIN_VALUE)
        if (rawState != Int.MIN_VALUE) {
            return mapStateEvent(source, protocolId, rawState).copy(
                curRoadName = d.currentRoad(), oemBroadcast = source == NavChannelSource.BROADCAST,
            )
        }

        // 9.5 正常导航也周期发送 autoStatus=12，不能按旧版 state=12 结束导航。
        // 仅接受 AIDL 的成功状态通知；整数文本可兼容，但不截断小数为启停提示。
        val autoStatus = d.strictInt("autoStatus")
        if (source != NavChannelSource.AIDL || autoStatus == null ||
            (root.has("messageType") && root.optString("messageType") != "dispatch") ||
            (root.has("statusCode") && root.strictInt("statusCode") != 200) ||
            (d.has("resultCode") && d.strictInt("resultCode") != 10000)
        ) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        return ParsedNavEvent.StateUpdate(source, protocolId, autoStatus, NavStateKind.AUTO_STATUS)
    }

    private fun JSONObject.strictInt(key: String): Int? = when (val value = opt(key)) {
        is Int -> value
        is Long, is String -> value.toString().trim().toIntOrNull()
        else -> null
    }

    private fun mapStateEvent(source: NavChannelSource, protocolId: Int, rawState: Int): ParsedNavEvent.StateUpdate =
        when (rawState) {
            8 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.NAV_START, isSimulation = false)
            10, 34 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.NAV_START, isSimulation = true)
            9, 11, 12, 35 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.NAV_STOP, isSimulation = false)
            24 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.CRUISE_START, isSimulation = false)
            25 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.CRUISE_STOP, isSimulation = false)
            else -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.OTHER, isSimulation = false)
        }

    private data class ParsedLaneArray(
        val items: List<NavLaneItem>,
        val singleDirAdvisedMask: Int,
        val hasNaviLaneSignature: Boolean,
    )

    private fun parseAidlLanes(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val array = d.optJSONArray("trafficLaneInfos")
            ?: d.optJSONArray("laneInfos")
            ?: d.optJSONArray("lanes")
            ?: d.optJSONArray("drive_way_info")
        val flag = when {
            source == NavChannelSource.BROADCAST -> optExplicitBoolOrNull(d, "trafficLaneEnabled", "enabled", "drive_way_enabled")
            d.has("trafficLaneEnabled") || d.has("enabled") || d.has("drive_way_enabled") ->
                optBoolFlex(d, "trafficLaneEnabled", "enabled", "drive_way_enabled")
            else -> null
        }
        return laneEvent(array, flag, source, protocolId)
    }

    private fun laneEvent(
        array: JSONArray?,
        flag: Boolean?,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val broadcast = source == NavChannelSource.BROADCAST
        val parsed = parseLaneArray(if (flag == false) null else array, strictIcons = broadcast)
        // 未携带车道、格式错误或整组无有效图标均不得清除旧提示。混合数组保留未知图标占位。
        if (broadcast && flag != false && (array == null ||
                (array.length() != 0 && parsed.items.none { it.icon >= 0 }))) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        val enabled = flag ?: parsed.items.isNotEmpty()
        val effectiveEnabled = enabled && parsed.items.isNotEmpty()
        return ParsedNavEvent.LanesUpdate(
            source = source,
            protocolId = protocolId,
            lanes = NavLaneData(
                enabled = effectiveEnabled,
                items = if (enabled) parsed.items else emptyList(),
                source = source,
            ),
            singleDirAdvisedMask = if (effectiveEnabled) parsed.singleDirAdvisedMask else 0,
            hasNaviLaneSignature = if (effectiveEnabled) parsed.hasNaviLaneSignature else false,
        )
    }

    private fun parseLaneArray(array: JSONArray?, strictIcons: Boolean): ParsedLaneArray {
        if (array == null || array.length() == 0) {
            return ParsedLaneArray(emptyList(), singleDirAdvisedMask = 0, hasNaviLaneSignature = false)
        }
        val count = array.length().coerceAtMost(MAX_LANES)
        val items = ArrayList<NavLaneItem>(count)
        var singleDirAdvisedMask = 0
        var hasNaviLaneSignature = false
        for (i in 0 until count) {
            val obj = array.optJSONObject(i) ?: continue
            val laneNo = optIntFlex(obj, "trafficLaneNo", "laneNo", "drive_way_number", defaultValue = i)
            // 保留未知图标标识 -1，严禁 coerceAtLeast(0) 误转成直行(0)；0..89 合成码按真值表规范化，>89 原样透传交由渲染层降级
            val rawIcon = optLaneIcon(
                obj, strictIcons,
                "trafficLaneIcon",
                "icon",
                "laneIcon",
                "trafficLaneBackIcon",
                "drive_way_lane_Back_icon",
            )
            val explicitAdvised = optBoolFlex(obj, "trafficLaneAdvised", "advised", "isAdvised", "recommend")
            val rawLaneType = optIntFlex(obj, "trafficLaneType", "laneType").coerceAtLeast(0)
            val extended = optIntFlex(obj, "trafficLaneExtended", "extended", "trafficLaneExt").coerceAtLeast(0)
            val itemIndex = items.size
            if (rawIcon in 15..29 || rawIcon in 56..62) {
                singleDirAdvisedMask = singleDirAdvisedMask or (1 shl itemIndex)
            }
            if (rawIcon in 0..14 || rawIcon in 30..55 || rawIcon in 63..83) {
                hasNaviLaneSignature = true
            }
            items.add(normalizeLaneItem(laneNo, rawIcon, explicitAdvised, rawLaneType, extended))
        }
        return ParsedLaneArray(
            items = items,
            singleDirAdvisedMask = singleDirAdvisedMask,
            hasNaviLaneSignature = hasNaviLaneSignature,
        )
    }

    /**
     * 将高德 9.5 `30424` / `EXTRA_DRIVE_WAY` 下发的 `0..89` 合成图标码规范化为内部标准 `landBack` 枚举、
     * 推荐态与特殊车道类型（依据官方 `libhsl.so::InitLandList()` 真值表）。
     */
    internal fun normalizeLaneItem(
        laneNo: Int,
        rawIcon: Int,
        explicitAdvised: Boolean,
        rawLaneType: Int,
        extended: Int = 0,
    ): NavLaneItem {
        val safeLaneType = rawLaneType.coerceAtLeast(0)
        val safeExtended = extended.coerceAtLeast(0)
        val icon: Int
        val advised: Boolean
        val defaultLaneType: Int
        when {
            rawIcon < 0 -> {
                icon = UNKNOWN_LANE_ICON
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon in 0..14 -> {
                icon = rawIcon
                advised = explicitAdvised
                defaultLaneType = 0
            }
            // 15..29 既对应巡航态 front=-1 也对应导航单向推荐 front=back，必须信任显式 advised
            rawIcon in 15..29 -> {
                icon = rawIcon - 15
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon in 30..48 -> {
                icon = when (rawIcon) {
                    30, 31 -> 2
                    32, 33 -> 4
                    34, 35 -> 6
                    36, 37, 38 -> 7
                    39, 40 -> 9
                    41, 42 -> 10
                    43, 44 -> 11
                    45, 46 -> 12
                    else -> 14 // 47, 48
                }
                advised = true
                defaultLaneType = 0
            }
            rawIcon in 49..53 -> {
                icon = rawIcon - 33
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon == 54 || rawIcon == 61 -> {
                icon = 21
                advised = explicitAdvised
                defaultLaneType = 1
            }
            rawIcon == 55 || rawIcon == 62 -> {
                icon = 23
                advised = explicitAdvised
                defaultLaneType = 3
            }
            rawIcon in 56..60 -> {
                icon = rawIcon - 40
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon in 63..70 -> {
                advised = true
                when (rawIcon) {
                    63 -> {
                        icon = 0
                        defaultLaneType = 0
                    }
                    64 -> {
                        icon = 1
                        defaultLaneType = 0
                    }
                    65 -> {
                        icon = 3
                        defaultLaneType = 0
                    }
                    66 -> {
                        icon = 5
                        defaultLaneType = 0
                    }
                    67 -> {
                        icon = 8
                        defaultLaneType = 0
                    }
                    68 -> {
                        icon = 13
                        defaultLaneType = 0
                    }
                    69 -> {
                        icon = 21
                        defaultLaneType = 1
                    }
                    else -> { // 70
                        icon = 23
                        defaultLaneType = 3
                    }
                }
            }
            rawIcon in 71..83 -> {
                icon = when (rawIcon) {
                    71, 72, 73 -> 16
                    74, 75 -> 17
                    76, 77, 78 -> 18
                    79, 80, 81 -> 19
                    else -> 20 // 82, 83
                }
                advised = true
                defaultLaneType = 0
            }
            rawIcon == 85 -> {
                icon = 25
                advised = explicitAdvised
                defaultLaneType = 2
            }
            rawIcon == 88 -> {
                icon = 24
                advised = explicitAdvised
                defaultLaneType = 5
            }
            rawIcon == 89 -> {
                // 实车 9.5 抓包（30424/13012_DRIVEWAY）：icon 89 为「未划线车道」（地图不画导向箭头/无标线），
                // 原真值表默认 laneType=6(ETC) 会导致 Hub 在普通路口给未划线车道画 ETC 徽标（与地图不符）。
                // ETC 车道类型由显式 trafficLaneType=6 表达，不再由 icon 89 推断。
                icon = 22
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon == 84 || rawIcon == 86 || rawIcon == 87 -> {
                icon = UNKNOWN_LANE_ICON
                advised = explicitAdvised
                defaultLaneType = 0
            }
            // > 89（如 255）保持原值透传，由下游渲染层判定未知并降级跳过
            else -> {
                icon = rawIcon
                advised = explicitAdvised
                defaultLaneType = 0
            }
        }
        val laneType = if (safeLaneType == 0 && defaultLaneType != 0) defaultLaneType else safeLaneType
        return NavLaneItem(
            laneNo = laneNo,
            icon = icon,
            advised = advised,
            laneType = laneType,
            extended = safeExtended,
        )
    }

    private fun optLaneIcon(obj: JSONObject, strict: Boolean, vararg keys: String): Int {
        for (k in keys) {
            val parsed = if (strict) optDoubleFlex(obj, k).exactInt() ?: continue
                else optIntFlex(obj, k, defaultValue = Int.MIN_VALUE)
            if (parsed >= 0) return parsed
        }
        return UNKNOWN_LANE_ICON
    }

    private fun parseAidlManeuverVector(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.ManeuverVectorUpdate {
        val iconId = optIntFlex(d, "iconId", "iconID", "turnIcon").coerceAtLeast(0)
        val aroundNum = optIntFlex(d, "aroundNum", "roundAboutNum").coerceAtLeast(0)
        val roadArray = d.optJSONArray("iconRoadInfoList")
        val roads = ArrayList<NavManeuverRoad>()
        if (roadArray != null) {
            val roadCount = roadArray.length().coerceAtMost(MAX_MANEUVER_ROADS)
            for (i in 0 until roadCount) {
                val obj = roadArray.optJSONObject(i) ?: continue
                val roadType = optIntFlex(obj, "roadType")
                val roadUsage = optIntFlex(obj, "roadUsage")
                val points = parseVectorPoints(obj.opt("vectorPoints"))
                if (points.size >= 2) {
                    roads.add(
                        NavManeuverRoad(
                            roadType = roadType,
                            roadUsage = roadUsage,
                            vectorPoints = points,
                        ),
                    )
                }
            }
        }
        val hash = computeManeuverHash(iconId, aroundNum, roads)
        return ParsedNavEvent.ManeuverVectorUpdate(
            source = source,
            protocolId = protocolId,
            maneuver = NavManeuverVectorData(
                iconId = iconId,
                aroundNum = aroundNum,
                roads = roads,
                contentHash = hash,
                source = source,
            ),
        )
    }

    /** 将坐标序列裁至最多 64 点（128 个 Int，严格保证 x/y 成对偶数长度）。 */
    private fun parseVectorPoints(raw: Any?): IntArray {
        val maxCoords = MAX_VECTOR_POINTS * 2
        val coords = ArrayList<Int>()
        when (raw) {
            is JSONArray -> {
                for (i in 0 until raw.length()) {
                    if (coords.size >= maxCoords) break
                    when (val elem = raw.opt(i)) {
                        is Number -> coords.add(elem.toInt())
                        is String -> elem.trim().toIntOrNull()?.let { coords.add(it) }
                        is JSONObject -> {
                            val x = optIntFlex(elem, "x", "X", defaultValue = Int.MIN_VALUE)
                            val y = optIntFlex(elem, "y", "Y", defaultValue = Int.MIN_VALUE)
                            if (x != Int.MIN_VALUE && y != Int.MIN_VALUE && coords.size + 1 < maxCoords) {
                                coords.add(x)
                                coords.add(y)
                            }
                        }
                    }
                }
            }
            is String -> {
                val tokens = raw.split(',', ';', ' ')
                for (tok in tokens) {
                    if (coords.size >= maxCoords) break
                    val n = tok.trim().toIntOrNull() ?: continue
                    coords.add(n)
                }
            }
            else -> return IntArray(0)
        }
        val evenLen = (coords.size.coerceAtMost(maxCoords)) and 1.inv()
        if (evenLen <= 0) return IntArray(0)
        return IntArray(evenLen) { coords[it] }
    }

    internal fun computeManeuverHash(
        iconId: Int,
        aroundNum: Int,
        roads: List<NavManeuverRoad>,
    ): Int {
        var h = 17
        h = 31 * h + iconId
        h = 31 * h + aroundNum
        for (r in roads) {
            h = 31 * h + r.roadType
            h = 31 * h + r.roadUsage
            h = 31 * h + r.vectorPoints.contentHashCode()
        }
        return h
    }

    private fun parseAidlTmc(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val flag = when {
            source == NavChannelSource.BROADCAST -> optExplicitBoolOrNull(d, "tmcEnabled", "enabled")
            d.has("tmcEnabled") || d.has("enabled") -> optBoolFlex(d, "tmcEnabled", "enabled")
            else -> null
        }
        return tmcEvent(
            d.optJSONArray("tmcInfoList") ?: d.optJSONArray("tmcList"), flag, source, protocolId,
            optIntFlex(d, "totalDistance", "totalDis").coerceAtLeast(0),
            optIntFlex(d, "remainDistance", "remainDis").coerceAtLeast(0),
            optIntFlex(d, "finishDistance", "finishDis").coerceAtLeast(0),
        )
    }

    private fun tmcEvent(
        array: JSONArray?,
        flag: Boolean?,
        source: NavChannelSource,
        protocolId: Int,
        totalDistance: Int = 0,
        remainDistance: Int = 0,
        finishDistance: Int = 0,
    ): ParsedNavEvent {
        val broadcast = source == NavChannelSource.BROADCAST
        val items = if (flag == false) emptyList() else parseTmcArray(array, totalDistance, strict = broadcast)
        if (broadcast && flag != false && (array == null || (array.length() != 0 && items.isEmpty()))) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        val enabled = if (broadcast) items.isNotEmpty() else flag ?: items.isNotEmpty()
        return ParsedNavEvent.TmcUpdate(
            source = source,
            protocolId = protocolId,
            tmc = NavTmcData(
                enabled = enabled,
                totalDistance = totalDistance,
                remainDistance = remainDistance,
                finishDistance = finishDistance,
                items = items,
                source = source,
            ),
        )
    }

    private fun parseTmcArray(array: JSONArray?, totalDistance: Int, strict: Boolean = false): List<NavTmcItem> {
        if (array == null || array.length() == 0) return emptyList()
        val count = array.length().coerceAtMost(MAX_TMC_ITEMS)
        val items = ArrayList<NavTmcItem>(count)
        for (i in 0 until count) {
            val obj = array.optJSONObject(i) ?: continue
            val status = if (strict) {
                optDoubleFlex(obj, "status", "tmcStatus", "tmc_status").exactInt()?.takeIf { it >= 0 } ?: continue
            } else optIntFlex(obj, "status", "tmcStatus", "tmc_status").coerceAtLeast(0)
            val dist = optIntFlex(obj, "distance", "tmcDis", "tmcDistance", "tmc_distance", "length").coerceAtLeast(0)
            val rawPct = optDoubleFlex(obj, "percent", "tmcPercent", "tmc_percent", "ratio")
            if (strict && dist <= 0 && (rawPct == null || rawPct <= 0.0)) continue
            val pct = when {
                rawPct != null && rawPct > 1.0 -> (rawPct / 100.0).coerceIn(0.0, 1.0).toFloat()
                rawPct != null && rawPct > 0.0 -> rawPct.coerceIn(0.0, 1.0).toFloat()
                totalDistance > 0 && dist > 0 -> (dist.toFloat() / totalDistance.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
            items.add(NavTmcItem(status = status, distance = dist, percent = pct))
        }
        return items
    }

    private fun parseAidlRouteOverview(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val routeInfos = d.optJSONArray("protocolRouteInfos")
        val target = if (routeInfos != null && routeInfos.length() > 0) {
            routeInfos.optJSONObject(0) ?: d
        } else {
            d
        }
        val streetArr = target.optJSONArray("streetNames")
        val streets = parseStreetNames(streetArr)
        val totalDistance = optIntFlex(target, "distance", "totalDistance").coerceAtLeast(0)
        val totalTime = optIntFlex(target, "time", "totalTime").coerceAtLeast(0)
        val trafficLights = optIntFlex(target, "trafficLights", "trafficLightNum").coerceAtLeast(0)
        val tolls = optIntFlex(target, "tolls", "tollCost").coerceAtLeast(0)
        val endPoiName = optCleanString(target, "endPOIName", "endPoiName")
            .ifEmpty { optCleanString(d, "endPOIName", "endPoiName") }
        val initialTmc = parseTmcSegments(target.opt("tmcSegments") ?: d.opt("tmcSegments"), totalDistance, source)
        if (streets.isEmpty() && totalDistance <= 0 && totalTime <= 0 && endPoiName.isEmpty() && initialTmc == null) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        return ParsedNavEvent.RouteOverviewUpdate(
            source = source,
            protocolId = protocolId,
            overview = NavRouteOverviewData(
                streetNames = streets,
                totalDistance = totalDistance,
                totalTime = totalTime,
                trafficLights = trafficLights,
                tolls = tolls,
                endPoiName = endPoiName,
                source = source,
            ),
            initialTmc = initialTmc,
        )
    }

    /** 解析 30005 ProtocolRouteInfo.tmcSegments（JSON 字符串/对象/数组），供无 30435 时瞬时兜底光柱。 */
    private fun parseTmcSegments(
        raw: Any?,
        fallbackTotalDistance: Int,
        source: NavChannelSource,
    ): NavTmcData? {
        if (raw == null || raw === JSONObject.NULL) return null
        val parsed: Any? = when (raw) {
            is JSONObject, is JSONArray -> raw
            is String -> {
                val s = raw.trim()
                if (!boundedJson(s, MAX_JSON_LENGTH)) return null
                when {
                    s.startsWith("{") -> runCatching { JSONObject(s) }.getOrNull()
                    s.startsWith("[") -> runCatching { JSONArray(s) }.getOrNull()
                    else -> null
                }
            }
            else -> null
        } ?: return null

        var totalDistance = fallbackTotalDistance.coerceAtLeast(0)
        var remainDistance = totalDistance
        var finishDistance = 0
        val arr: JSONArray? = when (parsed) {
            is JSONArray -> parsed
            is JSONObject -> {
                val objTotal = optIntFlex(parsed, "totalDistance", "total_distance", "totalDis", defaultValue = 0)
                if (objTotal > 0) totalDistance = objTotal
                val objRemain = optIntFlex(parsed, "remainDistance", "remain_distance", "remainDis", defaultValue = -1)
                if (objRemain >= 0) remainDistance = objRemain
                val objFinish = optIntFlex(parsed, "finishDistance", "finish_distance", "finishDis", defaultValue = -1)
                if (objFinish >= 0) finishDistance = objFinish
                parsed.optJSONArray("tmc_info")
                    ?: parsed.optJSONArray("tmcInfoList")
                    ?: parsed.optJSONArray("tmcSegments")
                    ?: parsed.optJSONArray("segments")
            }
            else -> null
        }
        val items = parseTmcArray(arr, totalDistance)
        if (items.isEmpty()) return null
        val resolvedTotal = if (totalDistance > 0) totalDistance else items.sumOf { it.distance }
        val normalizedItems = if (totalDistance <= 0 && resolvedTotal > 0 && items.all { it.percent <= 0f }) {
            items.map { it.copy(percent = (it.distance.toFloat() / resolvedTotal.toFloat()).coerceIn(0f, 1f)) }
        } else {
            items
        }
        return NavTmcData(
            enabled = true,
            totalDistance = resolvedTotal,
            remainDistance = remainDistance.coerceAtLeast(0),
            finishDistance = finishDistance.coerceAtLeast(0),
            items = normalizedItems,
            source = source,
        )
    }

    private fun parseStreetNames(array: JSONArray?): List<String> {
        if (array == null || array.length() == 0) return emptyList()
        val count = array.length().coerceAtMost(MAX_STREET_NAMES)
        val result = ArrayList<String>(count)
        for (i in 0 until count) {
            val s = cleanString(array.optString(i, ""), maxLen = MAX_STREET_LEN)
            if (s.isNotEmpty()) result.add(s)
        }
        return result
    }

    private fun parseAidlTrafficLight(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val list = d.optJSONArray("trafficLightInfos") ?: d.optJSONArray("lights")
        if (list != null) {
            // 空列表明确撤灯。非空列表全部解析失败时忽略坏包，不撤销当前的有效灯组。
            if (list.length() == 0) return NavTrafficLightItem().update(source, protocolId)
            val items = parseTrafficLightItems(list, protocolId == PROTO_TRAFFIC_LIGHT)
            val primary = items.firstOrNull { it.dir == 2 } ?: items.firstOrNull()
                ?: return ParsedNavEvent.UnhandledPacket(source, protocolId)
            // 整组只有撤销时，沿用单灯灭灯事件；其它情况保留完整的有效方向列表。
            return primary.update(source, protocolId, if (primary.hasSignal()) items else emptyList())
        }
        val item = d.lightItem(protocolId == PROTO_TRAFFIC_LIGHT) ?: return ParsedNavEvent.UnhandledPacket(source, protocolId)
        return item.update(source, protocolId)
    }

    private fun NavTrafficLightItem.update(
        source: NavChannelSource, protocolId: Int, items: List<NavTrafficLightItem> = emptyList(),
    ) = ParsedNavEvent.TrafficLightUpdate(
        source, protocolId, NavTrafficLightData(
            dir = dir, status = status, redCountDownSec = redCountDownSec,
            greenLastSec = greenLastSec, waitRound = waitRound, source = source, items = items,
            greenWithoutCountdown = greenWithoutCountdown,
        ),
    )

    private fun NavTrafficLightItem.hasSignal() =
        status == 3 || redCountDownSec > 0 || greenLastSec > 0 || isUntimedGreen()

    // 缺失与明确写入 0 含义不同。协议编号、状态码和灯态都不能通过截断小数得出。
    private fun Double?.exactInt(): Int? =
        if (this != null && this == toInt().toDouble()) toInt() else null

    private fun JSONObject.lightItem(from80189: Boolean): NavTrafficLightItem? {
        fun field(vararg keys: String): Int? {
            val key = keys.firstOrNull { has(it) } ?: return null
            return optDoubleFlex(this, key).exactInt() ?: return INVALID_LIGHT_FIELD
        }
        return checkedLightItem(
            rawLightDir(), field("trafficLightStatus", "status", "TRAFFIC_LIGHT_STATUS", "STATUS"),
            field("redLightCountDownSeconds", "redCountDownSec", "redLightCountDown", "RED_LIGHT_COUNT_DOWN_SECONDS", "RED_COUNT_DOWN"),
            field("greenLightLastSecond", "greenLastSec", "greenLightCountDown", "GREEN_LIGHT_LAST_SECOND", "GREEN_LAST_SECOND"),
            optIntFlex(this, "waitRound", "WAIT_ROUND"),
            from80189 = from80189,
        )
    }

    private fun checkedLightItem(
        dir: Int, status: Int?, red: Int?, green: Int?, waitRound: Int,
        from80189: Boolean = false,
    ): NavTrafficLightItem? {
        if (status == null || status == INVALID_LIGHT_FIELD) return null
        // 已明确转红时，缺失或损坏的读秒不能使上一条绿灯继续显示。红灯不使用绿灯尾秒。
        if (status == 1) return normalizeTrafficLightItem(dir, status, red ?: 0, 0, waitRound)
        if ((red ?: 0) < 0 || (green ?: 0) < 0) return null
        // 绿灯尾秒 1..3 是常量；只有主倒计时明确归零时，才按过渡黄灯显示。
        if (status == 4 && red == null && (green == null || green in 1..3)) return null
        // 仅 80189 显式双零能标记为通行。只发一个零仍按旧协议撤灯，巡航状态由 reducer 判定。
        if (from80189 && status == 4 && red == 0 && green == 0) {
            if (canonicalLightDir(dir) == 0) return null
            return normalizeTrafficLightItem(dir, status, red, green, waitRound).copy(greenWithoutCountdown = true)
        }
        val item = normalizeTrafficLightItem(dir, status, red ?: 0, green ?: 0, waitRound)
        return item.takeIf { status in KNOWN_RAW_LIGHT_STATUSES || it.hasSignal() }
    }

    /**
     * 解析 80189 全部有效信号灯项（上限 8，返回不可变副本）：
     * - 未知 status(!in 0..4) 严格只接受单侧唯一正倒计时，双正或双零一律丢弃；
     * - 按稳定规范键排序（已知方向 1..4 优先、dir 升序、实际灯色组升序、倒计时降序、waitRound 升序），防数组重排抖动；
     * - 同 (dir, 实际灯色组) 去重保留规范首项；同 dir 异色冲突（含未知 status 推导出的红/绿冲突）予以保留，交由渲染层拒放行。
     */
    private fun parseTrafficLightItems(list: JSONArray, from80189: Boolean): List<NavTrafficLightItem> {
        val rawCount = list.length().coerceAtMost(MAX_RAW_TRAFFIC_LIGHTS)
        val parsed = ArrayList<NavTrafficLightItem>(rawCount)
        var off: NavTrafficLightItem? = null
        var blockedGreenDirs = 0
        for (i in 0 until rawCount) {
            val item = list.optJSONObject(i)?.lightItem(from80189) ?: continue
            // 同向同时收到红、黄或撤灯时，不能等它们过期后重新亮起本帧的无秒绿灯。
            if (item.status != 2 || !item.hasSignal()) blockedGreenDirs = blockedGreenDirs or (1 shl item.dir)
            if (item.hasSignal()) parsed.add(item)
            else if (off == null || item.dir == 2) off = item
        }
        if (blockedGreenDirs != 0) {
            parsed.removeAll { it.isUntimedGreen() && (blockedGreenDirs and (1 shl it.dir)) != 0 }
        }
        if (parsed.isEmpty()) return listOfNotNull(off)
        parsed.sortWith(TRAFFIC_LIGHT_ITEM_COMPARATOR)
        val deduped = ArrayList<NavTrafficLightItem>(parsed.size.coerceAtMost(MAX_TRAFFIC_LIGHTS))
        for (item in parsed) {
            val colorGroup = trafficLightColorGroup(item)
            val duplicateSameColor = deduped.any {
                it.dir == item.dir && trafficLightColorGroup(it) == colorGroup
            }
            if (!duplicateSameColor) {
                deduped.add(item)
                if (deduped.size >= MAX_TRAFFIC_LIGHTS) break
            }
        }
        return Collections.unmodifiableList(ArrayList(deduped))
    }

    private fun normalizeTrafficLightItem(
        dir: Int,
        status: Int,
        rawRed: Int,
        rawGreen: Int,
        waitRound: Int,
    ): NavTrafficLightItem {
        val f = decodeTrafficLightFields(status, rawRed, rawGreen, waitRound)
        return NavTrafficLightItem(
            dir = if (status == RAW_STATUS_TRANSITION) 0 else canonicalLightDir(dir),
            status = f.status,
            redCountDownSec = f.redSec,
            greenLastSec = f.greenSec,
            waitRound = f.waitRound,
        )
    }

    /** 解析层内部使用的规范灯态字段（1=红、2=绿、3=黄、0=无/灭）。 */
    private class CanonicalLightFields(
        val status: Int,
        val redSec: Int,
        val greenSec: Int,
        val waitRound: Int,
    )

    /**
     * 高德车机版 9.5 标准导航红绿灯原始枚举（80189 AIDL JSON，实车抓包校准）：
     * - 1 = 红灯，倒计时在 redLightCountDownSeconds；
     * - 4 = 绿灯，倒计时仍写在 redLightCountDownSeconds（greenLightLastSecond 恒为绿灯尾秒常量，不参与读秒）；
     * - 4 且 red=0 且 green=1..3 = 绿灯归零瞬间，按黄灯过渡展示；
     * - -1 = 黄灯/过渡态（实测出现在绿灯与红灯之间，dir=0、redLightCountDownSeconds 为黄灯余秒），一律按黄灯处理且不带方向；
     * - 2/3/5/6 = 黄灯族（兼容保留）；0 且全零 = 灭灯；0 带正秒数按黄灯族处理；
     * - 其它未知值沿用历史兼容规则：仅接受单侧唯一正倒计时。
     * 解析层统一归一为规范灯态：1=红、2=绿、3=黄、0=无/灭，下游 reducer 与渲染层只处理规范灯态。
     */
    private fun decodeTrafficLightFields(
        rawStatus: Int,
        rawRed: Int,
        rawGreen: Int,
        rawWaitRound: Int,
    ): CanonicalLightFields {
        val r = rawRed.coerceAtLeast(0)
        val g = rawGreen.coerceAtLeast(0)
        val w = rawWaitRound.coerceAtLeast(0)
        return when (rawStatus) {
            // 红灯
            1 -> CanonicalLightFields(1, r, 0, w)
            // 绿灯：倒计时归零瞬间（red=0 且 green=1..3）归为黄灯过渡，其余按绿灯处理
            4 -> when {
                r <= 0 && g in 1..3 -> CanonicalLightFields(3, 0, 0, 0)
                else -> CanonicalLightFields(2, 0, if (r > 0) r else g, 0)
            }
            // 黄灯/过渡态（实车绿灯与红灯之间出现）：按黄灯处理，不借用余秒制造红色倒计时
            RAW_STATUS_TRANSITION -> CanonicalLightFields(3, 0, 0, 0)
            // 原始 0：无秒数视为灭灯；带正秒数按黄灯族处理
            0 -> if (r > 0 || g > 0) CanonicalLightFields(3, 0, 0, 0) else CanonicalLightFields(0, 0, 0, 0)
            // 黄灯族（黄灯常亮、黄闪等）
            2, 3, 5, 6 -> CanonicalLightFields(3, 0, 0, 0)
            else -> when {
                r > 0 && g <= 0 -> CanonicalLightFields(1, r, 0, w)
                g > 0 && r <= 0 -> CanonicalLightFields(2, 0, g, 0)
                else -> CanonicalLightFields(0, 0, 0, 0)
            }
        }
    }

    // 协议原值 0 表示掉头，缺失或小数方向不能当成 0。
    private fun rawLightDir(value: Double?): Int =
        if (value != null && value in 0.0..8.0 && value == value.toInt().toDouble()) value.toInt() else -1

    private fun JSONObject.rawLightDir(): Int = rawLightDir(optDoubleFlex(this, "dir", "direction", "DIR", "DIRECTION"))

    /**
     * 高德原始方向枚举 → 规范方向（1=左、2=直行、3=右、4=掉头、0=未知）：
     * 原始 0=掉头、1=左、2/3=右（含右侧备选）、4=直行、5/6=左斜、7/8=右斜、其它（如 999）=未知。
     */
    internal fun canonicalLightDir(rawDir: Int): Int = when (rawDir) {
        0 -> 4
        1 -> 1
        2, 3 -> 3
        4 -> 2
        5, 6 -> 1
        7, 8 -> 3
        else -> 0
    }

    /** 规范灯态颜色分组：1=红、2=绿、3=黄、0=无效。 */
    private fun trafficLightColorGroup(item: NavTrafficLightItem): Int = when (item.status) {
        1 -> 1
        2 -> 2
        3 -> 3
        else -> 0
    }

    private val TRAFFIC_LIGHT_ITEM_COMPARATOR = Comparator<NavTrafficLightItem> { a, b ->
        val aKnown = if (a.dir in 1..4) 0 else 1
        val bKnown = if (b.dir in 1..4) 0 else 1
        if (aKnown != bKnown) return@Comparator aKnown.compareTo(bKnown)
        if (a.dir != b.dir) return@Comparator a.dir.compareTo(b.dir)
        val aGroup = trafficLightColorGroup(a)
        val bGroup = trafficLightColorGroup(b)
        if (aGroup != bGroup) return@Comparator aGroup.compareTo(bGroup)
        if (a.status != b.status) return@Comparator a.status.compareTo(b.status)
        val aSec = maxOf(a.redCountDownSec, a.greenLastSec)
        val bSec = maxOf(b.redCountDownSec, b.greenLastSec)
        if (aSec != bSec) return@Comparator bSec.compareTo(aSec)
        a.waitRound.compareTo(b.waitRound)
    }

    /**
     * 把高德原始灯态/方向归一为规范值（见 [decodeTrafficLightFields] 与 [canonicalLightDir]）：
     * 规范灯态 1=红、2=绿、3=黄、0=无/灭；规范方向 1=左、2=直、3=右、4=掉头。
     * 互斥倒计时字段在归一后只保留当前灯色一份（红/绿各最多一侧为正，黄灯与灭灯全部清零）。
     */
    internal fun normalizeTrafficLight(
        dir: Int,
        status: Int,
        rawRed: Int,
        rawGreen: Int,
        waitRound: Int,
        source: NavChannelSource,
    ): NavTrafficLightData {
        val item = normalizeTrafficLightItem(dir, status, rawRed, rawGreen, waitRound)
        return NavTrafficLightData(
            dir = item.dir,
            status = item.status,
            redCountDownSec = item.redCountDownSec,
            greenLastSec = item.greenLastSec,
            waitRound = item.waitRound,
            source = source,
        )
    }

    private fun parseAidlCamera(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val camera = readCamera(source, json = d, dedicated = true)
            ?: return ParsedNavEvent.UnhandledPacket(source, protocolId)
        return ParsedNavEvent.CameraUpdate(source, protocolId, camera)
    }

    // 30407/10001 中 type、distance、speed、show 可能属于引导本身。只在独立电子眼包或
    // 独立的 cameraInfo/camera 对象内读取这些简写，避免把巡航类型或行车速度当作电子眼。
    private fun readCamera(
        source: NavChannelSource,
        json: JSONObject? = null,
        extras: NavExtraReader? = null,
        dedicated: Boolean = false,
    ): NavCameraAlertData? {
        val nested = json?.optJSONObject("cameraInfo") ?: json?.optJSONObject("camera")
        val cameraOnly = dedicated || nested != null
        // 兼容只将细类放入 cameraInfo 的报文。若内外描述不同的点，不混用名称、距离和类型。
        val innerType = nested?.opt("cameraType") ?: nested?.opt("type")
        val innerDist = nested?.opt("cameraDist") ?: nested?.opt("cameraDistance")
            ?: nested?.opt("distance") ?: nested?.opt("dist")
        fun conflicts(inner: Any?, outer: Any?) =
            inner != null && outer != null && cameraInt(inner) != cameraInt(outer)
        val outer = json?.takeUnless {
            nested != null && (conflicts(innerType, it.opt("cameraType")) ||
                conflicts(innerDist, it.opt("cameraDist") ?: it.opt("cameraDistance")))
        }
        fun field(key: String, extra: String): Any? =
            nested?.opt(key) ?: outer?.opt(key) ?: extras?.getValue(extra) ?: extras?.getValue(key)
        fun cameraField(key: String, extra: String) =
            if (nested != null) nested.opt(key) else if (dedicated) field(key, extra) else null
        val type = cameraInt(innerType ?: field("cameraType", "CAMERA_TYPE") ?: cameraField("type", "TYPE"))
        val rawDistance = innerDist ?: field("cameraDist", "CAMERA_DIST") ?: field("cameraDistance", "CAMERA_DISTANCE")
            ?: cameraField("distance", "DISTANCE") ?: cameraField("dist", "DIST")
        val distance = cameraInt(rawDistance)
        val limit = cameraInt(
            field("cameraSpeed", "CAMERA_SPEED") ?: cameraField("limitSpeed", "LIMIT_SPEED")
                ?: cameraField("speed", "SPEED"),
        ) ?: 0
        val interval = cameraInt(
            field("intervalDistance", "INTERVAL_DISTANCE") ?: field("intervalDis", "INTERVAL_DIS")
                ?: field("intervalCameraDis", "INTERVAL_CAMERA_DIS"),
        ) ?: 0
        // 引导包单独的 averageSpeed 可能是行程均速，不能独立触发区间测速。
        val average = if (cameraOnly || interval > 0 || (type != null && type in 7..9)) {
            cameraInt(field("averageSpeed", "AVERAGE_SPEED") ?: field("avgSpeed", "AVG_SPEED")) ?: 0
        } else 0
        val show = cameraFlag(
            field("cameraShow", "CAMERA_SHOW") ?: field("isCameraShow", "IS_CAMERA_SHOW")
                ?: field("cameraActive", "CAMERA_ACTIVE") ?: cameraField("active", "ACTIVE")
                ?: cameraField("isShow", "IS_SHOW") ?: cameraField("show", "SHOW"),
        )
        val hiddenByParent = if (json != null && nested != null) {
            optExplicitBoolOrNull(json, "cameraShow", "isCameraShow", "cameraActive") == false ||
                (dedicated && optExplicitBoolOrNull(json, "active", "isShow", "show") == false)
        } else false
        val active = when {
            show == false || hiddenByParent -> false
            rawDistance != null && (distance == null || distance < -1) -> return null
            type == 9 -> (distance ?: 0) > 0
            interval > 0 || average > 0 || (distance ?: 0) > 0 -> true
            distance == -1 || distance == 0 || type == -1 -> false
            show == true && type != null && type >= 0 -> true
            else -> return null // 缺字段或格式错误既不续期也不撤销。
        }
        val name = if (active) {
            cleanCameraName(field("breakRuleSubTypeName", "BREAK_RULE_SUB_TYPE_NAME"))
                .ifEmpty { cleanCameraName(field("cameraSubTypeName", "CAMERA_SUB_TYPE_NAME")) }
                .ifEmpty { cleanCameraName(field("cameraName", "CAMERA_NAME")) }
                .ifEmpty { cleanCameraName(field("cameraTypeName", "CAMERA_TYPE_NAME")) }
                .ifEmpty { cleanCameraName(field("breakRuleName", "BREAK_RULE_NAME")) }
        } else ""
        val subTypes = if (active) {
            cameraSubTypes(
                field("breakRuleSubType", "BREAK_RULE_SUB_TYPE") ?: field("breakRuleSubTypes", "BREAK_RULE_SUB_TYPES")
                    ?: field("cameraSubType", "CAMERA_SUB_TYPE") ?: field("cameraSubTypes", "CAMERA_SUB_TYPES"),
            )
        } else emptyList()
        return NavCameraAlertData(
            active = active,
            cameraType = type?.takeIf { it >= 0 } ?: -1,
            distanceMeters = distance?.coerceAtLeast(0) ?: 0,
            limitSpeed = limit.coerceAtLeast(0),
            averageSpeed = average.coerceAtLeast(0),
            intervalDistance = interval.coerceAtLeast(0),
            source = source,
            cameraName = name,
            breakRuleSubTypes = subTypes,
        )
    }

    private fun cameraInt(value: Any?): Int? = when (value) {
        is Int -> value
        is Number -> value.toDouble().let { if (it == it.toInt().toDouble()) it.toInt() else null }
        is String -> value.takeIf { it.length <= 16 }?.trim()?.toIntOrNull()
        else -> null
    }

    private fun cameraFlag(value: Any?): Boolean? = when (value) {
        is Boolean -> value
        is String -> when (value.trim().lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
        else -> when (cameraInt(value)) {
            1 -> true
            0 -> false
            else -> null
        }
    }

    // 通用大类名称不得遮住同一条电子眼的细类。拒绝长文本、控制符和非名称占位值。
    private fun cleanCameraName(value: Any?): String {
        if (value !is String || value.length > 32) return ""
        val name = value.trim()
        if (name.length !in 2..24 || name.none { it in '\u4e00'..'\u9fff' } ||
            name.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return ""
        return when (name.removePrefix("前方")) {
            "", "未知", "未知类型", "其他", "电子眼", "摄像头", "监控", "抓拍", "拍照",
            "违章", "违法", "违章拍照", "违法拍照", "违章抓拍", "违法抓拍" -> ""
            else -> name
        }
    }

    private const val MAX_CAMERA_SUB_TYPES = 20
    private val CAMERA_SUB_TYPE_KEYS = setOf(
        "BREAK_RULE_SUB_TYPE", "BREAK_RULE_SUB_TYPES", "CAMERA_SUB_TYPE", "CAMERA_SUB_TYPES",
    )

    /** 只允许电子眼细类键携带小型数值数组；广播对象不跨线程传递。 */
    internal fun copyCameraSubTypeExtra(key: String, value: Any): List<Int>? {
        if (key !in CAMERA_SUB_TYPE_KEYS) return null
        return cameraSubTypes(value).takeIf { it.isNotEmpty() }
    }

    private fun cameraSubTypes(raw: Any?): List<Int> {
        if (raw == null || raw === JSONObject.NULL) return emptyList()
        val result = ArrayList<Int>()
        fun append(item: Any?) {
            val code = cameraInt(item) ?: return
            if (code in 1..MAX_CAMERA_SUB_TYPES && code !in result) result.add(code)
        }
        when (raw) {
            is JSONArray -> for (i in 0 until minOf(raw.length(), MAX_CAMERA_SUB_TYPES)) append(raw.opt(i))
            is IntArray -> for (i in 0 until minOf(raw.size, MAX_CAMERA_SUB_TYPES)) append(raw[i])
            is LongArray -> for (i in 0 until minOf(raw.size, MAX_CAMERA_SUB_TYPES)) append(raw[i])
            is List<*> -> for (i in 0 until minOf(raw.size, MAX_CAMERA_SUB_TYPES)) append(raw[i])
            is String -> {
                if (raw.length > 128) return emptyList()
                val text = raw.trim()
                if (text.startsWith("[")) {
                    if (!text.endsWith("]")) return emptyList()
                    return cameraSubTypes(runCatching { JSONArray(text) }.getOrNull())
                }
                for (item in text.split(',', limit = MAX_CAMERA_SUB_TYPES)) append(item)
            }
            else -> append(raw)
        }
        return Collections.unmodifiableList(result)
    }

    private fun parseAidlSafetyFacility(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        // 严格三态解析：仅当 active/isShow/show 显式存在且值为 false/0/"false"/"0" 时才视为撤销
        val explicitShow = optExplicitBoolOrNull(d, "active", "isShow", "show")
        if (explicitShow == false) {
            return ParsedNavEvent.SafetyFacilityUpdate(
                source = source,
                protocolId = protocolId,
                safety = NavSafetyAlertData(active = false, source = source),
            )
        }
        val list = d.optJSONArray("safetyInfos") ?: d.optJSONArray("facilityInfos")
        val target = if (list != null) {
            if (list.length() == 0) return ParsedNavEvent.UnhandledPacket(source, protocolId)
            var nearest: JSONObject? = null
            var nearestDist = Int.MAX_VALUE
            for (i in 0 until list.length()) {
                val obj = list.optJSONObject(i) ?: continue
                val dist = optIntFlex(obj, "distance", "dist", "cameraDist", defaultValue = -1)
                if (dist in 1 until nearestDist) {
                    nearestDist = dist
                    nearest = obj
                }
            }
            nearest ?: return ParsedNavEvent.UnhandledPacket(source, protocolId)
        } else {
            d
        }
        val dist = optIntFlex(target, "distance", "dist", "cameraDist", defaultValue = -1)
        if (dist <= 0) {
            // 空数组或缺有效正距离维持 UnhandledPacket，绝不误清电子眼或已有设施槽
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        val facilityType = optIntFlex(target, "facilityType", "safetyType", "type", "cameraType", defaultValue = -1)
        val limit = optIntFlex(target, "limitSpeed", "speed", "cameraSpeed").coerceAtLeast(0)
        return ParsedNavEvent.SafetyFacilityUpdate(
            source = source,
            protocolId = protocolId,
            safety = NavSafetyAlertData(
                active = true,
                facilityType = facilityType,
                distanceMeters = dist,
                limitSpeed = limit,
                source = source,
            ),
        )
    }

    private fun parseAidlLocation(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val lat = optDoubleFlex(d, "lat", "latitude", "carLatitude")
        val lon = optDoubleFlex(d, "lon", "lng", "longitude", "carLongitude")
        val road = d.currentRoad()
        if (!isValidLatLon(lat, lon)) {
            return roadEvent(source, protocolId, road)
        }
        val bearing = normalizeBearing(optDoubleFlex(d, "bearing", "course", "direction", "carDirection", "angle") ?: 0.0)
        val speed = (optDoubleFlex(d, "speed", "curSpeed", "gpsSpeed") ?: 0.0).coerceAtLeast(0.0).toFloat()
        return ParsedNavEvent.LocationUpdate(
            source = source,
            protocolId = protocolId,
            curRoadName = road,
            location = NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = bearing,
                speedKmh = speed,
                source = source,
            ),
        )
    }

    private fun JSONObject.currentRoad(): String =
        cleanString(opt("curRoadName") as? String)
            .ifEmpty { cleanString(opt("currentRoadName") as? String) }
            .ifEmpty { cleanString(opt("roadName") as? String) }

    private fun NavExtraReader.currentRoad(): String =
        cleanString(getString("CUR_ROAD_NAME"))
            .ifEmpty { cleanString(getString("CURRENT_ROAD_NAME")) }
            .ifEmpty { cleanString(getString("ROAD_NAME")) }

    private fun roadEvent(source: NavChannelSource, protocolId: Int, road: String): ParsedNavEvent =
        if (road.isNotEmpty()) ParsedNavEvent.RoadNameUpdate(source, protocolId, road)
        else ParsedNavEvent.UnhandledPacket(source, protocolId)

    // 仅解析已支持的字段。内外层同名或同义时外层优先，0、false、空串和显式清除均不可被覆盖。
    private class BroadcastFields(val outer: NavExtraReader, val body: JSONObject?) : NavExtraReader {
        private fun outerKey(key: String): String? {
            if (outer.contains(key)) return key
            return broadcastAliases[key]?.firstOrNull { outer.contains(it) }
        }

        private fun innerKey(key: String): String? {
            val json = body ?: return null
            if (json.has(key)) return key
            return broadcastAliases[key]?.firstOrNull { json.has(it) }
        }

        override fun contains(key: String) = outerKey(key) != null || innerKey(key) != null
        override fun getValue(key: String): Any? {
            outerKey(key)?.let { return outer.getValue(it) }
            return innerKey(key)?.let { body?.opt(it) }
        }

        override fun getString(key: String): String? {
            outerKey(key)?.let { return outer.getString(it) }
            return innerKey(key)?.let { body?.opt(it) as? String }
        }

        override fun getInt(key: String): Int? {
            outerKey(key)?.let { return outer.getInt(it) }
            return innerKey(key)?.let { body?.strictInt(it) }?.takeIf { it >= 0 }
        }

        override fun getLong(key: String): Long? {
            outerKey(key)?.let { return outer.getLong(it) }
            return getInt(key)?.toLong()
        }

        override fun getDouble(key: String): Double? {
            outerKey(key)?.let { return outer.getDouble(it) }
            val json = body ?: return null
            return innerKey(key)?.let { optDoubleFlex(json, it) }
        }

        override fun getBoolean(key: String) = cameraFlag(getValue(key))

        // 允许灯色在外层、方向与倒计时在内层。外层撤灯或两层灯色相冲突时，不拼接另一盏灯的秒数。
        fun lightFields(): BroadcastFields {
            val json = body ?: return this
            val outerName = outerKey("TRAFFIC_LIGHT_STATUS") ?: return this
            val status = outer.getDouble(outerName).exactInt()
            val inside = innerKey("TRAFFIC_LIGHT_STATUS")
            return if (status == 0 || (inside != null && optDoubleFlex(json, inside).exactInt() != status)) {
                BroadcastFields(outer, null)
            } else this
        }
    }

    private val NavExtraReader.packed: Boolean get() = this is BroadcastFields && body != null

    // 避免把已解析的数组或对象重新拼成字符串再解一次。
    private fun packetContainer(raw: Any?): Any? {
        if (raw is JSONArray || raw is JSONObject) return raw
        if (raw !is String || !boundedJson(raw)) return null
        return runCatching {
            if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONObject(raw)
        }.getOrNull()
    }

    private val broadcastAliases = buildMap<String, List<String>> {
        fun group(vararg keys: String) {
            val names = keys.toList()
            put(keys.first(), names)
        }
        group("EXTRA_STATE", "STATE", "state", "extraState")
        group("EXTRA_CROSS_MAP", "extraCrossMap")
        group("CUR_ROAD_NAME", "CURRENT_ROAD_NAME", "ROAD_NAME", "curRoadName", "currentRoadName", "roadName")
        group("NEXT_ROAD_NAME", "nextRoadName")
        group("NEXT_NEXT_ROAD_NAME", "nextNextRoadName")
        group("TYPE", "type")
        group("ICON", "icon")
        group("NEW_ICON", "newIcon")
        group("NEXT_NEXT_TURN_ICON", "nextNextTurnIcon")
        group("ROUND_ABOUT_NUM", "roundAboutNum")
        group("ROUNG_ALL_NUM", "ROUND_ALL_NUM", "roundAllNum")
        group("ROUNDABOUT_OUT_ANGLE", "roundaboutOutAngle")
        group("NEXT_ROAD_PROGRESS_PERCENT", "nextRoadProgressPrecent", "nextRoadProgressPercent")
        group("ROUTE_REMAIN_TRAFFIC_LIGHT_NUM", "TRAFFIC_LIGHT_NUM", "routeRemainTrafficLightNum")
        group("SEG_REMAIN_DIS", "segRemainDis")
        group("SEG_REMAIN_TIME", "segRemainTime")
        group("NEXT_SEG_REMAIN_DIS", "nextSegRemainDis")
        group("NEXT_SEG_REMAIN_TIME", "nextSegRemainTime")
        group("ROUTE_ALL_TIME", "routeAllTime")
        group("ROUTE_ALL_DIS", "routeAllDis", "totalDistance")
        group("ROUTE_REMAIN_TIME", "routeRemainTime")
        group("ROUTE_REMAIN_DIS", "routeRemainDis", "remainDistance")
        group("FINISH_DISTANCE", "finishDistance")
        group("CUR_SEG_NUM", "curSegNum")
        group("CUR_ROAD_SPEED", "curRoadSpeed")
        group("ROAD_TYPE", "roadType")
        group("LIMITED_SPEED", "limitedSpeed")
        group("ETA_TEXT", "etaText")
        group("END_POI_NAME", "endPOIName", "endPoiName")
        group("EXIT_NAME_INFO", "exitNameInfo")
        group("EXIT_DIRECTION_INFO", "exitDirectionInfo")
        group("SAPA_NAME", "sapaName")
        group("SAPA_TYPE", "sapaType")
        group("SAPA_DIST", "sapaDist")
        group("LAT", "LATITUDE", "CAR_LATITUDE", "lat", "latitude", "carLatitude")
        group("LON", "LONGITUDE", "CAR_LONGITUDE", "lon", "lng", "longitude", "carLongitude")
        group("CAR_LATITUDE", "LAT", "LATITUDE", "carLatitude", "lat", "latitude")
        group("CAR_LONGITUDE", "LON", "LONGITUDE", "carLongitude", "lon", "lng", "longitude")
        group("CAR_DIRECTION", "BEARING", "bearing", "course", "direction", "carDirection", "angle")
        group("BEARING", "CAR_DIRECTION", "bearing", "course", "direction", "carDirection", "angle")
        group("CUR_SPEED", "curSpeed")
        group("SPEED", "speed", "gpsSpeed")
        group("TRAFFIC_LIGHT_STATUS", "STATUS", "trafficLightStatus", "status")
        group("DIR", "DIRECTION", "dir", "direction")
        group("RED_LIGHT_COUNT_DOWN_SECONDS", "RED_COUNT_DOWN", "redLightCountDownSeconds", "redCountDownSec", "redLightCountDown")
        group("GREEN_LIGHT_LAST_SECOND", "GREEN_LAST_SECOND", "greenLightLastSecond", "greenLastSec", "greenLightCountDown")
        group("WAIT_ROUND", "waitRound")
        group("TRAFFIC_LIGHT_INFOS", "trafficLightInfos", "lights")
        group("TRAFFIC_LANE_INFOS", "EXTRA_DRIVE_WAY", "LANE_INFO", "trafficLaneInfos", "laneInfos", "lanes", "drive_way_info")
        group("TRAFFIC_LANE_ENABLED", "drive_way_enabled", "trafficLaneEnabled", "enabled")
        group("TMC_INFO", "tmcInfoList", "tmcList")
        group("TMC_ENABLED", "tmcEnabled")
        group("CAMERA_DIST", "cameraDist", "CAMERA_DISTANCE", "cameraDistance")
        group("CAMERA_TYPE", "cameraType")
        group("STREET_NAMES", "streetNames")
        group("TOLLS", "tolls", "tollCost")
        group("EXT_DATA", "EXTRA_JSON", "extData", "extraJson")
    }

    // Android JSONTokener 递归解析且允许注释。先限制容器深度、体积和键数，不递归展开 DATA_JSON。
    private fun boundedJson(raw: String, maxLength: Int = 64 * 1024, maxDepth: Int = 8): Boolean {
        if (raw.length !in 2..maxLength) return false
        var quoted = false
        var escaped = false
        var depth = 0
        var complete = false
        for (c in raw) {
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                quoted -> if (c == '"') quoted = false
                c.isWhitespace() -> Unit
                complete -> return false
                c == '{' || c == '[' -> if (++depth > maxDepth) return false
                depth == 0 -> return false
                c == '}' || c == ']' -> complete = --depth == 0
                c == '"' -> quoted = true
                c in "/'#;" -> return false
            }
        }
        return complete && !quoted
    }

    private fun broadcastObject(raw: String, keyType: Int): JSONObject? {
        val state = keyType == BC_STATE || keyType == BC_CRUISE_INFO
        val maxSize = if (state || keyType == BC_GUIDE) 8 * 1024 else 64 * 1024
        if (!boundedJson(raw, maxSize, maxDepth = if (state) 1 else 8)) return null
        val body = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return body.takeIf { it.length() in 1..64 && !it.has("DATA_JSON") }
    }

    private fun parseBroadcastGuide(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent.GuideUpdate {
        val curRoad = r.currentRoad()
        val nextRoad = cleanString(r.getString("NEXT_ROAD_NAME"))
        val icon = (r.getInt("ICON") ?: 0).coerceAtLeast(0)
        val newIcon = (r.getInt("NEW_ICON") ?: 0).coerceAtLeast(0)
        val segRemainDis = (r.getInt("SEG_REMAIN_DIS") ?: 0).coerceAtLeast(0)
        val segRemainTime = (r.getInt("SEG_REMAIN_TIME") ?: 0).coerceAtLeast(0)
        val nextSegRemainDis = (r.getInt("NEXT_SEG_REMAIN_DIS") ?: 0).coerceAtLeast(0)
        val routeRemainDis = (r.getInt("ROUTE_REMAIN_DIS") ?: 0).coerceAtLeast(0)
        val routeRemainTime = (r.getInt("ROUTE_REMAIN_TIME") ?: 0).coerceAtLeast(0)
        val routeAllDis = (r.getInt("ROUTE_ALL_DIS") ?: 0).coerceAtLeast(0)

        val guide = NavGuideData(
            curRoadName = curRoad,
            nextRoadName = nextRoad,
            nextNextRoadName = cleanString(r.getString("NEXT_NEXT_ROAD_NAME")),
            roundaboutOutAngle = (r.getInt("ROUNDABOUT_OUT_ANGLE") ?: 0).coerceAtLeast(0),
            nextRoadProgressPercent = (r.getInt("NEXT_ROAD_PROGRESS_PERCENT") ?: 0).coerceIn(0, 100),
            turnIcon = icon,
            newTurnIcon = newIcon,
            nextNextTurnIcon = (r.getInt("NEXT_NEXT_TURN_ICON") ?: 0).coerceAtLeast(0),
            roundAboutNum = (r.getInt("ROUND_ABOUT_NUM") ?: 0).coerceAtLeast(0),
            // 高德标准广播历史拼写为 ROUNG_ALL_NUM
            roundAllNum = (r.getInt("ROUNG_ALL_NUM") ?: r.getInt("ROUND_ALL_NUM") ?: 0).coerceAtLeast(0),
            segRemainDis = segRemainDis,
            segRemainTime = segRemainTime,
            nextSegRemainDis = nextSegRemainDis,
            routeRemainDis = routeRemainDis,
            routeRemainTime = routeRemainTime,
            routeAllDis = routeAllDis,
            routeAllTime = r.getInt("ROUTE_ALL_TIME")?.takeIf { it >= 0 },
            nextSegRemainTime = r.getInt("NEXT_SEG_REMAIN_TIME")?.takeIf { it >= 0 },
            curSegNum = r.getInt("CUR_SEG_NUM")?.takeIf { it >= 0 },
            mapSpeed = r.getInt("CUR_SPEED")?.takeIf { it >= 0 },
            roadSpeedRaw = r.getInt("CUR_ROAD_SPEED")?.takeIf { it >= 0 },
            etaText = cleanString(r.getString("ETA_TEXT")),
            routeRemainTrafficLightNum = (r.getInt("ROUTE_REMAIN_TRAFFIC_LIGHT_NUM") ?: r.getInt("TRAFFIC_LIGHT_NUM") ?: 0).coerceAtLeast(0),
            exitNameInfo = cleanString(r.getString("EXIT_NAME_INFO")),
            exitDirectionInfo = cleanString(r.getString("EXIT_DIRECTION_INFO")),
            sapaName = cleanString(r.getString("SAPA_NAME")),
            sapaDist = (r.getInt("SAPA_DIST") ?: 0).coerceAtLeast(0),
            sapaType = (r.getInt("SAPA_TYPE") ?: 0).coerceAtLeast(0),
            endPoiName = cleanString(r.getString("END_POI_NAME")),
            limitedSpeed = (r.getInt("LIMITED_SPEED") ?: 0).coerceAtLeast(0),
            roadType = (r.getInt("ROAD_TYPE") ?: 0).coerceAtLeast(0),
            source = source,
        )

        val lat = r.getDouble("CAR_LATITUDE") ?: r.getDouble("LAT")
        val lon = r.getDouble("CAR_LONGITUDE") ?: r.getDouble("LON")
        val location = if (isValidLatLon(lat, lon)) {
            NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = normalizeBearing(r.getDouble("CAR_DIRECTION") ?: r.getDouble("BEARING") ?: 0.0),
                speedKmh = (r.getDouble("CUR_SPEED") ?: r.getDouble("SPEED") ?: 0.0).coerceAtLeast(0.0).toFloat(),
                source = source,
            )
        } else {
            null
        }

        val camera = broadcastCamera(source, r, dedicated = false)

        val guideType = r.getInt("TYPE") ?: -1
        val isNavPacket = guideType != 2 &&
            (segRemainDis > 0 || routeRemainDis > 0 || nextRoad.isNotEmpty())
        return ParsedNavEvent.GuideUpdate(
            source = source,
            protocolId = keyType,
            guide = guide,
            location = location,
            camera = camera,
            isNavigationPacket = isNavPacket,
            guideType = guideType,
            hasTurnFields = r.contains("ICON") || r.contains("NEW_ICON"),
            hasRoundabout = r.contains("ROUND_ABOUT_NUM"),
            hasNextRoad = r.contains("NEXT_ROAD_NAME"),
            hasSegmentDistance = r.contains("SEG_REMAIN_DIS"),
            oemBroadcast = r.packed || keyType == PROTO_GUIDE,
        )
    }

    private fun NavExtraReader.broadcastState(): Int? {
        val key = if (contains("EXTRA_STATE")) "EXTRA_STATE" else "STATE"
        return when (val raw = getValue(key)) {
            is Int -> raw
            is Long, is Byte, is Short, is String -> raw.toString().trim().toIntOrNull()
            else -> null
        }
    }

    private fun parseBroadcastState(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val rawState = r.broadcastState() ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
        return mapStateEvent(source, keyType, rawState).copy(
            curRoadName = r.currentRoad(),
            oemBroadcast = r.packed || keyType == PROTO_STATE,
            crossMapFlag = r.getInt("EXTRA_CROSS_MAP"),
        )
    }

    private fun NavExtraReader.hasLightStatus() = contains("TRAFFIC_LIGHT_STATUS") || contains("STATUS")

    private fun parseBroadcastTrafficLight(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        if (!r.hasLightStatus()) {
            val lights = r.getValue("TRAFFIC_LIGHT_INFOS") ?: r.getValue("trafficLightInfos") ?: r.getValue("lights")
            if (lights != null) {
                val array = packetContainer(lights) as? JSONArray
                    ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
                return parseAidlTrafficLight(JSONObject().put("trafficLightInfos", array), source, keyType)
            }
        }
        fun field(key: String, alias: String): Int? {
            val name = if (r.contains(key)) key else if (r.contains(alias)) alias else return null
            return r.getDouble(name).exactInt() ?: INVALID_LIGHT_FIELD
        }
        val item = checkedLightItem(
            rawLightDir(r.getDouble("DIR") ?: r.getDouble("DIRECTION")),
            field("TRAFFIC_LIGHT_STATUS", "STATUS"),
            field("RED_LIGHT_COUNT_DOWN_SECONDS", "RED_COUNT_DOWN"),
            field("GREEN_LIGHT_LAST_SECOND", "GREEN_LAST_SECOND"),
            r.getInt("WAIT_ROUND") ?: 0,
        ) ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
        return item.update(source, keyType)
    }

    private fun isBroadcastLanePayload(r: NavExtraReader): Boolean {
        val hasLaneKey = r.contains("EXTRA_DRIVE_WAY") ||
            r.contains("TRAFFIC_LANE_INFOS") ||
            r.contains("LANE_INFO") ||
            r.contains("TRAFFIC_LANE_ENABLED") ||
            r.contains("drive_way_enabled")
        if (!hasLaneKey) return false
        val hasTrafficLightKey = r.contains("TRAFFIC_LIGHT_INFOS") || r.contains("trafficLightInfos") ||
            r.contains("lights") || r.contains("TRAFFIC_LIGHT_STATUS") ||
            r.contains("STATUS") ||
            r.contains("RED_LIGHT_COUNT_DOWN_SECONDS") ||
            r.contains("RED_COUNT_DOWN") ||
            r.contains("GREEN_LIGHT_LAST_SECOND") ||
            r.contains("GREEN_LAST_SECOND") ||
            r.contains("DIR") ||
            r.contains("WAIT_ROUND")
        return !hasTrafficLightKey
    }

    private fun parseBroadcastLanes(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        // 广播外层显式关闭标志优先级最高，避免被 JSON 对象内部数组存在覆盖复活
        val outerEnabled = r.getBoolean("TRAFFIC_LANE_ENABLED")
        if (outerEnabled == false) return laneEvent(null, false, source, keyType)
        return when (val data = packetContainer(r.getValue("TRAFFIC_LANE_INFOS"))) {
            is JSONArray -> laneEvent(data, outerEnabled, source, keyType)
            is JSONObject -> parseAidlLanes(data, source, keyType)
            else -> ParsedNavEvent.UnhandledPacket(source, keyType)
        }
    }

    private fun parseBroadcastRouteOrTmc(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val tmcEnabled = r.getBoolean("TMC_ENABLED")
        if (tmcEnabled == false) return tmcEvent(null, false, source, keyType)
        when (val data = packetContainer(r.getValue("TMC_INFO"))) {
            is JSONObject -> return parseAidlTmc(data, source, keyType)
            is JSONArray -> return tmcEvent(
                data, tmcEnabled, source, keyType,
                (r.getInt("ROUTE_ALL_DIS") ?: 0).coerceAtLeast(0),
                (r.getInt("ROUTE_REMAIN_DIS") ?: 0).coerceAtLeast(0),
                (r.getInt("FINISH_DISTANCE") ?: 0).coerceAtLeast(0),
            )
        }
        when (val routes = packetContainer(r.getValue("protocolRouteInfos") ?: r.getValue("STREET_NAMES"))) {
            is JSONObject -> return parseAidlRouteOverview(routes, source, keyType)
            is JSONArray -> {
                if (routes.optJSONObject(0) != null) {
                    val overview = if (r is BroadcastFields && r.body?.opt("protocolRouteInfos") === routes) r.body
                        else JSONObject().put("protocolRouteInfos", routes)
                    return parseAidlRouteOverview(overview, source, keyType)
                }
                val streets = parseStreetNames(routes)
                if (streets.isNotEmpty()) {
                    return ParsedNavEvent.RouteOverviewUpdate(
                        source = source,
                        protocolId = keyType,
                        overview = NavRouteOverviewData(
                            streetNames = streets,
                            totalDistance = (r.getInt("ROUTE_ALL_DIS") ?: 0).coerceAtLeast(0),
                            totalTime = (r.getInt("ROUTE_ALL_TIME") ?: r.getInt("ROUTE_REMAIN_TIME") ?: 0).coerceAtLeast(0),
                            trafficLights = (r.getInt("TRAFFIC_LIGHT_NUM") ?: 0).coerceAtLeast(0),
                            tolls = (r.getInt("TOLLS") ?: 0).coerceAtLeast(0),
                            endPoiName = cleanString(r.getString("END_POI_NAME")),
                            source = source,
                        ),
                    )
                }
            }
        }
        if (r.contains("NEXT_ROAD_NAME") || r.contains("SEG_REMAIN_DIS")) {
            return parseBroadcastGuide(r, source, keyType)
        }
        return ParsedNavEvent.UnhandledPacket(source, keyType)
    }

    private fun parseBroadcastLocation(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val lat = r.getDouble("LAT") ?: r.getDouble("CAR_LATITUDE") ?: r.getDouble("LATITUDE")
        val lon = r.getDouble("LON") ?: r.getDouble("CAR_LONGITUDE") ?: r.getDouble("LONGITUDE")
        val road = r.currentRoad()
        val location = if (isValidLatLon(lat, lon)) {
            NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = normalizeBearing(r.getDouble("BEARING") ?: r.getDouble("CAR_DIRECTION") ?: 0.0),
                speedKmh = (r.getDouble("SPEED") ?: r.getDouble("CUR_SPEED") ?: 0.0).coerceAtLeast(0.0).toFloat(),
                source = source,
            )
        } else null
        // 10065 可在同一包内携带巡航启停、路名与定位，按一个事件归并，避免先后覆盖。
        if (keyType == BC_CRUISE_INFO) {
            val state = r.broadcastState()
            if (state != null) return mapStateEvent(source, keyType, state).copy(
                curRoadName = road, location = location, oemBroadcast = r.packed,
            )
        }
        return if (location != null) ParsedNavEvent.LocationUpdate(source, keyType, location, road)
        else roadEvent(source, keyType, road)
    }

    private fun broadcastCamera(source: NavChannelSource, r: NavExtraReader, dedicated: Boolean): NavCameraAlertData? {
        if (r is BroadcastFields && r.body != null) {
            // 外层明确给出电子眼时不附加内层另一处抓拍点的名称、细类或距离。
            readCamera(source, extras = r.outer, dedicated = dedicated)?.let { return it }
            return readCamera(source, json = r.body, extras = r, dedicated = dedicated)
        }
        return readCamera(source, extras = r, dedicated = dedicated)
    }

    private fun parseBroadcastCamera(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val camera = broadcastCamera(source, r, dedicated = keyType == BC_CAMERA)
            ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
        return ParsedNavEvent.CameraUpdate(source, keyType, camera)
    }

    private fun parseBroadcastExt(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val raw = r.getValue("EXT_DATA") ?: r.getValue("EXTRA_JSON")
        val envelope = if (raw != null) packetContainer(raw) as? JSONObject
            else (r as? BroadcastFields)?.body
        if (envelope != null && envelope.hasProtocolId()) {
            val protocol = envelope.protocolId() ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
            return parseJsonProtocol(envelope, source, protocol)
        }
        if (r.contains("TRAFFIC_LANE_INFOS") || r.contains("EXTRA_DRIVE_WAY")) {
            return parseBroadcastLanes(r, source, keyType)
        }
        if (r.contains("TMC_INFO") || r.contains("TMC_ENABLED")) {
            return parseBroadcastRouteOrTmc(r, source, keyType)
        }
        if (r.contains("CAMERA_DIST") || r.contains("CAMERA_TYPE")) {
            return parseBroadcastCamera(r, source, keyType)
        }
        return ParsedNavEvent.UnhandledPacket(source, keyType)
    }

    internal fun isValidLatLon(lat: Double?, lon: Double?): Boolean {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return false
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        if (abs(lat) < 0.001 && abs(lon) < 0.001) return false
        return true
    }

    internal fun normalizeBearing(deg: Double): Float {
        if (!deg.isFinite()) return 0f
        var m = deg % 360.0
        if (m < 0.0) m += 360.0
        return m.toFloat()
    }

    private fun optCleanString(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val s = cleanString(obj.optString(k, ""))
            if (s.isNotEmpty()) return s
        }
        return ""
    }

    private fun cleanString(raw: String?, maxLen: Int = MAX_STRING_LEN): String {
        if (raw == null) return ""
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return ""
        return if (trimmed.length > maxLen) trimmed.substring(0, maxLen) else trimmed
    }

    private fun optIntFlex(obj: JSONObject, vararg keys: String, defaultValue: Int = 0): Int {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Int -> v
                is Number -> v.toDouble().takeIf { it.isFinite() }?.toInt()
                is Boolean -> if (v) 1 else 0
                is String -> v.trim().let { s ->
                    s.toIntOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
                }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return defaultValue
    }

    private fun optDoubleFlex(obj: JSONObject, vararg keys: String): Double? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Double -> if (v.isFinite()) v else null
                is Float -> if (v.isFinite()) v.toDouble() else null
                is Number -> v.toDouble().takeIf { it.isFinite() }
                is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return null
    }

    /** 严格三态布尔解析：仅接受布尔值、0/1 数值及 "true"/"false"/"1"/"0" 字符串，缺失/null/非法值返回 null。 */
    private fun optExplicitBoolOrNull(obj: JSONObject, vararg keys: String): Boolean? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Boolean -> v
                is Number -> {
                    val d = v.toDouble()
                    when {
                        !d.isFinite() -> null
                        d == 0.0 -> false
                        d == 1.0 -> true
                        else -> null
                    }
                }
                is String -> when (v.trim().lowercase()) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> null
                }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return null
    }

    private fun optBoolFlex(obj: JSONObject, vararg keys: String): Boolean {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                is String -> when (v.trim().lowercase()) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> null
                }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return false
    }
}
