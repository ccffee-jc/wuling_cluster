package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.floor
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.theme.L31AuroraWingPalette.Companion.withAlpha

/**
 * 1280×480 全幅自绘地图（MAP_FULLBLEED）：Apple Maps 3D 城市地图 + Liquid Glass 语言的原生矢量导航。
 *
 * 画面层次（自下而上）：
 * 1. 三段渐变天空 + 地平线暖雾 + 柔和云絮 + 三重平滑远山；
 * 2. 会随车速推进滚动的 2.5D 城市地图：暖白地底、白色路网（横街随行进向眼前滚动）、
 *    公园绿地、带立体侧面的楼块（透视缩放 + 挤出高度）、路缘行道树；
 * 3. 主路：三层沥青渐变、路肩投影、路缘白线、滚动虚线、蓝色推荐车道、地面导向箭头；
 * 4. 小号原厂自车车模 + 接触投影与尾灯柔光；
 * 5. 导航态：顶部 Liquid Glass 导航卡 + 红绿灯倒计时胶囊 / 电子眼·安全设施胶囊 + 底部行程胶囊；
 * 6. 巡航态：路名、多方向信号灯、电子眼依次分行；待机仅保留地图与车模。
 *
 * 背景滚动统一由 [NavRoadMotion.phase]（车速推进相位，0..1 循环）驱动，图案按 4 个周期无缝重复，
 * 停车静止、行驶时向眼前流动，不是一张静态贴图。
 */
