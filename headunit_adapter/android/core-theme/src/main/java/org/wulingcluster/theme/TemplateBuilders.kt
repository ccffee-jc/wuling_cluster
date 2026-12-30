package org.wulingcluster.theme

import org.wulingcluster.sdk.L31PaletteId

/** Common V2 node factories shared by the editable official templates. */
internal abstract class TemplateBuilders {
    protected data class Colors(val dark: String, val light: String)

    protected fun palette(color: (M5Tokens) -> Int): Colors {
        fun hex(id: L31PaletteId) = "#" + (color(M5Tokens.forId(id)) and 0xffffff)
            .toString(16).padStart(6, '0')
        return Colors(hex(L31PaletteId.NIGHT_BLUE), hex(L31PaletteId.DAY_BLUE))
    }

    protected val ink = palette { it.ink }
    protected val sub = palette { it.sub }
    protected val body = palette { it.body }
    protected val chip = palette { it.chip }
    protected val divider = palette { it.div }
    protected val green = palette { it.green }
    protected val red = palette { it.red }
    protected val ice = palette { it.ice }
    protected val electric = palette { it.electric }
    protected val accent = palette { it.progress }

    protected fun box(
        id: String, label: String, x: Int, y: Int, width: Int, height: Int, color: Colors,
        radius: Int = 0,
    ) = ThemeWidget(
        id, label, WidgetType.BACKGROUND, x, y, width, height, zIndex = 0,
        colorDark = color.dark, colorLight = color.light, cornerRadius = radius.toFloat(), locked = false,
    )

    protected fun panel(kind: ClusterComponent, radius: Int = 12, color: Colors = body) =
        box("panel", "卡片背景", 0, 0, kind.width, kind.height, color, radius)

    // Plain BACKGROUND uses a gradient. Original cards paint flat rectangles instead.
    protected fun ThemeWidget.flatFill(): ThemeWidget =
        if (type == WidgetType.BACKGROUND && effects?.shape == null)
            copy(effects = (effects ?: WidgetEffects()).copy(shape = ShapeStyle()))
        else this

    protected fun text(
        id: String, label: String, x: Int, y: Int, width: Int, height: Int, size: Int,
        source: String = "", color: Colors = ink, bold: Boolean = false,
        align: String = "center", format: String = if (source.isEmpty()) label else "%s",
        condition: String = "",
    ) = ThemeWidget(
        id, label, WidgetType.TEXT, x, y, width, height, zIndex = 0,
        binding = source, format = format, fontSize = size.toFloat(), bold = bold,
        colorDark = color.dark, colorLight = color.light, align = align, condition = condition,
    )

    protected fun bar(
        id: String, label: String, x: Int, y: Int, width: Int, height: Int, source: String,
        color: Colors,
    ) = ThemeWidget(
        id, label, WidgetType.PROGRESS_BAR, x, y, width, height, zIndex = 0,
        binding = source, accentColor = color.dark, cornerRadius = height / 2f,
    )

    protected fun state(
        rule: String, color: Colors? = null, format: String? = null, dy: Int = 0,
    ) = StateStyle(
        conditions = listOf(rule), colorDark = color?.dark.orEmpty(), colorLight = color?.light.orEmpty(),
        format = format, dy = dy,
    )

    protected fun ThemeWidget.styles(vararg states: StateStyle) =
        copy(effects = WidgetEffects(states = states.toList()))

    protected fun MutableList<ThemeWidget>.section(
        id: String, label: String, x: Int, y: Int, width: Int, height: Int, children: List<ThemeWidget>,
        condition: String = "",
    ) {
        add(ThemeWidget(id, label, WidgetType.GROUP, x, y, width, height, zIndex = 0, condition = condition))
        for (node in children) {
            add(node.copy(
                id = "${id}_${node.id}",
                parentId = if (node.parentId.isEmpty()) id else "${id}_${node.parentId}",
            ))
        }
    }
}
