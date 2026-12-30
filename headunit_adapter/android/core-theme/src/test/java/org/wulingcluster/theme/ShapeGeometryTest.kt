package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShapeGeometryTest {
    @Test
    fun partialDialIncludesBothEndsAndMajorTickSpacing() {
        val lines = mutableListOf<FloatArray>()
        val scale = ShapeStyle(EffectShape.TICKS, count = 5, majorEvery = 2, length = 10f)
        ShapeGeometry.ticks(scale, 100f, 80f, 0f, 180f, 4f) { x, y, endX, endY, weight ->
            lines.add(floatArrayOf(x, y, endX, endY, weight))
        }
        assertEquals(5, lines.size)
        assertEquals(88f, lines[0][0], .001f)
        assertEquals(98f, lines[0][2], .001f)
        assertEquals(40f, lines[0][3], .001f)
        assertEquals(2.2f, lines[1][4], .001f)
        assertEquals(50f, lines[2][2], .001f)
        assertEquals(78f, lines[2][3], .001f)
        assertEquals(4f, lines[2][4], .001f)
        assertEquals(2f, lines.last()[2], .001f)
    }

    @Test
    fun fullCircleWrapsAndTinyDialClampsOversizeMarks() {
        val scale = ShapeStyle(EffectShape.TICKS, count = 4, length = 2048f)
        val endpoints = mutableListOf<Pair<Float, Float>>()
        ShapeGeometry.ticks(scale, 1f, 1f, 360f, -360f, 512f) { x, y, endX, endY, weight ->
            assertEquals(.5f, x, .001f)
            assertEquals(.5f, y, .001f)
            assertTrue(weight in .1f..1f)
            endpoints.add(endX to endY)
        }
        assertEquals(4, endpoints.distinct().size)
        assertEquals(.75f, endpoints[0].first, .001f)
        assertEquals(.25f, endpoints[1].second, .001f)
        assertEquals(.25f, endpoints[2].first, .001f)
        assertEquals(.75f, endpoints[3].second, .001f)
    }

    @Test
    fun segmentedBarShowsPartialFillAndFitsEvenWhenGapIsTooWide() {
        val bars = mutableListOf<List<Float>>()
        val scale = ShapeStyle(EffectShape.SEGMENTS, count = 3, gap = 2f)
        ShapeGeometry.segments(scale, 34f, .5f) { x, end, fill -> bars.add(listOf(x, end, fill)) }
        assertEquals(
            listOf(listOf(0f, 10f, 10f), listOf(12f, 22f, 17f), listOf(24f, 34f, 24f)),
            bars,
        )
        var edge = 0f
        ShapeGeometry.segments(scale.copy(count = 360, gap = 1000f), 8f, 1f) { x, end, fill ->
            assertTrue(x >= edge && end > x)
            assertEquals(end, fill, .0001f)
            edge = end
        }
        assertEquals(8f, edge, .0001f)
    }

    @Test
    fun ordinaryLayoutRoundTripKeepsShapesAndNormalizedVertices() {
        for (kind in EffectShape.entries) {
            val style = ShapeStyle(kind)
            val widget = ThemeWidget(
                "node", "图形", WidgetType.BACKGROUND, 12, 5, 160, 62, locked = false,
                effects = WidgetEffects(shape = style),
                binding = if (kind == EffectShape.SEGMENTS) "soc" else "",
            )
            val decoded = SceneFormat.decode(SceneFormat.encode(widget))
            assertEquals(widget, decoded)
            if (kind == EffectShape.LINE) assertEquals(listOf(0f, .5f, 1f, .5f), style.vertices)
            if (kind == EffectShape.PATH) assertEquals(6, style.vertices.size)
        }
    }
}
