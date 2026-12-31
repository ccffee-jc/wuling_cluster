package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/**
 * 宝骏云海 F410S 紧凑 3 节点混动能量流图（发动机 — 车轮 — 动力电池），
 * 视觉语言对齐「官方右翼能源与续航」：无外框底板、细长发光轨道（同 energyBar）、简约图标 + 标签。
 * 供独立可拖拽组件 [ClusterComponent.ENERGY_FLOW] 渲染复用。
 */
internal object F410sEnergyFlowArtwork {
    const val DEFAULT_WIDTH = 296f
    const val DEFAULT_HEIGHT = 30f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val trackRect = RectF()
    private val iconRect = RectF()
    private val bypassPath = Path()

    fun draw(
        canvas: Canvas,
        left: Float,
        top: Float,
        isDay: Boolean,
        subColor: Int,
        elapsedMs: Long,
        frozen: Boolean,
        width: Float = DEFAULT_WIDTH,
        inkColor: Int = if (isDay) 0xFF0F172A.toInt() else 0xFFF2F6FA.toInt(),
        emptyColor: Int = if (isDay) 0x1F0F172A else 0x26FFFFFF,
        nativeFlowCode: Int? = null,
    ) {
        val w = width.coerceAtLeast(220f)
        val right = left + w
        val bottom = top + DEFAULT_HEIGHT
        val midY = (top + bottom) * 0.5f

        // 使用原车 10011 零 Hook 解码的 pkt10[0x3D]（energyFlowCode）
        val raw = nativeFlowCode ?: -1
        val engOn = raw in setOf(6, 7, 8, 9, 11, 13)

        val engToWheel = raw in setOf(7, 8, 9, 13)
        val clutchEngaged = engToWheel
        val batToWheel = raw in setOf(1, 2, 5, 8, 12, 13)
        val wheelToBat = raw in setOf(3, 4, 10, 11)
        val engToBat = raw == 6 || raw == 9

        // 对齐官方右翼能源条色系（EV 青绿 / 回收极光蓝 / 燃油与发电琥珀橙）
        val evColor = if (isDay) 0xFF0EA57D.toInt() else 0xFF34D399.toInt()
        val regenColor = if (isDay) 0xFF0284C7.toInt() else 0xFF38BDF8.toInt()
        val engColor = if (isDay) 0xFFEA580C.toInt() else 0xFFFB923C.toInt()
        val genColor = if (isDay) 0xFFD97706.toInt() else 0xFFFBBF24.toInt()

        val labelSize = if (w >= 480f) 14f else 12f
        val iconGap = if (w >= 480f) 24f else 20f
        textPaint.textSize = labelSize

        val engLabel = "发动机"
        val whlLabel = "车轮"
        val batLabel = "电池"
        val engTextW = textPaint.measureText(engLabel)
        val whlTextW = textPaint.measureText(whlLabel)
        val batTextW = textPaint.measureText(batLabel)
        val engNodeW = iconGap + engTextW
        val whlNodeW = iconGap + whlTextW
        val batNodeW = iconGap + batTextW

        val padX = if (w >= 520f) 8f else 4f
        val centerX = (left + right) * 0.5f
        val engLeft = left + padX
        val engRight = engLeft + engNodeW
        val whlLeft = centerX - whlNodeW * 0.5f
        val whlRight = centerX + whlNodeW * 0.5f
        val batRight = right - padX
        val batLeft = batRight - batNodeW

        val engActive = if (engOn) engColor else null
        val whlActive = when {
            engToWheel || batToWheel -> evColor
            wheelToBat -> regenColor
            else -> null
        }
        val batActive = when {
            batToWheel -> evColor
            wheelToBat -> regenColor
            engToBat -> genColor
            else -> null
        }

        // 简约标签 + 与官方右翼一致的小图标（无厚重矩形框）
        fun drawLabel(x: Float, text: String, activeColor: Int?) {
            textPaint.color = if (activeColor != null) inkColor else subColor
            textPaint.typeface = if (activeColor != null) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            canvas.drawText(text, x, midY + labelSize * 0.36f, textPaint)
        }

        // 发动机图标（简约双层活塞/机舱轮廓）
        val engCol = engActive ?: subColor
        strokePaint.color = engCol
        strokePaint.strokeWidth = 1.5f
        iconRect.set(engLeft, midY - 4.5f, engLeft + 14f, midY + 5.5f)
        canvas.drawRoundRect(iconRect, 2f, 2f, strokePaint)
        canvas.drawLine(engLeft + 3f, midY - 7f, engLeft + 11f, midY - 7f, strokePaint)
        canvas.drawLine(engLeft + 7f, midY - 7f, engLeft + 7f, midY - 4.5f, strokePaint)
        if (engActive != null) {
            fillPaint.color = L31AuroraWingPalette.withAlpha(engActive, if (isDay) 0.18f else 0.28f)
            canvas.drawRoundRect(iconRect, 2f, 2f, fillPaint)
        }
        drawLabel(engLeft + iconGap, engLabel, engActive)

        // 车轮图标（同心双圆）
        val whlCol = whlActive ?: subColor
        val whlCx = whlLeft + 7.5f
        strokePaint.color = whlCol
        strokePaint.strokeWidth = 1.6f
        canvas.drawCircle(whlCx, midY, 6.2f, strokePaint)
        fillPaint.color = whlCol
        canvas.drawCircle(whlCx, midY, 2.2f, fillPaint)
        drawLabel(whlLeft + iconGap, whlLabel, whlActive)

        // 电池图标（直接对齐 drawEnergyAreaLocked 电池外形）
        val batCol = batActive ?: subColor
        strokePaint.color = batCol
        strokePaint.strokeWidth = 1.5f
        iconRect.set(batLeft, midY - 5f, batLeft + 14f, midY + 5f)
        canvas.drawRoundRect(iconRect, 2f, 2f, strokePaint)
        fillPaint.color = batCol
        trackRect.set(batLeft + 15f, midY - 2.3f, batLeft + 17f, midY + 2.3f)
        canvas.drawRoundRect(trackRect, 0.8f, 0.8f, fillPaint)
        iconRect.set(batLeft + 2.4f, midY - 2.6f, batLeft + 11.6f, midY + 2.6f)
        fillPaint.color = if (batActive != null) batActive else L31AuroraWingPalette.withAlpha(subColor, 0.45f)
        canvas.drawRoundRect(iconRect, 0.9f, 0.9f, fillPaint)
        drawLabel(batLeft + iconGap, batLabel, batActive)

        // 细长发光能量轨道（对齐 L31AuroraWingRenderer.energyBar）
        fun drawFlowRail(
            xStart: Float,
            xEnd: Float,
            dirRight: Boolean,
            activeColor: Int?,
            drawIdleTicks: Boolean = true,
        ) {
            val span = xEnd - xStart
            if (span < 12f) return
            val h = 5f
            val r = h * 0.5f
            val yTop = midY - r
            val yBot = midY + r

            // 底轨 + 顶部细微高光（同 energyBar）
            trackRect.set(xStart, yTop, xEnd, yBot)
            fillPaint.shader = null
            fillPaint.color = emptyColor
            canvas.drawRoundRect(trackRect, r, r, fillPaint)
            fillPaint.color = L31AuroraWingPalette.withAlpha(subColor, 0.14f)
            canvas.drawRect(xStart + 2f, yTop + 0.8f, xEnd - 2f, yTop + 1.6f, fillPaint)

            if (activeColor == null) {
                if (drawIdleTicks) {
                    // 待机态仅保留极淡方向小刻度，干净克制
                    val ticks = (span / 60f).toInt().coerceIn(1, 3)
                    strokePaint.color = L31AuroraWingPalette.withAlpha(subColor, 0.28f)
                    strokePaint.strokeWidth = 1.2f
                    val dx = if (dirRight) 2.8f else -2.8f
                    for (i in 1..ticks) {
                        val cx = xStart + span * i / (ticks + 1)
                        canvas.drawLine(cx - dx, midY - 3.2f, cx + dx, midY, strokePaint)
                        canvas.drawLine(cx + dx, midY, cx - dx, midY + 3.2f, strokePaint)
                    }
                }
                return
            }

            // 激活态：双脉冲流动光带 + 多箭头波动流（提高频率，突出能量方向与波动感）
            val basePhase = if (frozen) 0.35f else ((elapsedMs % 720L).toFloat() / 720f)

            // 淡色基底满轨
            fillPaint.color = L31AuroraWingPalette.withAlpha(activeColor, if (isDay) 0.20f else 0.24f)
            canvas.drawRoundRect(trackRect, r, r, fillPaint)

            // 双脉冲波纹光带（相位错开 0.5，形成连续涌动感）
            val pulseW = (span * 0.44f).coerceIn(26f, 120f)
            for (waveIdx in 0..1) {
                val p = (basePhase + waveIdx * 0.5f) % 1f
                val headX = if (dirRight) xStart + p * (span + pulseW) else xEnd - p * (span + pulseW)
                val segStart = (if (dirRight) headX - pulseW else headX).coerceIn(xStart, xEnd)
                val segEnd = (if (dirRight) headX else headX + pulseW).coerceIn(xStart, xEnd)
                if (segEnd - segStart > 2f) {
                    val env = kotlin.math.sin(p * kotlin.math.PI).toFloat().coerceIn(0f, 1f)
                    val peakAlpha = (0.35f + 0.55f * env).coerceIn(0f, 0.92f)
                    val gradColors = if (dirRight) {
                        intArrayOf(
                            L31AuroraWingPalette.withAlpha(activeColor, 0.04f),
                            L31AuroraWingPalette.withAlpha(activeColor, peakAlpha),
                        )
                    } else {
                        intArrayOf(
                            L31AuroraWingPalette.withAlpha(activeColor, peakAlpha),
                            L31AuroraWingPalette.withAlpha(activeColor, 0.04f),
                        )
                    }
                    fillPaint.shader = LinearGradient(segStart, midY, segEnd, midY, gradColors, null, Shader.TileMode.CLAMP)
                    trackRect.set(segStart, yTop, segEnd, yBot)
                    canvas.drawRoundRect(trackRect, r, r, fillPaint)
                    fillPaint.shader = null
                }
            }

            // 连续流动的多组箭头波（>>> / <<<）：日间加琥珀深描边衬底，夜间加柔光晕，保证在浅/深底与任意轨色上都高对比度醒目
            val step = if (w >= 480f) 28f else 19f
            val arrowCount = (span / step).toInt().coerceIn(2, 10)
            val dx = if (dirRight) (if (w >= 480f) 4.4f else 4.0f) else (if (w >= 480f) -4.4f else -4.0f)
            val halfH = if (w >= 480f) 5.2f else 4.6f
            val chevronBase = strokePaint.strokeWidth
            val casingW = if (w >= 480f) 3.8f else 3.4f
            val coreW = if (w >= 480f) 2.1f else 1.85f
            val casingColor = if (isDay) 0xFF78350F.toInt() else 0xFFFACC15.toInt()
            val arrowColor = 0xFFFACC15.toInt()
            val arrowColorHi = 0xFFFEF08A.toInt()
            for (i in 0 until arrowCount) {
                val u = (i.toFloat() + basePhase) / arrowCount
                val cx = if (dirRight) xStart + u * span else xEnd - u * span
                val edgeFade = kotlin.math.sin(u * kotlin.math.PI).toFloat().coerceIn(0f, 1f)
                val ripple = 0.5f + 0.5f * kotlin.math.sin(((u * 2f - basePhase) * 2f * kotlin.math.PI)).toFloat()
                val alpha = (edgeFade * (0.55f + 0.45f * ripple)).coerceIn(0f, 1f)
                if (alpha < 0.08f) continue
                // 外层深描边（日间）或柔光晕（夜间）
                strokePaint.strokeWidth = casingW
                strokePaint.color = L31AuroraWingPalette.withAlpha(casingColor, if (isDay) alpha * 0.85f else alpha * 0.35f)
                canvas.drawLine(cx - dx, midY - halfH, cx + dx, midY, strokePaint)
                canvas.drawLine(cx + dx, midY, cx - dx, midY + halfH, strokePaint)
                // 内层高饱和亮黄箭头芯
                strokePaint.strokeWidth = coreW
                strokePaint.color = L31AuroraWingPalette.withAlpha(if (ripple > 0.68f) arrowColorHi else arrowColor, alpha)
                canvas.drawLine(cx - dx, midY - halfH, cx + dx, midY, strokePaint)
                canvas.drawLine(cx + dx, midY, cx - dx, midY + halfH, strokePaint)
            }
            strokePaint.strokeWidth = chevronBase
        }

        // 发动机 — 车轮 轨道与中点双片离合符号（┤├── 结合 / ┤ ├ 断开）
        fun drawEngineClutchRail(xStart: Float, xEnd: Float, engaged: Boolean, engineRunning: Boolean) {
            val span = xEnd - xStart
            if (span < 20f) {
                drawFlowRail(xStart, xEnd, dirRight = true, activeColor = if (engaged) engColor else null)
                return
            }
            val cx = (xStart + xEnd) * 0.5f
            val plateHalfH = if (w >= 480f) 7.2f else 6.0f
            val plateStroke = if (w >= 480f) 2.2f else 1.9f
            val railH = 4f
            val railR = railH * 0.5f

            if (engaged) {
                // 结合态：连续发光轨道贯穿双片紧贴的离合器
                drawFlowRail(xStart, xEnd, dirRight = true, activeColor = engColor)
                val halfGap = if (w >= 480f) 1.9f else 1.7f
                // 暖色光晕衬底突出紧贴结合状态
                fillPaint.shader = null
                fillPaint.color = L31AuroraWingPalette.withAlpha(engColor, if (isDay) 0.20f else 0.30f)
                trackRect.set(cx - halfGap - 2.6f, midY - plateHalfH - 1f, cx + halfGap + 2.6f, midY + plateHalfH + 1f)
                canvas.drawRoundRect(trackRect, 3f, 3f, fillPaint)
                strokePaint.color = engColor
                strokePaint.strokeWidth = plateStroke
                canvas.drawLine(cx - halfGap, midY - plateHalfH, cx - halfGap, midY + plateHalfH, strokePaint)
                canvas.drawLine(cx + halfGap, midY - plateHalfH, cx + halfGap, midY + plateHalfH, strokePaint)
                // 中心高光接缝
                strokePaint.color = if (isDay) 0xFFFFFFFF.toInt() else 0xFFFFEDD5.toInt()
                strokePaint.strokeWidth = 1.0f
                canvas.drawLine(cx, midY - plateHalfH + 1.5f, cx, midY + plateHalfH - 1.5f, strokePaint)
            } else {
                // 断开态：左右半轨在中点明显断口留缝，两片竖板分离（┤  ├）
                val halfGap = if (w >= 480f) 5.6f else 4.6f
                val leftPlateX = cx - halfGap
                val rightPlateX = cx + halfGap
                val leftEnd = leftPlateX - 0.6f
                val rightStart = rightPlateX + 0.6f

                fillPaint.shader = null
                // 左半轨（发动机侧：串联发电时微亮琥珀橙，表示发动机在转但未结合车轮）
                if (leftEnd > xStart + 2f) {
                    trackRect.set(xStart, midY - railR, leftEnd, midY + railR)
                    fillPaint.color = if (engineRunning) {
                        L31AuroraWingPalette.withAlpha(engColor, if (isDay) 0.32f else 0.38f)
                    } else {
                        emptyColor
                    }
                    canvas.drawRoundRect(trackRect, railR, railR, fillPaint)
                    fillPaint.color = L31AuroraWingPalette.withAlpha(subColor, 0.14f)
                    canvas.drawRect(xStart + 2f, midY - railR + 0.8f, leftEnd - 1f, midY - railR + 1.6f, fillPaint)
                }
                // 右半轨（车轮侧：保持冷灰断开）
                if (xEnd > rightStart + 2f) {
                    trackRect.set(rightStart, midY - railR, xEnd, midY + railR)
                    fillPaint.color = emptyColor
                    canvas.drawRoundRect(trackRect, railR, railR, fillPaint)
                    fillPaint.color = L31AuroraWingPalette.withAlpha(subColor, 0.14f)
                    canvas.drawRect(rightStart + 1f, midY - railR + 0.8f, xEnd - 2f, midY - railR + 1.6f, fillPaint)
                }

                // 离合双片竖板
                strokePaint.strokeWidth = plateStroke
                strokePaint.color = if (engineRunning) {
                    L31AuroraWingPalette.withAlpha(engColor, 0.72f)
                } else {
                    L31AuroraWingPalette.withAlpha(subColor, 0.48f)
                }
                canvas.drawLine(leftPlateX, midY - plateHalfH, leftPlateX, midY + plateHalfH, strokePaint)
                strokePaint.color = L31AuroraWingPalette.withAlpha(subColor, 0.44f)
                canvas.drawLine(rightPlateX, midY - plateHalfH, rightPlateX, midY + plateHalfH, strokePaint)
            }
        }

        val railGap = if (w >= 480f) 14f else 10f
        drawEngineClutchRail(engRight + railGap, whlLeft - railGap, engaged = clutchEngaged, engineRunning = engOn)
        when {
            wheelToBat -> drawFlowRail(whlRight + railGap, batLeft - railGap, dirRight = true, activeColor = regenColor)
            batToWheel -> drawFlowRail(whlRight + railGap, batLeft - railGap, dirRight = false, activeColor = evColor)
            else -> drawFlowRail(whlRight + railGap, batLeft - railGap, dirRight = false, activeColor = null)
        }

        // 串联发电充电旁路线（eng -> bat，圆角折线 + 顶部流动光点）
        if (engToBat) {
            val topY = top + 2.2f
            val sx = engLeft + 7f
            val ex = batLeft + 7f
            val sy = midY - 7.8f
            val ey = midY - 6.6f
            val corner = 4.5f
            bypassPath.reset()
            bypassPath.moveTo(sx, sy)
            bypassPath.quadTo(sx, topY, sx + corner, topY)
            bypassPath.lineTo(ex - corner, topY)
            bypassPath.quadTo(ex, topY, ex, ey)
            strokePaint.color = L31AuroraWingPalette.withAlpha(genColor, 0.78f)
            strokePaint.strokeWidth = 1.4f
            canvas.drawPath(bypassPath, strokePaint)
            // 电池端向下小箭头
            canvas.drawLine(ex - 2.6f, ey - 2.8f, ex, ey, strokePaint)
            canvas.drawLine(ex + 2.6f, ey - 2.8f, ex, ey, strokePaint)
            // 顶部发电脉冲光点（高频 3 点连续流动）
            val spanTop = (ex - corner) - (sx + corner)
            if (spanTop > 16f) {
                val baseP = if (frozen) 0.5f else ((elapsedMs % 850L).toFloat() / 850f)
                fillPaint.shader = null
                for (i in 0..2) {
                    val p = (baseP + i / 3f) % 1f
                    val env = kotlin.math.sin(p * kotlin.math.PI).toFloat().coerceIn(0f, 1f)
                    val dotX = sx + corner + p * spanTop
                    fillPaint.color = L31AuroraWingPalette.withAlpha(genColor, 0.35f * env)
                    canvas.drawCircle(dotX, topY, 3.8f, fillPaint)
                    fillPaint.color = L31AuroraWingPalette.withAlpha(genColor, 0.35f + 0.65f * env)
                    canvas.drawCircle(dotX, topY, 2.1f, fillPaint)
                }
            }
        }
    }
}
