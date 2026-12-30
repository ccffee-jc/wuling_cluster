package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NavCarAssetTest {
    @Test fun v2AssetsRetainOriginalOffsetsDoorStatesAndOverlappingLampOrder() {
        val s = NavCarLayout.f510s
        val c = NavCarLayout.f510c
        val left = s.single { it.name == "NomCarTurnLeft_FORO" }
        assertEquals(19, left.x)
        assertEquals(2, left.y)
        assertEquals("左转向灯 · 左前门开、尾门开", left.node.label)
        assertTrue(left.visible(0x121))
        assertFalse(left.visible(0x120))
        assertFalse(left.visible(0x101))
        assertEquals(listOf("NomCarBrakeL", "NomCarBrakeR", "NomCarBrakeH",
            "NomCarPosition_DoorClose", "NomCarTurnLeft_FCRC"),
            s.filter { !it.visible(0) && it.visible(0x2500) }.map { it.name })
        assertEquals(listOf("NomCarTurnLeft", "NomCarPosition_DoorClose",
            "NomCarBrakeL", "NomCarBrakeR", "NomCarBrakeH"),
            c.filter { !it.visible(0) && it.visible(0x2500) }.map { it.name })
        assertEquals(94, s.maxOf { it.beamReach })
        assertEquals(27, c.maxOf { it.beamReach })
        assertEquals(2, s.count { it.isBase })
        assertEquals(1, c.count { it.isBase })
    }

    @Test fun layoutEditsDriveNamesGeometryAndPredicatesWithoutChangingTheCachedDefinition() {
        val base = NavCarLayout.f510c.first().node
        val old = NavCarLayout.f510c.single { it.name == "NomCarBrakeH" }.node
        val edited = old.copy(label = "示例", x = 5, y = 7, effects = WidgetEffects(hideDefault = true,
            states = listOf(StateStyle(listOf("body:turn_right", "body_off:front_right")))))
        val layer = NavCarLayout.decode("F510C", listOf(base, edited)).last()
        assertEquals("示例", layer.node.label)
        assertEquals(5, layer.x)
        assertEquals(7, layer.y)
        assertTrue(layer.visible(0x0200))
        assertFalse(layer.visible(0x0202))
        assertFalse(layer.visible(0x2000))
        assertEquals("高位刹车灯", old.label)
    }

    @Test fun brokenAssetCannotSilentlyCreateAPartialCar() {
        val nodes = NavCarLayout.f510s.map { it.node }
        val base = nodes.first()
        val light = nodes.single { it.id == "NomCarBrakeH" }
        fun invalid(vararg changed: ThemeWidget) {
            assertThrows(IllegalArgumentException::class.java) {
                NavCarLayout.decode("F510S", changed.toList())
            }
        }
        invalid(light)
        invalid(base, base)
        invalid(base, light.copy(assetDark = "assets/../bad.png"))
        for (rules in listOf(listOf("body:unknown"), listOf("body:brake", "body_off:brake"), listOf("on:brake"))) {
            invalid(base, light.copy(effects = WidgetEffects(hideDefault = true, states = listOf(StateStyle(rules)))))
        }
    }
}
