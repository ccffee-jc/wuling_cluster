package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/** 只处理原车前向目标图。组合道路、独立目标和驾驶辅助卡共用相同的取景和对齐方式。 */
internal class NavTargetPainter {
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bounds = Rect()
    private val sources = IdentityHashMap<Bitmap, Rect>()

    fun draw(c: Canvas, bitmap: Bitmap?, x: Float, y: Float, width: Float, height: Float): Boolean {
        if (bitmap == null || bitmap.isRecycled) return false
        val source = sources.getOrPut(bitmap) { visibleBounds(bitmap) }
        val scale = minOf(width / source.width(), height / source.height())
        val w = (source.width() * scale).roundToInt().coerceAtLeast(1)
        val h = (source.height() * scale).roundToInt().coerceAtLeast(1)
        val l = (x - w * .5f).roundToInt()
        val t = (y - h * .5f).roundToInt()
        bounds.set(l, t, l + w, t + h)
        PriorityRegions.mark(c, l.toFloat(), t.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        c.drawBitmap(bitmap, source, bounds, image)
        return true
    }

    // 原图边角有近乎透明的残影，尤以锥桶为甚。每张资源只扫描一次，保留 1px 抗锯齿边缘。
    private fun visibleBounds(bitmap: Bitmap): Rect {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var left = w
        var right = 0
        var top = h
        var bottom = 0
        for (y in 0 until h) for (x in 0 until w) {
            if (pixels[y * w + x] ushr 24 < 32) continue
            left = minOf(left, x)
            right = maxOf(right, x + 1)
            top = minOf(top, y)
            bottom = maxOf(bottom, y + 1)
        }
        if (left >= right) return Rect(0, 0, w, h)
        return Rect(maxOf(0, left - 1), maxOf(0, top - 1), minOf(w, right + 1), minOf(h, bottom + 1))
    }
}

/** 自车后轮位置不动。车头前优先保留原车文字和高德指引，不把跟车目标画进相邻车道。 */
internal class NavAssistRoadLayout {
    enum class Front { STACK, ROW, SIDE }

    var front = Front.STACK
        private set
    var frontY = 0f
        private set
    var flankTop = 0f
        private set
    val flankY get() = (flankTop + NavCarPose.GROUND_Y) / 2f

    fun update(messageBottom: Float, lanes: RoadMarkingLayout?) {
        val end = lanes?.firstMarkingTop ?: NavLaneGeometry.DEFAULT_ARROW_BOTTOM_Y
        flankTop = maxOf(NavCarPose.NOSE_Y, messageBottom + 3f, (lanes?.arrowBottom ?: ROAD_TOP) + 4f)
        front = when {
            end - messageBottom >= 46f -> Front.STACK
            end - messageBottom >= 24f -> Front.ROW
            else -> Front.SIDE
        }
        frontY = if (front == Front.SIDE) flankY else (messageBottom + end) * .5f
    }
}

/**
 * 原车辅助线只画在车身两侧，和上方高德车道箭头分区。不从高德路线推断辅助驾驶状态，
 * 不把间距档位换算成米数。所有位置固定在车身坐标系内，不随道路动画或车速滚动。
 */
internal class NavAssistRoadCanvas {
    private val layout = NavAssistRoadLayout()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textSize = 14f
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val targets = NavTargetPainter()

