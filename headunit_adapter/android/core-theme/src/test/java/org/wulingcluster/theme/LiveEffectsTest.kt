package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState

class LiveEffectsTest {
    private val state = StandardVehicleState(powertrainCode = 1)
    private val box = ThemeWidget("item", "test", WidgetType.BACKGROUND, 80, 90, 80, 20, locked = false)
    private fun theme(vararg nodes: ThemeWidget) = ThemePackage(ThemeManifest("visual", "test"), nodes.toList())

    @Test fun conditionOnlyStateWakesOnBodyAndValidZeroButNotOnOtherLights() {
        val w = box.copy(type = WidgetType.IMAGE, effects = WidgetEffects(
            states = listOf(
                StateStyle(listOf("body:turn_left", "body:front_left"), assetDark = "assets/open.png"),
                StateStyle(listOf("body:turn_left", "body_off:front_left"), assetDark = "assets/shut.png"),
            ), hideDefault = true,
        ))
        val scene = LiveScene(theme(w))
        val off = state.copy(carBodyWord = 0)
        assertTrue(scene.update(off, 0))
        assertTrue(scene.normal.isEmpty())
        val on = state.copy(carBodyWord = 0x100)
        assertTrue(scene.update(on, 1))
        assertEquals("assets/shut.png", scene.effect(w.id)!!.frame!!.widget.assetDark)
        assertFalse(scene.update(on.copy(carBodyWord = 0x120), 2))
        assertTrue(scene.update(on.copy(carBodyWord = 0x101), 3))
        assertEquals("assets/open.png", scene.effect(w.id)!!.frame!!.widget.assetDark)
        assertTrue(scene.update(on.copy(vehicleFresh = false), 4))
        assertTrue(scene.normal.isEmpty())
        assertNull(scene.effect(w.id)!!.area)
        assertNotNull(scene.effect(w.id)!!.previous)
        assertTrue(scene.update(on, 5))
        assertFalse(scene.repaintAll)
    }

    @Test fun movingAcrossGridCellsRepaintsOverlappingNodesInOrder() {
        val w = box.copy(effects = WidgetEffects(motions = listOf(
            WidgetMotion(EffectKind.TRANSLATE_X, source = "speed_kmh", to = 900f),
        )))
        val overlay = box.copy(id = "frame", x = 980, zIndex = 20)
        val scene = LiveScene(theme(w, overlay))
        scene.update(state, 0)
        assertEquals(listOf(w.id, overlay.id), scene.normal.map { it.id })
        assertFalse(scene.update(state.copy(soc = 44), 10))
        assertTrue(scene.update(state.copy(speedKmh = 100), 20))
        val slot = scene.effect(w.id)!!
        assertEquals(PaintArea(80, 90, 160, 110), slot.previous)
        assertEquals(PaintArea(980, 90, 1060, 110), slot.area)
        val damage = DirtyRects(1280, 480).apply {
            reset(false)
            add(990, 90, 1000, 110)
        }
        assertEquals(2, scene.intersecting(damage).cardinality())
        assertFalse(scene.needsMotionFrames)
    }

    @Test fun rotatingEditorHitUsesThePivotAndRetainsTheAuthoringCoordinates() {
        val w = box.copy(effects = WidgetEffects(
            motions = listOf(WidgetMotion(EffectKind.ROTATE, from = 90f, to = 90f)),
        ))
        val scene = EditorScene(theme(w).scene, state, emptySet(), LampView.SIMULATED, emptyList())
        assertTrue(scene.hits(90f, 100f).isEmpty())
        assertEquals(w, scene.hits(120f, 70f).single())
        val bounds = scene.displayBounds(w.id)!!
        assertEquals(110, bounds.x)
        assertEquals(60, bounds.y)
        assertEquals(20, bounds.width)
        assertEquals(80, bounds.height)
    }

    @Test fun onlyActiveEffectsRequestTimeAndHiddenPagesSleep() {
        val blinking = box.copy(effects = WidgetEffects(
            motions = listOf(WidgetMotion(EffectKind.BLINK, durationMs = 800)),
        ))
        val loop = box.copy(id = "loop", pageFilter = 1, effects = WidgetEffects(
            motions = listOf(WidgetMotion(EffectKind.ROTATE, durationMs = 1000, to = 360f)),
            states = listOf(StateStyle(listOf("gear:P"), hidden = true)),
        ))
        val scene = LiveScene(theme(blinking.copy(pageFilter = 0), loop))
        scene.update(state, 0)
        assertFalse(scene.needsMotionFrames)
        assertEquals(400L, scene.nextBlink)
        assertFalse(scene.update(state, 399))
        assertTrue(scene.update(state, 400))
        assertEquals(800L, scene.nextBlink)
        val p = state.copy(curPage = 1)
        assertTrue(scene.update(p, 500))
        assertEquals(Long.MAX_VALUE, scene.nextBlink)
        assertFalse(scene.needsMotionFrames)
        val d = p.copy(gear = "D")
        assertTrue(scene.update(d, 501))
        assertTrue(scene.needsMotionFrames)
        assertFalse(scene.update(d, 502, advanceMotion = false))
        assertTrue(scene.update(d, 540))
        assertTrue(scene.update(p, 600))
        assertFalse(scene.needsMotionFrames)
    }

