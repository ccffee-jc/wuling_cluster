package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.Closeable
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** Check the pixels after serialization, including frames with no new player callback. */
class LyricWindowCanvasTest {
    private val car = StandardVehicleState(themeDark = true, vehicleFresh = true)
    private val song = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            title = "测试曲目", hasTrack = true, playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
            durationMs = 12_000, positionMs = 5_000, positionCapturedElapsedMs = 1_000,
            lyricsRevision = 1,
        ),
        lyrics = List(12) { L31LyricLine(it * 1_000L, "模拟行 $it") },
        stateVersion = 1,
    )

    private class Projection(source: ThemePackage) : Closeable {
        private val previous = BindingFrame.current
        private val previousMusic = ThemeMediaState.current
        private val theme = ThemePackage(source.portableManifest(), ThemePackage.parseWidgets(source.toLayoutJson(), 2))
        private val width = theme.manifest.width
        private val height = theme.manifest.height
        private val actual = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val expected = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(actual)
        private val full = Canvas(expected)
        private val prefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.MUSIC)
        private val renderer = ThemeCanvasRenderer().apply { setL31VisualPrefs(prefs) }
        private val reference = ThemeCanvasRenderer().apply { setL31VisualPrefs(prefs) }
        private val baseline = LiveScene(theme)
        val scene = LiveScene(theme)
        val damage = DirtyRects(width, height)

        fun draw(now: Long, car: StandardVehicleState, music: L31MusicRenderState) {
            damage.reset(false)
            if (scene.update(car, now, music = music, prefs = prefs)) {
                renderer.prepareLive(scene, car, damage, false)
                if (damage.full || damage.count > 0) renderer.composeLive(canvas, scene, car, damage, true) {}
            }
            baseline.update(car, now, reset = true, music = music, prefs = prefs)
            reference.prepareLive(baseline, car, DirtyRects(width, height), true)
            reference.renderLive(full, baseline, car, false)
            reference.renderLive(full, baseline, car, true)
            assertTrue("Partial update differs from full render at $now ms", expected.sameAs(actual))
            scene.activateBindings()
        }

        fun pixels(y: Int = 0, rows: Int = height) = IntArray(width * rows).also {
            actual.getPixels(it, 0, width, 0, y, width, rows)
        }

        override fun close() {
            renderer.clearCache()
            reference.clearCache()
            actual.recycle()
            expected.recycle()
            BindingFrame.current = previous
            ThemeMediaState.current = previousMusic
        }
    }

    private fun line(offset: Int, y: Int, height: Int, parent: String = "") = ThemeWidget(
        "line_$offset", "歌词 $offset", WidgetType.TEXT, 0, y, 304, height, parentId = parent,
        fontSize = 16f, binding = LyricBindings.key(offset),
        condition = "has:" + Signals.wire(LyricBindings.key(offset)),
    )

    @Test fun nineRowsFollowPauseSeekAndAnOuterLineRevision() {
        val rows = (-4..4).map { line(it, (it + 4) * 36, 36) }
        val doc = ThemePackage(ThemeManifest("nine", "九行", width = 304, height = 324), rows)
        Projection(doc).use { p ->
            p.draw(1_000, car, song)
            assertEquals(9, p.scene.normal.size)
            for ((i, row) in rows.withIndex()) {
                assertEquals("模拟行 ${i + 1}", resolveBindingText(row, car))
                assertTrue("Empty row $i", p.pixels(row.y, row.height).any { it != Color.BLACK })
            }
            val before = p.pixels()
            p.draw(7_000, car, song)
            assertArrayEquals(before, p.pixels())
            val revised = song.copy(
                snapshot = song.snapshot.copy(lyricsRevision = 2),
                lyrics = song.lyrics.mapIndexed { i, row -> if (i == 9) row.copy(text = "第九行更新") else row },
                stateVersion = 2,
            )
            p.draw(7_100, car, revised)
            assertFalse(p.damage.full)
            assertTrue(p.damage.count > 0)
            assertTrue(p.damage.intersects(0, 288, 304, 324))
            assertFalse(p.damage.intersects(0, 0, 304, 252))
            assertFalse(before.contentEquals(p.pixels()))
            p.draw(7_200, car, revised.copy(snapshot = revised.snapshot.copy(positionMs = 11_000)))
            assertEquals(5, p.scene.normal.size)
            assertTrue(p.pixels(180, 144).all { it == Color.BLACK })
            p.draw(7_300, car, revised.copy(snapshot = revised.snapshot.copy(positionMs = 0)))
            assertEquals(5, p.scene.normal.size)
            assertTrue(p.pixels(0, 144).all { it == Color.BLACK })
        }
    }

    @Test fun onlyTheInheritedNextTwoRuleSubscribesToThePlaybackClock() {
        val group = ThemeWidget("group", "分组", WidgetType.GROUP, 0, 0, 304, 64,
            condition = "has:media.lyric_next_2")
        val child = ThemeWidget("child", "提示", WidgetType.TEXT, 0, 0, 304, 64,
            parentId = group.id, format = "还有两句")
        val theme = ThemePackage(ThemeManifest("rule", "显隐", width = 304, height = 64), listOf(group, child))
        Projection(theme).use { p ->
            val playing = song.copy(snapshot = song.snapshot.copy(
                playbackState = L31MusicSnapshot.PLAYBACK_PLAYING, positionMs = 10_000))
            p.draw(1_000, car, playing)
            assertTrue(p.pixels().all { it == Color.BLACK })
            val sought = playing.copy(snapshot = playing.snapshot.copy(
                positionCapturedElapsedMs = 2_000, positionMs = 9_000))
            p.draw(2_000, car, sought)
            assertTrue(p.pixels().any { it != Color.BLACK })
            assertTrue(p.scene.mediaTickVisible && p.scene.nextBlink <= 3_000)
            p.draw(3_000, car, sought)
            assertTrue(p.pixels().all { it == Color.BLACK })
        }
    }

    @Test fun officialBayRestoresTheUpdatedLyricsAfterCriticalAlert() {
        val original = OfficialTemplates.create(ClusterComponent.NAV_BAY)
        val group = original.widgets.single { it.id == "music_lyrics" }
        val rows = (-2..2).map { line(it, (it + 2) * 22, 22, group.id) }
        val doc = original.copy(widgets = original.widgets.filterNot { it.parentId == group.id } + rows)
        val alert = car.copy(activeLamps = listOf("vehicle_fault"))
        Projection(doc).use { p ->
            p.draw(1_000, car, song)
            assertEquals(5, p.scene.normal.count { it.parentId == group.id })
            val before = p.pixels(group.y, group.height)
            p.draw(1_500, alert, song)
            assertTrue(p.scene.normal.any { it.id == "faults_title" })
            assertFalse(p.scene.normal.any { it.parentId == group.id })
            val duringAlert = p.pixels()
            val sought = song.copy(snapshot = song.snapshot.copy(positionMs = 7_000))
            p.draw(2_000, alert, sought)
            assertArrayEquals(duringAlert, p.pixels())
            p.draw(2_500, car, sought)
            assertEquals(5, p.scene.normal.count { it.parentId == group.id })
            assertFalse(p.scene.normal.any { it.id == "faults_title" })
            assertEquals("模拟行 9", resolveBindingText(rows.last(), car))
            assertFalse(before.contentEquals(p.pixels(group.y, group.height)))
        }
    }
}
