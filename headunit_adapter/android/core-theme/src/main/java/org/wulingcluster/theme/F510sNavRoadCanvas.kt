package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import org.wulingcluster.sdk.L31PaletteId

internal const val ROAD_LEFT = 392f
internal const val ROAD_TOP = 256f
internal const val ROAD_RIGHT = 888f
internal const val ROAD_BOTTOM = 376f

/** 默认三道地平线柔光；生产绘制按实时远宽传入半径。 */
internal fun roadGlowRadius(left: Float, right: Float, centerX: Float): Float {
    if (!left.isFinite() || !right.isFinite() || !centerX.isFinite() || right <= left) return 0f
    val clearance = minOf(centerX - left, right - centerX)
    return minOf(NavRoadGeometry.adaptiveFarWidth(3) * 0.5f + 8f, clearance).coerceAtLeast(0f)
}

internal fun roadGlowHalfHeight(top: Float): Float {
    if (!top.isFinite() || top >= ROAD_BOTTOM) return 0f
    return minOf(16f, ROAD_BOTTOM - top)
}

// 地面标线与字形避让都使用物理像素，不把柔光计入车道占位。
private const val SPECIAL_LEFT_OFFSET = 2.2f
private const val SPECIAL_RIGHT_OFFSET = 1.4f
private const val SPECIAL_FAR_WIDTH = 1.3f
private const val SPECIAL_NEAR_WIDTH = 1.8f
private const val RAIL_FAR_WIDTH = 1.35f
private const val RAIL_NEAR_WIDTH = 2.45f
private const val RIM_FAR_WIDTH = 1.3f
private const val RIM_NEAR_WIDTH = 3.1f

internal fun dashScreenY(q: Float): Float = ROAD_TOP + (ROAD_BOTTOM - ROAD_TOP) * (0.28f * q + 0.72f * q * q)
internal fun dashHalfWidth(q: Float): Float = 0.36f + 0.95f * q