    fun draw(
        canvas: Canvas, p: M5Tokens, assist: NavAssistDisplay, messageBottom: Float,
        roadWithLanes: F510sNavRoadCanvas?, nowElapsedMs: Long, layer: RoadLayer? = null,
    ) {
        if (!assist.hasRoadGraphics) return
        layout.update(messageBottom, roadWithLanes?.layout)
        val save = canvas.save()
        try {
            if (!canvas.clipRect(ROAD_LEFT, ROAD_TOP, ROAD_RIGHT, ROAD_BOTTOM)) return
            val y = layout.flankY.roundToInt().toFloat()
            if ((layer == null || layer == RoadLayer.TARGET || layer == RoadLayer.GAP) &&
                (assist.targetType != 0 || assist.followingGap != 0)) drawFront(canvas, p, assist, layer)
            if (layer == null || layer == RoadLayer.LEFT_LINE)
                drawLane(canvas, p, -1f, assist.leftLineType, assist.leftLineColor)
            if (layer == null || layer == RoadLayer.RIGHT_LINE)
                drawLane(canvas, p, 1f, assist.rightLineType, assist.rightLineColor)
            if ((layer == null || layer == RoadLayer.CHANGE) && assist.laneChange != 0 && assist.blinkOn(nowElapsedMs)) {
                val side = if (assist.laneChange == 1) -1f else 1f
                drawChange(canvas, p, NavCarPose.CX + side * 89.5f, y, side)
            }
            if ((layer == null || layer == RoadLayer.DEPARTURE) && assist.laneDeparture != 0) {
                drawDeparture(canvas, p, NavCarPose.CX - 204f, y, assist.laneDeparture)
            }
            if ((layer == null || layer == RoadLayer.REAR) && assist.rearCollision)
                drawRearWarning(canvas, p, NavCarPose.CX - 151f, y, underCar = true)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawFront(c: Canvas, p: M5Tokens, a: NavAssistDisplay, layer: RoadLayer?) {
        val target = NavFrontTarget.fromCode(a.targetType)
        val gap = a.followingGap != 0
        if (layer == RoadLayer.TARGET && target == null || layer == RoadLayer.GAP && !gap) return
        // A gap without a detected target owns its own caption. A pair shares a
        // single plate beneath target and bars, never double-blended.
        val showTarget = layer != RoadLayer.GAP || target == null
        val bitmap = if (showTarget) target?.icon(a.targetColor)?.bitmap else null
        val pair = target != null && gap
        val cx = NavCarPose.CX
        val y = layout.frontY.roundToInt().toFloat()
        val stacked = layout.front == NavAssistRoadLayout.Front.STACK
        val side = layout.front == NavAssistRoadLayout.Front.SIDE
        var gapX = cx
        var gapY = y
        if (stacked) {
            // 无车道指引时沿中轴排列。上方目标与下方四档间距之间保留间隙。
            val iconY = if (pair) y - 9f else y
            val size = if (pair) 28f else 40f
            if (showTarget && target != null && !targets.draw(c, bitmap, cx, iconY, size, size)) {
                label.color = p.ink
                markTargetLabel(c, target.label, cx, iconY)
                c.drawText(target.label, cx, iconY + 5f, label)
            }
            if (pair) gapY += 14f
        } else {
            // 普通车道上方只有 24px；有特殊车道或两行告警时改用右侧状态牌。
            // 右侧固定左边距，三字标签向右扩展，避开辅助变道箭头。
            val title = target?.label ?: "车距"
            val textWidth = title.length * label.textSize
            val width = textWidth + (if (pair) 86f else 50f)
            val left = if (side) cx + (if (pair) 109f else 127f) else cx - width * .5f
            val halfHeight = if (side) 14f else 11f
            if (showTarget) {
                PriorityRegions.mark(c, left, y - halfHeight, left + width, y + halfHeight)
                brush.color = p.chip
                c.drawRoundRect(left, y - halfHeight, left + width, y + halfHeight, 7f, 7f, brush)
                label.color = p.ink
                c.drawText(title, left + 7f + textWidth * .5f, y + 5f, label)
                targets.draw(c, bitmap, left + textWidth + 30f, y, 32f, if (side) 26f else 20f)
            }
            gapX = left + width - 22f
        }
        if (gap && layer != RoadLayer.TARGET) {
            val center = gapX
            val bottom = gapY + 8f
            val width = if (stacked) 20f else 14f
            if (stacked || layer == RoadLayer.GAP)
                PriorityRegions.mark(c, center - width - 1f, bottom - 16f, center + width + 1f, bottom)
            // 第一档贴近自车。每条占满 3 行像素，留出 1 行分隔，不把四档糊成一块。
            for (i in 0..3) {
                val half = width - (i * 1.5f).roundToInt()
                val bar = bottom - i * 4f
                brush.color = p.body
                c.drawRoundRect(center - half - 1f, bar - 4f, center + half + 1f, bar, 2f, 2f, brush)
                brush.color = if (i < a.followingGap) blue(p) else p.track
                c.drawRoundRect(center - half, bar - 3f, center + half, bar, 1.5f, 1.5f, brush)
            }
        }
    }

    private fun markTargetLabel(c: Canvas, text: String, x: Float, y: Float) {
        val half = label.measureText(text) * .5f
        PriorityRegions.mark(c, x - half, y - 10f, x + half, y + 10f)
    }

    /** 以组件中心为原点，单独显示时不带道路、跟车档位或自车下方的警示线。 */
    fun drawSymbol(c: Canvas, p: M5Tokens, kind: ClusterComponent, a: NavAssistDisplay, elapsedMs: Long) {
        when (kind) {
            ClusterComponent.FRONT_TARGET -> {
                val target = NavFrontTarget.fromCode(a.targetType) ?: return
                val bitmap = target.icon(a.targetColor)?.bitmap
                if (!targets.draw(c, bitmap, 0f, 0f, 60f, 60f)) {
                    label.color = p.ink
                    markTargetLabel(c, target.label, 0f, 0f)
                    c.drawText(target.label, 0f, 5f, label)
                }
            }
            ClusterComponent.LANE_CHANGE -> if (a.laneChange != 0 && a.blinkOn(elapsedMs)) {
                drawChange(c, p, 0f, 0f, if (a.laneChange == 1) -1f else 1f)
            }
            ClusterComponent.LANE_DEPARTURE -> if (a.laneDeparture != 0) drawDeparture(c, p, 0f, 0f, a.laneDeparture)
            ClusterComponent.REAR_WARNING -> if (a.rearCollision) drawRearWarning(c, p, 0f, 0f, underCar = false)
            else -> Unit
        }
    }

    // 后碰撞使用独立的警示符号，不复用前向识别到的目标类别。
    private fun drawRearCar(c: Canvas, p: M5Tokens, x: Float, y: Float) {
        val half = 13f
        val roof = 9f
        brush.color = p.body
        c.drawRoundRect(x - half - 1f, y - 9f, x + half + 1f, y + 9f, 4f, 4f, brush)
        brush.color = p.amber
        c.drawRoundRect(x - roof, y - 8f, x + roof, y + 4f, 3f, 3f, brush)
        c.drawRoundRect(x - half, y - 2f, x + half, y + 6f, 2.5f, 2.5f, brush)
        c.drawRect(x - half + 1f, y + 4f, x - half + 5f, y + 8f, brush)
        c.drawRect(x + half - 5f, y + 4f, x + half - 1f, y + 8f, brush)
        brush.color = p.body
        c.drawRoundRect(x - roof + 2f, y - 6f, x + roof - 2f, y - 2f, 1.6f, 1.6f, brush)
        c.drawRect(x - half + 2f, y, x - half + 7f, y + 3f, brush)
        c.drawRect(x + half - 7f, y, x + half - 2f, y + 3f, brush)
    }

    private fun drawLane(c: Canvas, p: M5Tokens, side: Float, type: Int, color: Int) {
        if (type == 0) return
        val tone = when (color) {
            1 -> blue(p)
            2 -> p.amber
            3 -> p.red
            else -> p.mute
        }
        val top = layout.flankTop + 2f
        val height = NavCarPose.GROUND_Y - top
        val inner = NavCarPose.CX + side * 54f
        val outer = NavCarPose.CX + side * 67f
        PriorityRegions.mark(c, minOf(inner, outer) - 3f, top - 3f, maxOf(inner, outer) + 3f, top + height + 3f)
        // 两行文字加特殊车道时只有 30px。两根 6px 宽的圆头之间仍要留出实质空隙。
        val count = when {
            type == 1 -> 1
            height < 44f -> 2
            else -> 3
        }
        val gap = 9f
        val dash = (height - gap * (count - 1)) / count
        path.rewind()
        for (i in 0 until count) {
            val a = i * (dash + gap)
            val b = a + dash
            path.moveTo(NavCarPose.CX + side * (54f + 13f * a / height), top + a)
            path.lineTo(NavCarPose.CX + side * (54f + 13f * b / height), top + b)
        }
        stroke(c, p.body, 6f)
        stroke(c, tone, 4f)
    }

    private fun drawChange(c: Canvas, p: M5Tokens, cx: Float, y: Float, side: Float) {
        PriorityRegions.mark(c, cx - 13f, y - 12f, cx + 13f, y + 12f)
        path.rewind()
        repeat(2) { i ->
            val x = cx + side * (i * 11f - 9.5f)
            path.moveTo(x, y - 8f)
            path.lineTo(x + side * 8f, y)
            path.lineTo(x, y + 8f)
        }
        stroke(c, p.body, 7f)
        stroke(c, blue(p), 4.5f)
    }

    // 偏离信号只给严重度，不指明侧别。用对称车道符号，避免暗示应向哪侧打方向。
    private fun drawDeparture(c: Canvas, p: M5Tokens, x: Float, y: Float, level: Int) {
        PriorityRegions.mark(c, x - 20f, y - 15f, x + 20f, y + 15f)
        val tone = if (level == 1) p.red else p.amber
        brush.color = p.chip
        c.drawRoundRect(x - 20f, y - 15f, x + 20f, y + 15f, 8f, 8f, brush)
        path.rewind()
        path.moveTo(x - 8f, y - 9f)
        path.lineTo(x - 14f, y + 9f)
        path.moveTo(x + 8f, y - 9f)
        path.lineTo(x + 14f, y + 9f)
        path.moveTo(x, y - 8f)
        path.lineTo(x, y + 2f)
        stroke(c, tone, 4f)
        brush.color = tone
        c.drawCircle(x, y + 8f, 2f, brush)
    }

    private fun drawRearWarning(c: Canvas, p: M5Tokens, x: Float, y: Float, underCar: Boolean) {
        PriorityRegions.mark(c, x - 20f, y - 15f, x + 20f, y + 15f)
        if (underCar) {
            PriorityRegions.mark(c, NavCarPose.CX - 26f, NavCarPose.GROUND_Y - 1f,
                NavCarPose.CX + 26f, NavCarPose.GROUND_Y + 10f)
        }
        brush.color = p.chip
        c.drawRoundRect(x - 20f, y - 15f, x + 20f, y + 15f, 8f, 8f, brush)
        drawRearCar(c, p, x, y - 4f)
        path.rewind()
        path.moveTo(x - 13f, y + 7f)
        path.quadTo(x, y + 14f, x + 13f, y + 7f)
        if (underCar) repeat(2) { i ->
            val row = NavCarPose.GROUND_Y + 1f + i * 4f
            path.moveTo(NavCarPose.CX - 24f, row)
            path.quadTo(NavCarPose.CX, row + 5f, NavCarPose.CX + 24f, row)
        }
        stroke(c, p.body, 4f)
        stroke(c, p.amber, 3f)
    }

    private fun stroke(c: Canvas, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        c.drawPath(path, line)
    }

    private fun blue(p: M5Tokens) = if (p.day) 0xFF005AAA.toInt() else 0xFF50BCFF.toInt()
}
