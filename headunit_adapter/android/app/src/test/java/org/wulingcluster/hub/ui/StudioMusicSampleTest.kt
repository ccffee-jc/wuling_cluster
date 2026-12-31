package org.wulingcluster.hub.ui

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.*

class StudioMusicSampleTest {
    @After fun reset() = ThemeMediaState.reset()

    private val offsets = -4..4
    private val doc = ThemePackage(ThemeManifest("demo", "测试"), offsets.map { offset ->
        val key = LyricBindings.key(offset)
        ThemeWidget("row${offset + 4}", LyricBindings.label(offset), WidgetType.TEXT, 0,
            (offset + 4) * 32, 400, 32, binding = key, condition = "has:${Signals.wire(key)}")
    })

    private fun visible(sample: StudioMusicSample?): List<Int> {
        val editor = EditorScene(
            doc.scene, StandardVehicleState(), emptySet(), LampView.SIMULATED, emptyList(),
            music = sample?.snapshotMusic(), now = ComponentSamples.PREVIEW_TIME_MS,
        )
        return offsets.filter { editor.shown("row${it + 4}") }
    }

    @Test fun relativeRowsTrackIntroMiddleEndingAndSeekingBackwards() {
        val sample = StudioMusicSample()
        assertEquals(sample.snapshotMusic(), ComponentSamples.music.snapshotMusic())
        assertTrue(sample.snapshotMusic().lyrics.size >= 15)
        assertEquals((0..4).toList(), visible(sample.seek(0)))
        assertEquals((0..4).toList(), visible(sample.seek(StudioMusicSample.FIRST)))
        assertEquals(offsets.toList(), visible(sample))
        assertEquals("当前歌词高亮预览", ThemeMediaState.lyricCurrent)
        assertEquals((-4..0).toList(), visible(sample.seek(StudioMusicSample.LAST)))
        assertEquals(offsets.toList(), visible(sample.seek(StudioMusicSample.MIDDLE)))
    }

    @Test fun togglingExamplesDoesNotLeakRowsOrChangeTheTheme() {
        val studio = StudioState(doc)
        studio.openMusicSimulation()
        assertTrue(studio.showMusicControls)
        studio.musicDemo = StudioMusicSample(LyricSample.LONG)
        assertEquals(offsets.toList(), visible(studio.sampleMusic))
        assertTrue(ThemeMediaState.lyricCurrent.length > 25)
        studio.musicDemo = StudioMusicSample(LyricSample.SINGLE)
        assertEquals(listOf(0), visible(studio.sampleMusic))
        assertEquals(0L, studio.musicDemo.snapshotMusic().lyrics.single().timeMs)
        studio.musicDemo = StudioMusicSample(LyricSample.MISSING)
        assertTrue(visible(studio.sampleMusic).isEmpty())
        assertTrue(ThemeMediaState.hasTrack)
        studio.previewMusic = false
        assertTrue(visible(studio.sampleMusic).isEmpty())
        assertFalse(ThemeMediaState.hasTrack)
        assertSame(doc, studio.doc)
        assertFalse(studio.canUndo)
        assertFalse(studio.dirty)
    }

    @Test fun previewClockPausesAndStopsAtEndAndDoesNotMutateOtherSessions() {
        val initial = StudioMusicSample()
        assertSame(initial, initial.advance(5_000L))
        val playing = initial.togglePlayback().advance(5_000L)
        val snapshot = playing.snapshotMusic().snapshot
        assertEquals(L31MusicSnapshot.PLAYBACK_PLAYING, snapshot.playbackState)
        assertEquals(95_000L, snapshot.estimatePositionMs(ComponentSamples.PREVIEW_TIME_MS))
        visible(playing)
        assertEquals("下一行歌词示例", ThemeMediaState.lyricCurrent)
        assertEquals(90_000L, ComponentSamples.music.snapshotMusic().snapshot.positionMs)
        val paused = playing.togglePlayback()
        assertSame(paused, paused.advance(500L))
        assertEquals(0L, paused.seek(-1L).positionMs)
        val end = playing.advance(StudioMusicSample.DURATION)
        assertFalse(end.playing)
        assertEquals(StudioMusicSample.DURATION, end.positionMs)
        assertEquals(0L, end.togglePlayback().positionMs)
    }
}
