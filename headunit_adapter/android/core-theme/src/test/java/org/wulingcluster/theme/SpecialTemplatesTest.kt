package org.wulingcluster.theme

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class SpecialTemplatesTest {
    private val car = StandardVehicleState(modelId = "F510S")
    private val music = L31MusicRenderState(snapshot = L31MusicSnapshot(
        title = "音乐预览", artist = "示例", playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
        hasTrack = true, durationMs = 90_000, bridgeAvailable = true,
    ))
    private val tripPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP)

    @After fun reset() {
        ThemeMediaState.reset()
        BindingFrame.current = BindingFrame.empty
    }

    @Test fun bayLyricsRemainOneMovableGroupUnderTheMusicPageAfterSharing() {
        val source = OfficialTemplates.create(NAV_BAY)
        val shared = ThemePackage(source.portableManifest(), ThemePackage.parseWidgets(source.toLayoutJson(), 2))
        val scene = shared.scene
        val lyrics = scene.nodes.getValue("music_lyrics")
        assertEquals(WidgetType.GROUP, lyrics.type)
        assertEquals("media:bay.music", scene.nodes.getValue(lyrics.parentId).condition)
        val rows = scene.children.getValue(lyrics.id)
        assertTrue(rows.all { it.type == WidgetType.TEXT && !it.locked })
        assertEquals(mapOf("music_prev" to 110, "music_current" to 135, "music_next" to 179,
            "music_no_lyrics" to 140), rows.associate { it.id to scene.world.getValue(it.id).y })

        val track = music.copy(
            snapshot = music.snapshot.copy(positionMs = 5_000L, lyricsRevision = 1L),
            lyrics = listOf(L31LyricLine(0, "前"), L31LyricLine(5_000, "中"), L31LyricLine(10_000, "后")),
        )
        val frame = LiveScene(shared)
        fun shown() = frame.normal.filter { it.parentId == lyrics.id }.map { it.id }
        frame.update(car, 0L, music = music)
        assertEquals(listOf("music_no_lyrics"), shown())
        frame.update(car, 200L, music = track)
        val three = listOf("music_prev", "music_current", "music_next")
        assertEquals(three, shown())
        frame.update(car.copy(activeLamps = listOf("vehicle_fault")), 400L, music = track)
        assertTrue(shown().isEmpty())
        frame.update(car, 600L, music = track)
        assertEquals(three, shown())
    }

    @Test fun editableBayRespondsToPrefsAndAcknowledgmentWithoutAnotherMediaFrame() {
        val theme = OfficialTemplates.create(NAV_BAY)
        assertTrue(theme.usesNavBay && ThemePages(theme).pageKeysControlPanel)
        val frame = LiveScene(theme)
        var now = 1000L
        fun test(state: StandardVehicleState, prefs: L31VisualPrefs, wantMusic: Boolean, wantTrip: Boolean) {
            now += 100
            assertTrue(frame.update(state, now, music = music, prefs = prefs))
            assertEquals(wantMusic, frame.normal.any { it.binding == "media_title" })
            assertEquals(wantTrip, frame.normal.any { it.binding == "trip_km" })
            val detail = !wantMusic && !wantTrip && L31AuroraWingLogic.isCritical(state)
            val tires = !wantMusic && !wantTrip && !detail
            val reminder = (wantMusic || wantTrip) && L31AuroraWingLogic.hasAlert(state)
            assertFalse(frame.normal.any { it.visual == SpecialTemplates.BAY_ALERTS })
            assertEquals(detail, frame.normal.any { it.binding == "alert.item.0" })
            assertEquals(if (tires) 4 else 0, frame.normal.count { it.binding.startsWith("tire_kpa_") })
            assertEquals(reminder, frame.normal.any { it.binding == "alert.summary" })
            val editor = EditorScene(theme.scene, state, emptySet(), LampView.SIMULATED,
                emptySet(), music = music, now = now, prefs = prefs)
            assertEquals(wantMusic, editor.items.any { it.widget.binding == "media_title" })
            assertEquals(wantTrip, editor.items.any { it.widget.binding == "trip_km" })
            assertEquals(detail, editor.items.any { it.widget.binding == "alert.item.0" })
            assertEquals(tires, editor.items.any { it.widget.binding == "tire_kpa_0" })
            assertEquals(reminder, editor.items.any { it.widget.binding == "alert.summary" })
        }
        test(car, L31VisualPrefs(), true, false)
        test(car, tripPrefs, false, true)
        val tire = car.copy(activeLamps = listOf("tire_pressure"))
        test(tire, tripPrefs, false, false)
        val manual = tripPrefs.copy(manualPanelAlerts = L31AuroraWingLogic.panelAlerts(tire))
        test(tire, manual, false, true)
        test(tire.copy(activeLamps = listOf("tire_pressure", "vehicle_fault")), manual, false, false)
        test(car, L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS), false, false)
        test(car, L31VisualPrefs(), true, false)
        frame.update(car, now + 200, music = null)
        assertFalse(frame.normal.any { it.binding == "media_title" })
    }

    @Test fun splitTopBarsKeepOriginalProtectedLampPass() {
        for (kind in listOf(NAV_TOP_BAR, SAFETY_BAR)) {
            val theme = OfficialTemplates.create(kind)
            val frame = LiveScene(theme)
            frame.update(car, 0L)
            assertTrue(frame.safety.any { it.binding == "clock" })
            assertEquals(listOf(kind), frame.ultraSafety.map { it.component })
            assertEquals(4, theme.portableManifest().minRuntime)
            assertEquals(2, theme.copy(widgets = listOf(kind.create("old", 1280, 480))).portableManifest().minRuntime)
        }
    }

    @Test fun panelConditionsAlsoWorkAsStandaloneRules() {
        val condition = "media:bay.trip"
        val title = ThemeWidget("panel", "行程", WidgetType.TEXT, 0, 0, 200, 44, format = "行程")
        val item = title.copy(effects = WidgetEffects(states = listOf(
            StateStyle(conditions = listOf(condition), format = "行程页"),
        )))
        for (w in listOf(title.copy(condition = condition), item)) {
            val theme = ThemePackage(ThemeManifest("custom", "副舱条件"), listOf(w))
            assertTrue(ThemePages(theme).pageKeysControlPanel)
            assertTrue(theme.usesOfficialWidgets)
            assertEquals(4, theme.portableManifest().minRuntime)
            val frame = LiveScene(theme)
            frame.update(car, 1000L, music = music)
            assertTrue(frame.update(car, 1010L, music = music, prefs = tripPrefs))
            assertEquals(listOf(w.id), frame.normal.map { it.id })
        }
    }

    @Test fun expandedBayIsPortableAndNeverTakesLayoutPageKeys() {
        val theme = OfficialTemplates.create(NAV_BAY)
        val flat = theme.copy(widgets = ThemePackage.parseWidgets(theme.toLayoutJson(), 2),
            componentRoots = emptySet())
        assertTrue(ThemePages(flat).pageKeysControlPanel)
        assertTrue(flat.widgets.any { it.condition == "media:bay.music" })
        assertTrue(flat.widgets.any { it.condition == "media:bay.trip" })
        assertEquals(4, flat.portableManifest().minRuntime)
        assertTrue(flat.widgets.none { it.pageFilter >= 0 })
        val separatePage = ThemeWidget("test", "分页内容", WidgetType.TEXT, 0, 0, 96, 24, pageFilter = 0, format = "0")
        assertFalse(ThemePages(flat.copy(widgets = flat.widgets + separatePage)).pageKeysControlPanel)
    }
}
