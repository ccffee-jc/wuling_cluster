package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import org.wulingcluster.sdk.ParkingRadar
import org.wulingcluster.sdk.StandardVehicleState

/** 路面上沿到车头只有 55px。按实际字宽排版，不截断原厂的操作指令。 */
internal class NavRoadMessageCanvas {
    private val state = RoadMessageState()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    // 描边以字形边缘为中心，随后填字，外侧保留约 1px 的明暗边界。
    private val outline = Paint(label).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeJoin = Paint.Join.ROUND
    }
    private val ink = Rect()
    private val first = Line()
    private val second = Line()
    private var compact = false
    private var sideBySide = false
    private var urgent = false
    private var top = ROAD_TOP
    private var height = 0f
    private var halfWidth = 0f
    private var bottom = ROAD_TOP
    private var parking: ParkingRadar? = null
    private var frontDistance = ""
    private var rearDistance = ""

    /** 车道标记从返回的下边界之后开始。无消息时不改变原布局。 */
    fun prepare(
        vehicle: StandardVehicleState,
        lanes: Boolean,
        assist: NavAssistDisplay = NavAssistDisplay.resolve(vehicle),
        allowParking: Boolean = true,
    ): Float {
        val messagesChanged = state.update(vehicle, assist)
        val hasVehicle = state.vehicle.isNotEmpty()
        val hasAssist = state.assist.isNotEmpty()
        // 只用空闲的道路提示区。车道、目标、接管或任何原车文案出现时立即让位。
        val radar = if (allowParking && !hasVehicle && !hasAssist && state.extra.isEmpty())
            NavParkingRadar.visible(vehicle, lanes, assist) else null
        if (!messagesChanged && lanes == compact && (parking == radar ||
            NavParkingRadar.word(parking) == NavParkingRadar.word(radar))) return bottom
        compact = lanes
        parking = radar
        if (radar != null) {
            frontDistance = radar.frontCm?.let { "$it cm" } ?: "—"
            rearDistance = radar.rearCm?.let { "$it cm" } ?: "—"
            bottom = ROAD_TOP + 46f
            return bottom
        }
        if (!hasVehicle && !hasAssist) {
            bottom = ROAD_TOP
            return bottom
        }
        val hasExtra = state.extra.isNotEmpty()
        val both = (hasVehicle || hasExtra) && hasAssist
        val text = when {
            hasVehicle -> state.vehicle
            hasExtra -> state.extra
            else -> state.assist
        }
        val tone = when {
            hasVehicle -> state.vehicleTone
            hasExtra -> state.extraTone
            else -> state.assistTone
        }
        val three = hasVehicle && hasExtra
        // 两行、并排或第三条独立告警任一为红色，都保留整组的可读性保护。
        urgent = tone == RoadMessageTone.URGENT ||
            (both && state.assistTone == RoadMessageTone.URGENT) ||
            (three && state.extraTone == RoadMessageTone.URGENT)
        label.textSize = 18f
        val pairWithVehicle = three && label.measureText(text) < label.measureText(state.assist)
        val split = if (both || compact) -1 else text.indexOf('\n')
        // 有真实车道时尽量并排，避免两条短提示把车模和车道箭头挤小。
        sideBySide = both && !three && compact && fitsPair(text, state.assist)
        val twoRows = (both && !sideBySide) || split >= 0
        val size = when {
            twoRows -> if (compact) 16f else 19f
            else -> if (compact) 18f else 23f
        }
        height = when {
            twoRows -> if (compact) 19f else 23f
            else -> if (compact) 22f else 32f
        }
        top = if (compact) ROAD_TOP else if (twoRows) ROAD_TOP + 2f else ROAD_TOP + 6f
        bottom = top + if (twoRows) 2f * height else height
        first.set(if (split >= 0) text.substring(0, split) else text, tone, size, pairWithVehicle)
        when {
            both -> second.set(state.assist, state.assistTone, size, three && !pairWithVehicle)
            split >= 0 -> second.set(text.substring(split + 1), tone, size)
            else -> second.clear()
        }
        val width = if (sideBySide) first.width + GAP + second.width else maxOf(first.width, second.width)
        halfWidth = width * 0.5f + 12f
        return bottom
    }

    private fun fitsPair(vehicle: String, assist: String): Boolean {
        if ('\n' in vehicle || '\n' in assist) return false
        label.textSize = 18f
        return label.measureText(vehicle) + GAP + label.measureText(assist) <= MAX_WIDTH
    }

    private inner class Line {
        var text = ""
        var width = 0f
        private var size = 0f
        private var offset = 0f
        private var tone = RoadMessageTone.VEHICLE
        private var prefixWidth = 0f
        private var naturalWidth = 0f

        fun clear() {
            text = ""
            width = 0f
        }

        fun set(raw: String, color: RoadMessageTone, preferred: Float, withAlert: Boolean = false) {
            text = raw.replace('\n', ' ')
            tone = color
            label.textSize = preferred
            val gap = if (withAlert) ALERT_GAP else 0f
            val measured = label.measureText(text) + if (withAlert) label.measureText(state.extra) else 0f
            // 双长弹窗并发独立警告时，先适当收窄字形，保留可读字高和全部原文。
            val fit = if (measured > MAX_WIDTH - gap) (MAX_WIDTH - gap) / measured else 1f
            label.textSize = if (withAlert) maxOf(15f, preferred * fit) else preferred * fit
            label.getTextBounds(text, 0, text.length, ink)
            size = label.textSize
            prefixWidth = if (withAlert) label.measureText(state.extra) + gap else 0f
            // 使用实测字宽，避免字体逐字取整让长句的衬底越出路面。
            naturalWidth = label.measureText(text) + prefixWidth
            width = minOf(naturalWidth, MAX_WIDTH)
            offset = -ink.exactCenterY()
        }

        private fun color(p: M5Tokens, tone: RoadMessageTone) = when (tone) {
            RoadMessageTone.VEHICLE -> p.ink
            RoadMessageTone.ASSIST -> p.ice
            RoadMessageTone.CHARGE -> p.green
            RoadMessageTone.WARNING -> p.amber
            RoadMessageTone.URGENT -> if (p.day) p.red else 0xFFFF848A.toInt()
        }

        fun draw(canvas: Canvas, p: M5Tokens, cx: Float, cy: Float) {
            val saved = if (!urgent || naturalWidth > width) canvas.save() else -1
            try {
                if (!urgent) {
                    canvas.clipRect(ROAD_LEFT, cy - height * .5f, ROAD_RIGHT, cy + height * .5f)
                    // 此时仍在整行坐标中。width 已包含联动告警前缀及长句横向压缩。
                    val radius = width * .5f + 2f
                    PriorityRegions.mark(canvas, cx - radius, cy - height * .5f, cx + radius, cy + height * .5f)
                }
                if (naturalWidth > width) canvas.scale(width / naturalWidth, 1f, cx, cy)
                label.textSize = size
                val prefixX = cx - (naturalWidth - prefixWidth + ALERT_GAP) * .5f
                val textX = cx + prefixWidth * .5f
                val baseline = cy + offset
                if (!urgent) {
                    outline.textSize = size
                    if (prefixWidth > 0f) canvas.drawText(state.extra, prefixX, baseline, outline)
                    canvas.drawText(text, textX, baseline, outline)
                }
                if (prefixWidth > 0f) {
                    label.color = color(p, state.extraTone)
                    canvas.drawText(state.extra, prefixX, baseline, label)
                }
                label.color = color(p, tone)
                canvas.drawText(text, textX, baseline, label)
            } finally {
                if (saved >= 0) canvas.restoreToCount(saved)
            }
        }
    }

    fun draw(canvas: Canvas, p: M5Tokens) {
        if (bottom <= ROAD_TOP) return
        val x = NavCarPose.CX
        parking?.let {
            PriorityRegions.mark(canvas, x - 128f, ROAD_TOP + 2f, x + 128f, bottom)
            brush.color = p.chip
            canvas.drawRoundRect(x - 128f, ROAD_TOP + 2f, x + 128f, bottom, 9f, 9f, brush)
            drawRadarRow(canvas, p, it, FRONT_ZONES, ROAD_TOP + 14f, "前", frontDistance)
            drawRadarRow(canvas, p, it, REAR_ZONES, ROAD_TOP + 34f, "后", rearDistance)
            return
        }
        if (urgent) {
            PriorityRegions.mark(canvas, x - halfWidth, top, x + halfWidth, bottom)
            brush.color = p.chip
            canvas.drawRoundRect(x - halfWidth, top, x + halfWidth, bottom, 8f, 8f, brush)
        } else {
            outline.color = if (p.day) 0xA6FFFFFF.toInt() else 0xA6000000.toInt()
        }
        val y = top + height * 0.5f
        if (sideBySide) {
            val divider = x + (first.width - second.width) * 0.5f
            if (!urgent) PriorityRegions.mark(canvas, divider - .5f, y - 7f, divider + .5f, y + 7f)
            brush.color = p.sub
            canvas.drawRect(divider - 0.5f, y - 7f, divider + 0.5f, y + 7f, brush)
            first.draw(canvas, p, x - (second.width + GAP) * 0.5f, y)
            second.draw(canvas, p, x + (first.width + GAP) * 0.5f, y)
        } else {
            first.draw(canvas, p, x, y)
            if (second.text.isNotEmpty()) second.draw(canvas, p, x, y + height)
        }
    }

    private fun drawRadarRow(
        canvas: Canvas, p: M5Tokens, radar: ParkingRadar, zones: IntArray,
        cy: Float, title: String, distance: String,
    ) {
        val cx = NavCarPose.CX
        label.color = p.ink
        label.textSize = 16f
        canvas.drawText(title, cx - 108f, cy + 5f, label)
        canvas.drawText(distance, cx + 88f, cy + 5f, label)
        for (i in zones.indices) {
            val left = cx - 88f + i * 24f
            val code = radar.zone(zones[i])
            brush.color = when (code) {
                1 -> p.green
                2 -> p.amber
                3 -> p.red
                0 -> p.track
                else -> p.mute
            }
            // 不可用的分区仅画短横线，区别于有效且未亮的底槽。
            if (code == null) canvas.drawRect(left + 5f, cy - 1f, left + 15f, cy + 1f, brush)
            else canvas.drawRoundRect(left, cy - 5f, left + 20f, cy + 5f, 3f, 3f, brush)
        }
    }

    private companion object {
        // 沿用原车车头向上时的左右顺序，分区下标从 0 起。
        val FRONT_ZONES = ParkingRadar.frontIndices.toIntArray()
        val REAR_ZONES = ParkingRadar.rearIndices.toIntArray()
        const val MAX_WIDTH = ROAD_RIGHT - ROAD_LEFT - 26f
        const val GAP = 24f
        const val ALERT_GAP = 12f
    }
}
