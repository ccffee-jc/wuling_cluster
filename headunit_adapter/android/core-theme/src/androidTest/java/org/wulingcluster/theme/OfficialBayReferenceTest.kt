package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_BAY
import kotlin.math.abs

/** The hard-coded full-dashboard renderer is an independent reference. Comparing an
 * INSTRUMENT with its expansion alone would exercise the same static tree twice. */
class OfficialBayReferenceTest {
    @Test fun pausedRecordAndTripRetainTheDashboardsBaselinesAndColours() {
        val before = BindingFrame.current
        val previousMusic = ThemeMediaState.current
        val studio = ThemeCanvasRenderer()
        val track = L31MusicRenderState(
            snapshot = L31MusicSnapshot(
                title = "曲目名称示例", artist = "歌手名称示例", hasTrack = true, bridgeAvailable = true,
                playbackState = L31MusicSnapshot.PLAYBACK_PAUSED, positionMs = 90_000L, durationMs = 225_000L,
            ),
            lyrics = listOf(L31LyricLine(80_000L, "上一行歌词示例"), L31LyricLine(89_000L, "当前歌词高亮预览"),
                L31LyricLine(94_000L, "下一行歌词示例")),
            stateVersion = 1,
        )
        val a = Bitmap.createBitmap(304, 220, Bitmap.Config.ARGB_8888)
        val b = Bitmap.createBitmap(304, 220, Bitmap.Config.ARGB_8888)
        try {
            studio.setL31MusicDataSource(object : L31MusicDataSource {
                override fun snapshotMusic() = track
                override fun musicStateVersion() = track.stateVersion
            })
            val template = OfficialTemplates.create(NAV_BAY)
            val source = ThemePackage(template.manifest, listOf(NAV_BAY.create("bay", 304, 220)))
            val reference = source.originalInstrument()
            val expanded = ThemePackage(template.portableManifest(), ThemePackage.parseWidgets(template.toLayoutJson(), 2))
            for (tone in L31ColorTone.entries) for (dark in listOf(false, true)) {
                val car = StandardVehicleState(modelId = "F510S", powertrain = "PHEV", powertrainCode = 1,
                    vehicleFresh = true, themeDark = dark, tripKm = 38.6, odoKm = 38276, hevOdoKm = 9200)
                for (mode in listOf(L31SubPanelMode.TRIP, L31SubPanelMode.MUSIC)) {
                    val prefs = L31VisualPrefs(colorTone = tone, subPanelMode = mode)
                    a.eraseColor(Color.TRANSPARENT)
                    b.eraseColor(Color.TRANSPARENT)
                    studio.setL31VisualPrefs(prefs)
                    studio.preview(Canvas(a), reference, car, elapsedMs = 60_000L)
                    studio.preview(Canvas(b), expanded, car, elapsedMs = 60_000L)
                    compare("$tone dark=$dark", a, b, mode == L31SubPanelMode.MUSIC)
                    if (InstrumentationRegistry.getArguments().getString("saveBay") == "true") {
                        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
                        val dir = File(ctx.getExternalFilesDir(null), "bay").apply { mkdirs() }
                        fun save(name: String, frame: Bitmap) {
                            File(dir, "${tone}_${if (dark) "night" else "day"}_${mode}_$name.png")
                                .outputStream().use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        }
                        save("legacy", a)
                        save("expanded", b)
                        a.eraseColor(Color.TRANSPARENT)
                        studio.preview(Canvas(a), source, car, elapsedMs = 60_000L)
                        assertTrue(a.sameAs(b))
                        save("component", a)
                    }
                }
            }
        } finally {
            studio.clearCache()
            a.recycle()
            b.recycle()
            BindingFrame.current = before
            ThemeMediaState.current = previousMusic
        }
    }

    private fun compare(title: String, a: Bitmap, b: Bitmap, music: Boolean) {
        fun pixels(image: Bitmap) = IntArray(304 * 220).also { image.getPixels(it, 0, 304, 0, 0, 304, 220) }
        val source = pixels(a)
        val actual = pixels(b)
        val channels = intArrayOf(0, 8, 16)
        assertTrue(source.count { Color.alpha(it) > 32 } > 500)
        for (i in source.indices) {
            val p = source[i]
            val q = actual[i]
            if (p == q) continue
            val x = i % 304
            val y = i / 304
            if (!music || x !in 1..68 || y !in 27..94) assertEquals("$title x=$x y=$y", p, q)
            // Independent rounded clips may round antialiasing differently on the cover only.
            val aa = Color.alpha(p)
            val ba = Color.alpha(q)
            assertTrue("$title cover alpha", abs(aa - ba) <= 3)
            for (shift in channels) {
                val delta = abs((p ushr shift and 255) * aa - (q ushr shift and 255) * ba)
                assertTrue("$title cover x=$x y=$y", delta <= 3 * 255)
            }
        }
    }
}
