package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.wulingcluster.sdk.StandardVehicleState

/** 扩展素材不是高德 ID。全部 14 项在构造期一次性预建，热路径零分配。 */
enum class NavExtraArtwork {
    ENTER_LEFT, ENTER_RIGHT, EXIT_LEFT,
    FORK_LEFT, FORK_RIGHT, FORK_CENTER,
    ROUND_EXIT, ROUND_CLOCKWISE, ROUND_COUNTERCLOCKWISE,
    JOIN_MAIN, JOIN_SIDE, MERGE, WAYPOINT, PARKING,
}

/** 感知带电子眼分类图标枚举（含区间测速与通用兜底）。 */
enum class NavCameraKind {
    SPEED, RED_LIGHT, CAPTURE, EMERGENCY, BUS_LANE, INTERVAL, GENERIC,
    PEDESTRIAN, PARKING, PHONE, SEAT_BELT, LANE_LINE, BICYCLE_LANE, ETC,
}

/** 感知带 30425 国标三角安全警示牌分类枚举。 */
enum class NavSafetyKind {
    BEND, SERIES_BEND, STEEP_SLOPE, ROCKFALL, SCHOOL, GENERIC,
}

/** 底栏高速沿途设施（sapaType）分类枚举；默认与未知严禁落回 FUEL。 */
enum class NavServiceKind {
    FACILITY, FUEL, CHARGE, TOLL_GATE, PARKING,
}

/** 纯 Kotlin 安全设施分类：未知或未证实类型统一降级为 GENERIC（中性三角感叹号）。 */
internal fun resolveSafetyKind(facilityType: Int): NavSafetyKind = when (facilityType) {
    11, 12 -> NavSafetyKind.BEND
    13, 14 -> NavSafetyKind.SERIES_BEND
    15, 16 -> NavSafetyKind.STEEP_SLOPE
    19, 20 -> NavSafetyKind.ROCKFALL
    18, 24, 25 -> NavSafetyKind.SCHOOL
    else -> NavSafetyKind.GENERIC
}

/** 纯 Kotlin 沿途设施分类：sapaType == 0 或未知一律返回中性综合服务区 FACILITY，绝不默认画加油机。 */
internal fun resolveServiceKind(sapaType: Int): NavServiceKind = when (sapaType) {
    1 -> NavServiceKind.TOLL_GATE
    2 -> NavServiceKind.FUEL
    3 -> NavServiceKind.CHARGE
    4 -> NavServiceKind.PARKING
    else -> NavServiceKind.FACILITY
}

/**
 * 原型 groundMark 鸟瞰坐标：x = (u - .5) * span，y = v * 32。只发出直线顶点，不做投影。
 * 各分支一律从杆底右侧起笔，沿右边上行、左边下行；镜像时同步交换内外缘，保证同向 winding。
 */
private inline fun groundMark(
    code: String, part: Char, level: Int, span: Float, fall: Float, sharp: Boolean = false,
    add: (Float, Float) -> Unit,
) {
    val side = if (part == 'R' || part == 'B' || part == 'V') -1f else 1f
    val solo = code.length == 1
    val half = when (level) { 0 -> 2.85f; 1 -> 2.55f; 2 -> 2.3f; else -> 2.05f }
    val wing = when (level) { 0 -> 7f; 1 -> 6.3f; 2 -> 5.8f; else -> 5.25f }
    val tilt = sqrt(1f + fall * fall)
    val shaft = half * tilt
    val reach = min(24.5f, span * .46f)
    val tail = 30.25f
    val turning = 'L' in code || 'R' in code || 'A' in code || 'B' in code
    val hasStraight = 'S' in code
    // 生产协议还允许同侧转向 + 掉头再带直行/对向转向，仍按 LU/RV 给横臂留出空间。
    val coupled = ('L' in code && 'U' in code) || ('R' in code && 'V' in code)
    val shift = when {
        solo && (part == 'L' || part == 'R') -> min(16.5f, span * .2f)
        coupled -> reach * .4f
        solo -> reach * .36f
        else -> reach * .32f
    }
    val left = 'L' in code || 'A' in code || 'U' in code
    val right = 'R' in code || 'B' in code || 'V' in code
    val axis = if (!turning || left == right) 0f else if (left) shift else -shift
    val x1 = axis + shaft
    val x2 = axis - shaft
    add(x1, tail)
    when (part) {
        'S' -> {
            val w = if (solo) wing else wing - .65f
            add(x1, 10.1f); add(axis + w, 11.25f); add(axis, 1.75f)
            add(axis - w, 11.25f); add(x2, 10.1f)
        }
        'L', 'R' -> {
            // 横臂上下边严格等高，折角与翼背只用直线；不在母版里预加切变。
            val len = min(33f, reach + side * axis)
            val base = len - min(14.5f, len * if (level == 0) .49f else .45f)
            val slu = coupled && hasStraight
            val arm = when {
                solo -> half * .94f
                slu -> min(half, 2.1f)
                else -> min(half, 2.5f)
            }
            val h = arm + when {
                solo -> 3.4f
                slu -> 2.6f
                else -> 3.1f
            }
            val y = when {
                solo -> tail - arm - 5.9f * half / tilt
                slu -> 14.8f
                coupled -> 21.5f
                else -> 19.5f
            }
            val back = axis - side * base
            add(x1, y - side * arm); add(back, y - side * arm); add(back, y - side * h)
            add(axis - side * len, y)
            add(back, y + side * h); add(back, y + side * arm); add(x2, y + side * arm)
        }
        'A', 'B' -> {
            val out = -side * fall
            val len = reach + side * axis
            // 协议另有向后急转，沿用斜臂轮廓，只反转斜率和翼背方向。
            val elbow = if (sharp) 8f else 24.5f
            val slope = if (sharp) -.75f else min((elbow - 3.2f) / len, .94f - .42f * out)
            val head = min(9.4f + .9f * out, len * .43f)
            val base = len - head
            val h = minOf(wing, head * .84f, base - shaft)
            val arm = min(shaft * 1.04f, h * .46f)
            val skew = if (sharp) -.55f else minOf((base - shaft - 1f) / h, .67f, .55f - 1.1f * out)
            val y = elbow - slope * base
            val neck = arm / (1f + slope * skew)
            val back = axis - side * base
            add(x1, elbow + side * (slope * shaft - arm))
            add(back + skew * neck, y - side * neck); add(back + skew * h, y - side * h)
            add(axis - side * len, elbow - slope * len)
            add(back - skew * h, y + side * h); add(back - skew * neck, y + side * neck)
            add(x2, elbow - side * (slope * shaft - arm))
        }
        'U', 'V' -> {
            // 保留独立掉头的外顶 1.9、内顶 5.75 和原翼尺寸，改为两条平顶直角边；
            // 含直行 'S' 时让掉头钩从直行箭翼或 'L' 横臂下方起弯，杜绝与直行箭翼重叠。
            val slu = coupled && hasStraight
            val width = when {
                slu -> minOf(8.8f, maxOf(6.2f, reach * .40f), reach + side * axis - 3.3f)
                // 双侧转向时轴线居中，给横向尖端留出路面层判定所需的 > .55px 净空。
                coupled -> minOf(10f, maxOf(6.6f, reach * .44f), reach + side * axis - 3.7f)
                turning -> min(10f, reach - 3.1f)
                else -> min(if (solo) 12.6f else 10.7f, reach - 3.1f)
            }
            val outer = when {
                slu -> 18.8f
                hasStraight -> 12.2f
                turning -> 2.6f
                else -> 1.9f
            }
            val inner = when {
                slu -> 21.4f
                hasStraight -> 15.2f
                turning -> 5.9f
                else -> 5.75f
            }
            val top1 = if (side > 0f) outer else inner
            val top2 = if (side > 0f) inner else outer
            val leg = when {
                slu -> 1.35f
                turning -> 1.5f
                else -> 1.8f
            }
            val w = when {
                slu -> 2.6f
                turning -> 3f
                else -> min(4.7f, reach - width - .12f)
            }
            val base = when {
                slu -> 24.4f
                hasStraight -> 20.4f
                coupled -> 8.8f
                turning -> 12.8f
                solo -> 16.6f
                else -> 12.2f
            }
            val neck = if (turning) base else base + .65f
            val bottom = when {
                slu -> 29.4f
                hasStraight -> 27.0f
                else -> base + if (turning) 5.2f else 7.4f
            }
            val x = axis - side * width
            add(x1, top1); add(x - leg, top1); add(x - leg, neck)
            add(x - w, base); add(x, bottom); add(x + w, base)
            add(x + leg, neck); add(x + leg, top2); add(x2, top2)
        }
    }
    add(x2, tail)
}

/** 顶点直接写入路面实例的数组；下方归一化用的工作区只属于当前实例。 */
private class GroundMark {
    private val xy = FloatArray(11 * 2)
    private var count = 0

    private fun add(x: Float, y: Float) {
        xy[count++] = x
        xy[count++] = y
    }

