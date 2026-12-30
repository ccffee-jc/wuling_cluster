package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.*
import org.wulingcluster.theme.ClusterComponent.*

/** Compare the independent foreground regions of the original renderer and the fully serialized tree. */
class NavigationFidelityCanvasTest {
    private val now = 1300L
    private val car = StandardVehicleState(modelId = "F510S", vehicleFresh = true)
    private val guide = NavGuideData(
        curRoadName = "测试公路", nextRoadName = "东站", segRemainDis = 300, nextSegRemainDis = 210,
        turnIcon = 2, nextNextTurnIcon = 3, limitedSpeed = 80, sapaName = "西站", sapaDist = 2100,
        routeRemainDis = 16500, routeRemainTime = 1200, etaText = "14:53", expiresAtElapsedMs = 7000,
    )
    private val traffic = NavTrafficLightData(
        dir = 1, status = 1, redCountDownSec = 34, anchorElapsedMs = 1000, expiresAtElapsedMs = 3000,
        items = listOf(NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 34)),
    )
    private val route = ClusterNavSnapshot(mode = NavMode.NAVIGATING, guide = guide, trafficLight = traffic)

    private inner class Compare(val kind: ClusterComponent) : AutoCloseable {
        private val raw = ThemePackage(
            ThemeManifest("native", kind.label, width = kind.width, height = kind.height),
            listOf(kind.create("component", kind.width, kind.height)),
        )
        private val flat = OfficialTemplates.convert(raw, "component", "F510S").let {
            ThemePackage(it.portableManifest(), ThemePackage.parseWidgets(it.toLayoutJson(), 2))
        }
        private val a = Bitmap.createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
        private val b = Bitmap.createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
        private val renderer = ThemeCanvasRenderer().apply {
            setL31VisualPrefs(L31VisualPrefs(colorTone = L31ColorTone.BLUE, subPanelMode = L31SubPanelMode.MUSIC))
        }
        private val oldBindings = BindingFrame.current
        private val oldMusic = ThemeMediaState.current
        fun render(nav: ClusterNavSnapshot, dark: Boolean, media: L31MusicDataSource? = null,
            state: StandardVehicleState = car) {
            renderer.setL31MusicDataSource(media)
            fun paint(pkg: ThemePackage, image: Bitmap) {
                image.eraseColor(Color.TRANSPARENT)
                renderer.preview(Canvas(image), pkg, state.copy(themeDark = dark), elapsedMs = now, navSnapshot = nav)
            }
            paint(raw.originalInstrument(), a)
            paint(flat, b)
        }
        fun region(label: String, x: Int, y: Int, width: Int, height: Int, expectEmpty: Boolean = false) {
            val src = IntArray(width * height)
            val dst = IntArray(src.size)
            a.getPixels(src, 0, width, x, y, width, height)
            b.getPixels(dst, 0, width, x, y, width, height)
            val ink = src.count { Color.alpha(it) > 32 }
            if (expectEmpty) assertTrue("unexpected content in $label", src.all { Color.alpha(it) == 0 })
            else assertTrue("empty reference $label", ink > 15)
            val delta = src.indices.filter { src[it] != dst[it] }
            val detail = delta.take(6).joinToString { i ->
                "(${x + i % width},${y + i / width}) ${src[i].toUInt().toString(16)}->${dst[i].toUInt().toString(16)}"
            }
            assertTrue("$label changed ${delta.size} pixels (ink=$ink) $detail", delta.isEmpty())
        }
        override fun close() {
            renderer.clearCache()
            BindingFrame.current = oldBindings
            ThemeMediaState.current = oldMusic
            a.recycle()
            b.recycle()
        }
    }

    @Test fun editableClockAndModeKeepOriginalSpacingAndBaseline() {
        for (kind in listOf(NAV_TOP_BAR, SAFETY_BAR)) Compare(kind).use { pair ->
            for (dark in listOf(true, false)) {
                pair.render(ClusterNavSnapshot.EMPTY, dark, state = car.copy(clockText = "09:21", driveMode = "P"))
                pair.region("$kind clock", 16, 6, 100, 40)
                if (kind == NAV_TOP_BAR) pair.region("mode", 732, 17, 76, 26)
                pair.render(ClusterNavSnapshot.EMPTY, dark, state = car.copy(clockText = "", vehicleFresh = false))
                pair.region("$kind clock fallback", 16, 6, 100, 40)
            }
        }
    }

    @Test fun turnAndSubsequentManeuverShareTheSameNativeScale() {
        Compare(NAVIGATION).use { pair ->
            for (dark in listOf(true, false)) {
                pair.render(route, dark)
                pair.region("turn", 12, 4, 332, 96)
                pair.region("next maneuver", 12, 108, 84, 40)
                pair.region("traffic lights", 356, 4, 152, 96)
                pair.region("limit sign", 240, 108, 40, 40)
                pair.region("trip", 12, 280, 224, 28)
                pair.region("service", 344, 280, 160, 28)
                pair.render(route, dark, state = car.copy(faultPopupId = 12, adasPopupId = 2))
                pair.region("road warning", 12, 152, 496, 48)
                pair.render(route.copy(mode = NavMode.CRUISE, trafficLight = traffic.copy(
                    items = traffic.items + NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 15))), dark)
                pair.region("cruise signals", 12, 44, 496, 56)
                pair.render(ClusterNavSnapshot.EMPTY, dark)
                pair.region("standby title area", 108, 18, 304, 24, expectEmpty = true)
                pair.region("standby compass and car", 12, 44, 496, 232)
            }
        }
    }

    @Test fun spectrumAndProgressFollowTheSamePlaybackClock() {
        Compare(NAV_BAY).use { pair ->
            for (playing in listOf(true, false)) {
                val media = object : L31MusicDataSource {
                    val value = L31MusicRenderState(snapshot = L31MusicSnapshot(
                        title = "测试", artist = "歌手", hasTrack = true, bridgeAvailable = true,
                        playbackState = if (playing) L31MusicSnapshot.PLAYBACK_PLAYING else L31MusicSnapshot.PLAYBACK_PAUSED,
                        positionMs = 12000, durationMs = 170000, positionCapturedElapsedMs = 1100,
                    ), stateVersion = if (playing) 1 else 2)
                    override fun snapshotMusic() = value
                    override fun musicStateVersion() = value.stateVersion
                }
                pair.render(ClusterNavSnapshot.EMPTY, true, media)
                pair.region("spectrum", 252, 35, 52, 24)
                pair.region("progress and glow", 76, 88, 228, 16)
            }
        }
    }

    @Test fun bayThumbnailPreservesTheWholeCoverInsideItsEditableBorder() {
        val cover = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            Canvas(this).drawRect(0f, 0f, 14f, 64f, android.graphics.Paint().apply { color = Color.YELLOW })
        }
        try {
            val media = object : L31MusicDataSource {
                val value = L31MusicRenderState(snapshot = L31MusicSnapshot(title = "测试", artist = "音乐",
                    hasTrack = true, bridgeAvailable = true, playbackState = L31MusicSnapshot.PLAYBACK_PLAYING),
                    stateVersion = 1, coverBitmap = cover, coverRevision = 1)
                override fun snapshotMusic() = value
                override fun musicStateVersion() = value.stateVersion
            }
            Compare(NAV_BAY).use { pair ->
                pair.render(ClusterNavSnapshot.EMPTY, true, media)
                pair.region("cover interior", 3, 38, 64, 46)
            }
        } finally {
            cover.recycle()
        }
    }
}
