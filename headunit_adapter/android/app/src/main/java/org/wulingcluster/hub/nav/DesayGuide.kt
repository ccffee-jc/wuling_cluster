package org.wulingcluster.hub.nav

import android.os.Parcel

/** 德赛 NavigationInfoCallback 的状态是同步事务 1，详情是单向事务 3。 */
internal fun readDesayInfo(code: Int, data: Parcel): PsmapNavSession.() -> Unit {
    when (code) {
        1 -> {
            val active = data.flag()
            return { desayState(active) }
        }
        3 -> {
            require(data.flag())
            val details = decodeDesayGuide({ data.int() }, { data.long() }, { data.text() })
            return { desayGuide(details) }
        }
        else -> throw IllegalArgumentException()
    }
}

internal data class DesayGuide(
    val type: Int,
    val road: String?,
    val icon: Int,
    val nearIcon: Int,
    val remaining: Int,
    val nearDistance: Int,
    val seconds: Int,
    val segment: Int,
    val total: Int,
    val eta: String?,
) {
    companion object {
        const val MAIN = 1
        const val NEAR = 8
        const val CLEAR_NEAR = 11
    }
}

/** v1496 的 NavigationDetailsInfo 总是写满 19 项，未赋值的槽位不能当成实时数据。 */
internal inline fun decodeDesayGuide(int: () -> Int, long: () -> Long, text: () -> String?): DesayGuide {
    val type = int()
    val road = text()
    val icon = int()
    val nearIcon = int()
    val remaining = int()
    val nearDistance = int()
    val seconds = int()
    val segment = int()
    val total = int()
    repeat(2) { text() }
    repeat(3) { int() }
    repeat(2) { text() }
    val eta = text()
    long()
    int()
    return DesayGuide(type, road, icon, nearIcon, remaining, nearDistance, seconds, segment, total, eta)
}

// 星期、未知语言等无法唯一解释的字符串交给 reducer 按剩余秒数估计。
private val DESAY_CLOCK = Regex(
    """(?:(今天|明天|后天|大后天)\s*)?(?:(凌晨|早上|上午|中午|下午|晚上)\s*)?([01]?\d|2[0-3])[:：]([0-5]\d)\s*(?:到达|抵达)?""",
)

internal fun desayEta(raw: String?): String {
    if (raw == null || raw.length !in 1..64) return ""
    val (day, period, hourText, minute) = DESAY_CLOCK.matchEntire(raw.trim())?.destructured ?: return ""
    val prefix = when (day) {
        "明天" -> "+1 "
        "后天" -> "+2 "
        "大后天" -> "+3 "
        else -> ""
    }
    val hour = hourText.toIntOrNull() ?: return ""
    if (period.isNotEmpty() && hour !in 1..12) return ""
    val clock = when (period) {
        "下午", "晚上" -> hour % 12 + 12
        "中午" -> if (hour in 1..5) hour + 12 else hour
        "凌晨", "上午", "早上" -> hour % 12
        else -> hour
    }
    return prefix + clock.toString().padStart(2, '0') + ":" + minute
}