internal fun effectiveArrowWidthPx(
    road: NavRoadGeometry,
    laneIndex: Int,
    laneCount: Int,
    lanes: NavLaneLayout,
    y: Float = F510sNavRoadCanvas.ARROW_CENTER_Y,
): Float {
    if (laneCount !in 1..F510sNavRoadCanvas.MAX_LANES || laneIndex !in 0 until laneCount) return 0f
    val idx = lanes.roadStart + laneIndex
    val width = road.laneWidthAtY(y, laneCount)
    if (!width.isFinite() || width <= 0f) return 0f
    val t = ((y - road.top) / (road.bottom - road.top).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val rail = (RAIL_FAR_WIDTH + (RAIL_NEAR_WIDTH - RAIL_FAR_WIDTH) * t) * 0.5f
    val rim = (RIM_FAR_WIDTH + (RIM_NEAR_WIDTH - RIM_FAR_WIDTH) * t) * 0.5f
    // 反解 t=.28q+.72q²，净宽不随动画相位改变。
    val dash = dashHalfWidth((kotlin.math.sqrt(0.0784f + 2.88f * t) - 0.28f) / 1.44f)
    val first = laneIndex == 0
    val last = laneIndex == laneCount - 1
    var left = if (first) rim else dash
    var right = if (last) rim else dash
    if (lanes.advised[idx]) {
        if (first || !lanes.advised[idx - 1]) left = maxOf(left, rail)
        if (last || !lanes.advised[idx + 1]) right = maxOf(right, rail)
    }
    // 窄道保留方向分支：分档只计实体线，母版内收另按边线斜率计算。
    if (laneCount < 14 && lanes.types[idx] in 1..F510sNavRoadCanvas.SPECIAL_LANE_TYPE_COUNT) {
        val half = (SPECIAL_FAR_WIDTH + (SPECIAL_NEAR_WIDTH - SPECIAL_FAR_WIDTH) * t) * 0.5f
        left = maxOf(left, SPECIAL_LEFT_OFFSET + half)
        right = maxOf(right, SPECIAL_RIGHT_OFFSET + half)
    }
    return (width - left - right).coerceAtLeast(0f)
}

/** 短标沿所在车道中心定位，随消息让位；仅在超宽时横向收窄。 */
internal class SpecialBadgePlacement {
    var centerX = 0f
        private set
    var centerY = 0f
        private set
    var scaleX = 1f
        private set
    var scaleY = 1f
        private set

    @Suppress("UNUSED_PARAMETER")
    fun fit(
        road: NavRoadGeometry, slot: Int, count: Int, inkWidth: Float, inkHeight: Float, compact: Boolean,
        offsetY: Float = 0f,
    ): Boolean {
        if (count !in 1..F510sNavRoadCanvas.MAX_LANES || slot !in 0 until count ||
            !inkWidth.isFinite() || !inkHeight.isFinite() || inkWidth <= 0f || inkHeight <= 0f
        ) return false
        val available = road.laneWidthAtY(F510sNavRoadCanvas.SPECIAL_BADGE_TOP_Y + offsetY, count) - 5f
        if (available <= 0f) return false
        centerX = road.projectXAtY((2f * slot + 1f) / count - 1f, F510sNavRoadCanvas.SPECIAL_BADGE_CENTER_Y + offsetY)
        centerY = 267f + offsetY
        scaleX = minOf(1f, available / inkWidth)
        scaleY = 1f
        return true
    }
}

/** 优先使用原短标的空位。仅在双路提示或特殊车道挤占箭头时等比缩小车身，后轮锚点不动。 */
internal class RoadMarkingLayout {
    var messageBottom = ROAD_TOP
        private set
    var badgeOffset = 0f
        private set
    var arrowTop = NavLaneGeometry.DEFAULT_ARROW_TOP_Y
        private set
    var arrowBottom = NavLaneGeometry.DEFAULT_ARROW_BOTTOM_Y
        private set
    var firstMarkingTop = NavLaneGeometry.DEFAULT_ARROW_TOP_Y
        private set
    val arrowCenter get() = (arrowTop + arrowBottom) / 2f
    val carHeight get() = NavCarPose.GROUND_Y - arrowBottom - 4f

    fun update(bottom: Float, special: Boolean) {
        messageBottom = bottom
        val reserve = if (special) 17f else 3f
        badgeOffset = if (special) (bottom - ROAD_TOP - 2f).coerceAtLeast(0f) else 0f
        arrowTop = maxOf(NavLaneGeometry.DEFAULT_ARROW_TOP_Y, bottom + reserve)
        arrowBottom = maxOf(NavLaneGeometry.DEFAULT_ARROW_BOTTOM_Y, arrowTop + 20f)
        firstMarkingTop = if (special) F510sNavRoadCanvas.SPECIAL_BADGE_TOP_Y + badgeOffset else arrowTop
    }
}

/** M5：固定梯形与四点投影共用 NavRoadGeometry；车道数据不变时只更新虚线。 */
internal class F510sNavRoadCanvas(
    private val style: F510sNavVisualStyle,
    private val assets: F510sNavVectorAssets,
) {
    // 四组原生色板预先创建。自定颜色按节点参数缓存，避免滚动虚线时重复创建渐变。
    private val materials = L31PaletteId.values().map { Materials(M5Tokens.forId(it)) }
    private val custom = object : LinkedHashMap<ThemeVisualParams, CustomMaterials>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ThemeVisualParams, CustomMaterials>) =
            size > 12
    }
    private val road = NavRoadGeometry()
    private val laneGeo = NavLaneGeometry().apply { prepareDrawing() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val badgeBounds = Rect()
    private val badgePlacement = SpecialBadgePlacement()
    internal val layout = RoadMarkingLayout()
    private val pavement = Path()
    private val wash = Path()
    private val leftRim = Path()
    private val rightRim = Path()
    private val outerRail = Path()
    private val innerRail = Path()
    private val rail = Path()
    private val specialEdges = Path()
    private val dashes = Path()
    private val arrows = Array(MAX_LANES) { Path() }
    private val strokeWidths = FloatArray(MAX_LANES)
    private val icons = IntArray(MAX_LANES)
    private var count = 0
    private var advisedMask = 0
    private var specialMask = 0
    private var dashMask = 0
    private var dashPhase = Float.NaN
    private var previousCycles = 0

    fun clearCache() {
        count = 0
        custom.clear()
        dashPhase = Float.NaN
        fill.shader = null
    }

    /** Project the geometry once. Every leaf sees the same warning and lane bounds. */
    fun prepare(lanes: NavLaneLayout, messageBottom: Float) {
        val active = lanes.takeIf { it.hasProtocolData && it.roadCount in 1..MAX_LANES }
        updatePlan(active, if (active != null) messageBottom else TOP)
    }

    fun draw(
        canvas: Canvas,
        lanes: NavLaneLayout,
        motion: NavRoadMotion,
        params: ThemeVisualParams,
        layer: RoadLayer? = null,
        roadCar: Bitmap? = null,
    ) {
        val choices = if (params.isEmpty) null else custom.getOrPut(params) { CustomMaterials(params) }
        val appearance = choices?.appearance
        val mat = choices?.resolve(style.p.id) ?: materials[style.p.id.ordinal]
        val glowEnabled = appearance?.glow != false
        val save = canvas.save()
        try {
            if (!canvas.clipRect(LEFT, TOP, RIGHT, BOTTOM)) return
            if (layer == null || layer == RoadLayer.PAVEMENT) {
                if (glowEnabled) glow(canvas, mat.horizon, road.cx, TOP, road.farW * 0.5f + 8f, roadGlowHalfHeight(TOP))
                drawPath(canvas, pavement, mat.pavement)
            }
            if (layer == null || layer == RoadLayer.WASH) drawPath(canvas, wash, mat.wash)
            if (layer == null || layer == RoadLayer.LEFT_EDGE) drawPath(canvas, leftRim, mat.rim)
            if (layer == null || layer == RoadLayer.RIGHT_EDGE) drawPath(canvas, rightRim, mat.rim)
            if (layer == null || layer == RoadLayer.GUIDE) {
                drawPath(canvas, outerRail, mat.outerRail)
                drawPath(canvas, innerRail, mat.innerRail)
                drawPath(canvas, rail, mat.rail)
                drawPath(canvas, specialEdges, mat.special)
            }
            if (layer == null || layer == RoadLayer.DASHES) {
                updateDashes(motion.phase, appearance?.dashCount ?: DASH_CYCLES)
                drawPath(canvas, dashes, mat.dash)
            }
            if (layer == null || layer == RoadLayer.EGO) {
                // 只能在避让后的剩余空间内缩放，不允许覆盖车道箭头或上方告警。
                val height = layout.carHeight * (appearance?.carScale ?: 1f)
                if (glowEnabled) glow(canvas, mat.nose, road.cx, NavCarPose.GROUND_Y - height - 2f, 55f, 42f)
                fill.shader = null
                assets.drawCar(canvas, NavCarPose.CX, NavCarPose.GROUND_Y,
                    NavCarPose.WIDTH * height / NavCarPose.HEIGHT, height, roadCar)
            }
            // 导向箭头和特殊车道文字始终在光束上方。
            if ((layer == null || layer == RoadLayer.MARKINGS) && lanes.hasProtocolData) drawMarkings(canvas, lanes, mat)
        } finally {
            fill.shader = null
            canvas.restoreToCount(save)
        }
    }

    private fun updatePlan(lanes: NavLaneLayout?, messageBottom: Float) {
        val n = lanes?.roadCount ?: FALLBACK_LANE_COUNT
        var advised = 0
        var special = 0
        var changed = n != count
        for (i in 0 until n) {
            val icon = lanes?.icons?.get(i) ?: -1
            if (icons[i] != icon) changed = true
            icons[i] = icon
            if (lanes != null) {
                if (lanes.advised[i]) advised = advised or (1 shl i)
                if (lanes.types[i] in 1..SPECIAL_LANE_TYPE_COUNT) special = special or (1 shl i)
            }
        }
        if (!changed && advisedMask == advised && specialMask == special && layout.messageBottom == messageBottom) return
        layout.update(messageBottom, special != 0)
        count = n
        advisedMask = advised
        specialMask = special
        dashMask = 0
        dashPhase = Float.NaN
        road.sample(LEFT, TOP, RIGHT, BOTTOM, NavCarPose.NOSE_Y, 0f, n)
        pavement.rewind()
        wash.rewind()
        leftRim.rewind()
        rightRim.rewind()
        outerRail.rewind()
        innerRail.rewind()
        rail.rewind()
        specialEdges.rewind()
        strip(pavement, 0, n)
        edge(leftRim, 0, RIM_FAR_WIDTH, RIM_NEAR_WIDTH)
        edge(rightRim, n, RIM_FAR_WIDTH, RIM_NEAR_WIDTH)

        // 仅在连续推荐区两端画光轨；两个相邻推荐道共享铺装，内部仍走虚线。
        var start = 0
        for (i in 0..n) {
            val before = i > 0 && selected(advised, i - 1)
            val after = i < n && selected(advised, i)
            if (before != after) {
                if (after) start = i else strip(wash, start, i)
                edge(outerRail, i, 6f, 10f)
                edge(innerRail, i, 3.5f, 5.5f)
                edge(rail, i, RAIL_FAR_WIDTH, RAIL_NEAR_WIDTH)
            } else if (i > 0 && i < n && !selected(special, i - 1) && !selected(special, i)) {
                dashMask = dashMask or (1 shl i)
            }
        }
        for (i in 0 until n) {
            val marked = selected(special, i)
            if (marked) {
                edge(specialEdges, i, SPECIAL_FAR_WIDTH, SPECIAL_NEAR_WIDTH, SPECIAL_LEFT_OFFSET)
                edge(specialEdges, i + 1, SPECIAL_FAR_WIDTH, SPECIAL_NEAR_WIDTH, -SPECIAL_RIGHT_OFFSET)
            }
            arrows[i].rewind()
            if (lanes == null || !isKnownLaneIcon(icons[i])) continue
            val width = effectiveArrowWidthPx(road, i, n, lanes, layout.arrowCenter)
            val detail = laneGeo.detailForLaneWidthPx(width)
            if (detail == LaneArrowDetail.HIDDEN) continue
            strokeWidths[i] = NavLaneGeometry.outlineWidth(detail)
            laneGeo.appendLaneArrow(road, i, n, icons[i], layout.arrowTop, layout.arrowBottom, detail, marked, arrows[i])
        }
    }

    private fun selected(mask: Int, i: Int) = (mask and (1 shl i)) != 0

    private fun x(i: Int, y: Float) = road.projectXAtY(2f * i / count - 1f, y)

    private fun strip(path: Path, a: Int, b: Int) {
        path.moveTo(x(a, TOP), TOP)
        path.lineTo(x(b, TOP), TOP)
        path.lineTo(x(b, BOTTOM), BOTTOM)
        path.lineTo(x(a, BOTTOM), BOTTOM)
        path.close()
    }

    private fun edge(path: Path, i: Int, wt: Float, wb: Float, offset: Float = 0f) {
        val a = x(i, TOP) + offset
        val b = x(i, BOTTOM) + offset
        path.moveTo(a - wt * 0.5f, TOP)
        path.lineTo(a + wt * 0.5f, TOP)
        path.lineTo(b + wb * 0.5f, BOTTOM)
        path.lineTo(b - wb * 0.5f, BOTTOM)
        path.close()
    }

    private fun updateDashes(phase: Float, cycles: Int) {
        if (phase == dashPhase && cycles == previousCycles) return
        previousCycles = cycles
        dashPhase = phase
        dashes.rewind()
        if (dashMask == 0) return
        for (j in -1 until cycles) {
            val a = ((j + phase) / cycles).coerceIn(0f, 1f)
            val b = ((j + phase + 0.47f) / cycles).coerceIn(0f, 1f)
            if (b <= a) continue
            val y0 = dashScreenY(a)
            val y1 = dashScreenY(b)
            val h0 = dashHalfWidth(a)
            val h1 = dashHalfWidth(b)
            for (i in 1 until count) {
                if (!selected(dashMask, i)) continue
                val x0 = x(i, y0)
                val x1 = x(i, y1)
                dashes.moveTo(x0 - h0, y0)
                dashes.lineTo(x0 + h0, y0)
                dashes.lineTo(x1 + h1, y1)
                dashes.lineTo(x1 - h1, y1)
                dashes.close()
            }
        }
    }

    private fun drawMarkings(canvas: Canvas, lanes: NavLaneLayout, mat: Materials) {
        val compact = road.laneWidthAtY(SPECIAL_BADGE_TOP_Y + layout.badgeOffset, count) - 5f < 25f
        outline.color = mat.outline
        for (i in 0 until count) {
            val label = specialLaneLabel(lanes.types[i])
            if (label != null) {
                val text = style.text(if (compact) 11f else 12f, mat.badge, bold = true)
                text.getTextBounds(label, 0, label.length, badgeBounds)
                val pos = badgePlacement
                if (pos.fit(road, i, count, text.measureText(label), badgeBounds.height().toFloat(), compact, layout.badgeOffset)) {
                    val save = canvas.save()
                    try {
                        canvas.translate(pos.centerX, pos.centerY)
                        canvas.scale(pos.scaleX, pos.scaleY)
                        canvas.drawText(label, -badgeBounds.exactCenterX(), -badgeBounds.exactCenterY(), text)
                    } finally {
                        canvas.restoreToCount(save)
                    }
                }
            }
            val arrow = arrows[i]
            if (arrow.isEmpty) continue
            val advised = selected(advisedMask, i)
            if (advised) {
                outline.strokeWidth = strokeWidths[i]
                canvas.drawPath(arrow, outline)
            }
            fill.color = if (advised) mat.p.arrow else mat.p.other
            canvas.drawPath(arrow, fill)
        }
    }

    private fun drawPath(canvas: Canvas, path: Path, shader: Shader) {
        if (path.isEmpty) return
        fill.shader = shader
        canvas.drawPath(path, fill)
    }

    private fun glow(canvas: Canvas, shader: Shader, x: Float, y: Float, w: Float, h: Float) {
        val save = canvas.save()
        try {
            canvas.translate(x, y)
            canvas.scale(w, h)
            fill.shader = shader
            canvas.drawRect(-1f, -1f, 1f, 1f, fill)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private inner class CustomMaterials(params: ThemeVisualParams) {
        val appearance = RoadAppearance(params)
        private val palettes = arrayOfNulls<Materials>(materials.size)

        fun resolve(id: L31PaletteId): Materials {
            val index = id.ordinal
            palettes[index]?.let { return it }
            val p = materials[index].p
            val colors = appearance.colors(p.day)
            val result = if (colors.original) materials[index] else Materials(p, colors)
            palettes[index] = result
            return result
        }
    }

    private class Materials(val p: M5Tokens, colors: RoadAppearance.Colors? = null) {
        private val railColor = colors?.rail ?: p.rail
        private val roadColor = colors?.pavement ?: p.mid
        val horizon = glow(p.turn, 0.12f)
        val nose = glow(p.tip, if (p.day) 0.035f else 0.055f)
        val pavement = gradient(alpha(p.far, 0.35f), p.far, roadColor, alpha(p.near, 0.12f), 0.10f, 0.72f)
        private val washColor = colors?.wash ?: p.wash
        val wash = gradient(alpha(washColor, 0.21f), washColor, washColor, alpha(washColor, 0.13f), 0.13f, 0.72f)
        val rim = fade(colors?.edge ?: p.rim, 0.8f)
        val outerRail = fade(railColor, if (p.day) 0.05f else 0.08f)
        val innerRail = fade(railColor, if (p.day) 0.13f else 0.20f)
        val rail = fade(railColor, if (p.day) 1f else 0.92f)
        val special = fade(if (p.day) 0xFF956517.toInt() else 0xFFF2C775.toInt(), 0.87f)
        val dash = fade(colors?.dash ?: p.dash, 0.84f)
        val badge = if (p.day) 0xFF704500.toInt() else 0xFFFFDB8F.toInt()
        val outline = if (p.day) 0xFFFAF7E8.toInt() else 0xFF19242B.toInt()

        private fun alpha(c: Int, a: Float) = L31AuroraWingPalette.withAlpha(c, a)

        private fun gradient(a: Int, b: Int, c: Int, d: Int, s1: Float, s2: Float) = LinearGradient(
            0f, TOP, 0f, BOTTOM, intArrayOf(a, b, c, d), floatArrayOf(0f, s1, s2, 1f), Shader.TileMode.CLAMP,
        )

        private fun fade(c: Int, a: Float) = gradient(
            alpha(c, 0.08f * a), alpha(c, 0.94f * a), alpha(c, a), alpha(c, 0.04f * a), 0.12f, 0.74f,
        )

        private fun glow(c: Int, a: Float) = RadialGradient(
            0f, 0f, 1f, intArrayOf(alpha(c, a), alpha(c, a * 0.48f), alpha(c, 0f)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
    }

    companion object {
        const val LEFT = ROAD_LEFT
        const val TOP = ROAD_TOP
        const val RIGHT = ROAD_RIGHT
        const val BOTTOM = ROAD_BOTTOM
        const val MAX_LANES = NavLaneLayout.MAX_SLOTS
        const val FALLBACK_LANE_COUNT = NavLaneLayout.DEFAULT_FALLBACK_LANES
        const val ARROW_TOP_Y = NavLaneGeometry.DEFAULT_ARROW_TOP_Y
        const val ARROW_BOTTOM_Y = NavLaneGeometry.DEFAULT_ARROW_BOTTOM_Y
        const val ARROW_CENTER_Y = NavLaneGeometry.DEFAULT_ARROW_CENTER_Y
        const val SPECIAL_BADGE_TOP_Y = 260f
        const val SPECIAL_BADGE_CENTER_Y = 268f
        const val SPECIAL_BADGE_BOTTOM_Y = ARROW_TOP_Y - 6f
        internal const val MIN_ARROW_EFFECTIVE_WIDTH_PX = 26f
        internal const val SPECIAL_LANE_TYPE_COUNT = 6
        private const val DASH_CYCLES = 7

        internal fun specialLaneLabel(laneType: Int): String? = when (laneType) {
            1 -> "公交"
            2 -> "潮汐"
            3 -> "可变"
            4 -> "多乘"
            5 -> "专用"
            6 -> "ETC"
            else -> null
        }
    }
}
