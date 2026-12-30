package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class WidgetEffectsJsonTest {
    private fun decode(text: String) = parseWidgetEffects(parseThemeJson(text))

    @Test
    fun compactDefaultsRemainDistinctFromExplicitEmptyOverrides() {
        assertEquals("{}", WidgetEffects().toJson().toString())
        val effects = decode("""{"shape":{},"motions":[{"kind":"BLINK"}],"states":[{},{"format":"","opacity":0}]}""")
        assertEquals(ShapeStyle(), effects.shape)
        assertEquals(listOf(WidgetMotion(EffectKind.BLINK)), effects.motions)
        assertEquals(listOf(StateStyle(), StateStyle(format = "", opacity = 0)), effects.states)
        assertFalse(effects.toJson().getJSONArray("motions").getJSONObject(0).has("source"))
        assertEquals(effects, decode(effects.toJson().toString()))
    }

    @Test
    fun orderedStatesShapeAndMotionsRoundTripWithPublicSignalIds() {
        val effects = WidgetEffects(
            pivotX = 0f, pivotY = .3f, hideDefault = true,
            shape = ShapeStyle(
                kind = EffectShape.PATH, points = listOf(0f, .3f, .8f, 1f), filled = false,
                count = 12, majorEvery = 3, length = 21.5f, gap = 6f,
            ),
            states = listOf(
                StateStyle(
                    conditions = listOf("gear:D", "gt:vehicle.speed:50"),
                    assetLight = "assets/day.png", assetDark = "assets/night.png",
                    colorDark = "#FAFAFA", colorLight = "#101010", dx = -3, dy = 6,
                    width = 108, height = 240, opacity = 95, fontSize = 24.5f, format = "%s km/h",
                ),
                StateStyle(conditions = listOf("missing:vehicle.speed"), hidden = true),
            ),
            motions = listOf(
                WidgetMotion(EffectKind.ROTATE, "speed_kmh", 5f, 240f, -130f, 130f, smoothingMs = 130),
                WidgetMotion(EffectKind.TRANSLATE_Y, durationMs = 1500),
            ),
        )
        val encoded = effects.toJson()
        assertEquals("vehicle.speed", encoded.getJSONArray("motions").getJSONObject(0).getString("source"))
        assertEquals(effects, decode(encoded.toString()))
    }

    @Test
    fun rejectsUnknownFieldsInvalidEnumsAndCoercions() {
        listOf(
            """{"effect":{}}""",
            """{"pivotX":null}""",
            """{"pivotY":1e99}""",
            """{"hideDefault":"false"}""",
            """{"shape":"RECT"}""",
            """{"shape":{"kind":"rect"}}""",
            """{"shape":{"size":20}}""",
            """{"shape":{"count":1.5}}""",
            """{"shape":{"points":[0,"0"]}}""",
            """{"shape":{"points":[1e99]}}""",
            """{"states":[null]}""",
            """{"states":[{"extra":0}]}""",
            """{"states":[{"format":5}]}""",
            """{"states":[{"dx":4294967296}]}""",
            """{"states":[{"conditions":[true]}]}""",
            """{"motions":{}}""",
            """{"motions":[{}]}""",
            """{"motions":[{"kind":"ZOOM"}]}""",
            """{"motions":[{"kind":"SCALE","source":null}]}""",
            """{"motions":[{"kind":"BLINK","durationMs":"300"}]}""",
            """{"motions":[{"kind":"BLINK","duration":300}]}""",
        ).forEach { raw ->
            assertThrows(raw, IllegalArgumentException::class.java) { decode(raw) }
        }
    }

    @Test
    fun rejectsOverlongArraysBeforeCreatingEffectObjects() {
        fun repeatItem(item: String, amount: Int) = List(amount) { item }.joinToString(",")
        listOf(
            """{"shape":{"points":[${repeatItem("0", 257)}]}}""",
            """{"states":[${repeatItem("{}", 65)}]}""",
            """{"states":[{"conditions":[${repeatItem("\"night\"", 17)}]}]}""",
            """{"motions":[${repeatItem("""{"kind":"BLINK"}""", 8)}]}""",
        ).forEach { raw ->
            assertThrows(IllegalArgumentException::class.java) { decode(raw) }
        }
    }
}
