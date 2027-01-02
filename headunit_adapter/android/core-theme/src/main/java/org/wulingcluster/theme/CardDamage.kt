package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

internal fun StandardVehicleState.driveStatusText(): String = when {
    hasLamp("hv_ready") -> "READY 可行驶"
    hasLamp("hv") -> "HV 高压上电"
    else -> "待机中"
}

// 高于 16 位车身字的两位只用于卡片刷新比较，补足前舱盖和未区分门位的旧数据。
private const val CARD_HOOD = 1 shl 16
private const val CARD_GENERIC_DOOR = 1 shl 17

internal fun StandardVehicleState.pageDoors(): Int = with(NavCarSignals) {
    val side = LEFT_FRONT or RIGHT_FRONT or LEFT_REAR or RIGHT_REAR
    var doors = visibleWord(modelId, carBodyWord) and (side or TAIL)
    if (doors and side == 0 && hasLamp("door_open")) doors = doors or CARD_GENERIC_DOOR
    if (hasLamp("hood_open")) doors = doors or CARD_HOOD
    if (hasLamp("trunk_open")) doors = doors or TAIL
    doors
}

internal fun StandardVehicleState.pageDoorWarning(): String? = with(NavCarSignals) {
    val doors = pageDoors()
    if (doors == 0) return@with null
    buildList {
        if (doors and LEFT_FRONT != 0) add("左前门")
        if (doors and RIGHT_FRONT != 0) add("右前门")
        if (doors and LEFT_REAR != 0) add("左后门")
        if (doors and RIGHT_REAR != 0) add("右后门")
        if (doors and CARD_GENERIC_DOOR != 0) add("车门")
        if (doors and CARD_HOOD != 0) add("前舱盖")
        if (doors and TAIL != 0) add("尾门")
    }.joinToString("、", postfix = "未关")
}

internal val StandardVehicleState.pageShowsFuel: Boolean
    get() = powertrain == "PHEV"

private const val RANGE_COLUMN_OFFSET = .22f

internal inline fun StandardVehicleState.pageRanges(
    width: Float, draw: (offsetX: Float, label: String, km: Int) -> Unit,
) {
    val dx = if (pageShowsFuel) width * RANGE_COLUMN_OFFSET else 0f
    draw(-dx, "纯电续航", evRangeKm)
    if (pageShowsFuel) draw(dx, "燃油续航", fuelRangeKm)
}

internal fun StandardVehicleState.pageOdometerText(): String {
    val total = "总里程  : $odoKm km"
    return if (pageShowsFuel) "$total (HEV $hevOdoKm km)" else total
}

/** The card backdrop and page title stay fixed until the page or theme changes. */
internal fun DirtyRects.card(w: ThemeWidget, a: StandardVehicleState, b: StandardVehicleState) {
    val cx = w.x + w.width / 2
    val cy = w.y + w.height / 2
    val bottom = w.y + w.height
    val modelChanged = a.modelId != b.modelId
    if (a.faultPopupId != b.faultPopupId || modelChanged && b.faultPopupId > 0) {
        // 提示出现或消失时，门盖和行程文字也会换行。
        val top = if (b.curPage == 0 || b.curPage == 1) bottom - 84 else bottom - 56
        add(w.x, top, w.x + w.width, bottom - 8)
    }
    when (b.curPage) {
        0 -> {
            if (a.driveStatusText() != b.driveStatusText())
                add(cx - 112, cy - 24, cx + 112, cy + 18)
            if (a.pageDoors() != b.pageDoors())
                add(w.x, bottom - 84, w.x + w.width, bottom - 12)
        }
        1 -> {
            val dx = (w.width * RANGE_COLUMN_OFFSET).toInt()
            if (a.pageShowsFuel != b.pageShowsFuel) {
                // 单列与双列切换需要同时擦除旧数值、下方标题和居中位置。
                add(cx - dx - 176, cy - 56, cx + dx + 176, cy + 44)
            } else {
                val evX = if (b.pageShowsFuel) cx - dx else cx
                if (a.evRangeKm != b.evRangeKm) add(evX - 176, cy - 56, evX + 176, cy + 16)
                if (b.pageShowsFuel && a.fuelRangeKm != b.fuelRangeKm)
                    add(cx + dx - 176, cy - 56, cx + dx + 176, cy + 16)
            }
            if (a.tripKm != b.tripKm || a.powerKw != b.powerKw)
                add(w.x, bottom - 84, w.x + w.width, bottom - 14)
        }
        2 -> {
            for (i in 0..3) {
                if (!modelChanged && a.tirePressureKpa(i) == b.tirePressureKpa(i) &&
                    a.tireTemperatureC(i) == b.tireTemperatureC(i) &&
                    a.isTireAbnormal(i) == b.isTireAbnormal(i)
                ) continue
                val x = cx + (w.width * if (i % 2 == 0) -.24f else .24f).toInt()
                val y = cy + (w.height * if (i < 2) -.19f else .19f).toInt()
                add(x - 104, y - 38, x + 104, y + 36)
            }
        }
        4 -> if (a.adasPopupId != b.adasPopupId || modelChanged && b.adasPopupId > 0)
            add(w.x, cy - 30, w.x + w.width, cy + 24)
        else -> {
            // Version and model strings are supplied by the adapter and can overflow the card.
            fun row(y: Int) = add(w.x + 20, w.y + y - 26, Int.MAX_VALUE, w.y + y + 12)
            if (a.modelId != b.modelId || a.powertrain != b.powertrain) row(96)
            if (a.odoKm != b.odoKm || a.pageShowsFuel != b.pageShowsFuel ||
                (b.pageShowsFuel && a.hevOdoKm != b.hevOdoKm)) row(136)
            if (a.lampWord1 != b.lampWord1 || a.lampWord2 != b.lampWord2) row(176)
            if (a.swVersion != b.swVersion) row(216)
        }
    }
}

internal fun StandardVehicleState.badgeKeys() =
    activeLamps.filter { it != "turn_left" && it != "turn_right" }.take(12)

// Drawing and erasing use identical positions, including the gap around the clock.
internal inline fun ThemeWidget.badgeSlots(count: Int, visit: (Int, Int) -> Unit) {
    var left = x
    for (i in 0 until count) {
        if (left in 551..719) left = 720
        if (left + 56 > x + width) break
        visit(i, left)
        left += 60
    }
}

internal fun DirtyRects.badges(w: ThemeWidget, a: StandardVehicleState, b: StandardVehicleState) {
    val old = a.badgeKeys()
    val new = b.badgeKeys()
    val cy = w.y + w.height / 2
    w.badgeSlots(maxOf(old.size, new.size)) { i, x ->
        if (old.getOrNull(i) != new.getOrNull(i))
            add(x - 12, minOf(w.y - 2, cy - 16), x + 66, maxOf(w.y + w.height + 2, cy + 18))
    }
}