    /** turnShapes：先按未投影的点集包围盒归一化，再做 72 单位画布上的光学补偿。 */
    fun turn(out: Path, code: String, small: Boolean, sharp: Boolean = false, grid: Float = 0f) {
        val uTurn = code == "U"
        val source = if (uTurn) "S" else code
        count = 0
        groundMark(source, source[0], 0, 36f, 0f, sharp) { x, y -> add(x, y) }
        var l = xy[0]; var r = l
        var t = xy[1]; var b = t
        for (i in 2 until count step 2) {
            l = min(l, xy[i]); r = maxOf(r, xy[i])
            t = min(t, xy[i + 1]); b = maxOf(b, xy[i + 1])
        }
        val w = if (source == "S") 26f else 50f
        val h = if (code == "R") 50f else 62f
        for (i in 0 until count step 2) {
            val x = ((xy[i] - l) / (r - l) - .5f) * w
            val y = ((xy[i + 1] - t) / (b - t) - .5f) * h
            xy[i] = if (uTurn) x - 12f else x
            xy[i + 1] = if (uTurn) -y - 6f else y
        }
        if (uTurn) {
            // 翻转直行翼，直接续成平顶双折角，内侧没有多余线段。
            xy[1] = -21f
            xy[count - 1] = -31f
            add(25f, -31f); add(25f, 31f); add(15f, 31f); add(15f, -21f)
        }
        val dx = when (code) { "R" -> 4f; "U" -> -2f; else -> 0f }
        val dy = when (code) { "R", "U" -> 2.5f; "B" -> 1.5f; else -> 0f }
        val scale = 96f / 72f * if (small && code == "R") 1.12f else 1f
        // 在目标像素网格上取整，再还原到 96 单位母版。斜转向保留原始斜率。
        fun coordinate(v: Float) = if (grid > 0f) (v * grid / 96f).roundToInt() * 96f / grid else v
        for (i in 0 until count step 2) {
            val x = coordinate(48f + (xy[i] + dx) * scale)
            val y = coordinate(48f + (xy[i + 1] + dy) * scale)
            if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
        }
        out.close()
    }
}

