package org.wulingcluster.theme

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.StandardVehicleState

class LyricBindingsTest {
    private val before = ThemeMediaState.current
    private val frame = BindingFrame.current
    private val car = StandardVehicleState(vehicleFresh = false)
    private val rows = List(9) { L31LyricLine(it * 1000L, "第${it + 1}行") }
    private val paused = L31MusicRenderState(
        L31MusicSnapshot(hasTrack = true, positionMs = 4000, durationMs = 12000,
            playbackState = L31MusicSnapshot.PLAYBACK_PAUSED),
        lyrics = rows,
    )
    private fun line(offset: Int) = ThemeWidget(
        "row${offset + 4}", LyricBindings.label(offset), WidgetType.TEXT, 0, (offset + 4) * 40, 220, 36,
        binding = LyricBindings.key(offset),
    )
    private fun layout(vararg children: ThemeWidget) =
        ThemePackage(ThemeManifest("lyric", "歌词"), children.toList())

    @After fun restore() {
        ThemeMediaState.current = before
        BindingFrame.current = frame
    }

    @Test fun nineTextSignalsRoundTripAndAppearInTheInspector() {
        val offsets = -4..4
        val nodes = offsets.map(::line)
        val doc = layout(*nodes.toTypedArray())
        val ids = nodes.map { Signals.wire(it.binding) }
        assertEquals(listOf(
            "media.lyric_prev_4", "media.lyric_prev_3", "media.lyric_prev_2", "media.lyric_prev",
            "media.lyric_current", "media.lyric_next", "media.lyric_next_2", "media.lyric_next_3",
            "media.lyric_next_4",
        ), ids)
        for ((idx, id) in ids.withIndex()) {
            assertEquals(idx - 4, LyricBindings.offset(id))
            assertEquals(idx - 4, LyricBindings.offset(Signals.legacy(id)))
            assertTrue(validThemeCondition("has:$id"))
            assertTrue(validThemeCondition("missing:$id"))
            assertFalse(validThemeCondition("gt:$id:0"))
        }
        assertFalse(validThemeCondition("has:media.lyric_prev_5"))
        assertNull(LyricBindings.offset("media.lyric_index"))
        assertNull(LyricBindings.offset("media.lyric_next_1"))
        assertEquals(nodes, ThemePackage.parseWidgets(doc.toLayoutJson(), 2))
        val results = SignalReadings.sample(car, ClusterNavSnapshot.EMPTY, paused, 1000L, ids)
        assertEquals(rows.map { it.text }, results.map { it.value })
        assertTrue(results.none { it.numeric })
        BindingFrame.preview(doc, null, 120000L, paused, car)
        assertEquals(rows.map { it.text }, nodes.map { resolveBindingText(it, car) })
    }

    @Test fun introAndDuplicateTimestampsUseTheNativeBaySelectionWithoutChangingSourceNumbers() {
        val doc = layout(line(0))
        val source = paused.copy(lyrics = listOf(
            L31LyricLine(1000, "  甲  "), L31LyricLine(2000, " "),
            L31LyricLine(3000, "旧乙"), L31LyricLine(3000, "乙"), L31LyricLine(6000, "丙"),
        ))
        val bay = NavBayLyrics()
        fun seek(ms: Long): BindingFrame {
            val value = source.copy(snapshot = source.snapshot.copy(positionMs = ms))
            bay.select(value, ms)
            BindingFrame.preview(doc, null, ms, value)
            assertEquals(listOf(bay.prev, bay.current, bay.next),
                (-1..1).map { resolveBindingText(line(it), car) })
            return BindingFrame.current
        }
        val intro = seek(0)
        assertNull(intro.number("media.lyric_index"))
        assertNull(intro.number("media.lyric_progress"))
        assertEquals("甲", ThemeMediaState.lyricCurrent)
        assertEquals("丙", resolveBindingText(line(2), car))
        assertEquals(0f, bay.offsetPx(100f, false), 0f)
        val mid = seek(4500)
        assertEquals("乙", ThemeMediaState.lyricCurrent)
        assertEquals("甲", ThemeMediaState.lyricPrev)
        assertEquals(5f, mid.number("media.lyric_count")!!, 0f)
        assertEquals(4f, mid.number("media.lyric_index")!!, 0f)
        assertEquals(50f, mid.number("media.lyric_progress")!!, 0f)
        seek(6000)
        assertTrue(VisibilityRule("missing:media.lyric_next").matches(car))
        assertEquals("", resolveBindingText(line(4), car))
        seek(1500)
        assertTrue(VisibilityRule("has:media.lyric_next_2").matches(car))
        assertEquals("", resolveBindingText(line(-2), car))
    }

