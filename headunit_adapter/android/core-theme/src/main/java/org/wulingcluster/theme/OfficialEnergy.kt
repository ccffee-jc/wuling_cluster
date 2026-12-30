package org.wulingcluster.theme

import kotlin.math.abs
import kotlin.math.min

/** Actual V2 geometry. Only the optical treatment of a pristine leaf uses the OEM painter. */
internal object OfficialEnergy : TemplateBuilders() {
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

    private val unavailable = listOf("lt:battery.soc:0", "gt:battery.soc:100", "missing:battery.soc")
    private val noSoc = unavailable.map { state(it, sub, "—") }.toTypedArray()
    private val hide = unavailable.map { StateStyle(conditions = listOf(it), hidden = true) }.toTypedArray()
    private val hybrid = Colors("#46e47a", "#007638")
    private val invalidRange = state("lt:battery.range:0", format = "—")

    val items: List<ThemeWidget> = buildList {
        // The backlight and divider are present even when the drivetrain signal is unavailable.
        add(box("glow", "能源区底光", 8, 0, 332, 126, electric).copy(
            visual = GLOW, effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE)),
        ))
        add(box("rule", "底部分隔线", 20, 115, 336, 1, divider).copy(
            visual = RULE, effects = WidgetEffects(shape = ShapeStyle(EffectShape.RECT)),
        ))
        // Bar rectangles include the original bloom at each end, so incremental repaint
        // also erases the old highlight when the range or operating mode changes.
        section("ev", "纯电车型", 0, 0, 380, 126, listOf(
            text("soc", "电量百分比", 36, 3, 130, 60, 48, "soc", bold = true,
                align = "left", format = "%s%%").copy(visual = EV_SOC).styles(*noSoc),
            text("range", "纯电续航数值", 180, 9, 160, 50, 32, "ev_range", sub, bold = true,
                align = "right", format = "%s km").copy(visual = EV_RANGE).styles(invalidRange),
            bar("bar", "电量条", 25, 61, 355, 17, "soc", electric).copy(visual = EV_RAIL).styles(*hide),
            text("charge", "电量", 36, 78, 130, 27, 16, color = sub, align = "left").copy(visual = EV_CAPTION),
            text("label", "纯电续航", 180, 78, 160, 27, 16, color = sub, align = "right").copy(visual = EV_LABEL),
        ), condition = "powertrain:EV")
        section("phev", "插混车型", 0, 0, 380, 126, listOf(
            box("outline", "电池外框", 35, 15, 22, 16, electric, 2).copy(
                visual = BATTERY, binding = "soc", stroke = 2f,
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.RECT, filled = false)),
            ),
            box("post", "电池正极", 57, 20, 3, 6, electric, 1).copy(
                visual = POST, binding = "soc", effects = WidgetEffects(shape = ShapeStyle()),
            ),
            bar("cell", "电池电量", 39, 19, 14, 8, "soc", electric)
                .copy(visual = CELL, cornerRadius = 1f).styles(*hide),
            text("soc", "电量百分比", 66, 3, 66, 40, 28, "soc", bold = true, align = "left", format = "%s%%")
                .copy(visual = SOC).styles(*noSoc),
            bar("soc_bar", "电量条", 125, 17, 144, 16, "soc", electric).copy(visual = RAIL).styles(*hide),
            text("ev", "纯电续航", 252, 6, 88, 36, 23, "ev_range", sub, bold = true,
                align = "right", format = "%s km").copy(visual = RANGE).styles(invalidRange),
            SafetyPart.FUEL_ICON.node("fuel_icon", "燃油指示灯", 31, 45),
            text("fuel", "燃油", 66, 44, 62, 29, 17, "fuel_bars", sub,
                align = "left", format = "燃油").copy(visual = FUEL),
            bar("fuel_bar", "燃油条", 125, 50, 144, 16, "fuel_bars", ice)
                .copy(condition = "has:fuel.bars", visual = FUEL_RAIL),
            text("unavailable", "无油量数据", 132, 43, 112, 29, 17, color = sub,
                format = "—", condition = "missing:fuel.bars").copy(visual = NO_FUEL),
            text("fuel_range", "燃油续航", 252, 39, 88, 36, 23, "fuel_range", sub, bold = true,
                align = "right", format = "%s km").copy(visual = FUEL_RANGE)
                .styles(state("lt:fuel.range:0", format = "—")),
            text("caption", "综合续航", 36, 80, 78, 30, 16, color = sub, align = "left")
                .copy(visual = COMBINED_CAPTION),
            text("ev_mode", "EV 指示", 122, 78, 66, 30, 18, color = hybrid, bold = true,
                align = "right", format = "EV", condition = "state:hybrid_ev").copy(visual = EV_MODE)
                .styles(state("state:hybrid_ev_blue", Colors("#5ca7ff", "#075ebe"))),
            text("hev_mode", "HEV 指示", 122, 78, 66, 30, 18, color = hybrid, bold = true,
                align = "right", format = "HEV", condition = "state:hybrid_hev").copy(visual = HEV_MODE),
            text("range", "综合续航数值", 215, 74, 125, 36, 24, "combined_range", bold = true,
                align = "right", format = "%s km").copy(visual = COMBINED)
                .styles(state("missing:vehicle.combined_range", format = "—")),
        ), condition = "powertrain:PHEV")

        // Both powertrain filters deliberately fail on a stale frame. Never infer the
        // powertrain from cached SOC, fuel or hybrid mode and never reuse their values.
        section("offline", "车况不可用", 0, 0, 380, 126, listOf(
            text("soc", "电量缺值", 36, 5, 132, 58, 38, color = sub, align = "left", format = "— %"),
            text("range", "续航缺值", 180, 10, 160, 50, 28, color = sub, align = "right", format = "— km"),
            box("rail", "电量空轨", 36, 66, 304, 7, palette { it.empty }, 3),
            text("caption", "电量与续航", 36, 78, 140, 27, 16, color = sub, align = "left"),
            text("message", "车况不可用", 180, 78, 160, 27, 16, color = sub, align = "right"),
        ), condition = "missing:vehicle.powertrain")
    }

    private val originals = items.filter { it.visual.startsWith(PREFIX) }.associateBy { it.visual }

    fun originalStyle(w: ThemeWidget) = originalWingStyle(w, originals[w.visual])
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
