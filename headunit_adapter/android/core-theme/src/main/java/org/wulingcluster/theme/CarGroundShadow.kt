package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/** Identical projection under the rear wheels in the road view and in an editable CAR. */
internal class CarGroundShadow {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 1f, intArrayOf(0xBD000000.toInt(), 0x5B000000, 0),
            floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP,
        )
    }

    fun draw(canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float) {
        val save = canvas.save()
        try {
            canvas.translate(cx, cy)
            canvas.scale(rx, ry)
            canvas.drawCircle(0f, 0f, 1f, paint)
        } finally {
            canvas.restoreToCount(save)
        }
    }
}

/** The node clip is set before this transform. The projection depends only on its own
 * position and size, not on an editor marker, the old component ID or external artwork. */
internal fun ThemeWidget.projectCarPart(c: Canvas, dst: RectF? = null): Boolean {
    val p = paramsValue
    val w = p.int("w", 0)
    val h = p.int("h", 0)
    val x0 = p.int("x", 0)
    val y0 = p.int("y", 0)
    val padX = p.float("padX", 0f)
    val padY = p.float("padY", 0f)
    val k = p.float("scale", 0f)
    val l = p.float("l", 0f)
    val t = p.float("t", 0f)
    val r = p.float("r", 0f)
    val b = p.float("b", 0f)
    if (w !in 1..8192 || h !in 1..8192 || x0 !in 0..8192 || y0 !in 0..8192 ||
        padX !in -1f..4096f || padY !in -1f..4096f ||
        k <= 0f || k > 64f) return false
    if (dst != null && (l < -512f || r > 512f || t < -512f || b > 512f || l >= r || t >= b)) return false
    val sx = width.toFloat() / w
    val sy = height.toFloat() / h
    // Replay the same operations in the same order as the native renderer. Adding the
    // offsets into a single global float before the scale shifts bilinear interpolation.
    c.translate(x - x0 * sx, y - y0 * sy)
    c.scale(sx, sy)
    c.translate(padX, padY)
    c.scale(k, k)
    c.translate(0f, -InstrumentCarPose.roadOrigin)
    c.translate(InstrumentCarPose.centerX, InstrumentCarPose.roadOrigin + InstrumentCarPose.ground)
    dst?.set(l, t, r, b)
    return true
}
