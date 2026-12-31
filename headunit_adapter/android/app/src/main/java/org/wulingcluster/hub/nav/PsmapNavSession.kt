package org.wulingcluster.hub.nav

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.wulingcluster.sdk.NavChannelSource.AIDL
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem

/** 一个已验证的 PSMap 服务连接独占一个会话。所有回调都在同一个 IO 队列执行。 */
internal class PsmapNavSession(
    private val elapsed: () -> Long,
    private val emit: (ParsedNavEvent) -> Unit,
) {
    var guiding = false
        private set
    private var guide = NavGuideData(source = AIDL)
    private var hasTbt = false
    private var iconUntil = 0L
    private var nearUntil = 0L
    private var desayStopped = false
    private var areaUntil = 0L
    private var exitUntil = 0L
    private var total = 0

    fun reset() {
        guiding = false
        guide = NavGuideData(source = AIDL)
        hasTbt = false
        iconUntil = 0L
        nearUntil = 0L
        desayStopped = false
        areaUntil = 0L
        exitUntil = 0L
        total = 0
    }

    /** 查询异常用 null 表达，不能把异常或初次查询的待机状态当成导航结束。 */
    fun state(active: Boolean?) {
        if (active == null || active == guiding) return
        reset()
        guiding = active
        emit(ParsedNavEvent.StateUpdate(
            source = AIDL, protocolId = PROTO_STATE,
            rawState = if (active) 8 else 9,
            kind = if (active) NavStateKind.NAV_START else NavStateKind.NAV_STOP,
        ))
    }

    fun desayState(active: Boolean) {
        state(active)
        // 明确结束后，忽略异步队列中迟到的详情，直至服务发来下一次开始。
        desayStopped = !active
    }

    fun desayGuide(value: DesayGuide) {
        when (value.type) {
            DesayGuide.MAIN -> {
                if (desayStopped || (value.road?.length ?: 0) > 128 ||
                    value.segment < 0 || value.remaining < 0 || value.seconds < 0 ||
                    (value.road.isNullOrBlank() && value.segment == 0 && value.remaining == 0)) return
                // 中途绑定可能收不到已发过的开始回调。仅完整引导可启动，重复开始不丢首帧。
                if (!guiding) state(true)
                total = value.total.takeIf { it >= value.remaining } ?: 0
                updateTbt(value.road, value.segment, value.remaining, value.seconds, value)
            }
            DesayGuide.NEAR, DesayGuide.CLEAR_NEAR -> {
                if (!guiding) return
                val clear = value.type == DesayGuide.CLEAR_NEAR
                if (!clear && (value.nearIcon !in 0..999 || value.nearDistance < 0)) return
                val now = elapsed()
                val expiredTurn = prune(now)
                nearUntil = if (clear) 0L else now + ATTACHMENT_MS
                patch(guide.copy(
                    nextNextTurnIcon = if (clear) 0 else value.nearIcon,
                    nextSegRemainDis = if (clear) 0 else value.nearDistance,
                ), turn = expiredTurn)
            }
        }
    }

    fun desayTraffic(data: NavTmcData) {
        if (guiding) emit(ParsedNavEvent.TmcUpdate(AIDL, PROTO_TMC, data))
    }

    fun routeLength(length: Long) {
        if (guiding && length in 0L..Int.MAX_VALUE.toLong()) total = length.toInt()
    }

    /** 转向与出口图标只按对应回调续期。路口切换或完整引导超时后不再借用旧附件。 */
    private fun prune(now: Long, switched: Boolean = false): Boolean {
        val hadIcon = guide.turnIcon > 0
        if (switched || now >= iconUntil) {
            iconUntil = 0
            if (guide.turnIcon != 0) guide = guide.copy(turnIcon = 0)
        }
        if (switched || now >= nearUntil) {
            nearUntil = 0L
            if (guide.nextNextTurnIcon != 0 || guide.nextSegRemainDis != 0) {
                guide = guide.copy(nextNextTurnIcon = 0, nextSegRemainDis = 0)
            }
        }
        if (switched || now >= areaUntil) {
            areaUntil = 0
            if (guide.sapaName.isNotEmpty()) guide = guide.copy(sapaName = "", sapaDist = 0, sapaType = 0)
        }
        if (switched || now >= exitUntil) {
            exitUntil = 0
            if (guide.exitNameInfo.isNotEmpty() || guide.exitDirectionInfo.isNotEmpty()) {
                guide = guide.copy(exitNameInfo = "", exitDirectionInfo = "")
            }
        }
        return hadIcon && guide.turnIcon == 0
    }

    fun widgetTbt(raw: String) {
        val obj = readJson(raw) as? JSONObject ?: return
        val name = if (obj.has("nextRouteName")) obj.opt("nextRouteName") as? String ?: return else null
        val segment = if (obj.has("distanceNextRoad")) number(obj.opt("distanceNextRoad")) ?: return else null
        val distance = if (obj.has("remainDist")) number(obj.opt("remainDist")) ?: return else null
        val time = if (obj.has("remainTime")) number(obj.opt("remainTime")) ?: return else null
        tbt(name, segment, distance, time)
    }

    fun tbt(name: String?, segment: Int?, distance: Int?, seconds: Int?) =
        updateTbt(name, segment, distance, seconds, null)

    private fun updateTbt(name: String?, segment: Int?, distance: Int?, seconds: Int?, details: DesayGuide?) {
        if (!guiding || (name?.length ?: 0) > 128 ||
            (segment ?: 0) < 0 || (distance ?: 0) < 0 || (seconds ?: 0) < 0) return
        if (name.isNullOrBlank() && (segment ?: 0) == 0 && (distance ?: 0) == 0) return
        val road = name?.trim() ?: ""
        val changed = hasTbt && (road != guide.nextRoadName ||
            (segment != null && segment > guide.segRemainDis) || (road.isEmpty() && segment == null))
        val hadIcon = guide.turnIcon > 0
        val now = elapsed()
        prune(now, changed)
        if (details != null) iconUntil = now + ATTACHMENT_MS
        guide = guide.copy(
            nextRoadName = road,
            turnIcon = if (details == null) guide.turnIcon else details.icon.takeIf { it in 1..999 } ?: 0,
            etaText = desayEta(details?.eta),
            segRemainDis = segment ?: 0,
            routeRemainDis = distance ?: 0,
            routeRemainTime = seconds ?: 0,
            routeAllDis = total,
        )
        hasTbt = true
        emit(ParsedNavEvent.GuideUpdate(
            source = AIDL, protocolId = PROTO_GUIDE, guide = guide,
            hasTurnFields = guide.turnIcon > 0 || hadIcon || changed,
            hasNextRoad = name != null, hasSegmentDistance = segment != null,
        ))
    }

    private fun patch(next: NavGuideData, turn: Boolean = false) {
        if (!guiding) return
        guide = next
        if (hasTbt) emit(ParsedNavEvent.GuideUpdate(
            source = AIDL, protocolId = PROTO_GUIDE, guide = next,
            partialGuide = true, hasTurnFields = turn,
        ))
    }

    fun image(id: String?) {
        if (!guiding) return
        val icon = if (id.isNullOrBlank()) 0 else {
            if (id.length > 256) return
            ICON.find(id)?.groupValues?.get(1)?.toIntOrNull() ?: return
        }
        val now = elapsed()
        prune(now)
        iconUntil = now + ATTACHMENT_MS
        patch(guide.copy(turnIcon = icon), turn = true)
    }

    fun serviceArea(name: String?, distance: Long, highway: Boolean) {
        if (!guiding || (name?.length ?: 0) > 128) return
        val place = name.orEmpty().trim()
        if (place.isNotEmpty() && distance !in 0L..Int.MAX_VALUE.toLong()) return
        val now = elapsed()
        val expiredTurn = prune(now)
        areaUntil = now + ATTACHMENT_MS
        patch(guide.copy(
            sapaName = place,
            sapaDist = if (place.isEmpty()) 0 else distance.toInt(),
            sapaType = if (place.isNotEmpty() && highway) 1 else 0,
        ), turn = expiredTurn)
    }

    /** 缺字段表示保持。清空名称或更换出口时，不得继续使用原出口方向。 */
    fun exit(name: String?, direction: String?) {
        if (!guiding || (name?.length ?: 0) > 128 || (direction?.length ?: 0) > 128) return
        if (name == null && direction == null) return
        val now = elapsed()
        val expiredTurn = prune(now)
        exitUntil = now + ATTACHMENT_MS
        val next = name?.trim() ?: guide.exitNameInfo
        val dir = direction?.trim() ?: if (next != guide.exitNameInfo || name?.isBlank() == true) "" else guide.exitDirectionInfo
        patch(guide.copy(exitNameInfo = next, exitDirectionInfo = dir), turn = expiredTurn)
    }

    fun hideLanes() = lanes(emptyList())

    private fun lanes(items: List<NavLaneItem>, advised: Int = 0) {
        if (!guiding) return
        emit(ParsedNavEvent.LanesUpdate(
            source = AIDL, protocolId = PROTO_LANES,
            lanes = NavLaneData(enabled = items.isNotEmpty(), items = items, source = AIDL),
            singleDirAdvisedMask = advised,
        ))
    }

    /** 整数合成图标和 Widget 的前后景分离枚举是两套编码。 */
    fun laneCodes(codes: IntArray) {
        if (!guiding || codes.size !in 1..MAX_LANES) return
        var advised = 0
        val items = codes.mapIndexed { index, raw ->
            if (raw !in 0..89 && raw != 255 && raw != -1) return
            if (raw in 15..29 || raw in 56..62) advised = advised or (1 shl index)
            AmapNavProtocolParser.normalizeLaneItem(index, raw, raw in 15..29 || raw in 56..62, 0)
        }
        if (items.any { it.icon in 0..25 }) lanes(items, advised)
    }

    fun widgetLanes(raw: String) {
        if (!guiding) return
        val obj = readJson(raw) as? JSONObject ?: return
        when (obj.opt("trafficLaneEnabled")) {
            false, 0, "0", "false" -> return hideLanes()
            true, 1, "1", "true", null -> Unit
            else -> return
        }
        val back = obj.optJSONArray("amapBackLane") ?: obj.optJSONArray("backLane")
        val front = obj.optJSONArray("amapFrontLane") ?: obj.optJSONArray("frontLane")
        val types = obj.optJSONArray("frontLaneType")
        val primary = back ?: front ?: return
        val size = primary.length()
        if (size !in 1..MAX_LANES || (front != null && front.length() != size)) return
        val items = List(size) { i ->
            val icon = number(primary.opt(i)) ?: return
            if (icon !in 0..25 && icon != 255) return
            val f = if (front == null) 255 else number(front.opt(i)) ?: return
            if (f !in 0..25 && f != 255) return
            val type = types?.opt(i)?.let(::number)?.takeIf { it in 1..6 } ?: when (icon) {
                21 -> 1
                25 -> 2
                23 -> 3
                else -> 0
            }
            NavLaneItem(laneNo = i, icon = icon, advised = f != 255 && f != 15 && f != 22, laneType = type)
        }
        if (items.any { it.icon != 255 }) lanes(items)
    }

    fun traffic(raw: String, remaining: Long) {
        if (!guiding || remaining !in 0L..Int.MAX_VALUE.toLong()) return
        val payload = readJson(raw)
        val array = when (payload) {
            is JSONArray -> payload
            is JSONObject -> {
                when (payload.opt("tmcEnabled") ?: payload.opt("enabled")) {
                    false, 0, "0", "false" -> return clearTraffic()
                    true, 1, "1", "true", null -> Unit
                    else -> return
                }
                payload.optJSONArray("tmcInfo") ?: payload.optJSONArray("tmcInfoList")
                    ?: payload.optJSONArray("items") ?: payload.optJSONArray("lightBarItems")
                    ?: payload.optJSONArray("segments") ?: return
            }
            else -> return
        }
        if (array.length() == 0) return clearTraffic()
        if (array.length() > MAX_TMC) return
        val items = List(array.length()) { i ->
            val item = array.optJSONObject(i) ?: return
            val status = number(item.opt("status") ?: item.opt("tmcStatus")) ?: return
            val dist = number(item.opt("length") ?: item.opt("distance") ?: item.opt("tmcDistance") ?: 0) ?: return
            val pct = (item.opt("percent") ?: 0).toString().toFloatOrNull() ?: return
            if (status !in 0..5 || pct !in 0f..100f || (dist == 0 && pct == 0f)) return
            NavTmcItem(status, dist, pct)
        }
        val sum = items.sumOf { it.distance.toLong() }
        if (sum > Int.MAX_VALUE) return
        val fractions = items.all { it.percent > 0f }
        if (!fractions && items.any { it.distance <= 0 }) return
        val weight = if (fractions) items.sumOf { it.percent.toDouble() } else sum.toDouble()
        val normalized = items.map { item ->
            val part = if (fractions) item.percent.toDouble() else item.distance.toDouble()
            item.copy(percent = (part / weight).toFloat())
        }
        val length = maxOf(total, remaining.toInt(), sum.toInt())
        emit(ParsedNavEvent.TmcUpdate(AIDL, PROTO_TMC, NavTmcData(
            enabled = true, totalDistance = length, remainDistance = remaining.toInt(),
            finishDistance = length - remaining.toInt(), items = normalized, source = AIDL,
        )))
    }

    private fun clearTraffic() {
        emit(ParsedNavEvent.TmcUpdate(AIDL, PROTO_TMC, NavTmcData(enabled = false, source = AIDL)))
    }

    companion object {
        const val PROTO_STATE = 1941201
        const val PROTO_GUIDE = 1941202
        const val PROTO_LANES = 1941203
        const val PROTO_TMC = 1941204
        const val MAX_LANES = 16
        private const val MAX_TMC = 64
        private const val ATTACHMENT_MS = 12_000L
        private val ICON = Regex("""(?:^|[^a-zA-Z0-9])sou(\d{1,3})(?:$|[^a-zA-Z0-9])""", RegexOption.IGNORE_CASE)

        private fun number(value: Any?): Int? {
            val d = when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull() ?: return null
                else -> return null
            }
            return d.toInt().takeIf { it >= 0 && d == it.toDouble() }
        }

        private fun readJson(raw: String): Any? {
            if (raw.length !in 2..AmapNavProtocolParser.MAX_JSON_LENGTH) return null
            // 大小和深度先于 JSONTokener 递归解析检查，包含 Android 支持的单引号。
            var depth = 0
            var quote = '\u0000'
            var escaped = false
            for (c in raw) {
                when {
                    escaped -> escaped = false
                    quote != '\u0000' -> when (c) {
                        '\\' -> escaped = true
                        quote -> quote = '\u0000'
                    }
                    c == '"' || c == '\'' -> quote = c
                    c == '[' || c == '{' -> if (++depth > 8) return null
                    c == ']' || c == '}' -> if (--depth < 0) return null
                    c == '#' || c == '/' -> return null
                }
            }
            if (depth != 0 || quote != '\u0000') return null
            return runCatching {
                val tokener = JSONTokener(raw)
                tokener.nextValue().takeIf { tokener.nextClean() == '\u0000' }
            }.getOrNull()
        }
    }
}
