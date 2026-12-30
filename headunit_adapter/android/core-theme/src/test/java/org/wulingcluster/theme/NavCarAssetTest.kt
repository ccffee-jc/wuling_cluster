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

    @Test fun cloudModelsKeepUnderlaysBeamVariantsAndTheBodyAnchor() {
        val ocean = NavCarLayout.f410s
        assertEquals(32, ocean.size)
        assertEquals(listOf("NomCarLowBeam", "NomCarHighBeam", "NomCar"), ocean.take(3).map { it.name })
        assertEquals(74f, NavCarLayout.bodyHeight("F410S", ocean.first { it.isBase }.node.height), 0f)
        assertEquals(103, ocean.maxOf { it.beamReach })
        for ((word, suffix) in listOf(0x100 to "FCRC", 0x120 to "FCRO", 0x101 to "FORC", 0x121 to "FORO")) {
            val signal = ocean.single { it.visible(word) && it.name.startsWith("NomCarTurnLeft") }
            assertEquals("NomCarTurnLeft_$suffix", signal.name)
        }

        val day = NavCarLayout.eq100
        val night = NavCarLayout.eq100Dark
        assertEquals(18, day.size)
        assertEquals(4, day.indexOfFirst { it.isBase })
        assertEquals(40f, NavCarLayout.centerX("EQ100", day[4].node.width), 0f)
        assertEquals(75f, NavCarLayout.bodyHeight("EQ100", day[4].node.height), 0f)
        assertEquals(86, day[4].drawHeight("EQ100", day[4].node.height))
        assertTrue(day.dropLast(2).indices.all { day[it] === night[it] })
        assertEquals(listOf("NomCarHighBeam2", "NomCarLowBeam2"), day.takeLast(2).map { it.name })
        assertEquals(listOf("NomCarHighBeam1", "NomCarLowBeam1"), night.takeLast(2).map { it.name })
        for (layers in listOf(day, night)) {
            val ambient = layers.single { it.name == "NomCarAmbient" }
            assertTrue(ambient.visible(NavCarSignals.AMBIENT))
            assertFalse(ambient.visible(NavCarSignals.AMBIENT or NavCarSignals.TAIL))
            assertFalse(ambient.visible(NavCarSignals.visibleWord("F410S", NavCarSignals.AMBIENT)))
            assertEquals("NomCarDoorTail", layers.single { it.isBase && it.visible(NavCarSignals.TAIL) }.name)
        }

        for ((model, layers) in listOf("F410S" to ocean, "EQ100" to day, "EQ100" to night)) {
            for (layer in layers) {
                val bytes = requireNotNull(javaClass.getResourceAsStream(layer.resource(model)))
                java.io.DataInputStream(bytes).use {
                    it.readFully(ByteArray(16))
                    assertEquals(layer.node.width, it.readInt())
                    assertEquals(layer.node.height, it.readInt())
                }
            }
        }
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
