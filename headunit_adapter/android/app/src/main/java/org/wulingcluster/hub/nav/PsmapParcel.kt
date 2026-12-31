package org.wulingcluster.hub.nav

import android.os.Parcel

/** 在 Binder 线程完成边界检查与复制，非法包不进入导航队列。 */
internal fun Parcel.int(): Int {
    require(dataAvail() >= 4)
    return readInt()
}

internal fun Parcel.long(): Long {
    require(dataAvail() >= 8)
    return readLong()
}

internal fun Parcel.flag(): Boolean = when (int()) {
    0 -> false
    1 -> true
    else -> throw IllegalArgumentException()
}

internal fun Parcel.text(): String? {
    val start = dataPosition()
    val size = int()
    require(size in -1..AmapNavProtocolParser.MAX_JSON_LENGTH)
    if (size < 0) return null
    require(dataAvail() >= (size + 1) * 2)
    setDataPosition(start)
    return requireNotNull(readString())
}
