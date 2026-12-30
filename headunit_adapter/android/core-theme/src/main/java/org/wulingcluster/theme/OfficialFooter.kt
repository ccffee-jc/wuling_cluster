package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.F510sNavWidgetLayout as Layout

/** The navigation panorama uses a taller footer than the standalone components. */
internal object OfficialFooter {
    private val height = (NavFooterLayout.OFFICIAL.bottom - Layout.FOOTER_TOP).toInt()

    fun draw(
        c: Canvas, w: ThemeWidget, dst: RectF, state: StandardVehicleState, prefs: L31VisualPrefs,
        style: F510sNavVisualStyle,
    ): Boolean {
        if (w.type != WidgetType.TEXT || w.fontPath.isNotEmpty() || w.overflow != "fit" ||
            w.modeTint || w.effects != null || w.format != "%s") return false
        val name = w.binding == "nav.sapaName"
        val right = w.binding == "nav.sapaDist"
        if (!name && !right && w.binding != "nav.routeTimeText" && w.binding != "nav.routeRemainDis" &&
            w.binding != "nav.etaText") return false
        if (w.align != (if (right) "right" else "left")) return false
        val color = runCatching { Color.parseColor(w.paintColor(state.themeDark, prefs, false)) }.getOrNull()
            ?: return false
        val raw = resolveBindingText(w, state)
        val baseline = dst.top + dst.height() * (NavFooterLayout.OFFICIAL.baseline - Layout.FOOTER_TOP) / height
        val save = c.save()
        try {
            c.clipRect(dst)
            if (name) {
                val distance = BindingFrame.current.number("nav.sapaDist")?.toInt() ?: return false
                val digits = F510sAmapNavVectorLogic.formatDistanceCompact(distance)
                val room = dst.width() - style.text(w.fontSize, color, true, tabular = true).measureText(digits) - 6f
                if (room > 0f) {
                    val paint = style.text(w.fontSize, color, w.bold)
                    val label = Layout.compactServiceName(raw, room, paint::measureText, style::fit)
                    c.drawText(label, dst.left, baseline, paint)
                }
            } else {
                val align = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                val paint = style.text(w.fontSize, color, w.bold, align, tabular = true)
                drawWithin(c, raw, if (right) dst.right else dst.left, baseline, dst.width(), paint)
            }
        } finally {
            c.restoreToCount(save)
        }
        return true
    }
}
