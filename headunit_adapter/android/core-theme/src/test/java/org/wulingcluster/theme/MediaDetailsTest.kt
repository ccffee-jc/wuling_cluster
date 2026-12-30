package org.wulingcluster.theme

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class MediaDetailsTest {
    private val car = StandardVehicleState(modelId = "F510S")
    private val previous = BindingFrame.current
    private val media = ThemeMediaState.current
    private val song = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            hasTrack = true, title = "演示", artist = "车机", durationMs = 60_000,
            positionMs = 15_000, positionCapturedElapsedMs = 1000, playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
        ),
        stateVersion = 1,
    )

    @After fun restore() {
        BindingFrame.current = previous
        ThemeMediaState.current = media
    }

    private fun rendered(kind: ClusterComponent, source: L31MusicRenderState?): Map<String, EffectFrame> {
        val doc = ThemePackage(ThemeManifest("test", "测试"), BasicTemplates.children(kind))
        BindingFrame.preview(doc, null, 1000, source)
        return doc.scene.ordered.filter { it.effects != null && doc.scene.shown(it, car) }
            .mapNotNull { w -> EffectPlayer().resolve(w, car, 1000L) }.associateBy { it.widget.id }
    }

    @Test fun playbackIndicatorsAndFallbacksAreIndependentEditableNodes() {
        val active = rendered(MUSIC, song)
        val bars = active.values.filter { it.widget.visual == BasicTemplates.BEAT_BAR }
        assertEquals(5, bars.size)
        assertEquals((0..4).toList(), bars.map { it.widget.paramsValue.int("barIndex", -1) })
        assertTrue(bars.all { it.widget.binding == "media_position_ms" })
        assertTrue("lyrics_missing" in active)
        assertFalse("song_pause_0" in active)
        assertEquals(73f, active.getValue("time_progress_tip").tx, .001f)
        assertEquals(4, active.keys.count { it.startsWith("album_ring_") })
        assertEquals(3f, playbackBarHalfHeight(0, 0), 0f)
        assertNotEquals(playbackBarHalfHeight(0, 0), playbackBarHalfHeight(600, 0))
        val paused = rendered(MUSIC, song.copy(snapshot = song.snapshot.copy(
            playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
        )))
        assertFalse(paused.values.any { it.widget.visual == BasicTemplates.BEAT_BAR })
        assertTrue("song_pause_0" in paused && "song_pause_1" in paused)
        val stream = rendered(MUSIC_PROGRESS, song.copy(snapshot = song.snapshot.copy(durationMs = 0)))
        assertTrue("track" in stream)
        assertFalse("progress_tip" in stream)
        val empty = rendered(MUSIC, null)
        assertFalse("song_pause_0" in empty || "lyrics_missing" in empty || "time_track" in empty)
    }

    @Test fun lyricScrollFollowsSeekAndPauseAndRestartsAtTheNextSentence() {
        val doc = ThemePackage(ThemeManifest("test", "测试"), BasicTemplates.children(LYRICS))
        val current = doc.widgets.single { it.id == "current" }
        val player = EffectPlayer()
        val music = song.copy(
            lyrics = listOf(L31LyricLine(12_000, "甲"), L31LyricLine(18_000, "乙")),
            snapshot = song.snapshot.copy(playbackState = L31MusicSnapshot.PLAYBACK_PAUSED),
        )
        fun phase(now: Long, position: Long): Float {
            BindingFrame.preview(doc, null, now, music.copy(snapshot = music.snapshot.copy(positionMs = position)))
            return requireNotNull(player.resolve(current, car, now)?.scroll)
        }
        assertEquals(.5f, phase(1_000L, 15_000L), .001f)
        assertEquals(.5f, phase(2_500L, 15_000L), .001f)
        assertTrue(phase(3_000L, 17_000L) > .5f)
        assertTrue(phase(4_000L, 18_000L) < .2f)
        // An ordinary text's scroll remains a repeating editor-defined animation.
        val normal = current.copy(visual = "")
        assertEquals(.25f, player.resolve(normal, car, 1450)!!.scroll!!, .001f)
    }

    @Test fun originalAccentPropagatesToEveryTintedPartAndSurvivesTheLayoutCodec() {
        for (kind in listOf(MUSIC, TRACK, MUSIC_PROGRESS, TRIP)) {
            val source = kind.create("old", 1280, 480).copy(accentColor = "#DB4723", modeTint = true)
            val doc = ThemePackage(ThemeManifest("test", "测试"), BasicTemplates.children(kind, source))
            val converted = ThemePackage.parseWidgets(doc.toLayoutJson(), 2)
            val targets = converted.filter { it.modeTint }
            val expected = when (kind) { MUSIC -> 7; TRACK -> 5; MUSIC_PROGRESS -> 2; else -> 1 }
            assertEquals(kind.name, expected, targets.size)
            assertTrue(targets.all { it.accentColor == source.accentColor })
            assertEquals(doc.widgets, converted)
        }
    }

    @Test fun onlyParkingUsesTheParkingGlyph() {
        val doc = ThemePackage(ThemeManifest("test", "测试"), BasicTemplates.children(NAV_SERVICE))
        fun icons(code: Int): Set<String> {
            val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING,
                guide = NavGuideData(sapaName = "前方设施", sapaDist = 280, sapaType = code, expiresAtElapsedMs = 3000))
            BindingFrame.current = BindingFrame(nav, 1000L)
            return doc.scene.ordered.filter { it.parentId == "icon" && doc.scene.shown(it, car) }
                .map { it.id }.toSet()
        }
        assertEquals(setOf("icon_frame", "icon_parking"), icons(4))
        assertEquals(setOf("icon_roof", "icon_wall", "icon_door"), icons(1))
        assertEquals(icons(0), icons(99))
    }

    @Test fun editableFooterKeepsCompactDistanceAndCrossDayEta() {
        val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING, guide = NavGuideData(
            routeRemainDis = 15_800, sapaName = "测试服务区", sapaDist = 3200,
            etaText = "预计明天 9:05 到达", expiresAtElapsedMs = 3000,
        ))
        BindingFrame.current = BindingFrame(nav, 1000L)
        for (visual in listOf("", NavigationPart.FOOTER)) {
            fun read(kind: ClusterComponent, id: String): String {
                val source = kind.create("source", kind.width, kind.height).copy(visual = visual)
                return resolveBindingText(BasicTemplates.children(kind, source).single { it.id == id }, car)
            }
            assertEquals("3.2km", read(NAV_SERVICE, "distance"))
            assertEquals("15km", read(NAV_TRIP, "distance"))
            assertEquals("+1 09:05", read(NAV_TRIP, "eta"))
        }
    }
}