class F510sNavFullBleedCanvas(
    private val style: F510sNavVisualStyle,
    private val assets: F510sNavVectorAssets,
) {
    /**
     * 主题参数（布局节点 `params`，全部可选，缺省即 Apple 默认画面）：
     * `carWidth`/`carHeight`/`carGround` 车模尺寸与接地点；`showLimit`/`showTrafficLight`/
     * `showCamera`/`showFooter`/`showCruiseHud` 各浮层开关。
     */
    private var params: ThemeVisualParams = ThemeVisualParams.EMPTY
    private val carW: Float get() = params.float("carWidth", CAR_W)
    private val carH: Float get() = params.float("carHeight", CAR_H)
    private val carGround: Float get() = params.float("carGround", CAR_GROUND)
    private val showLimit: Boolean get() = params.bool("showLimit", true)
    private val showTrafficLight: Boolean get() = params.bool("showTrafficLight", true)
    private val showCamera: Boolean get() = params.bool("showCamera", true)
    private val showFooter: Boolean get() = params.bool("showFooter", true)
    private val showCruiseHud: Boolean get() = params.bool("showCruiseHud", true)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val backdrop = Paint(Paint.DITHER_FLAG)
    private val rect = RectF()
    private val oval = RectF()
    private val glyphPath = Path()
    private val facePath = Path()
    private val dashes = Path()
    private val laneBand = Path()
    private val roadPath = buildRoadPath()
    private val edgeLeft = buildEdge(-1f)
    private val edgeRight = buildEdge(1f)
    private val displayLight = NavDisplayLight()
    private val cruiseLights = NavCruiseLights()

    private val hillFar = Path().apply {
        moveTo(0f, 168f)
        cubicTo(90f, 146f, 190f, 130f, 300f, 142f)
        cubicTo(410f, 154f, 500f, 170f, 610f, 154f)
        cubicTo(700f, 141f, 790f, 130f, 890f, 144f)
        cubicTo(990f, 158f, 1080f, 170f, 1170f, 152f)
        cubicTo(1220f, 142f, 1250f, 142f, W, 148f)
        lineTo(W, HORIZON + 10f); lineTo(0f, HORIZON + 10f); close()
    }
    private val hillMid = Path().apply {
        moveTo(0f, 178f)
        cubicTo(110f, 162f, 210f, 158f, 330f, 168f)
        cubicTo(450f, 178f, 540f, 166f, 660f, 156f)
        cubicTo(770f, 147f, 870f, 162f, 970f, 170f)
        cubicTo(1070f, 178f, 1170f, 162f, W, 168f)
        lineTo(W, HORIZON + 10f); lineTo(0f, HORIZON + 10f); close()
    }
    private val hillNear = Path().apply {
        moveTo(0f, 188f)
        cubicTo(140f, 181f, 260f, 190f, 400f, 185f)
        cubicTo(540f, 180f, 660f, 190f, 800f, 186f)
        cubicTo(940f, 182f, 1080f, 190f, W, 185f)
        lineTo(W, HORIZON + 10f); lineTo(0f, HORIZON + 10f); close()
    }
    private var skins: Array<Skin> = emptyArray()
    private var skinCarGround = Float.NaN
    private var skinCarH = Float.NaN

    private fun ensureSkins() {
        val g = carGround
        val h = carH
        if (skins.isEmpty() || skinCarGround != g || skinCarH != h) {
            skins = arrayOf(Skin(day = false), Skin(day = true))
            skinCarGround = g
            skinCarH = h
        }
    }

    fun draw(canvas: Canvas, frame: ThemeVisualFrame) {
        params = frame.params
        ensureSkins()
        val snap = frame.snapshot
        val mode = frame.mode
        val visual = frame.visual
        val lanes = frame.lanes
        val motion = frame.motion
        val nowMs = frame.nowMs
        val skin = skins[if (style.p.isDay) 1 else 0]
        val saved = canvas.save()
        try {
            canvas.clipRect(0f, 0f, W, H)
            drawBackdrop(canvas, skin)
            drawCity(canvas, skin, motion.phase)
            drawRoad(canvas, skin, lanes, motion)
            drawEgo(canvas, skin)
            // 仅内置全屏地图叠加官方灯栏时，导航卡和胶囊置于两排灯与车道箭头之间。
            // 保留地图、车模、车道箭头与底部行程条的原始坐标。
            val inset = params.bool("reserveSafetyBar", false)
            if (inset) {
                canvas.save()
                canvas.translate(0f, 96f)
                canvas.scale(.9f, .9f, W / 2f, 0f)
            }
            if (mode == NavMode.NAVIGATING && visual != null) {
                val hasLight = showTrafficLight && F510sAmapNavVectorLogic.resolveDisplayTrafficLight(
                    snap.trafficLight, visual, mode, nowMs, displayLight,
                )
                val fallbackCount = if (showTrafficLight && !hasLight) {
                    cruiseLights.resolve(snap.trafficLight, nowMs, mode)
                } else 0
                drawNavigationHud(canvas, skin, snap, visual)
                drawFloatingPills(canvas, skin, snap, hasLight, nowMs, fallbackCount)
            } else if (mode == NavMode.CRUISE) {
                val count = if (showTrafficLight) cruiseLights.resolve(snap.trafficLight, nowMs) else 0
                if (showCruiseHud) drawCruiseHud(canvas, skin, snap)
                if (count > 0) drawCruiseLights(canvas, count)
                drawFloatingPills(canvas, skin, snap, hasLight = false, nowMs = nowMs)
            }
            if (inset) canvas.restore()
            if (mode == NavMode.NAVIGATING && visual != null && showFooter) drawFooterBar(canvas, skin, snap)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    // ---------------------------------------------------------------- backdrop

    private fun drawBackdrop(canvas: Canvas, skin: Skin) {
        // 天空：三段渐变（天顶蓝 → 浅天蓝 → 地平线暖白）
        backdrop.shader = skin.sky
        canvas.drawRect(0f, 0f, W, HORIZON + 2f, backdrop)
        // 地平线柔光
        backdrop.shader = skin.sun
        canvas.drawRect(0f, 0f, W, HORIZON + 2f, backdrop)
        backdrop.shader = null
        // 极淡云絮（径向柔光团，无硬边）
        drawCloudWisp(canvas, skin, 176f, 70f, 1.35f, 0.85f)
        drawCloudWisp(canvas, skin, 1096f, 58f, 1.15f, 0.75f)
        drawCloudWisp(canvas, skin, 688f, 34f, 0.8f, 0.5f)
        // 远山（三重，越远越贴近天空色）
        backdrop.shader = skin.hillFar
        canvas.drawPath(hillFar, backdrop)
        backdrop.shader = skin.hillMid
        canvas.drawPath(hillMid, backdrop)
        backdrop.shader = skin.hillNear
        canvas.drawPath(hillNear, backdrop)
        // 地图底图（暖白/浅灰绿）
        backdrop.shader = skin.ground
        canvas.drawRect(0f, HORIZON + 2f, W, H, backdrop)
        backdrop.shader = null
        // 地平线薄雾
        backdrop.shader = skin.haze
        canvas.drawRect(0f, HORIZON - 46f, W, HORIZON + 30f, backdrop)
        backdrop.shader = null
    }

    /** 径向柔光云絮：多层半透明椭圆叠出无硬边软云。 */
    private fun drawCloudWisp(canvas: Canvas, skin: Skin, cx: Float, cy: Float, s: Float, alpha: Float) {
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        fill.shader = skin.cloudShader
        fill.alpha = (a * if (skin.day) 0.62f else 0.34f).toInt()
        oval.set(cx - 132f * s, cy - 18f * s, cx + 132f * s, cy + 18f * s)
        canvas.drawOval(oval, fill)
        oval.set(cx - 72f * s, cy - 34f * s, cx + 54f * s, cy + 16f * s)
        canvas.drawOval(oval, fill)
        oval.set(cx - 18f * s, cy - 28f * s, cx + 108f * s, cy + 14f * s)
        canvas.drawOval(oval, fill)
        fill.alpha = 255
        fill.shader = null
    }

    // ---------------------------------------------------------------- animated city map

    /** 深度 d∈[0,1] → 屏幕 y（二次透视，越近越舒展）。 */
    private fun yAt(d: Float): Float {
        val u = d.coerceIn(0f, 1f)
        return KY_MAP + (H - KY_MAP) * u * u
    }

    /** 深度 d 处的透视缩放（地平线为 0.02，屏底为 1）。 */
    private fun scaleAt(d: Float): Float {
        val u = d.coerceIn(0f, 1f)
        return 0.02f + 0.98f * u * u
    }

    private fun xAt(u: Float, d: Float): Float = CAR_CX + u * 640f * scaleAt(d)

    /** 4 个周期无缝循环：模板深度 c∈[0,0.25) + k 个周期 + 车速相位偏移。 */
    private fun dep(c: Float, k: Int, shift: Float): Float {
        val v = c + k * 0.25f + shift
        return v - floor(v)
    }

    private fun drawCity(canvas: Canvas, skin: Skin, phase: Float) {
        val shift = phase.coerceIn(0f, 1f) * 0.25f
        for (k in 0 until 4) {
            // 横向街道（先画街道，再画街区建筑）
            drawStreet(canvas, skin, 0.000f, 0.030f, k, shift)
            drawStreet(canvas, skin, 0.205f, 0.022f, k, shift)
            // 公园绿地
            drawPark(canvas, skin, -0.94f, -0.58f, 0.048f, 0.112f, k, shift)
            drawPark(canvas, skin, 0.56f, 0.92f, 0.048f, 0.112f, k, shift)
            // 立体楼块（u 范围, 深度范围, 挤出高度 px, 色调 0/1）
            drawBuilding(canvas, skin, -1.38f, -0.98f, 0.042f, 0.104f, 24f, 0, k, shift)
            drawBuilding(canvas, skin, -1.34f, -0.94f, 0.124f, 0.190f, 34f, 1, k, shift)
            drawBuilding(canvas, skin, -0.88f, -0.56f, 0.126f, 0.186f, 16f, 0, k, shift)
            drawBuilding(canvas, skin, 0.94f, 1.38f, 0.042f, 0.102f, 24f, 1, k, shift)
            drawBuilding(canvas, skin, 0.96f, 1.40f, 0.124f, 0.190f, 34f, 0, k, shift)
            drawBuilding(canvas, skin, 0.56f, 0.88f, 0.126f, 0.186f, 16f, 1, k, shift)
            // 路缘行道树（按主路左右边缘随深度分布）
            drawRoadsideTrees(canvas, skin, k, shift)
        }
    }

    private fun drawStreet(canvas: Canvas, skin: Skin, c: Float, thickness: Float, k: Int, shift: Float) {
        val d1 = dep(c, k, shift)
        val d2 = dep(c + thickness, k, shift)
        if (d2 <= d1 || d2 < 0.01f) return
        val pad = 0.008f
        // 路缘（略宽的灰边）
        streetQuad(canvas, skin.streetCasing, -1.8f, 1.8f, (d1 - pad).coerceAtLeast(0f), (d2 + pad).coerceAtMost(1f))
        // 白色路面
        streetQuad(canvas, skin.street, -1.8f, 1.8f, d1, d2)
    }

    private fun streetQuad(canvas: Canvas, color: Int, u1: Float, u2: Float, d1: Float, d2: Float) {
        facePath.rewind()
        facePath.moveTo(xAt(u1, d1), yAt(d1))
        facePath.lineTo(xAt(u2, d1), yAt(d1))
        facePath.lineTo(xAt(u2, d2), yAt(d2))
        facePath.lineTo(xAt(u1, d2), yAt(d2))
        facePath.close()
        fill.color = color
        canvas.drawPath(facePath, fill)
    }

    private fun drawPark(canvas: Canvas, skin: Skin, u1: Float, u2: Float, c1: Float, c2: Float, k: Int, shift: Float) {
        val d1 = dep(c1, k, shift)
        val d2 = dep(c2, k, shift)
        if (d2 <= d1 || d2 < 0.03f) return
        streetQuad(canvas, skin.park, u1, u2, d1, d2)
        // 公园里两棵小树点缀
        val midD = (d1 + d2) * 0.5f
        val s = scaleAt(midD)
        val r = 2.6f + 5f * s
        fill.color = skin.treeLight
        canvas.drawCircle(xAt(u1 + (u2 - u1) * 0.32f, midD), yAt(midD) - r * 0.2f, r, fill)
        fill.color = skin.treeDark
        canvas.drawCircle(xAt(u1 + (u2 - u1) * 0.7f, midD + 0.02f), yAt(midD + 0.02f), r * 0.85f, fill)
    }

    /** 2.5D 楼块：底面四边形 + 两侧立面 + 朝向观察者的近端立面 + 屋顶面。 */
    private fun drawBuilding(
        canvas: Canvas,
        skin: Skin,
        u1: Float,
        u2: Float,
        c1: Float,
        c2: Float,
        heightPx: Float,
        tone: Int,
        k: Int,
        shift: Float,
    ) {
        val d1 = dep(c1, k, shift)
        val d2 = dep(c2, k, shift)
        if (d2 <= d1 || d2 < 0.028f) return
        val xFL = xAt(u1, d1)
        val xFR = xAt(u2, d1)
        val yF = yAt(d1)
        val xNL = xAt(u1, d2)
        val xNR = xAt(u2, d2)
        val yN = yAt(d2)
        val lift = heightPx * scaleAt(d2)
        val liftFar = heightPx * scaleAt(d1)

        // 左侧立面
        facePath.rewind()
        facePath.moveTo(xFL, yF)
        facePath.lineTo(xNL, yN)
        facePath.lineTo(xNL, yN - lift)
        facePath.lineTo(xFL, yF - liftFar)
        facePath.close()
        fill.color = if (tone == 0) skin.bldSideDark else skin.bldSideDarkB
        canvas.drawPath(facePath, fill)

        // 右侧立面
        facePath.rewind()
        facePath.moveTo(xFR, yF)
        facePath.lineTo(xNR, yN)
        facePath.lineTo(xNR, yN - lift)
        facePath.lineTo(xFR, yF - liftFar)
        facePath.close()
        fill.color = if (tone == 0) skin.bldSide else skin.bldSideB
        canvas.drawPath(facePath, fill)

        // 近端立面
        facePath.rewind()
        facePath.moveTo(xNL, yN)
        facePath.lineTo(xNR, yN)
        facePath.lineTo(xNR, yN - lift)
        facePath.lineTo(xNL, yN - lift)
        facePath.close()
        fill.color = if (tone == 0) skin.bldFront else skin.bldFrontB
        canvas.drawPath(facePath, fill)

        // 屋顶
        facePath.rewind()
        facePath.moveTo(xFL, yF - liftFar)
        facePath.lineTo(xFR, yF - liftFar)
        facePath.lineTo(xNR, yN - lift)
        facePath.lineTo(xNL, yN - lift)
        facePath.close()
        fill.color = if (tone == 0) skin.bldTop else skin.bldTopB
        canvas.drawPath(facePath, fill)
    }

    private fun drawRoadsideTrees(canvas: Canvas, skin: Skin, k: Int, shift: Float) {
        for (c in TREE_DEPTHS) {
            val d = dep(c, k, shift)
            if (d < 0.05f) continue
            val y = yAt(d)
            if (y < ROAD_TOP + 4f) continue
            val s = scaleAt(d)
            val r = 1.8f + 4.6f * s
            val edge = halfAt(y) + 10f + 24f * s
            for (side in -1..1 step 2) {
                val cx = CAR_CX + side * edge
                // 树影
                fill.color = skin.treeShadow
                oval.set(cx - r * 0.95f, y - r * 0.25f, cx + r * 0.95f, y + r * 0.42f)
                canvas.drawOval(oval, fill)
                // 树冠
                fill.color = skin.treeDark
                canvas.drawCircle(cx, y - r * 0.55f, r, fill)
                fill.color = skin.treeLight
                canvas.drawCircle(cx - r * 0.26f, y - r * 0.82f, r * 0.58f, fill)
            }
        }
    }

    // ---------------------------------------------------------------- road

    private fun drawRoad(canvas: Canvas, skin: Skin, lanes: NavLaneLayout, motion: NavRoadMotion) {
        val n = laneCount(lanes)
        // 路肩外阴影（路堤投影）
        line.color = skin.shoulder
        line.strokeWidth = 22f
        canvas.drawPath(edgeLeft, line)
        canvas.drawPath(edgeRight, line)
        // 路面三层渐变
        backdrop.shader = skin.road
        canvas.drawPath(roadPath, backdrop)
        backdrop.shader = null

        // 推荐车道蓝色导引带
        if (lanes.hasProtocolData) {
            for (i in 0 until n) {
                if (i >= lanes.advised.size || !lanes.advised[i]) continue
                buildLaneBand(i, n)
                fill.color = skin.bandFill
                canvas.drawPath(laneBand, fill)
            }
        }
        // 路缘实线（先画柔边再画白芯）
        line.color = skin.edgeSoft
        line.strokeWidth = 9f
        canvas.drawPath(edgeLeft, line)
        canvas.drawPath(edgeRight, line)
        line.color = skin.edge
        line.strokeWidth = 4.2f
        canvas.drawPath(edgeLeft, line)
        canvas.drawPath(edgeRight, line)

        // 分道滚动虚线
        buildDashes(n, motion.phase)
        fill.color = skin.dash
        canvas.drawPath(dashes, fill)

        // 地面导向箭头
        if (lanes.hasProtocolData) {
            for (i in 0 until n) {
                val icon = if (i < lanes.icons.size) lanes.icons[i] else -1
                val mask = F510sAmapNavVectorLogic.resolveLaneArrowMask(icon)
                if (!mask.straight && !mask.left && !mask.right && !mask.uTurnLeft && !mask.uTurnRight) continue
                val cx = laneCenter(i, n, 300f)
                val hot = i < lanes.advised.size && lanes.advised[i]
                drawLaneArrow(canvas, mask, cx, ARROW_TOP, ARROW_HEIGHT, if (hot) skin.arrowHot else skin.arrowDim)
            }
        }
    }

    private fun laneCount(lanes: NavLaneLayout): Int {
        if (!lanes.hasProtocolData) return DEFAULT_LANE_COUNT
        return lanes.roadCount.coerceIn(1, MAX_LANE_COUNT)
    }

    private fun buildDashes(n: Int, phase: Float) {
        dashes.rewind()
        if (n < 2) return
        val cycles = 7
        for (k in -1 until cycles) {
            val u0 = (k + phase) / cycles
            val u1 = (k + phase + 0.44f) / cycles
            if (u1 <= 0f || u0 >= 1f) continue
            val t0 = u0.coerceIn(0f, 1f)
            val t1 = u1.coerceIn(0f, 1f)
            val y0 = roadY(t0)
            val y1 = roadY(t1)
            val hw0 = 1.0f + 4.0f * t0
            val hw1 = 1.0f + 4.0f * t1
            for (i in 1 until n) {
                val xa = laneX(i, n, y0)
                val xb = laneX(i, n, y1)
                dashes.moveTo(xa - hw0, y0)
                dashes.lineTo(xa + hw0, y0)
                dashes.lineTo(xb + hw1, y1)
                dashes.lineTo(xb - hw1, y1)
                dashes.close()
            }
        }
    }

    private fun buildLaneBand(i: Int, n: Int) {
        laneBand.rewind()
        val y0 = ROAD_TOP + 1f
        val y1 = ROAD_BOTTOM
        laneBand.moveTo(laneX(i, n, y0), y0)
        laneBand.lineTo(laneX(i + 1, n, y0), y0)
        laneBand.lineTo(laneX(i + 1, n, y1), y1)
        laneBand.lineTo(laneX(i, n, y1), y1)
        laneBand.close()
    }

    /** 单枚地面导向箭头（按透视画在路面上，形态来自高德 0..25 车道图标掩码）。 */
    private fun drawLaneArrow(canvas: Canvas, mask: LaneArrowMask, cx: Float, top: Float, h: Float, color: Int) {
        val w = h * 0.64f
        val straight = mask.straight
        val left = mask.left || mask.uTurnLeft
        val right = mask.right || mask.uTurnRight
        if (!straight && !left && !right) return
        val stemX = when {
            straight && left && !right -> cx + w * 0.22f
            straight && right && !left -> cx - w * 0.22f
            else -> cx
        }
        line.color = color
        line.strokeWidth = w * 0.24f
        val bottom = top + h
        val stemTop = if (straight) top + h * 0.24f else top + h * 0.56f
        canvas.drawLine(stemX, bottom, stemX, stemTop, line)
        if (straight) {
            arrowHead(canvas, stemX, top + h * 0.12f, 0f, w * 0.84f, h * 0.30f, color)
        }
        if (left) {
            val branchY = top + h * (if (straight) 0.62f else 0.56f)
            glyphPath.rewind()
            glyphPath.moveTo(stemX, branchY + h * 0.02f)
            glyphPath.quadTo(stemX, top + h * 0.32f, cx - w * 0.42f, top + h * 0.30f)
            line.color = color
            canvas.drawPath(glyphPath, line)
            arrowHead(canvas, cx - w * 0.62f, top + h * 0.295f, -90f, w * 0.82f, h * 0.30f, color)
        }
        if (right) {
            val branchY = top + h * (if (straight) 0.62f else 0.56f)
            glyphPath.rewind()
            glyphPath.moveTo(stemX, branchY + h * 0.02f)
            glyphPath.quadTo(stemX, top + h * 0.32f, cx + w * 0.42f, top + h * 0.30f)
            line.color = color
            canvas.drawPath(glyphPath, line)
            arrowHead(canvas, cx + w * 0.62f, top + h * 0.295f, 90f, w * 0.82f, h * 0.30f, color)
        }
    }

    private fun arrowHead(canvas: Canvas, x: Float, y: Float, angleDeg: Float, w: Float, h: Float, color: Int) {
        val s = canvas.save()
        try {
            canvas.translate(x, y)
            canvas.rotate(angleDeg)
            glyphPath.rewind()
            glyphPath.moveTo(0f, -h * 0.62f)
            glyphPath.lineTo(w * 0.5f, h * 0.42f)
            glyphPath.lineTo(-w * 0.5f, h * 0.42f)
            glyphPath.close()
            fill.color = color
            canvas.drawPath(glyphPath, fill)
        } finally {
            canvas.restoreToCount(s)
        }
    }

    // ---------------------------------------------------------------- ego car

    private fun drawEgo(canvas: Canvas, skin: Skin) {
        // 车底接触投影
        fill.shader = skin.carShadow
        val ground = carGround
        oval.set(CAR_CX - 118f, ground - 26f, CAR_CX + 118f, ground + 16f)
        canvas.drawOval(oval, fill)
        fill.shader = null
        assets.drawCar(canvas, CAR_CX, ground, carW, carH)
        // 车尾刹车灯柔光
        fill.shader = skin.tailGlow
        canvas.drawCircle(CAR_CX, ground - carH * 0.30f, 46f, fill)
        fill.shader = null
    }

    // ---------------------------------------------------------------- HUD

    /** Liquid Glass 卡片底：柔和投影 + 半透明底 + 发丝描边。 */
    private fun glass(canvas: Canvas, skin: Skin, l: Float, t: Float, r: Float, b: Float, radius: Float) {
        fill.color = skin.shadow
        rect.set(l, t + 5f, r, b + 7f)
        canvas.drawRoundRect(rect, radius, radius, fill)
        fill.color = skin.cardFill
        rect.set(l, t, r, b)
        canvas.drawRoundRect(rect, radius, radius, fill)
        line.color = skin.cardStroke
        line.strokeWidth = 1.2f
        canvas.drawRoundRect(rect, radius, radius, line)
    }

    private fun drawNavigationHud(
        canvas: Canvas,
        skin: Skin,
        snap: ClusterNavSnapshot,
        visual: NavVisualGuidance,
    ) {
        val guide = snap.guide ?: return
        val x0 = CARD_LEFT
        val y0 = CARD_TOP
        val cw = CARD_WIDTH
        val ch = CARD_HEIGHT
        glass(canvas, skin, x0, y0, x0 + cw, y0 + ch, CARD_RADIUS)

        // 蓝色圆形转向标（未知转向不伪造方向，画中性双点）
        val ix = x0 + 56f
        val iy = y0 + ch / 2f
        fill.color = skin.accent
        canvas.drawCircle(ix, iy, 36f, fill)
        fill.color = skin.accentSoft
        oval.set(ix - 33f, iy - 36f, ix + 33f, iy + 30f)
        canvas.drawOval(oval, fill)
        val glyph = visual.glyph
        if (glyph != null) {
            assets.drawTurn(canvas, glyph, ix, iy, 46f, skin.onAccent, withAlpha(skin.onAccent, 0.5f))
        } else {
            fill.color = skin.onAccent
            rect.set(ix - 13f, iy - 4f, ix - 4f, iy + 4f)
            canvas.drawRoundRect(rect, 4f, 4f, fill)
            rect.set(ix + 4f, iy - 4f, ix + 13f, iy + 4f)
            canvas.drawRoundRect(rect, 4f, 4f, fill)
        }

        // 限速红圈（仅当高德下发有效限速且主题未关闭）
        val limit = if (showLimit) guide.limitedSpeed else -1
        if (limit > 0) {
            val lx = x0 + cw - 52f
            val ly = y0 + ch / 2f
            fill.color = skin.limitBg
            canvas.drawCircle(lx, ly, 28f, fill)
            line.color = skin.limitRing
            line.strokeWidth = 5.5f
            canvas.drawCircle(lx, ly, 24f, line)
            val digits = limit.coerceAtMost(999).toString()
            canvas.drawText(
                digits, lx, ly + 8f,
                style.text(if (digits.length >= 3) 19f else 22f, skin.limitText, bold = true, align = Paint.Align.CENTER, tabular = true),
            )
        }

        // 距离大数字 + 单位
        val textLeft = x0 + 108f
        val (num, unit) = F510sAmapNavVectorLogic.formatDistance(guide.segRemainDis)
        val dPaint = style.distanceText(40f)
        dPaint.color = skin.cardText
        val baseline = y0 + 52f
        canvas.drawText(num, textLeft, baseline, dPaint)
        val numWidth = dPaint.measureText(num)
        if (unit.isNotEmpty()) {
            canvas.drawText(unit, textLeft + numWidth + 6f, baseline - 2f, style.text(19f, skin.cardSub, bold = true))
        }

        // 路名
        val roadName = guide.nextRoadName.ifBlank { guide.curRoadName }
        if (roadName.isNotBlank()) {
            val maxW = cw - 108f - if (limit > 0) 92f else 24f
            canvas.drawText(style.fit(roadName, maxW), textLeft, y0 + 82f, style.text(21f, skin.cardSub, bold = true))
        }
    }

    // ---------------------------------------------------------------- floating pills

    private fun drawFloatingPills(
        canvas: Canvas,
        skin: Skin,
        snap: ClusterNavSnapshot,
        hasLight: Boolean,
        nowMs: Long,
        fallbackLightCount: Int = 0,
    ) {
        val safety = snap.safetyAlert?.takeIf { it.isValidAt(nowMs) }
        val camera = if (showCamera && safety == null) snap.camera?.takeIf { it.isValidAt(nowMs) } else null
        val showEvent = safety != null || camera != null
        val eventW = if (showEvent) measureEventPill(skin, safety, camera) else 0f
        if (!hasLight && fallbackLightCount > 0) {
            // 导航态无法唯一裁决本向主灯时，降级并排展示全部有效方向灯（带箭头），空间紧张时事件胶囊自动折到下一行。
            val layout = CruiseSignalLayout.FULL_BLEED
            val itemGap = 8f
            val multiW = fallbackLightCount * layout.width + (fallbackLightCount - 1) * itemGap
            val cy = PILL_TOP + layout.height / 2f
            val inlineEvent = eventW > 0f && multiW + 10f + eventW <= 560f
            val rowW = if (inlineEvent) multiW + 10f + eventW else multiW
            var x = W / 2f - rowW / 2f
            for (i in 0 until fallbackLightCount) {
                assets.drawCruiseSignal(canvas, cruiseLights[i], x + layout.width / 2f, cy, layout)
                x += layout.width + itemGap
            }
            if (eventW > 0f) {
                if (inlineEvent) {
                    drawEventPill(canvas, skin, safety, camera, x - itemGap + 10f, PILL_TOP, PILL_HEIGHT, eventW)
                } else {
                    drawEventPill(canvas, skin, safety, camera, W / 2f - eventW / 2f, PILL_TOP + PILL_HEIGHT + 8f, PILL_HEIGHT, eventW)
                }
            }
            return
        }
        val lightW = if (hasLight) measureLightPill(skin) else 0f
        if (lightW <= 0f && eventW <= 0f) return
        val gap = if (lightW > 0f && eventW > 0f) 10f else 0f
        var x = W / 2f - (lightW + eventW + gap) / 2f
        if (lightW > 0f) {
            drawLightPill(canvas, skin, x, PILL_TOP, PILL_HEIGHT, lightW)
            x += lightW + gap
        }
        if (eventW > 0f) {
            drawEventPill(canvas, skin, safety, camera, x, PILL_TOP, PILL_HEIGHT, eventW)
        }
    }

    private fun lightText(light: NavDisplayLight): String = when (light.phase) {
        NavSignalPhase.RED, NavSignalPhase.GREEN -> if (light.isUntimedGreen) "绿灯" else "${light.remainingSec}s"
        NavSignalPhase.YELLOW -> "黄灯"
        NavSignalPhase.NONE -> ""
    }

    private fun lightTextColor(skin: Skin, phase: NavSignalPhase): Int = when (phase) {
        NavSignalPhase.RED -> skin.signalRedText
        NavSignalPhase.YELLOW -> skin.signalYellowText
        NavSignalPhase.GREEN -> skin.signalGreenText
        NavSignalPhase.NONE -> skin.cardSub
    }

    private fun measureLightPill(skin: Skin): Float {
        val text = lightText(displayLight)
        if (text.isEmpty() && displayLight.phase == NavSignalPhase.NONE) return 0f
        var w = 20f + 3 * 12f + 2 * 6f + 10f
        w += style.text(19f, skin.cardText, bold = true, tabular = true).measureText(text)
        if (displayLight.showDirection && displayLight.dir in 1..4) w += 26f
        return w + 16f
    }

    private fun drawLightPill(canvas: Canvas, skin: Skin, x: Float, y: Float, h: Float, w: Float) {
        glass(canvas, skin, x, y, x + w, y + h, h / 2f)
        val cy = y + h / 2f
        val active = when (displayLight.phase) {
            NavSignalPhase.RED -> 0
            NavSignalPhase.YELLOW -> 1
            NavSignalPhase.GREEN -> 2
            NavSignalPhase.NONE -> -1
        }
        val colors = intArrayOf(skin.signalRed, skin.signalYellow, skin.signalGreen)
        var dotX = x + 20f
        for (i in 0..2) {
            if (i == active) {
                fill.color = withAlpha(colors[i], 0.24f)
                canvas.drawCircle(dotX, cy, 11f, fill)
                fill.color = colors[i]
                canvas.drawCircle(dotX, cy, 6.4f, fill)
            } else {
                fill.color = skin.dotOff
                canvas.drawCircle(dotX, cy, 5.4f, fill)
            }
            dotX += 18f
        }
        val text = lightText(displayLight)
        val tx = x + 20f + 3 * 12f + 2 * 6f + 4f
        val tp = style.text(19f, lightTextColor(skin, displayLight.phase), bold = true, tabular = true)
        canvas.drawText(text, tx, cy + 6.8f, tp)
        if (displayLight.showDirection && displayLight.dir in 1..4) {
            val ax = tx + tp.measureText(text) + 12f
            assets.drawDirectionArrow(canvas, displayLight.dir, ax, cy, 19f, skin.cardSub)
        }
    }

    private fun eventText(camera: NavCameraAlertData?, safety: NavSafetyAlertData?): String {
        if (camera != null) {
            val progress = camera.averageSpeed > 0 && camera.isIntervalSpeedCamera()
            if (progress) {
                val label = F510sAmapNavVectorLogic.formatIntervalProgressText(camera)
                if (label.isNotEmpty()) return label
            }
            val distance = F510sAmapNavVectorLogic.cameraDisplayDistance(camera)
            val label = F510sAmapNavVectorLogic.resolveCameraFullLabel(camera)
            if (distance > 0) {
                val (v, u) = F510sAmapNavVectorLogic.formatDistance(distance)
                return "$v$u · $label"
            }
            return label
        }
        if (safety != null) {
            val label = F510sAmapNavVectorLogic.resolveSafetyLabel(safety.facilityType)
            if (safety.distanceMeters > 0) {
                val (v, u) = F510sAmapNavVectorLogic.formatDistance(safety.distanceMeters)
                return "$v$u · $label"
            }
            return label
        }
        return ""
    }

    private fun measureEventPill(skin: Skin, safety: NavSafetyAlertData?, camera: NavCameraAlertData?): Float {
        val text = eventText(camera, safety)
        if (text.isEmpty()) return 0f
        val tw = style.text(17f, skin.cardText, bold = true).measureText(text)
        return 14f + 20f + 8f + tw + 16f
    }

    private fun drawEventPill(
        canvas: Canvas,
        skin: Skin,
        safety: NavSafetyAlertData?,
        camera: NavCameraAlertData?,
        x: Float,
        y: Float,
        h: Float,
        w: Float,
    ) {
        val text = eventText(camera, safety)
        if (text.isEmpty()) return
        glass(canvas, skin, x, y, x + w, y + h, h / 2f)
        val cy = y + h / 2f
        val ix = x + 24f
        if (camera != null) {
            assets.drawCameraIcon(canvas, resolveCameraKind(camera), ix, cy, 20f, skin.amber)
        } else if (safety != null) {
            assets.drawSafetyIcon(canvas, safety.facilityType, ix, cy, 20f, skin.amber)
        }
        canvas.drawText(text, x + 42f, cy + 6f, style.text(17f, skin.cardText, bold = true))
    }

    private fun drawFooterBar(canvas: Canvas, skin: Skin, snap: ClusterNavSnapshot) {
        val guide = snap.guide ?: return
        val sb = StringBuilder()
        val time = F510sAmapNavVectorLogic.formatRemainTime(guide.routeRemainTime)
        if (time != "--") sb.append(time)
        if (guide.routeRemainDis > 0) {
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append(F510sAmapNavVectorLogic.formatDistanceCompact(guide.routeRemainDis))
        }
        if (guide.etaText.isNotBlank()) {
            if (sb.isNotEmpty()) sb.append(" · ")
            // 实车 etaText 形如「预计11:27到达」，避免重复拼接「到达」
            val clean = guide.etaText.trim().removePrefix("预计").let { if (it.endsWith("到达")) it else "$it 到达" }
            sb.append(clean)
        }
        if (sb.isEmpty()) return
        val label = sb.toString()
        val tp = style.text(17f, skin.cardText, bold = true, tabular = true)
        val tw = tp.measureText(label)
        val w = tw + 44f
        val h = 34f
        val l = W / 2f - w / 2f
        val t = FOOTER_TOP
        glass(canvas, skin, l, t, l + w, t + h, h / 2f)
        canvas.drawText(label, W / 2f, t + h / 2f + 6.2f, style.text(17f, skin.cardText, bold = true, align = Paint.Align.CENTER, tabular = true))
    }

    // nav.card 的 332×280 卡片等比裁切后仅保留中央约 569px。四灯独占一行，不挤占下方的电子眼。
    private fun drawCruiseLights(canvas: Canvas, count: Int) {
        val layout = CruiseSignalLayout.FULL_BLEED
        val cy = CRUISE_LIGHT_TOP + layout.height / 2f
        val start = (W - count * CRUISE_LIGHT_STEP) / 2f
        for (i in 0 until count) {
            val cx = start + (i + 0.5f) * CRUISE_LIGHT_STEP
            assets.drawCruiseSignal(canvas, cruiseLights[i], cx, cy, layout)
        }
    }

    private fun drawCruiseHud(canvas: Canvas, skin: Skin, snap: ClusterNavSnapshot) {
        val name = snap.guide?.curRoadName?.takeIf { it.isNotBlank() } ?: return
        val label = name
        val tp = style.text(17f, skin.cardText, bold = true)
        val measured = tp.measureText(label)
        val text = if (measured > 420f) style.fit(label, 420f) else label
        val tw = tp.measureText(text)
        val w = tw + 52f
        val h = 38f
        val l = W / 2f - w / 2f
        val t = 16f
        glass(canvas, skin, l, t, l + w, t + h, h / 2f)
        // 左侧蓝色导航定位点
        fill.color = skin.accent
        canvas.drawCircle(l + 22f, t + h / 2f, 5f, fill)
        canvas.drawText(text, l + 34f, t + h / 2f + 6.2f, style.text(17f, skin.cardText, bold = true))
    }

    // ---------------------------------------------------------------- skin

    /** 昼夜两套固定配色（Apple Maps 浅色 / 深色 + Liquid Glass）；Shader 只建一次。 */
    private inner class Skin(val day: Boolean) {
        val sky = LinearGradient(
            0f, 0f, 0f, HORIZON,
            intArrayOf(
                if (day) 0xFF8FC1EA.toInt() else 0xFF070F1C.toInt(),
                if (day) 0xFFCBE5F7.toInt() else 0xFF13263B.toInt(),
                if (day) 0xFFF7F1E6.toInt() else 0xFF22364C.toInt(),
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        val sun = RadialGradient(
            W * 0.52f, HORIZON - 4f, 480f,
            intArrayOf(
                if (day) 0xCCFFF4DE.toInt() else 0x26386C9E,
                if (day) 0x40FFF4DE.toInt() else 0x101E4A78,
                0x00FFF4DE,
            ),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP,
        )
        val cloudShader = RadialGradient(
            0f, 0f, 84f,
            intArrayOf(0xFFFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        val hillFar = LinearGradient(
            0f, 124f, 0f, HORIZON,
            if (day) 0xFFD9E6F2.toInt() else 0xFF17293D.toInt(),
            if (day) 0xFFC4D9E9.toInt() else 0xFF122234.toInt(),
            Shader.TileMode.CLAMP,
        )
        val hillMid = LinearGradient(
            0f, 144f, 0f, HORIZON,
            if (day) 0xFFC6DAE7.toInt() else 0xFF122235.toInt(),
            if (day) 0xFFB0CBD9.toInt() else 0xFF0E1C2C.toInt(),
            Shader.TileMode.CLAMP,
        )
        val hillNear = LinearGradient(
            0f, 172f, 0f, HORIZON + 6f,
            if (day) 0xFFB4D0D2.toInt() else 0xFF0E1D24.toInt(),
            if (day) 0xFFA2C6BE.toInt() else 0xFF0B1820.toInt(),
            Shader.TileMode.CLAMP,
        )
        val haze = LinearGradient(
            0f, HORIZON - 46f, 0f, HORIZON + 30f,
            intArrayOf(
                0x00FFFFFF,
                if (day) 0xA6FFFBF2.toInt() else 0x224A7FAE,
                if (day) 0x7AFFFFFF.toInt() else 0x0A000000,
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        // 地底：Apple Maps 暖白 / 浅灰绿
        val ground = LinearGradient(
            0f, HORIZON + 2f, 0f, H,
            if (day) 0xFFF1F4EC.toInt() else 0xFF0E1A22.toInt(),
            if (day) 0xFFE2ECDA.toInt() else 0xFF0A141B.toInt(),
            Shader.TileMode.CLAMP,
        )
        val street = if (day) 0xFFFEFEFC.toInt() else 0xFF263746.toInt()
        val streetCasing = if (day) 0xFFD5DDD6.toInt() else 0xFF0D1821.toInt()
        val park = if (day) 0xFFC9E6BA.toInt() else 0xFF123020.toInt()
        val bldTop = if (day) 0xFFF8F7F3.toInt() else 0xFF2A3946.toInt()
        val bldTopB = if (day) 0xFFEFEEE8.toInt() else 0xFF23323F.toInt()
        val bldFront = if (day) 0xFFDAD7CF.toInt() else 0xFF182530.toInt()
        val bldFrontB = if (day) 0xFFD0CCC3.toInt() else 0xFF141F29.toInt()
        val bldSide = if (day) 0xFFE2DFD8.toInt() else 0xFF1E2B36.toInt()
        val bldSideB = if (day) 0xFFD8D4CC.toInt() else 0xFF192530.toInt()
        val bldSideDark = if (day) 0xFFC9C5BB.toInt() else 0xFF101A23.toInt()
        val bldSideDarkB = if (day) 0xFFC0BCB2.toInt() else 0xFF0D161E.toInt()
        val treeShadow = if (day) 0x2620472B else 0x66000000
        val treeLight = if (day) 0xFF9ED194.toInt() else 0xFF1F4433.toInt()
        val treeDark = if (day) 0xFF74B57C.toInt() else 0xFF163326.toInt()
        val road = LinearGradient(
            0f, ROAD_TOP, 0f, H,
            intArrayOf(
                if (day) 0xFFCBD7E3.toInt() else 0xFF2A3D51.toInt(),
                if (day) 0xFFA3B5C7.toInt() else 0xFF172838.toInt(),
                if (day) 0xFF7C92A9.toInt() else 0xFF0C1723.toInt(),
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        val carShadow = RadialGradient(
            CAR_CX, carGround + 2f, 132f,
            intArrayOf((if (day) 0x66000000 else 0x99000000).toInt(), if (day) 0x26000000 else 0x55000000, 0x00000000),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        val tailGlow = RadialGradient(
            CAR_CX, carGround - carH * 0.30f, 46f,
            intArrayOf(0x4DFF3B30, 0x14FF3B30, 0x00FF3B30),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        val shoulder = if (day) 0x261A3552 else 0x52000000
        val edgeSoft = if (day) 0x99FFFFFF.toInt() else 0x3392B4CE
        val edge = if (day) 0xFFFBFDFF.toInt() else 0xFFD9E5F0.toInt()
        val dash = if (day) 0xE6FFFFFF.toInt() else 0xCCD5E1EC.toInt()
        val bandFill = if (day) 0x3D3D9BFF else 0x3D3D9BFF
        val arrowDim = if (day) 0xB8FFFFFF.toInt() else 0x8CC8D8E6.toInt()
        val arrowHot = 0xFFFFFFFF.toInt()
        val shadow = if (day) 0x26000000 else 0x66000000
        val cardFill = if (day) 0xEBFFFFFF.toInt() else 0xD91C1C1E.toInt()
        val cardStroke = if (day) 0x1F000000 else 0x33FFFFFF
        val cardText = if (day) 0xFF1D1D1F.toInt() else 0xFFF5F5F7.toInt()
        val cardSub = if (day) 0xFF6E6E73.toInt() else 0xFFA1A1A6.toInt()
        val accent = 0xFF0A84FF.toInt()
        val accentSoft = if (day) 0x33FFFFFF else 0x1FFFFFFF
        val onAccent = 0xFFFFFFFF.toInt()
        val limitBg = 0xFFFFFFFF.toInt()
        val limitRing = if (day) 0xFFE5383B.toInt() else 0xFFFF453A.toInt()
        val limitText = 0xFF1D1D1F.toInt()
        val amber = if (day) 0xFFC25E00.toInt() else 0xFFFF9F0A.toInt()
        val dotOff = if (day) 0x261D1D1F else 0x3DFFFFFF
        val signalRed = if (day) 0xFFFF3B30.toInt() else 0xFFFF453A.toInt()
        val signalYellow = if (day) 0xFFFFCC00.toInt() else 0xFFFFD60A.toInt()
        val signalGreen = if (day) 0xFF34C759.toInt() else 0xFF30D158.toInt()
        val signalRedText = if (day) 0xFFD70015.toInt() else 0xFFFF6961.toInt()
        val signalYellowText = if (day) 0xFF9A6700.toInt() else 0xFFFFD60A.toInt()
        val signalGreenText = if (day) 0xFF1E8E3E.toInt() else 0xFF30D158.toInt()
    }

    companion object {
        const val W = 1280f
        const val H = 480f
        const val HORIZON = 186f
        const val KY_MAP = 194f
        const val ROAD_TOP = 200f
        const val ROAD_BOTTOM = 480f
        const val ROAD_HALF_TOP = 16f
        const val ROAD_HALF_BOTTOM = 560f
        const val CAR_CX = 640f

        /** 双后轮接地点；车模缩至 92×98，画面更克制。 */
        const val CAR_GROUND = 428f
        const val CAR_W = 92f
        const val CAR_H = 98f
        const val ARROW_TOP = 244f
        const val ARROW_HEIGHT = 70f
        const val MAX_LANE_COUNT = 6
        const val DEFAULT_LANE_COUNT = 3

        // 顶部 Liquid Glass 导航卡：居中 x∈[340, 940]，避开两侧 topSafety 卡片（x<220 / x>1060）。
        const val CARD_LEFT = 340f
        const val CARD_TOP = 14f
        const val CARD_WIDTH = 600f
        const val CARD_HEIGHT = 92f
        const val CARD_RADIUS = 28f

        // 卡片下方浮动胶囊行；底部行程胶囊。
        private const val CRUISE_LIGHT_TOP = 65f
        private const val CRUISE_LIGHT_STEP = 112f
        const val PILL_TOP = 118f
        const val PILL_HEIGHT = 42f
        const val FOOTER_TOP = 434f

        /** 行道树在单个周期内的深度模板（与 4 周期循环共用）。 */
        private val TREE_DEPTHS = floatArrayOf(0.062f, 0.120f, 0.168f, 0.228f)

        fun halfAt(y: Float): Float {
            val t = ((y - ROAD_TOP) / (ROAD_BOTTOM - ROAD_TOP)).coerceIn(0f, 1f)
            return ROAD_HALF_TOP + (ROAD_HALF_BOTTOM - ROAD_HALF_TOP) * t * t
        }

        fun roadY(t: Float): Float {
            val u = t.coerceIn(0f, 1f)
            return ROAD_TOP + (ROAD_BOTTOM - ROAD_TOP) * (0.30f * u + 0.70f * u * u)
        }

        /** 车道边界（0..n）；i=0 为左路缘，i=n 为右路缘。 */
        fun laneX(boundary: Int, n: Int, y: Float): Float =
            CAR_CX + (2f * boundary / n - 1f) * halfAt(y)

        /** 车道中心（0..n-1）。 */
        fun laneCenter(i: Int, n: Int, y: Float): Float =
            CAR_CX + ((2f * i + 1f) / n - 1f) * halfAt(y)

        private fun buildRoadPath(): Path {
            val path = Path()
            path.moveTo(CAR_CX - halfAt(ROAD_TOP), ROAD_TOP)
            var y = ROAD_TOP
            while (y <= ROAD_BOTTOM) {
                path.lineTo(CAR_CX + halfAt(y), y)
                y += 16f
            }
            y = ROAD_BOTTOM
            while (y >= ROAD_TOP) {
                path.lineTo(CAR_CX - halfAt(y), y)
                y -= 16f
            }
            path.close()
            return path
        }

        private fun buildEdge(side: Float): Path {
            val path = Path()
            path.moveTo(CAR_CX + side * halfAt(ROAD_TOP), ROAD_TOP)
            var y = ROAD_TOP
            while (y <= ROAD_BOTTOM) {
                path.lineTo(CAR_CX + side * halfAt(y), y)
                y += 16f
            }
            return path
        }
    }
}
