package org.wulingcluster.theme

import kotlin.math.abs
import kotlin.math.min
import org.json.JSONObject

/** Actual V2 geometry. Only the optical treatment of a pristine leaf uses the OEM painter. */
internal object OfficialEnergy {
    const val PREFIX = "native.energy."
    const val GLOW = PREFIX + "glow"
    const val RULE = PREFIX + "rule"
    const val EV_SOC = PREFIX + "evSoc"
    const val EV_RANGE = PREFIX + "evRange"
    const val EV_RAIL = PREFIX + "evRail"
    const val EV_CAPTION = PREFIX + "evCaption"
    const val EV_LABEL = PREFIX + "evLabel"
    const val BATTERY = PREFIX + "battery"
    const val POST = PREFIX + "post"
    const val CELL = PREFIX + "cell"
    const val SOC = PREFIX + "soc"
    const val RAIL = PREFIX + "rail"
    const val RANGE = PREFIX + "range"
    const val FUEL = PREFIX + "fuel"
    const val FUEL_RAIL = PREFIX + "fuelRail"
    const val NO_FUEL = PREFIX + "noFuel"
    const val FUEL_RANGE = PREFIX + "fuelRange"
    const val COMBINED_CAPTION = PREFIX + "combinedCaption"
    const val EV_MODE = PREFIX + "evMode"
    const val HEV_MODE = PREFIX + "hevMode"
    const val COMBINED = PREFIX + "combined"

    private val originals by lazy { wingOriginals(ClusterComponent.NAV_RIGHT_WING, PREFIX) }

    fun originalStyle(w: ThemeWidget) = originalWingStyle(w, originals[w.visual])
}

/**
 * The viewBox belongs to the native painter, while transform belongs to the author.
 * Read only the packaged reference, once per layout. Legacy exports need no params
 * and moving a leaf in the built-in JSON must not cancel out its new position.
 */
internal fun wingOriginals(kind: ClusterComponent, prefix: String): Map<String, ThemeWidget> = buildMap {
    for (node in ComponentAssets.children(kind)) {
        if (!node.visual.startsWith(prefix)) continue
        val params = JSONObject(node.params)
        val box = params.getJSONArray("viewBox")
        val source = node.copy(
            x = box.getInt(0), y = box.getInt(1), width = box.getInt(2), height = box.getInt(3),
            fontSize = params.optDouble("textSize", node.fontSize.toDouble()).toFloat(),
        )
        require(box.length() == 4 && source.width > 0 && source.height > 0) { "无效的原始画框 ${node.visual}" }
        require(put(node.visual, source) == null) { "重复的原生绘制项 ${node.visual}" }
    }
}

/** A restyled node follows its own binding and ordinary V2 paint, including state overrides. */
internal fun originalWingStyle(w: ThemeWidget, base: ThemeWidget?): ThemeWidget? {
    base ?: return null
    if (base.type != w.type || base.binding != w.binding || base.modeTint != w.modeTint ||
        base.colorDark != w.colorDark || base.colorLight != w.colorLight ||
        base.accentColor != w.accentColor || base.format != w.format || base.precision != w.precision ||
        base.bold != w.bold || base.align != w.align || base.overflow != w.overflow || w.fontPath.isNotBlank() ||
        w.borderWidth != 0f || w.assetLight.isNotBlank() || w.assetDark.isNotBlank() || w.dynamic.isNotBlank() ||
        w.min != base.min || w.max != base.max || w.reverse || w.effects?.shadow != null ||
        w.effects?.motions?.any { it.kind == EffectKind.SCROLL } == true ||
        w.effects?.shape?.kind != base.effects?.shape?.kind || w.effects?.shape?.filled != base.effects?.shape?.filled
    ) return null
    val scale = min(w.width.toFloat() / base.width, w.height.toFloat() / base.height)
    if (w.type == WidgetType.TEXT && abs(w.fontSize - base.fontSize * scale) > .6f) return null
    if (w.type != WidgetType.TEXT && abs(w.cornerRadius - base.cornerRadius * scale) > .6f) return null
    if (w.visual == OfficialEnergy.BATTERY && abs(w.stroke - base.stroke * scale) > .1f) return null
    return base
}

internal val ThemeWidget.isWingLeaf: Boolean
    get() = visual.startsWith(OfficialDial.PREFIX) || visual.startsWith(OfficialEnergy.PREFIX) ||
        visual.startsWith(OfficialOdometer.PREFIX) || visual == SpecialTemplates.TOP_CLOCK ||
        visual == SpecialTemplates.TOP_MODE