/** 单个渲染器独占。所有图标在构造期定型，绘制只平移和缩放。 */
class F510sNavVectorAssets(private val style: F510sNavVisualStyle) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val digits = CharArray(10)
    private val rect = RectF()
    private val matrix = Matrix()

    private inline fun Canvas.inBox(cx: Float, cy: Float, w: Float, h: Float, draw: () -> Unit) {
        if (w <= 0f || h <= 0f || !w.isFinite() || !h.isFinite() || !cx.isFinite() || !cy.isFinite()) return
        val checkpoint = save()
        try {
            translate(cx - w * 0.5f, cy - h * 0.5f)
            scale(w / 96f, h / 96f)
            draw()
        } finally {
            restoreToCount(checkpoint)
        }
    }

    private inline fun Canvas.inSymbol(cx: Float, cy: Float, size: Float, units: Float, draw: () -> Unit) {
        if (size <= 0f || !size.isFinite() || !cx.isFinite() || !cy.isFinite()) return
        val checkpoint = save()
        try {
            translate(cx, cy)
            scale(size / units, size / units)
            draw()
        } finally {
            restoreToCount(checkpoint)
        }
    }

    private fun ink(color: Int): Paint {
        fill.color = color
        return fill
    }

    private fun pen(color: Int, width: Float): Paint {
        stroke.color = color
        stroke.strokeWidth = width
        return stroke
    }

    private fun alpha(color: Int, opacity: Float) = L31AuroraWingPalette.withAlpha(color, opacity)

    private fun drawNumber(
        canvas: Canvas, number: Int, x: Float, y: Float, height: Float, width: Float,
        color: Int = style.p.m5.ink,
    ) {
        if (number <= 0) return
        var n = number
        var start = digits.size
        do {
            digits[--start] = ('0'.code + n % 10).toChar()
            n /= 10
        } while (n > 0)
        val count = digits.size - start
        text.color = color
        text.textSize = height
        val measured = text.measureText(digits, start, count)
        if (measured > width) text.textSize = height * width / measured
        canvas.drawText(digits, start, count, x, y - (text.ascent() + text.descent()) * 0.5f, text)
    }

    // 仅供原型未覆盖的环岛、隧道等扩展素材使用。
    private val unitHead = Path().apply {
        moveTo(-0.14f, -0.16f)
        quadTo(0.04f, 0f, -0.14f, 0.16f)
        lineTo(-0.80f, 0.91f)
        cubicTo(-0.94f, 1.07f, -1.06f, 0.96f, -0.98f, 0.74f)
        lineTo(-0.80f, 0.20f)
        quadTo(-0.73f, 0f, -0.80f, -0.20f)
        lineTo(-0.98f, -0.74f)
        cubicTo(-1.06f, -0.96f, -0.94f, -1.07f, -0.80f, -0.91f)
        close()
    }

    private fun head(out: Path, x: Float, y: Float, dx: Float, dy: Float, length: Float, wing: Float) {
        matrix.setSinCos(dy, dx)
        matrix.preScale(length, wing)
        matrix.postTranslate(x, y)
        unitHead.transform(matrix, out)
    }

    private class Turn(val structuralBranch: Boolean = false) {
        val track = Path()
        val branch = Path()
        val branchFill = Path()
        val solid = Path()
        var alternateSolid: Path? = null
    }

    private val turnMaster = GroundMark()
    private val headLength = 23f
    private val headWing = 15f
    private val tunnelHead = Path()
    private val glyphs = NavTurnGlyph.values()
    private val primary = Array(glyphs.size) { buildTurn(glyphs[it], false) }
    private val compact = Array(glyphs.size) { buildTurn(glyphs[it], true) }

    // M5 方向只写 solid 一条闭合轮廓；不叠描边、灰色支路或 30426 折线。
    private fun buildTurn(glyph: NavTurnGlyph, small: Boolean): Turn {
        val turn = Turn(
            structuralBranch = glyph == NavTurnGlyph.PARKING || glyph == NavTurnGlyph.DESTINATION ||
                glyph == NavTurnGlyph.TOLL_STATION,
        )
        // 只有长直边的方向图需要第二套像素对齐轮廓。两种尺寸均在构造时生成。
        fun orthogonal(code: String) {
            turnMaster.turn(turn.solid, code, small, grid = if (small) 32f else 72f)
            turn.alternateSolid = Path().also {
                turnMaster.turn(it, code, small, grid = if (small) 24f else 68f)
            }
        }
        val path = turn.track
        val length = if (small) 29f else headLength
        val wing = if (small) 21f else headWing
        val end = if (small) 79f else 82f
        val diag = 0.70710677f
        when (glyph) {
            NavTurnGlyph.STRAIGHT -> orthogonal("S")
            NavTurnGlyph.LEFT, NavTurnGlyph.RIGHT -> orthogonal("R")
            NavTurnGlyph.SLIGHT_LEFT, NavTurnGlyph.SLIGHT_RIGHT,
            NavTurnGlyph.KEEP_LEFT, NavTurnGlyph.KEEP_RIGHT,
            NavTurnGlyph.EXIT_LEFT, NavTurnGlyph.EXIT_RIGHT -> turnMaster.turn(turn.solid, "B", small)
            NavTurnGlyph.SHARP_LEFT, NavTurnGlyph.SHARP_RIGHT -> turnMaster.turn(turn.solid, "B", small, sharp = true)
            NavTurnGlyph.U_TURN_LEFT, NavTurnGlyph.U_TURN_RIGHT -> orthogonal("U")
            NavTurnGlyph.ROUNDABOUT -> {
                val r = if (small) 27f else 25f
                turn.branch.addCircle(43f, 50f, r, Path.Direction.CW)
                turn.branch.addCircle(43f, 50f, if (small) 15f else 16f, Path.Direction.CW)
                path.moveTo(43f, end + 3f)
                path.lineTo(43f, 50f + r)
                rect.set(43f - r, 50f - r, 43f + r, 50f + r)
                // 在出环前收弧，沿环线切线平顺过渡到右上出口。
                path.arcTo(rect, 90f, -120f)
                path.cubicTo(40f + 0.8660254f * r, 44.80385f - r * 0.5f, 63f, 30f, 68f, 25f)
                path.lineTo(77f, 16f)
                head(turn.solid, 89f, 4f, diag, -diag, length - 3f, wing - 3f)
            }
            NavTurnGlyph.DESTINATION -> {
                val r = if (small) 32f else 29f
                turn.solid.apply {
                    moveTo(48f, 78f)
                    cubicTo(43f, 78f, 48f - r, 49f, 48f - r, 34f)
                    cubicTo(48f - r, -4f, 48f + r, -4f, 48f + r, 34f)
                    cubicTo(48f + r, 49f, 53f, 78f, 48f, 78f)
                    close()
                    addCircle(48f, 34f, if (small) 13f else 11f, Path.Direction.CW)
                    fillType = Path.FillType.EVEN_ODD
                }
                turn.branch.moveTo(28f, 86f)
                turn.branch.lineTo(68f, 86f)
            }
            NavTurnGlyph.TOLL_STATION -> {
                // 收费站：梯形顶棚 + 3 指示灯镂空 + 中央高亮收费亭 + 左右辅助亭柱 + 底部基准线
                turn.solid.apply {
                    moveTo(8f, 35f)
                    lineTo(15f, 18f)
                    quadTo(17f, 15f, 21f, 15f)
                    lineTo(75f, 15f)
                    quadTo(79f, 15f, 81f, 18f)
                    lineTo(88f, 35f)
                    lineTo(88f, 41f)
                    lineTo(8f, 41f)
                    close()
                    addCircle(26f, 28f, 3.3f, Path.Direction.CW)
                    addCircle(48f, 28f, 3.3f, Path.Direction.CW)
                    addCircle(70f, 28f, 3.3f, Path.Direction.CW)
                    rect.set(40f, 49f, 56f, 69f)
                    addRoundRect(rect, 3.5f, 3.5f, Path.Direction.CW)
                    rect.set(44f, 53f, 52f, 60f)
                    addRect(rect, Path.Direction.CW)
                    fillType = Path.FillType.EVEN_ODD
                }
                turn.branchFill.apply {
                    addRect(12f, 44f, 18f, 72f, Path.Direction.CW)
                    addRect(78f, 44f, 84f, 72f, Path.Direction.CW)
                    rect.set(20f, 49f, 33f, 69f)
                    addRoundRect(rect, 3f, 3f, Path.Direction.CW)
                    rect.set(23.5f, 53f, 29.5f, 60f)
                    addRect(rect, Path.Direction.CW)
                    rect.set(63f, 49f, 76f, 69f)
                    addRoundRect(rect, 3f, 3f, Path.Direction.CW)
                    rect.set(66.5f, 53f, 72.5f, 60f)
                    addRect(rect, Path.Direction.CW)
                    fillType = Path.FillType.EVEN_ODD
                }
                turn.branch.moveTo(21f, 74f)
                turn.branch.lineTo(32f, 74f)
                turn.branch.moveTo(64f, 74f)
                turn.branch.lineTo(75f, 74f)
                path.moveTo(14f, 82f)
                path.lineTo(82f, 82f)
            }
            NavTurnGlyph.TUNNEL -> {
                // 薄拱门与箭翼之间留白，透视线从箭翼下方起笔。
                val outerR = 39f
                val innerR = if (small) 31f else 33f
                val cy = 48f
                turn.solid.apply {
                    moveTo(48f - outerR, 78f)
                    rect.set(48f - outerR, cy - outerR, 48f + outerR, cy + outerR)
                    arcTo(rect, 180f, 180f)
                    lineTo(48f + outerR, 78f)
                    lineTo(48f + innerR, 78f)
                    rect.set(48f - innerR, cy - innerR, 48f + innerR, cy + innerR)
                    arcTo(rect, 0f, -180f)
                    lineTo(48f - innerR, 78f)
                    close()
                }
                turn.branch.moveTo(25f, 84f)
                turn.branch.lineTo(35f, 59f)
                turn.branch.moveTo(71f, 84f)
                turn.branch.lineTo(61f, 59f)
                path.moveTo(48f, 84f)
                path.lineTo(48f, 46f)
                head(tunnelHead, 48f, 30f, 0f, -1f, length * 0.8f, wing * 0.8f)
                turn.solid.addPath(tunnelHead)
            }
            NavTurnGlyph.MAIN_ROAD -> {
                // 进主路：左侧粗直主路辅线 + 右侧辅路汇入主路箭头
                val mainX = if (small) 45f else 46f
                turn.branch.moveTo(26f, 84f)
                turn.branch.lineTo(26f, 16f)
                turn.branch.moveTo(mainX, 84f)
                turn.branch.lineTo(mainX, 42f)
                path.moveTo(74f, end)
                path.lineTo(74f, 68f)
                path.cubicTo(74f, 53f, mainX, 58f, mainX, 36f)
                path.lineTo(mainX, 25f)
                head(turn.solid, mainX, 6f, 0f, -1f, length, wing)
            }
            NavTurnGlyph.SIDE_ROAD -> {
                // 进辅路：左侧主路直通辅线 + 向右侧辅路平滑分流箭头
                val mainX = if (small) 27f else 28f
                val sideX = if (small) 69f else 68f
                turn.branch.moveTo(mainX, 84f)
                turn.branch.lineTo(mainX, 14f)
                path.moveTo(mainX, end)
                path.lineTo(mainX, 68f)
                path.cubicTo(mainX, 50f, sideX, 56f, sideX, 34f)
                path.lineTo(sideX, 25f)
                head(turn.solid, sideX, 6f, 0f, -1f, length, wing)
            }
            NavTurnGlyph.MERGE -> {
                // 并线：两侧来车汇入中央主线
                turn.branch.moveTo(15f, 83f)
                turn.branch.quadTo(15f, 57f, 48f, 46f)
                turn.branch.moveTo(81f, 83f)
                turn.branch.quadTo(81f, 57f, 48f, 46f)
                path.moveTo(48f, end)
                path.lineTo(48f, 25f)
                head(turn.solid, 48f, 6f, 0f, -1f, length, wing)
            }
            NavTurnGlyph.WAYPOINT -> {
                // 途经点：水滴双环靶心（与终点底座水滴清晰区分）
                val r = if (small) 31f else 29f
                turn.solid.apply {
                    moveTo(48f, 85f)
                    cubicTo(42f, 77f, 48f - r, 52f, 48f - r, 37f)
                    cubicTo(48f - r, -1f, 48f + r, -1f, 48f + r, 37f)
                    cubicTo(48f + r, 52f, 54f, 77f, 48f, 85f)
                    close()
                    addCircle(48f, 37f, if (small) 16f else 15f, Path.Direction.CW)
                    addCircle(48f, 37f, if (small) 7.5f else 7f, Path.Direction.CW)
                    fillType = Path.FillType.EVEN_ODD
                }
            }
            NavTurnGlyph.PARKING -> {
                // 停车目的地：圆角方框 + 粗体 P
                rect.set(14f, 14f, 82f, 82f)
                turn.branch.addRoundRect(rect, 13f, 13f, Path.Direction.CW)
                path.moveTo(36f, 70f)
                path.lineTo(36f, 26f)
                path.lineTo(54f, 26f)
                path.cubicTo(72f, 26f, 72f, 52f, 54f, 52f)
                path.lineTo(36f, 52f)
            }
        }
        when (glyph) {
            NavTurnGlyph.LEFT, NavTurnGlyph.SLIGHT_LEFT, NavTurnGlyph.SHARP_LEFT,
            NavTurnGlyph.U_TURN_RIGHT, NavTurnGlyph.KEEP_LEFT, NavTurnGlyph.EXIT_LEFT -> mirror(turn)
            else -> Unit
        }
        return turn
    }

    private val extraValues = NavExtraArtwork.values()
    private val extras = Array(extraValues.size) { buildArtwork(extraValues[it]) }

    // 全部 14 个 NavExtraArtwork 在构造期一次性预建，绘制热路径零懒建零分配。
    fun drawArtwork(canvas: Canvas, art: NavExtraArtwork, cx: Float, cy: Float, size: Float) {
        val turn = extras[art.ordinal]
        val small = size < 40f
        drawTurnPaths(
            canvas = canvas,
            turn = turn,
            cx = cx,
            cy = cy,
            size = size,
            primaryColor = style.route,
            mutedColor = alpha(style.p.m5.mute, 0.66f),
            small = small,
            number = 0,
            ring = art == NavExtraArtwork.ROUND_EXIT ||
                art == NavExtraArtwork.ROUND_CLOCKWISE ||
                art == NavExtraArtwork.ROUND_COUNTERCLOCKWISE,
        )
    }

    private fun buildArtwork(art: NavExtraArtwork): Turn {
        val t = Turn()
        val track = t.track
        val side = t.branch
        fun up(x: Float) {
            track.lineTo(x, 25f)
            head(t.solid, x, 5f, 0f, -1f, 24f, 15f)
        }
        when (art) {
            NavExtraArtwork.ENTER_LEFT, NavExtraArtwork.ENTER_RIGHT -> {
                side.moveTo(32f, 84f); side.lineTo(32f, 43f)
                track.moveTo(78f, 82f); track.cubicTo(78f, 59f, 32f, 66f, 32f, 35f)
                up(32f)
            }
            NavExtraArtwork.EXIT_LEFT -> return buildTurn(NavTurnGlyph.EXIT_RIGHT, false).also { mirror(it) }
            NavExtraArtwork.FORK_LEFT, NavExtraArtwork.FORK_RIGHT, NavExtraArtwork.FORK_CENTER -> {
                val middle = art == NavExtraArtwork.FORK_CENTER
                track.moveTo(48f, 84f); track.lineTo(48f, 62f)
                side.moveTo(48f, 62f); side.lineTo(84f, 20f)
                if (middle) {
                    side.moveTo(48f, 62f); side.lineTo(12f, 20f)
                    up(48f)
                } else {
                    side.moveTo(48f, 62f); side.lineTo(48f, 13f)
                    track.lineTo(25f, 31f)
                    head(t.solid, 12f, 14f, -0.6f, -0.8f, 22f, 14f)
                }
            }
            NavExtraArtwork.ROUND_EXIT -> {
                side.addCircle(37f, 53f, 25f, Path.Direction.CW)
                side.addCircle(37f, 53f, 16f, Path.Direction.CW)
                rect.set(12f, 28f, 62f, 78f)
                track.arcTo(rect, 170f, 100f, true); track.lineTo(72f, 28f)
                head(t.solid, 91f, 28f, 1f, 0f, 24f, 16f)
            }
            NavExtraArtwork.ROUND_CLOCKWISE, NavExtraArtwork.ROUND_COUNTERCLOCKWISE -> {
                side.addCircle(48f, 48f, 30f, Path.Direction.CW)
                side.addCircle(48f, 48f, 20f, Path.Direction.CW)
                rect.set(18f, 18f, 78f, 78f)
                track.arcTo(rect, -35f, 305f, true)
                head(t.solid, 66f, 18f, 1f, 0f, 21f, 13f)
            }
            NavExtraArtwork.JOIN_MAIN, NavExtraArtwork.JOIN_SIDE -> {
                val main = art == NavExtraArtwork.JOIN_MAIN
                val x = if (main) 28f else 68f
                side.moveTo(x, 84f); side.lineTo(x, 44f)
                side.moveTo(96f - x, 54f); side.lineTo(96f - x, 12f)
                track.moveTo(96f - x, 84f); track.cubicTo(96f - x, 50f, x, 59f, x, 30f)
                up(x)
            }
            NavExtraArtwork.MERGE -> {
                side.moveTo(12f, 82f); side.quadTo(12f, 57f, 48f, 46f)
                side.moveTo(84f, 82f); side.quadTo(84f, 57f, 48f, 46f)
                track.moveTo(48f, 81f); up(48f)
            }
            NavExtraArtwork.WAYPOINT -> {
                track.moveTo(26f, 84f); track.lineTo(26f, 13f)
                t.solid.moveTo(26f, 13f); t.solid.lineTo(82f, 32f); t.solid.lineTo(26f, 51f); t.solid.close()
            }
            NavExtraArtwork.PARKING -> {
                track.moveTo(33f, 81f); track.lineTo(33f, 15f); track.lineTo(54f, 15f)
                track.cubicTo(82f, 15f, 82f, 54f, 54f, 54f); track.lineTo(33f, 54f)
            }
        }
        if (art == NavExtraArtwork.ENTER_RIGHT || art == NavExtraArtwork.FORK_RIGHT ||
            art == NavExtraArtwork.ROUND_COUNTERCLOCKWISE
        ) mirror(t)
        return t
    }

    private fun mirror(turn: Turn) {
        matrix.setScale(-1f, 1f, 48f, 48f)
        turn.track.transform(matrix)
        turn.branch.transform(matrix)
        turn.branchFill.transform(matrix)
        turn.solid.transform(matrix)
        turn.alternateSolid?.transform(matrix)
    }

    /** 传入图框中心及边长；主转向 72/68，随后 32，灯向 24 共用同一母版。 */
    fun drawTurn(
        canvas: Canvas,
        glyph: NavTurnGlyph,
        cx: Float,
        cy: Float,
        size: Float,
        primaryColor: Int,
        mutedColor: Int,
        compact: Boolean = false,
    ) {
        val small = compact || size < 40f
        val turn = (if (small) this.compact else primary)[glyph.ordinal]
        drawTurnPaths(canvas, turn, cx, cy, size, primaryColor, mutedColor, small, 0, glyph == NavTurnGlyph.ROUNDABOUT)
    }

    /** 兼容既有环岛出口序号调用入口。 */
    fun drawTurn(canvas: Canvas, glyph: NavTurnGlyph, cx: Float, cy: Float, size: Float, number: Int) {
        val small = size < 40f
        val turn = (if (small) compact else primary)[glyph.ordinal]
        drawTurnPaths(
            canvas = canvas,
            turn = turn,
            cx = cx,
            cy = cy,
            size = size,
            primaryColor = style.route,
            mutedColor = alpha(style.p.m5.mute, 0.66f),
            small = small,
            number = number,
            ring = glyph == NavTurnGlyph.ROUNDABOUT,
        )
    }

    private fun drawTurnPaths(
        canvas: Canvas,
        turn: Turn,
        cx: Float,
        cy: Float,
        size: Float,
        primaryColor: Int,
        mutedColor: Int,
        small: Boolean,
        number: Int,
        ring: Boolean,
    ) {
        canvas.inBox(cx, cy, size, size) {
            drawRoads(canvas, turn, size, primaryColor, mutedColor, small)
            if (ring && number > 0) drawNumber(canvas, number, 43f, 50f, 22f, 23f)
        }
    }

    // 只有扩展素材带独立轨道及结构描边。
    private fun drawRoads(canvas: Canvas, turn: Turn, size: Float, primaryColor: Int, mutedColor: Int, small: Boolean) {
        val unitsPerPx = 96f / size
        if (!turn.branchFill.isEmpty) canvas.drawPath(turn.branchFill, ink(mutedColor))
        if ((!small || turn.structuralBranch) && !turn.branch.isEmpty) {
            canvas.drawPath(turn.branch, pen(mutedColor, if (small) 6f else 4.75f * unitsPerPx))
        }
        if (!turn.track.isEmpty) {
            canvas.drawPath(turn.track, pen(primaryColor, if (small) 13f else 9f * unitsPerPx))
        }
        val solid = if (size == 24f || size == 68f) turn.alternateSolid ?: turn.solid else turn.solid
        if (!solid.isEmpty) canvas.drawPath(solid, ink(primaryColor))
    }

    /** 兼容旧入口。30426 只参与上游可信度校验，不从折线推断方向或叠画路网。 */
    @Suppress("UNUSED_PARAMETER")
    fun drawJunction(
        canvas: Canvas, vector: NormalizedManeuverSet, arrowRoad: Int,
        cx: Float, cy: Float, size: Float, number: Int,
    ) = drawNeutralJunction(canvas, cx, cy, size)

    // 追尾视角：车头中心 (48, 0)，双后轮接地点在 y=96。所有路径只建一次。
    private val reflection = Path()
    private fun Path.reflectSide() {
        matrix.setScale(-1f, 1f, 48f, 48f)
        transform(matrix, reflection)
        addPath(reflection)
    }

    private val tires = Path().apply {
        moveTo(6f, 72f)
        quadTo(4f, 83f, 6f, 94f)
        quadTo(6.5f, 96f, 9f, 96f)
        lineTo(17f, 96f)
        quadTo(20f, 96f, 20f, 92f)
        lineTo(21f, 73f)
        close()
        reflectSide()
    }
    private val mirrors = Path().apply {
        moveTo(14f, 39f)
        lineTo(9f, 33f)
        quadTo(-1f, 30f, 1f, 39f)
        quadTo(3f, 43f, 9f, 42f)
        lineTo(12f, 45f)
        close()
        reflectSide()
    }
    private val nose = Path().apply {
        moveTo(22f, 13f)
        quadTo(23f, 3f, 30f, 2f)
        quadTo(48f, -1f, 66f, 2f)
        quadTo(73f, 3f, 74f, 13f)
        close()
    }
    private val shell = Path().apply {
        moveTo(48f, 5f)
        cubicTo(25f, 5f, 23f, 7f, 19f, 19f)
        lineTo(9f, 43f)
        cubicTo(2f, 50f, 2f, 62f, 3f, 75f)
        quadTo(4f, 85f, 16f, 87f)
        quadTo(48f, 91f, 80f, 87f)
        quadTo(92f, 85f, 93f, 75f)
        cubicTo(94f, 62f, 94f, 50f, 87f, 43f)
        lineTo(77f, 19f)
        cubicTo(73f, 7f, 71f, 5f, 48f, 5f)
        close()
    }
    private val roof = Path().apply {
        moveTo(21f, 21f)
        quadTo(25f, 8f, 32f, 8f)
        quadTo(48f, 6f, 64f, 8f)
        quadTo(71f, 8f, 75f, 21f)
        quadTo(48f, 18f, 21f, 21f)
        close()
    }
    private val rearGlass = Path().apply {
        moveTo(24f, 23f)
        quadTo(48f, 20f, 72f, 23f)
        lineTo(82f, 46f)
        quadTo(83f, 49f, 79f, 49f)
        quadTo(48f, 52f, 17f, 49f)
        quadTo(13f, 49f, 14f, 46f)
        close()
    }
    private val shoulders = Path().apply {
        moveTo(25f, 12f)
        lineTo(12f, 45f)
        lineTo(5f, 53f)
        lineTo(16f, 48f)
        lineTo(26f, 23f)
        close()
        reflectSide()
    }
    private val spoiler = Path().apply {
        moveTo(19f, 22f)
        quadTo(48f, 17f, 77f, 22f)
        lineTo(73f, 26f)
        quadTo(48f, 23f, 23f, 26f)
        close()
    }
    private val deck = Path().apply {
        moveTo(5f, 54f)
        lineTo(14f, 48f)
        quadTo(48f, 53f, 82f, 48f)
        lineTo(91f, 54f)
        quadTo(48f, 63f, 5f, 54f)
        close()
    }
    private val rubyStrip = Path().apply {
        moveTo(6f, 55f)
        lineTo(15f, 59f)
        quadTo(48f, 62f, 81f, 59f)
        lineTo(90f, 55f)
    }
    private val lampTips = Path().apply {
        moveTo(6f, 54f)
        lineTo(23f, 60f)
        lineTo(13f, 62f)
        lineTo(8f, 66f)
        close()
        reflectSide()
    }
    private val bumper = Path().apply {
        moveTo(4f, 69f)
        quadTo(48f, 76f, 92f, 69f)
        quadTo(95f, 83f, 82f, 86f)
        quadTo(48f, 91f, 14f, 86f)
        quadTo(1f, 83f, 4f, 69f)
        close()
    }
    private val diffuser = Path().apply {
        moveTo(6f, 78f)
        lineTo(19f, 81f)
        lineTo(25f, 85f)
        lineTo(71f, 85f)
        lineTo(77f, 81f)
        lineTo(90f, 78f)
        quadTo(90f, 89f, 78f, 90f)
        quadTo(48f, 93f, 18f, 90f)
        quadTo(6f, 89f, 6f, 78f)
        close()
    }
    private val haunch = Path().apply {
        moveTo(5f, 73f)
        quadTo(15f, 72f, 21f, 80f)
        lineTo(13f, 77f)
        lineTo(6f, 78f)
        close()
        reflectSide()
    }

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val glassPaint = Paint(bodyPaint)
    private val bumperPaint = Paint(bodyPaint)
    private val ground = CarGroundShadow()
    private class CarLayerBitmap(model: String, val layer: NavCarLayer, val bitmap: Bitmap) {
        val height = layer.drawHeight(model, bitmap.height)
        val source = if (height < bitmap.height) Rect(0, 0, bitmap.width, height) else null
    }

    // 门和光束可以先于车身绘制。只有车身贴图决定锚点和缩放。
    private class CarArtwork(model: String, val layers: Array<CarLayerBitmap>) {
        private val body = layers.first { it.layer.isBase }.bitmap
        val centerX = NavCarLayout.centerX(model, body.width)
        val bodyHeight = NavCarLayout.bodyHeight(model, body.height)
        val beamReach = layers.maxOf { it.layer.beamReach }
    }

    private var carArtwork: CarArtwork? = null
    private var carWord = 0
    private var useGenericCar = false

    /** 待机、巡航、导航共用同一帧的车型和门灯状态。 */
    fun prepareEgoCar(state: StandardVehicleState?) {
        val model = state?.modelId
        carWord = if (state?.vehicleFresh == false) 0 else NavCarSignals.visibleWord(model, state?.carBodyWord ?: 0)
        carArtwork = when (model) {
            "F510C" -> f510cArtwork
            "F510S" -> f510sArtwork
            "F410S" -> f410sArtwork
            "EQ100" -> if (state.themeDark) eq100DarkArtwork else eq100Artwork
            else -> null
        }
        useGenericCar = carArtwork == null && (model == "F410S" || model == "EQ100")
    }

    private val carBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val carDstRect = RectF()
    private var carRevision = 0
    private var edge = 0
    private var bright = 0
    private var rubber = 0
    private var ruby = 0

    private fun prepareCar() {
        if (bodyPaint.shader != null && carRevision == style.revision) return
        val p = style.p
        val m = style.m
        val metal = L31AuroraWingPalette.lerpColor(p.carMid, m.speedAccent, if (p.isDay) 0.05f else 0.14f)
        bright = L31AuroraWingPalette.lerpColor(p.carTop, if (p.isDay) p.surfaceGlass else p.textSecondary, 0.40f)
        edge = L31AuroraWingPalette.lerpColor(bright, m.speedTip, 0.40f)
        rubber = L31AuroraWingPalette.lerpColor(p.carWheel, if (p.isDay) p.textPrimary else p.bgEdge, 0.45f)
        ruby = L31AuroraWingPalette.lerpColor(rubber, p.critical, if (p.isDay) 0.74f else 0.62f)
        bodyPaint.shader = LinearGradient(
            3f, 0f, 93f, 0f,
            intArrayOf(p.carBot, metal, bright, metal, metal, bright, metal, p.carBot),
            floatArrayOf(0f, 0.05f, 0.10f, 0.21f, 0.79f, 0.90f, 0.95f, 1f), Shader.TileMode.CLAMP,
        )
        // 玻璃上的斜向天光只改变玻璃材质，灯带、尾门和轮胎不受影响。
        glassPaint.shader = LinearGradient(
            16f, 22f, 72f, 51f,
            intArrayOf(p.carGlass, L31AuroraWingPalette.lerpColor(p.carGlass, bright, 0.40f),
                p.carGlass, rubber, p.carGlass),
            floatArrayOf(0f, 0.32f, 0.34f, 0.76f, 1f), Shader.TileMode.CLAMP,
        )
        bumperPaint.shader = LinearGradient(
            0f, 70f, 0f, 89f, intArrayOf(bright, metal, p.carBot),
            floatArrayOf(0f, 0.28f, 1f), Shader.TileMode.CLAMP,
        )
        carRevision = style.revision
    }

    // 原 44×49 车模的椭圆半径为 31×6，阴影跟随车身缩放。
    private fun groundShadow(canvas: Canvas, width: Float, height: Float) {
        ground.draw(canvas, 0f, -2f * height / 49f, 31f * width / 44f, 6f * height / 49f)
    }

    /** 原厂追尾真车固定锚点绘制（别名，等价于 drawCar）。 */
    fun drawOemEgoCar(canvas: Canvas, cx: Float, groundY: Float, width: Float, height: Float) {
        drawCar(canvas, cx, groundY, width, height)
    }

    /** 严格以双后轮接地点 (cx, groundY) 为绝对锚点等比绘制自车；零倾斜、零旋转、零额外平移。 */
    @JvmOverloads
    fun drawCar(canvas: Canvas, cx: Float, groundY: Float, width: Float, height: Float, replacement: Bitmap? = null) {
        if (!cx.isFinite() || !groundY.isFinite() || width <= 0f || height <= 0f || !width.isFinite() || !height.isFinite()) return
        val p = style.p
        val saved = canvas.save()
        try {
            canvas.translate(cx, groundY)
            // A user-supplied complete rear view follows the same ground contact and
            // alert clearance as the OEM body. Never overlay unrelated OEM door pieces.
            if (replacement != null && !replacement.isRecycled) {
                val scale = minOf(width / replacement.width, height / replacement.height)
                val w = replacement.width * scale
                val h = replacement.height * scale
                groundShadow(canvas, w, h)
                carDstRect.set(-w / 2f, -h, w / 2f, 0f)
                canvas.drawBitmap(replacement, null, carDstRect, carBitmapPaint)
                return
            }
            groundShadow(canvas, width, height)
            val artwork = if (useGenericCar) null else carArtwork ?: staticArtwork
            if (artwork != null) {
                // 资源不完整时只画原 App 静态车模，不能沿用上一车型的开门状态。
                val word = if (carArtwork == null) 0 else carWord
                val scale = height / artwork.bodyHeight
                val beamScale = NavCarPose.beamScale(groundY, height, scale, artwork.beamReach)
                for (item in artwork.layers) {
                    val layer = item.layer
                    if (!layer.visible(word)) continue
                    val bitmap = item.bitmap
                    val left = layer.x - artwork.centerX
                    carDstRect.set(
                        left * scale, layer.topFromNose(scale, beamScale) - height,
                        (left + bitmap.width) * scale, (layer.y + item.height) * scale - height,
                    )
                    canvas.drawBitmap(bitmap, item.source, carDstRect, carBitmapPaint)
                }
                return
            }

            // 云朵、云海资源缺失时仍用通用矢量显示当前门灯，避免错用其他车型。
            prepareCar()
            canvas.scale(width / 96f, height / 96f)
            canvas.translate(-48f, -96f)
            if (useGenericCar) drawGenericDoorsAndBeams(canvas, groundY, height)

            canvas.drawPath(tires, ink(rubber))
            canvas.drawLine(8f, 85f, 9f, 93f, pen(p.carWheelEdge, 1.5f))
            canvas.drawLine(88f, 85f, 87f, 93f, pen(p.carWheelEdge, 1.5f))
            canvas.drawPath(mirrors, ink(p.carBot))
            canvas.drawPath(mirrors, pen(edge, 1.6f))
            canvas.drawPath(nose, ink(bright))
            canvas.drawPath(nose, pen(edge, 1.6f))
            canvas.drawPath(shell, bodyPaint)
            canvas.drawPath(shell, pen(alpha(edge, 0.76f), 1.7f))
            canvas.drawPath(roof, ink(p.carRoof))
            canvas.drawPath(roof, pen(alpha(bright, 0.86f), 1.8f))
            canvas.drawPath(shoulders, ink(bright))
            canvas.drawPath(rearGlass, pen(p.carBot, 3.5f))
            canvas.drawPath(rearGlass, glassPaint)
            canvas.drawPath(spoiler, ink(bright))
            canvas.drawPath(deck, ink(p.carMid))
            canvas.drawPath(deck, pen(alpha(edge, 0.64f), 1.4f))

            // 熏黑灯罩内的暗红细线，两端折起；不做外发光或刹车动画。
            canvas.drawPath(rubyStrip, pen(rubber, 7f))
            canvas.drawPath(lampTips, ink(ruby))
            canvas.drawPath(rubyStrip, pen(ruby, 3.2f))
            canvas.drawPath(rubyStrip, pen(alpha(p.critical, 0.45f), 1.25f))
            canvas.drawPath(bumper, bumperPaint)
            canvas.drawPath(haunch, ink(p.carBot))
            canvas.drawPath(diffuser, ink(rubber))
            canvas.drawLine(29f, 87f, 67f, 87f, pen(p.carWheelEdge, 1.8f))
            rect.set(37f, 71f, 59f, 79f)
            canvas.drawRoundRect(rect, 2f, 2f, ink(alpha(rubber, 0.66f)))
            canvas.drawLine(40f, 77f, 56f, 77f, pen(alpha(bright, 0.40f), 1.6f))
            if (useGenericCar) drawGenericTailAndLights(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    /** 通用矢量示意。按 96×96 车身坐标绘制，门灯只取当帧有效位。 */
    private class GenericParts {
        val door = Path().apply {
            moveTo(17f, 0f)
            lineTo(-2f, 4f)
            lineTo(-19f, 17f)
            lineTo(-18f, 35f)
            lineTo(12f, 27f)
            close()
        }
        val window = Path().apply {
            moveTo(12f, 5f)
            lineTo(-1f, 8f)
            lineTo(-14f, 18f)
            lineTo(8f, 14f)
            close()
        }
        val beam = Path().apply {
            moveTo(20f, 5f)
            lineTo(-8f, -96f)
            lineTo(43f, -96f)
            lineTo(34f, 5f)
            close()
        }
        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 5f, 0f, -96f, 0xC8D9F5FF.toInt(), 0x10C7EDFF, Shader.TileMode.CLAMP)
        }
    }

    private val genericParts by lazy { GenericParts() }

    private fun drawGenericDoorsAndBeams(canvas: Canvas, groundY: Float, height: Float) = with(NavCarSignals) {
        if (carWord and (LOW_BEAM or HIGH_BEAM or LEFT_FRONT or RIGHT_FRONT or LEFT_REAR or RIGHT_REAR) == 0) return@with
        val parts = genericParts
        val unit = height / 96f
        val beamLimit = NavCarPose.beamScale(groundY, height, unit, 96) / unit
        for (side in 0..1) {
            val saved = canvas.save()
            try {
                if (side == 1) canvas.scale(-1f, 1f, 48f, 0f)
                // 分开绘制近光和远光，双灯开启时两道光束都保留。
                if (beamLimit > 0f && carWord and HIGH_BEAM != 0) {
                    val save = canvas.save()
                    canvas.scale(.76f, beamLimit, 27f, 0f)
                    canvas.drawPath(parts.beam, parts.beamPaint)
                    canvas.restoreToCount(save)
                }
                if (beamLimit > 0f && carWord and LOW_BEAM != 0) {
                    val save = canvas.save()
                    canvas.scale(1f, min(.46f, beamLimit))
                    canvas.drawPath(parts.beam, parts.beamPaint)
                    canvas.restoreToCount(save)
                }
                for (row in 0..1) {
                    val mask = (if (row == 0) LEFT_FRONT else LEFT_REAR) shl side
                    if (carWord and mask == 0) continue
                    val save = canvas.save()
                    canvas.translate(if (row == 0) 2f else -3f, if (row == 0) 14f else 39f)
                    canvas.drawPath(parts.door, ink(style.p.carMid))
                    canvas.drawPath(parts.door, pen(bright, 2f))
                    canvas.drawPath(parts.window, ink(rubber))
                    canvas.drawLine(-16f, 32f, -15f, 24f, pen(0xFFFF972E.toInt(), 3f))
                    canvas.restoreToCount(save)
                }
            } finally {
                canvas.restoreToCount(saved)
            }
        }
    }

    private fun drawGenericTailAndLights(canvas: Canvas) = with(NavCarSignals) {
        val open = carWord and TAIL != 0
        if (open) {
            // 上翻尾门下露出深色行李舱，保留两侧灯位。
            canvas.drawRoundRect(19f, 30f, 77f, 71f, 6f, 6f, ink(rubber))
            canvas.drawRoundRect(17f, 7f, 79f, 33f, 5f, 5f, ink(style.p.carMid))
            canvas.drawRoundRect(17f, 7f, 79f, 33f, 5f, 5f, pen(bright, 2.5f))
            canvas.drawRoundRect(22f, 11f, 74f, 25f, 4f, 4f, glassPaint)
            canvas.drawLine(24f, 67f, 72f, 67f, pen(edge, 2f))
        }
        if (carWord and POSITION != 0) {
            val y = if (open) 30f else 60f
            canvas.drawLine(19f, y, 77f, y, pen(0xFFFF3648.toInt(), 3f))
        }
        if (carWord and BRAKE != 0) {
            val brake = pen(0xFFFF2739.toInt(), 5f)
            canvas.drawLine(7f, 56f, 17f, 60f, brake)
            canvas.drawLine(89f, 56f, 79f, 60f, brake)
            if (!open) canvas.drawLine(36f, 23f, 60f, 23f, brake)
        }
        val amber = pen(0xFFFFB325.toInt(), 5f)
        if (carWord and TURN_LEFT != 0) canvas.drawLine(7f, 49f, 16f, 52f, amber)
        if (carWord and TURN_RIGHT != 0) canvas.drawLine(89f, 49f, 80f, 52f, amber)
        if (carWord and REVERSE != 0) {
            val white = pen(0xFFFFFFFF.toInt(), 4f)
            canvas.drawLine(19f, 76f, 28f, 76f, white)
            canvas.drawLine(68f, 76f, 77f, 76f, white)
        }
        if (carWord and REAR_FOG != 0) canvas.drawLine(39f, 86f, 57f, 86f, pen(0xFFFF1C2A.toInt(), 4f))
    }

    // 微标保留大负形，细节不依赖底板的具体颜色。
    /** 未知指引：原型空心圆加下柄，不猜测转向。 */
    fun drawNeutralJunction(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        canvas.inSymbol(cx, cy, size, 72f) {
            val paint = pen(style.p.m5.mute, 4f)
            canvas.drawCircle(0f, -6f, 15f, paint)
            canvas.drawRect(-2f, 9f, 2f, 27f, ink(style.p.m5.mute))
        }
    }

    // 24px 事件图标的横竖线按 2px 实线对齐像素边界。环内直接留空，避免叠画不透明底色。
    private val intervalIcon = Path().apply {
        addCircle(-8f, -6f, 3f, Path.Direction.CW)
        addCircle(8f, -6f, 3f, Path.Direction.CW)
        moveTo(-5f, -6f); lineTo(5f, -6f)
        moveTo(-8f, -3f); lineTo(-8f, 9f)
        moveTo(8f, -3f); lineTo(8f, 9f)
        moveTo(-5f, 3f); lineTo(5f, 3f)
        moveTo(-2f, 0f); lineTo(-5f, 3f); lineTo(-2f, 6f)
        moveTo(2f, 0f); lineTo(5f, 3f); lineTo(2f, 6f)
    }
    private val busIcon = Path().apply {
        rect.set(-9f, -9f, 9f, 7f)
        addRoundRect(rect, 3f, 3f, Path.Direction.CW)
        moveTo(-9f, -1f); lineTo(9f, -1f)
        moveTo(-5f, 7f); lineTo(-5f, 9f)
        moveTo(5f, 7f); lineTo(5f, 9f)
    }
    private val cameraIcon = Path().apply {
        moveTo(-10f, -5f); lineTo(-5f, -5f); lineTo(-3f, -8f); lineTo(3f, -8f)
        lineTo(5f, -5f); lineTo(10f, -5f); lineTo(10f, 8f); lineTo(-10f, 8f); close()
    }
    private val surveillanceIcon = Path().apply {
        moveTo(-10f, -4f); lineTo(-7f, -10f); lineTo(10f, -3f)
        lineTo(5f, 2f); close()
        moveTo(0f, 0f); lineTo(-3f, 6f); lineTo(-10f, 6f)
        moveTo(-10f, 3f); lineTo(-10f, 9f)
        moveTo(8f, 0f); lineTo(10f, 2f); lineTo(7f, 5f); lineTo(5f, 2f)
    }
    private val speedCameraIcon = Path().apply {
        rect.set(-10f, -9f, 10f, 11f)
        addArc(rect, 145f, 250f)
        moveTo(-9f, 1f); lineTo(-7f, 1f)
        moveTo(-6f, -5f); lineTo(-5f, -4f)
        moveTo(0f, -8f); lineTo(0f, -6f)
        moveTo(9f, 1f); lineTo(7f, 1f)
        moveTo(0f, 3f); lineTo(5f, -4f)
    }
    private val emergencyLaneIcon = Path().apply {
        moveTo(-5f, -9f); lineTo(-10f, 9f)
        moveTo(1f, -9f); lineTo(1f, 9f)
        moveTo(-2f, -7f); lineTo(-2.5f, -4f)
        moveTo(-3.5f, 1f); lineTo(-4.5f, 7f)
        moveTo(7f, -7f); lineTo(7f, 1f)
    }
    private val pedestrianIcon = Path().apply {
        moveTo(-7f, 0f); lineTo(-6f, -3f); lineTo(0f, -4f)
        lineTo(4f, 0f); lineTo(7f, 0f)
        moveTo(0f, -4f); lineTo(-2f, 2f); lineTo(3f, 5f); lineTo(5f, 10f)
        moveTo(-2f, 2f); lineTo(-4f, 7f); lineTo(-8f, 10f)
    }
    private val noParkingIcon = Path().apply {
        addCircle(0f, 0f, 10f, Path.Direction.CW)
        moveTo(-7f, -7f); lineTo(7f, 7f)
        moveTo(7f, -7f); lineTo(-7f, 7f)
    }
    private val phoneIcon = Path().apply {
        rect.set(-6f, -10f, 6f, 10f)
        addRoundRect(rect, 2f, 2f, Path.Direction.CW)
        moveTo(-2f, -7f); lineTo(2f, -7f)
    }
    private val seatBeltIcon = Path().apply {
        moveTo(-7f, 2f); lineTo(-6f, -2f); quadTo(-5f, -4f, -2f, -4f); lineTo(3f, -4f)
        moveTo(7f, -1f); lineTo(8f, 5f)
        moveTo(-9f, 6f); lineTo(9f, -8f)
        moveTo(-9f, 6f); lineTo(9f, 6f)
        moveTo(-6f, 6f); lineTo(-6f, 10f)
        moveTo(6f, 6f); lineTo(6f, 10f)
    }
    private val laneLineIcon = Path().apply {
        moveTo(-4f, -10f); lineTo(-10f, 10f)
        moveTo(0f, -10f); lineTo(0f, 10f)
        moveTo(-5f, 7f); cubicTo(-5f, -1f, 7f, 3f, 7f, -7f)
        moveTo(3f, -3f); lineTo(7f, -7f); lineTo(11f, -3f)
    }
    private val bicycleIcon = Path().apply {
        addCircle(-7f, 4f, 3.8f, Path.Direction.CW)
        addCircle(7f, 4f, 3.8f, Path.Direction.CW)
        moveTo(-7f, 4f); lineTo(-3f, -3f); lineTo(4f, -3f); lineTo(0f, 4f); close()
        moveTo(-4f, -6f); lineTo(0f, 4f)
        moveTo(-6f, -6f); lineTo(-2f, -6f)
        moveTo(7f, 4f); lineTo(3f, -8f); lineTo(7f, -8f)
    }
    private val etcIcon = Path().apply {
        moveTo(-6f, -6f); lineTo(-10f, -6f); lineTo(-10f, 6f); lineTo(-6f, 6f)
        moveTo(-10f, 0f); lineTo(-7f, 0f)
        moveTo(-3f, -6f); lineTo(3f, -6f)
        moveTo(0f, -6f); lineTo(0f, 6f)
        moveTo(10f, -6f); lineTo(8f, -6f); quadTo(6f, -6f, 6f, -3f)
        lineTo(6f, 3f); quadTo(6f, 6f, 8f, 6f); lineTo(10f, 6f)
    }
    private val safetyTriangle = Path().apply {
        moveTo(0f, -11f); lineTo(12f, 10f); lineTo(-12f, 10f); close()
    }
    private val safetyBorder = Path().apply {
        moveTo(0f, -10f); lineTo(11f, 9f); lineTo(-11f, 9f); close()
    }
    private val safetyBend = Path().apply {
        moveTo(-3f, 6f); lineTo(-3f, 3f); quadTo(-3f, 1f, -1f, 1f); lineTo(3f, 1f)
        moveTo(1f, -1f); lineTo(3f, 1f); lineTo(1f, 3f)
    }
    private val safetyExclamation = Path().apply {
        addRect(-1f, -3f, 1f, 3f, Path.Direction.CW)
        addRect(-1f, 5f, 1f, 7f, Path.Direction.CW)
    }
    private val serviceIcon = Path().apply {
        moveTo(-9f, -2f); lineTo(0f, -8f); lineTo(9f, -2f)
        moveTo(-7f, -3f); lineTo(-7f, 7f); lineTo(7f, 7f); lineTo(7f, -3f)
        moveTo(-2f, 7f); lineTo(-2f, 0f); lineTo(2f, 0f); lineTo(2f, 7f)
    }
    private val parkingIcon = Path().apply {
        rect.set(-8f, -8f, 8f, 8f)
        addRoundRect(rect, 3f, 3f, Path.Direction.CW)
        moveTo(-3f, 4f); lineTo(-3f, -4f); lineTo(1f, -4f)
        cubicTo(5f, -4f, 5f, 1f, 1f, 1f); lineTo(-3f, 1f)
    }
    private val exitIcon = Path().apply {
        moveTo(-2f, -6f); lineTo(-7f, -6f); lineTo(-7f, 6f); lineTo(-2f, 6f)
        moveTo(-3f, 0f); lineTo(7f, 0f)
        moveTo(3f, -4f); lineTo(7f, 0f); lineTo(3f, 4f)
    }

    fun drawCameraIcon(canvas: Canvas, kind: NavCameraKind, cx: Float, cy: Float, size: Float, color: Int) {
        canvas.inSymbol(cx, cy, size, 24f) {
            val line = pen(color, 2f)
            when (kind) {
                NavCameraKind.INTERVAL -> canvas.drawPath(intervalIcon, line)
                NavCameraKind.BUS_LANE -> {
                    canvas.drawPath(busIcon, line)
                    canvas.drawCircle(-5f, 3f, 1.5f, ink(color))
                    canvas.drawCircle(5f, 3f, 1.5f, fill)
                }
                NavCameraKind.RED_LIGHT -> {
                    rect.set(-10f, -10f, -2f, 10f)
                    canvas.drawRoundRect(rect, 2f, 2f, line)
                    canvas.drawCircle(-6f, -6f, 1.5f, ink(color))
                    canvas.drawCircle(-6f, 0f, 1.5f, fill)
                    canvas.drawCircle(-6f, 6f, 1.5f, fill)
                    rect.set(1f, -4f, 11f, 6f)
                    canvas.drawRoundRect(rect, 1f, 1f, line)
                    canvas.drawCircle(6f, 1f, 2f, line)
                    canvas.drawRect(4f, -7f, 8f, -4f, fill)
                }
                NavCameraKind.GENERIC -> canvas.drawPath(surveillanceIcon, line)
                NavCameraKind.CAPTURE -> {
                    canvas.drawPath(cameraIcon, line)
                    canvas.drawCircle(0f, 1f, 4f, line)
                }
                NavCameraKind.SPEED -> {
                    canvas.drawPath(speedCameraIcon, line)
                    canvas.drawCircle(0f, 3f, 2f, ink(color))
                }
                NavCameraKind.EMERGENCY -> {
                    canvas.drawPath(emergencyLaneIcon, line)
                    canvas.drawCircle(7f, 6f, 1.5f, ink(color))
                }
                NavCameraKind.PEDESTRIAN -> {
                    canvas.drawPath(pedestrianIcon, pen(color, 2.5f))
                    canvas.drawCircle(1f, -8.5f, 2.4f, ink(color))
                }
                NavCameraKind.PARKING -> canvas.drawPath(noParkingIcon, line)
                NavCameraKind.PHONE -> {
                    canvas.drawPath(phoneIcon, line)
                    canvas.drawCircle(0f, 6f, 1.4f, ink(color))
                }
                NavCameraKind.SEAT_BELT -> {
                    canvas.drawPath(seatBeltIcon, line)
                    canvas.drawCircle(0f, -8f, 2.5f, ink(color))
                }
                NavCameraKind.LANE_LINE -> canvas.drawPath(laneLineIcon, line)
                NavCameraKind.BICYCLE_LANE -> canvas.drawPath(bicycleIcon, pen(color, 1.7f))
                NavCameraKind.ETC -> canvas.drawPath(etcIcon, line)
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun drawSafetyIcon(canvas: Canvas, facilityType: Int, cx: Float, cy: Float, size: Float, accentColor: Int) {
        val outline = 0xFF17191C.toInt()
        canvas.inSymbol(cx, cy, size, 24f) {
            canvas.drawPath(safetyTriangle, ink(0xFFFFD34E.toInt()))
            canvas.drawPath(safetyBorder, pen(outline, 2f))
            when (resolveSafetyKind(facilityType)) {
                NavSafetyKind.BEND, NavSafetyKind.SERIES_BEND -> canvas.drawPath(safetyBend, pen(outline, 2f))
                else -> canvas.drawPath(safetyExclamation, ink(outline))
            }
        }
    }

    /** 使用协议分类而非演示页枚举序号；仅确认的停车区绘 P，其余使用中性服务设施。 */
    fun drawServiceIcon(canvas: Canvas, sapaType: Int, cx: Float, cy: Float, size: Float, color: Int) {
        canvas.inSymbol(cx, cy, size, 20f) {
            val icon = if (resolveServiceKind(sapaType) == NavServiceKind.PARKING) parkingIcon else serviceIcon
            canvas.drawPath(icon, pen(color, 2f))
        }
    }

    // 巡航圆灯内的圆头箭头，24 单位图框。左右转共用同一条折线。
    private val signalStraight = Path().apply {
        moveTo(0f, 7f); lineTo(0f, -7f)
        moveTo(-6.5f, -0.5f); lineTo(0f, -7f); lineTo(6.5f, -0.5f)
    }
    private val signalLeft = Path().apply {
        moveTo(4f, 7f); lineTo(4f, -2f); lineTo(-7f, -2f)
        moveTo(-2f, -7f); lineTo(-7f, -2f); lineTo(-2f, 3f)
    }
    private val signalUTurn = Path().apply {
        moveTo(5.5f, 6f); lineTo(5.5f, -1.5f)
        cubicTo(5.5f, -8.5f, -4.5f, -8.5f, -4.5f, -1.5f)
        lineTo(-4.5f, 5f)
        moveTo(-8f, 1.5f); lineTo(-4.5f, 5f); lineTo(-1f, 1.5f)
    }

    private fun drawSignalLamp(
        canvas: Canvas, dir: Int, cx: Float, cy: Float, layout: CruiseSignalLayout, color: CruiseSignalColor,
    ) {
        val core = layout.radius - layout.ringWidth
        canvas.drawCircle(cx, cy, layout.radius, ink(color.ring))
        canvas.drawCircle(cx, cy, core, ink(color.core))
        if (dir == 0) return
        canvas.inSymbol(cx, cy, 2f * core, 24f) {
            if (dir == 3) canvas.scale(-1f, 1f)
            val path = when (dir) {
                2 -> signalStraight
                4 -> signalUTurn
                else -> signalLeft
            }
            canvas.drawPath(path, pen(0xFFFFFFFF.toInt(), if (dir == 4) 3f else 3.6f))
        }
    }

    /** 巡航多方向灯共用同一画法。黄灯及明确的无秒绿灯只在格子中央画方向灯，不绘制 0 秒。 */
    fun drawCruiseSignal(
        canvas: Canvas, light: NavDisplayLight, cx: Float, cy: Float, layout: CruiseSignalLayout,
        roundLabel: String? = null,
    ) {
        if (light.dir !in 1..4 && !light.isUndirectedYellow) return
        val color = CruiseSignalColor.forPhase(light.phase) ?: return
        if (light.phase == NavSignalPhase.YELLOW || light.isUntimedGreen) {
            drawSignalLamp(canvas, light.dir, cx, cy, layout, color)
            return
        }
        if (light.remainingSec <= 0) return
        val r = layout.height * 0.5f
        val half = layout.width * 0.5f
        val b = layout.border
        canvas.drawRoundRect(cx - half, cy - r, cx + half, cy + r, r, r, ink(color.ring))
        canvas.drawRoundRect(cx - half + b, cy - r + b, cx + half - b, cy + r - b,
            r - b, r - b, ink(0xFF152230.toInt()))
        drawSignalLamp(canvas, light.dir, cx + layout.lampX, cy, layout, color)

        val x = cx + layout.numberX
        val h = layout.height
        if (roundLabel == null) {
            drawNumber(canvas, light.remainingSec, x, cy, h * 0.80f, layout.numberWidth, color.ring)
        } else {
            drawNumber(canvas, light.remainingSec, x, cy - h * 0.15f, h * 0.56f, layout.stackedWidth, color.ring)
            val paint = style.text(h * 0.26f, color.ring, bold = true, align = Paint.Align.CENTER)
            val width = paint.measureText(roundLabel)
            if (width > layout.stackedWidth) paint.textSize *= layout.stackedWidth / width
            canvas.drawText(roundLabel, x, cy + h * 0.33f, paint)
        }
    }

    /** 异向灯与随后图标走相同的紧凑实心母版；未知灯向不绘制。 */
    fun drawDirectionArrow(canvas: Canvas, dir: Int, cx: Float, cy: Float, size: Float, color: Int) {
        val glyph = when (dir) {
            1 -> NavTurnGlyph.LEFT
            2 -> NavTurnGlyph.STRAIGHT
            3 -> NavTurnGlyph.RIGHT
            4 -> NavTurnGlyph.U_TURN_LEFT
            else -> return
        }
        drawTurn(canvas, glyph, cx, cy, size, color, color, compact = true)
    }

    /** 兼容既有通用电子眼入口（委托 drawCameraIcon GENERIC）。 */
    fun drawCamera(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        drawCameraIcon(canvas, NavCameraKind.GENERIC, cx, cy, size, color)
    }

    /** 兼容既有服务区入口（委托 drawServiceIcon 中性 FACILITY，避免误画加油机）。 */
    fun drawService(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        drawServiceIcon(canvas, 0, cx, cy, size, color)
    }

    fun drawExit(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        canvas.inSymbol(cx, cy, size, 16f) {
            canvas.drawPath(exitIcon, pen(color, 2f))
        }
    }

    /** 只释放依赖配色的缓存，常量路径及工作区继续复用。 */
    fun clearCache() {
        bodyPaint.shader = null
        glassPaint.shader = null
        bumperPaint.shader = null
    }

    companion object {
        // 生产 action 遵循高德 0..25 协议与 resolveLaneArrowMask；15、21..25 及未知值保持空白。
        private val laneCodes = arrayOf(
            "S", "L", "SL", "R", "SR", "U", "LR", "SLR", "V", "SU", "SV", "LU",
            "RV", "S", "LU", "", "SLU", "RU", "LRU", "SRU", "LV", "", "", "", "", "",
        )

        private fun laneCode(action: Int, level: Int, span: Float, fall: Float): String? {
            if (action !in laneCodes.indices || level !in 0..3) return null
            if (!span.isFinite() || span <= 0f || !fall.isFinite()) return null
            return laneCodes[action].ifEmpty { null }
        }

        /** 返回闭合轮廓数；sizes 按顶点计数，tips 逐点标记横向箭尖（左 -1，右 +1，其余 0）。 */
        fun buildLaneVertices(
            iconId: Int, level: Int, span: Float, fall: Float,
            points: FloatArray, sizes: IntArray, tips: IntArray,
        ): Int {
            val code = laneCode(iconId, level, span, fall) ?: return 0
            if (sizes.size < code.length) return 0
            val capacity = minOf(points.size / 2, tips.size)
            var n = 0
            for (i in code.indices) {
                val part = code[i]
                val start = n
                val dir = when (part) { 'L', 'A' -> -1; 'R', 'B' -> 1; else -> 0 }
                groundMark(code, part, level, span, fall) { x, y ->
                    if (n >= capacity) return 0
                    points[2 * n] = x
                    points[2 * n + 1] = y
                    tips[n] = if (n - start == 4) dir else 0
                    n++
                }
                sizes[i] = n - start
            }
            return code.length
        }

        internal const val OEM_CAR_RESOURCE = "/org/wulingcluster/theme/f510s_oem_ego_car_rear.png"

        internal fun resolveSafetyKind(facilityType: Int): NavSafetyKind =
            org.wulingcluster.theme.resolveSafetyKind(facilityType)

        internal fun resolveServiceKind(sapaType: Int): NavServiceKind =
            org.wulingcluster.theme.resolveServiceKind(sapaType)

        // 各车型按需解码一次，缩略图和实时绘制共享只读位图。缺图时整组回退，避免只画半辆车。
        private val staticArtwork by lazy {
            decodeOemCarBitmap(OEM_CAR_RESOURCE)?.let {
                // The static fallback must not require any external layout to load.
                val layer = NavCarLayer(ThemeWidget("fallback", "车身底图", WidgetType.IMAGE,
                    0, 0, it.width, it.height, params = """{"carBase":true}"""))
                CarArtwork("F510S", arrayOf(CarLayerBitmap("F510S", layer, it)))
            }
        }
        private val f510cArtwork by lazy { loadCarArtwork("F510C") { NavCarLayout.f510c } }
        private val f510sArtwork by lazy { loadCarArtwork("F510S") { NavCarLayout.f510s } }
        private val f410sArtwork by lazy { loadCarArtwork("F410S") { NavCarLayout.f410s } }
        private val eq100Artwork by lazy { loadCarArtwork("EQ100") { NavCarLayout.eq100 } }
        private val eq100DarkArtwork by lazy {
            loadCarArtwork("EQ100", eq100Artwork) { NavCarLayout.eq100Dark }
        }

        private fun loadCarArtwork(
            model: String, shared: CarArtwork? = null, layout: () -> Array<NavCarLayer>,
        ): CarArtwork? {
            val layers = runCatching(layout).getOrNull() ?: return null
            val items = Array(layers.size) { i ->
                val layer = layers[i]
                val cached = shared?.layers?.getOrNull(i)
                if (cached != null && cached.layer === layer) return@Array cached
                val path = layer.resource(model)
                val bitmap = if (path == OEM_CAR_RESOURCE) staticArtwork?.layers?.first()?.bitmap
                    else decodeOemCarBitmap(path)
                if (bitmap == null || layer.node.width != bitmap.width || layer.node.height != bitmap.height)
                    return null
                CarLayerBitmap(model, layer, bitmap)
            }
            return CarArtwork(model, items)
        }

        private fun decodeOemCarBitmap(resource: String): Bitmap? = try {
            F510sNavVectorAssets::class.java.getResourceAsStream(resource)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