    @Test fun stateWithOnlyNavAndMediaInputsCanRevealAnOtherwiseEmptyLabel() {
        val label = box.copy(type = WidgetType.TEXT, format = "", effects = WidgetEffects(
            states = listOf(StateStyle(listOf("nav:navigating", "gt:media.progress:50"), format = "OK")),
            hideDefault = true,
        ))
        val pkg = theme(label)
        val scene = LiveScene(pkg)
        assertTrue(pkg.usesNavigationWidgets)
        assertTrue(pkg.usesMusicWidgets)
        assertTrue(scene.usesMusic)
        val playing = L31MusicRenderState(
            snapshot = L31MusicSnapshot(
                hasTrack = true, playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
                durationMs = 10_000, positionMs = 4_950, positionCapturedElapsedMs = 1000,
            ), stateVersion = 1,
        )
        try {
            val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING)
            scene.update(state, 1000, nav = nav, music = playing)
            assertTrue(scene.normal.isEmpty())
            assertTrue(scene.mediaTickVisible)
            assertTrue(scene.update(state, 1210, nav = nav, music = playing))
            assertEquals("OK", scene.effect("item")!!.frame!!.widget.format)
            assertTrue(scene.update(state, 1220, music = playing))
            assertTrue(scene.normal.isEmpty())
        } finally {
            ThemeMediaState.reset()
        }
    }

    @Test fun segmentBarUsesTheSameMovementCadenceAsTheBuiltInGauge() {
        val bar = box.copy(binding = "speed_kmh", effects = WidgetEffects(shape = ShapeStyle(EffectShape.SEGMENTS)))
        val circle = box.copy(id = "dial", effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE)))
        val scene = LiveScene(theme(circle, bar))
        scene.update(state, 0)
        assertEquals(listOf(circle), scene.base)
        assertTrue(scene.update(state.copy(speedKmh = 80), 100))
        assertTrue(scene.needsMotionFrames)
        assertEquals(1, scene.dirty.cardinality())
    }

    @Test fun stateBlinkCancelsItsClockAndClearsOldPixelsOnExit() {
        val low = StateStyle(listOf("lt:battery.soc:20"), blinkMs = 500, colorDark = "#EE2233")
        val w = box.copy(effects = WidgetEffects(states = listOf(low)))
        val scene = LiveScene(theme(w))
        val warning = state.copy(soc = 15)
        scene.update(state, 0)
        assertEquals(Long.MAX_VALUE, scene.nextBlink)
        assertTrue(scene.update(warning, 100))
        assertEquals(250L, scene.nextBlink)
        assertTrue(scene.update(warning, 250))
        assertNotNull(scene.effect(w.id)!!.previous)
        assertNull(scene.effect(w.id)!!.area)
        assertTrue(scene.update(state, 270))
        assertEquals(Long.MAX_VALUE, scene.nextBlink)
        assertNotNull(scene.effect(w.id)!!.area)
        assertFalse(scene.update(state, 500))
    }

    @Test fun sweptGridBoundsContainTheMotionInBothStatesButLeaveDistantDecorationsBaked() {
        val widget = box.copy(effects = WidgetEffects(
            states = listOf(StateStyle(listOf("gear:D"), dx = 120, dy = -20, width = 32, height = 64)),
            motions = listOf(
                WidgetMotion(EffectKind.ROTATE, "speed_kmh", from = -155f, to = 130f),
                WidgetMotion(EffectKind.SCALE, "speed_kmh", from = .33f, to = 1.5f),
                WidgetMotion(EffectKind.TRANSLATE_X, "speed_kmh", from = -40f, to = 140f),
                WidgetMotion(EffectKind.TRANSLATE_Y, "speed_kmh", from = 110f, to = 20f),
            ), pivotX = .15f, pivotY = .93f,
        ))
        val decor = box.copy(id = "right", x = 980)
        val scene = LiveScene(theme(widget, decor))
        val coverage = scene.compiled.nodes.first().area
        for (i in 0..100) {
            scene.update(state.copy(speedKmh = i, gear = if (i % 2 == 0) "P" else "D"), i * 33L)
            assertTrue("sample $i", coverage.contains(scene.effect(widget.id)!!.area!!))
            assertEquals(listOf(decor), scene.base)
        }
    }

    @Test fun smoothingAcrossSamplesStopsTickingAtItsTarget() {
        val widget = box.copy(effects = WidgetEffects(motions = listOf(
            WidgetMotion(EffectKind.TRANSLATE_X, "speed_kmh", smoothingMs = 250),
        )))
        val scene = LiveScene(theme(widget))
        scene.update(state, 0)
        val fast = state.copy(speedKmh = 88)
        scene.update(fast, 10000)
        assertTrue(scene.needsMotionFrames)
        assertTrue(scene.update(fast, 10033))
        for (i in 2..40) scene.update(fast, 10000 + i * 33L)
        assertFalse(scene.needsMotionFrames)
        assertEquals(88f, scene.effect(widget.id)!!.frame!!.tx)
        assertFalse(scene.update(fast, 13000))
    }
}
