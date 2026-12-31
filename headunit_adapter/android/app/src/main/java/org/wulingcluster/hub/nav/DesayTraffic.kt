package org.wulingcluster.hub.nav

import android.os.Parcel
import org.wulingcluster.sdk.NavChannelSource.AIDL
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem

/** 只读取 TmcInfo 固定字段。回调返回后不能再访问 Parcel。 */
internal fun readDesayTraffic(data: Parcel): PsmapNavSession.() -> Unit {
    val traffic = decodeDesayTraffic({ data.int() }, { data.long() })
    return { desayTraffic(traffic) }
}

/** 德赛西威的 lightBarItems 是剩余路况分段，timeOfSeconds 为路段耗时。 */
internal inline fun decodeDesayTraffic(int: () -> Int, long: () -> Long): NavTmcData {
    val present = int()
    require(present in 0..1)
    if (present == 0) return NavTmcData(source = AIDL)
    val total = long()
    val remaining = long()
    val count = int()
    // 现有 PSMap 和仪表最多显示 64 段，避免截取前几段后错误地拉伸到终点。
    require(total in 0L..Int.MAX_VALUE.toLong() && remaining in 0L..total && count in -1..64)
    if (count <= 0) return NavTmcData(source = AIDL)

    val items = ArrayList<NavTmcItem>(count)
    var sum = 0L
    repeat(count) {
        require(int() == 1) // writeTypedList 每项的非空标志
        val status = int()
        val length = int()
        long() // timeOfSeconds
        repeat(6) { int() } // 起止 segment、link 索引及 link 状态
        require(status in 0..5 && length >= 0)
        sum += length.toLong()
        require(sum <= remaining)
        if (length > 0) items.add(NavTmcItem(status, length, length / remaining.toFloat()))
    }
    // 原车按各段 length 求和生成剩余距离。拒绝错位和不完整的分段。
    require(sum == remaining)
    if (items.isEmpty()) return NavTmcData(source = AIDL)
    return NavTmcData(
        enabled = true, totalDistance = total.toInt(), remainDistance = remaining.toInt(),
        finishDistance = (total - remaining).toInt(), items = items, source = AIDL,
    )
}
