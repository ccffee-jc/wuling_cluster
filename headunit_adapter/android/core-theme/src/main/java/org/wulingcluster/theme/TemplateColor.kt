package org.wulingcluster.theme

import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31PaletteId
import org.wulingcluster.sdk.L31VisualPrefs

/** Portable paint roles for layouts that follow the dashboard palette. Plain user
 * colours have no role. The two stored colours remain valid fallbacks on their own. */
internal enum class TemplateColor(val key: String, read: (M5Tokens) -> Int) {
    INK("ink", { it.ink }), SUB("sub", { it.sub }), DIVIDER("divider", { it.div }),
    SLOT("slot", { it.slot }), TURN("turn", { it.turn }), LYRIC("lyric", { it.lyric }),
    FUEL("fuel", { it.fuel }), MUTE("mute", { it.mute });

    private fun hex(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0')
    private val colors = L31PaletteId.entries.associateWith { hex(read(M5Tokens.forId(it))) }
    val dark = colors.getValue(L31PaletteId.NIGHT_BLUE)
    val light = colors.getValue(L31PaletteId.DAY_BLUE)

    fun resolve(value: String, night: Boolean, prefs: L31VisualPrefs): String {
        // An explicit edit overrides the linked colour for this mode only. Keep a
        // separate alpha on the record grooves and border in all four palettes.
        val original = if (night) dark else light
        val offset = if (value.length == 9) 3 else 1
        if (value.length != offset + 6 || !value.regionMatches(offset, original, 1, 6, true)) return value
        val day = if (prefs.followVehicleDayNight) !night else prefs.manualDayMode
        val id = if (prefs.colorTone == L31ColorTone.GOLD) {
            if (day) L31PaletteId.DAY_GOLD else L31PaletteId.NIGHT_GOLD
        } else if (day) L31PaletteId.DAY_BLUE else L31PaletteId.NIGHT_BLUE
        val result = colors.getValue(id)
        return if (offset == 1) result else value.take(3) + result.drop(1)
    }

    companion object {
        private val byName = entries.associateBy { it.key }
        fun named(key: String) = byName[key]
    }
}

internal val ThemeWidget.colorRole: TemplateColor?
    get() = if (params.isEmpty()) null else TemplateColor.named(paramsValue.string("colorRole", ""))

internal fun ThemeWidget.paintColor(night: Boolean, prefs: L31VisualPrefs, colorActive: Boolean): String {
    val value = if (night) colorDark else colorLight
    val role = colorRole ?: return value
    val active = when {
        !colorActive -> role
        // In the paused state both labels intentionally use the secondary text colour.
        binding == "media_title" || binding == "media_lyric_current" -> TemplateColor.SUB
        else -> return value
    }
    return active.resolve(value, night, prefs)
}
