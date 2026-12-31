package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_BAY

/** Exercise the actual studio sample and portable V2 layout. The expected paints below
 * are independent of both render paths, which now share a single component definition. */
class StaticComponentCanvasTest {
    @get:Rule val folder = TemporaryFolder()
    private val oldBindings = BindingFrame.current
    private val oldMusic = ThemeMediaState.current
    private val now = 60_000L
    private val car = StandardVehicleState(
        modelId = "F510S", vehicleFresh = true, speedKmh = 86, gear = "D", themeDark = true,
        powertrain = "PHEV", powertrainCode = 1, tripKm = 38.6, odoKm = 38276, hevOdoKm = 9200,
        powerPct = 24, powerKw = 18, clockText = "09:21", soc = 73, fuelBars = 68,
        driverAssist = DriverAssistState((2L shl 19) or (108L shl 8) or (1L shl 5), 0L),
    )
    private val music = L31VisualPrefs(subPanelMode = L31SubPanelMode.MUSIC)
    private val paused = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            title = "曲目名称示例", artist = "歌手名称示例", hasTrack = true,
            playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
            positionMs = 90_000L, durationMs = 225_000L, bridgeAvailable = true,
            sourcePkg = "local.preview", lyricsRevision = 1L,
        ),
        lyrics = listOf(
            L31LyricLine(80_000L, "上一行歌词示例"),
            L31LyricLine(89_000L, "当前歌词高亮预览"),
            L31LyricLine(94_000L, "下一行歌词示例"),
        ),
        stateVersion = 1,
    )
    private var media = paused
    private val renderer = ThemeCanvasRenderer().apply {
        setL31MusicDataSource(object : L31MusicDataSource {
            override fun snapshotMusic() = media
            override fun musicStateVersion() = media.stateVersion
        })
    }
    private val original = ThemePackage(
        ThemeManifest("test_bay", "副舱", width = 304, height = 220),
        listOf(NAV_BAY.create("bay", 304, 220)),
    )
    private val split by lazy { OfficialTemplates.convert(original, "bay", car.modelId) }

    @After fun release() {
        renderer.clearCache()
        BindingFrame.current = oldBindings
        ThemeMediaState.current = oldMusic
    }

    private fun share(theme: ThemePackage): ThemePackage {
        val archive = ThemeArchive(folder.newFolder())
        val bytes = ByteArrayOutputStream()
        archive.exportZip(theme, bytes)
        return archive.importZip(bytes.toByteArray().inputStream()).also {
            assertTrue(it.componentRoots.isEmpty() && it.componentDesign.isEmpty())
            assertEquals(theme.widgets, it.widgets)
        }
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    private fun draw(
        theme: ThemePackage, state: StandardVehicleState = car, prefs: L31VisualPrefs = music,
        nav: ClusterNavSnapshot = ClusterNavSnapshot.EMPTY,
    ): IntArray {
        val image = Bitmap.createBitmap(theme.manifest.width, theme.manifest.height, Bitmap.Config.ARGB_8888)
        return try {
            renderer.setL31VisualPrefs(prefs)
            renderer.preview(Canvas(image), theme, state, elapsedMs = now, navSnapshot = nav, navRoadFrozenPhase = 0f)
            image.pixels()
        } finally {
            image.recycle()
        }
    }

    private data class Swatch(val tone: L31ColorTone, val dark: Boolean, val center: Int, val slot: Int, val sub: Int)
    private val colors = listOf(
        Swatch(L31ColorTone.GOLD, true, 0xfff3d29a.toInt(), 0xff293b46.toInt(), 0xffa9bbcb.toInt()),
        Swatch(L31ColorTone.BLUE, true, 0xff92d7ff.toInt(), 0xff263f54.toInt(), 0xffa6bfd4.toInt()),
        Swatch(L31ColorTone.BLUE, false, 0xff005a89.toInt(), 0xffb9cfdf.toInt(), 0xff405b70.toInt()),
        Swatch(L31ColorTone.GOLD, false, 0xff795414.toInt(), 0xffbfcdd5.toInt(), 0xff455a69.toInt()),
    )

    private fun assertPausedPalette(pixels: IntArray, swatch: Swatch, artistColor: Int = swatch.sub) {
        // Two points outside the last groove. A generic shaded background would change both.
        assertEquals("disc $swatch", swatch.center, pixels[61 * 304 + 35])
        for (y in listOf(32, 90)) assertEquals("slot y=$y $swatch", swatch.slot, pixels[y * 304 + 35])
        fun containsColor(xs: IntRange, ys: IntRange, color: Int) =
            ys.any { y -> xs.any { x -> pixels[y * 304 + x] == color } }
        assertTrue("title $swatch", containsColor(84..239, 29..58, swatch.sub))
        assertTrue("artist $swatch", containsColor(84..239, 61..86, artistColor))
        for (row in listOf(110..134, 137..176, 179..206)) {
            assertTrue("lyric $row $swatch", containsColor(0..240, row, swatch.sub))
        }
    }

    @Test fun pausedStudioSampleKeepsTheActivePaletteAndExplicitArtistEdit() {
        val preset = OfficialTemplates.create(NAV_BAY)
        val received = share(split)
        val edited = share(split.copy(widgets = split.widgets.map {
            if (it.binding == "media_artist") it.copy(colorDark = "#ff00ff") else it
        }))
        for (c in colors) {
            val prefs = music.copy(colorTone = c.tone)
            val state = car.copy(themeDark = c.dark)
            val raw = draw(original, state, prefs)
            assertPausedPalette(raw, c)
            assertArrayEquals("preset $c", raw, draw(preset, state, prefs))
            assertArrayEquals("split $c", raw, draw(split, state, prefs))
            assertArrayEquals("shared $c", raw, draw(received, state, prefs))
            assertPausedPalette(draw(edited, state, prefs), c, if (c.dark) Color.MAGENTA else c.sub)
        }
    }

    @Test fun lyricEllipsisUsesMeasuredWidthAndLeavesScrollingTextIntact() {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f }
        val prefix = "测试"
        val width = paint.measureText(prefix + "…").toInt() + 2
        val line = ThemeWidget("lyric", "歌词", WidgetType.TEXT, 10, 4, width, 52,
            binding = LyricBindings.key(0), overflow = "ellipsis", fontSize = paint.textSize)
        fun frame(w: ThemeWidget) = draw(ThemePackage(ThemeManifest("ellipsis", "省略", width = 320, height = 60), listOf(w)))
        fun reference(text: String) = frame(line.copy(binding = "", format = text, overflow = "clip"))
        media = paused.copy(lyrics = listOf(L31LyricLine(0, prefix + "🚗测试长句")))
        // The remaining space cannot accommodate a supplementary character.
        assertArrayEquals(reference(prefix + "…"), frame(line))
        assertArrayEquals(reference(""), frame(line.copy(width = 1)))
        val scroll = line.copy(visual = BasicTemplates.SYNCED_LYRIC,
            effects = WidgetEffects(motions = listOf(WidgetMotion(EffectKind.SCROLL, durationMs = 5800))))
        assertArrayEquals(frame(scroll.copy(overflow = "clip")), frame(scroll))
        media = paused.copy(lyrics = listOf(L31LyricLine(0, prefix)))
        assertArrayEquals(reference(prefix), frame(line))
    }

    @Test fun editorPaintsTheSameFrameButOnlyExposesRealDocumentIds() {
        val image = Bitmap.createBitmap(304, 220, Bitmap.Config.ARGB_8888)
        val prefs = music.copy(colorTone = L31ColorTone.GOLD)
        val reference = draw(original, car, prefs)
        val received = share(split)
        try {
            for (theme in listOf(original, split, received)) {
                val editor = EditorScene(theme.scene, car, emptySet(), LampView.SIMULATED, emptySet(),
                    music = paused, now = now, prefs = prefs)
                image.eraseColor(Color.TRANSPARENT)
                renderer.renderEditor(Canvas(image), editor, false, elapsedMs = now)
                assertArrayEquals("editor vs preview", reference, image.pixels())
                val hits = editor.hits(35f, 61f)
                assertTrue(hits.isNotEmpty())
                assertTrue(hits.all { it.id in theme.scene.nodes })
                if (theme === original) assertEquals(listOf("bay"), hits.map { it.id })
                else assertTrue(hits.any { it.visual == OfficialBay.CENTER })
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun livePausedSceneRepaintsWithoutAChangeInVehicleOrMedia() {
        val image = Bitmap.createBitmap(304, 220, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val dirty = DirtyRects(304, 220)
        try {
            for (theme in listOf(original, share(split))) {
                val frame = LiveScene(theme)
                val day = car.copy(themeDark = false)
                for ((i, c) in colors.withIndex()) {
                    // Reuse identical inputs when only the tone changes.
                    val state = if (c.dark) car else day
                    val prefs = music.copy(colorTone = c.tone)
                    renderer.setL31VisualPrefs(prefs)
                    assertTrue("no refresh $c", frame.update(state, now + i, music = paused, prefs = prefs))
                    renderer.prepareLive(frame, state, dirty, false)
                    renderer.composeLive(canvas, frame, state, dirty, true) {}
                    assertPausedPalette(image.pixels(), c)
                }
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun realCoverAndPanelOverridesSurviveSplittingAndSharing() {
        val received = share(split)
        val cover = Bitmap.createBitmap(90, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        try {
            media = paused.copy(
                snapshot = paused.snapshot.copy(playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
                    positionCapturedElapsedMs = now),
                stateVersion = 2, coverBitmap = cover, coverRevision = 1,
            )
            fun checkPage(state: StandardVehicleState, mode: L31SubPanelMode): IntArray {
                val prefs = music.copy(subPanelMode = mode)
                val before = draw(original, state, prefs)
                assertTrue("$mode empty", before.any { Color.alpha(it) > 128 })
                assertArrayEquals("split $mode", before, draw(split, state, prefs))
                assertArrayEquals("shared $mode", before, draw(received, state, prefs))
                return before
            }
            val playing = checkPage(car, L31SubPanelMode.MUSIC)
            assertEquals(Color.GREEN, playing[61 * 304 + 35])
            val trip = checkPage(car, L31SubPanelMode.TRIP)
            assertFalse(trip.contains(Color.GREEN))
            assertFalse(trip.contentEquals(checkPage(car.copy(tripKm = 135.4), L31SubPanelMode.TRIP)))
            val warning = car.copy(activeLamps = listOf("tire_pressure"), tireAlert = intArrayOf(4, 0, 0, 0))
            val alert = checkPage(warning, L31SubPanelMode.MUSIC)
            assertFalse(alert.contains(Color.GREEN))
            assertArrayEquals(alert, checkPage(warning, L31SubPanelMode.TRIP))
            assertArrayEquals(playing, checkPage(car, L31SubPanelMode.MUSIC))
        } finally {
            cover.recycle()
        }
    }

    @Test fun nestedAndResizedComponentsPreserveTheWholeFrame() {
        val nav = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            guide = NavGuideData(curRoadName = "测试路", nextRoadName = "滨河路", turnIcon = 2,
                segRemainDis = 530, routeRemainDis = 6200, routeRemainTime = 730, etaText = "10:02",
                limitedSpeed = 80, sapaName = "测试服务区", sapaDist = 1500, expiresAtElapsedMs = now + 3000),
            lanes = NavLaneData(enabled = true, items = List(3) { NavLaneItem(advised = it == 1) }),
        )
        for (kind in OfficialTemplates.kinds) {
            val width = kind.width * 3 / 4 + 1
            val height = kind.height * 4 / 5 + 3
            val parent = ThemeWidget("parent", "外层", WidgetType.GROUP, 7, 9, width + 12, height + 14,
                opacity = 81, condition = "night")
            val child = kind.create("child", kind.width, kind.height).copy(
                parentId = parent.id, anchor = 4, width = width, height = height, x = 2, y = -1,
            )
            val source = ThemePackage(ThemeManifest("test", "嵌套", width = width + 26, height = height + 32),
                listOf(parent, child))
            val split = OfficialTemplates.convert(source, child.id, car.modelId)
            val state = if (kind == ClusterComponent.ALERTS) car.copy(faultPopupId = 12) else car
            val reference = draw(source, state, nav = nav)
            assertTrue("$kind empty", reference.any { Color.alpha(it) > 64 })
            assertArrayEquals(kind.name, reference, draw(split, state, nav = nav))
            val day = state.copy(themeDark = false)
            assertTrue("$kind escaped parent condition", draw(source, day, nav = nav).all { it == 0 })
        }
    }
}