    @Test fun aSingleRevisedFarLineOnlyDamagesThatNodeAndNeverLeaksIntoTheNextTrack() {
        val nodes = (-4..4).map { if (it == 0) line(it).copy(condition = "media:lyrics") else line(it) }
        val live = LiveScene(layout(*nodes.toTypedArray()))
        assertTrue(live.update(car, 1000, music = paused))
        assertFalse(live.update(car, 2000, music = paused))
        val changed = paused.copy(lyrics = rows.dropLast(1) + L31LyricLine(8000L, "新行"))
        assertTrue(live.update(car, 2100, music = changed))
        assertEquals(setOf(line(4).id), buildSet<String> {
            live.dirtyWidgets { node, _, _ -> add(node.id) }
        })
        assertEquals("新行", resolveBindingText(line(4), car))
        val loading = paused.copy(snapshot = paused.snapshot.copy(trackRevision = 2), lyrics = emptyList())
        assertTrue(live.update(car, 2200, music = loading))
        assertFalse(VisibilityRule("media:lyrics").matches(car))
        val single = loading.copy(lyrics = listOf(L31LyricLine(0L, "单句")))
        assertTrue(live.update(car, 2300, music = single))
        assertEquals("单句", resolveBindingText(line(0), car))
        assertTrue((-4..4).filterNot { it == 0 }.all { resolveBindingText(line(it), car).isEmpty() })
        assertTrue(live.update(car, 2400, music = paused.copy(snapshot = paused.snapshot.copy(hasTrack = false))))
        assertFalse(VisibilityRule("has:media.lyric_current").matches(car))
    }

    @Test fun onlyAHiddenParentOrStateCanSubscribeToThePlaybackClock() {
        val playing = paused.copy(snapshot = paused.snapshot.copy(
            positionMs = 0, positionCapturedElapsedMs = 1000L, playbackSpeed = 2f,
            playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
        ))
        val parent = ThemeWidget("group", "", WidgetType.GROUP, 0, 0, 240, 400, condition = "has:media.lyric_prev_4")
        val child = line(0).copy(parentId = parent.id, binding = "", format = "已过四句")
        val hiddenByState = line(1).copy(binding = "", format = "末尾", effects = WidgetEffects(
            hideDefault = true, states = listOf(StateStyle(listOf("missing:media.lyric_next_4"))),
        ))
        for ((scene, timestamp) in listOf(LiveScene(layout(parent, child)) to 3000L,
                LiveScene(layout(hiddenByState)) to 3500L)) {
            scene.update(car, 1000L, music = playing)
            assertTrue(scene.normal.isEmpty())
            assertTrue(scene.mediaTickVisible)
            assertTrue(scene.update(car, timestamp, music = playing))
            assertEquals(1, scene.normal.size)
        }
    }

    @Test fun overflowOnlyAnimatesDuringPlaybackAndResumesAfterSeeks() {
        val current = line(0).copy(
            visual = BasicTemplates.SYNCED_LYRIC,
            effects = WidgetEffects(motions = listOf(WidgetMotion(EffectKind.SCROLL, durationMs = 5800))),
        )
        val live = LiveScene(layout(current))
        val music = paused.copy(snapshot = paused.snapshot.copy(
            positionMs = 4_350, positionCapturedElapsedMs = 1000, playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
        ))
        live.update(car, 1000L, music = music)
        val effect = requireNotNull(live.effect(current.id))
        assertFalse(live.needsMotionFrames)
        effect.scrolling = true // Canvas measured a long line.
        assertTrue(live.needsMotionFrames)
        val first = effect.frame!!.scroll!!
        assertTrue(live.update(car, 1033L, music = music))
        assertTrue(effect.frame!!.scroll!! > first)
        val stopped = paused.copy(snapshot = paused.snapshot.copy(positionMs = 4383))
        live.update(car, 1050L, music = stopped)
        assertFalse(live.needsMotionFrames)
        assertTrue(live.update(car, 1150L, music = stopped.copy(snapshot = stopped.snapshot.copy(positionMs = 4250))))
        assertTrue(effect.frame!!.scroll!! < first)
        assertFalse(live.needsMotionFrames)
        live.update(car, 1200L, music = music)
        assertTrue(live.needsMotionFrames)
        live.update(car, 1610L, music = music)
        assertFalse(live.needsMotionFrames)
        live.update(car, 1850L, music = music)
        assertEquals("第6行", ThemeMediaState.lyricCurrent)
    }
}
