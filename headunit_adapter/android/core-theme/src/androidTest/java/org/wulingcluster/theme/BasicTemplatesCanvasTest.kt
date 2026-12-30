package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.StandardVehicleState

class BasicTemplatesCanvasTest {
    @Test fun movedCoverUsesLiveBitmapAndKeepsItsFallbackAfterFlattening() {
        val source = OfficialTemplates.create(ClusterComponent.MUSIC)
        // A resized, moved sub-element simulates an edit in the tree.
        val edited = source.copy(widgets = source.widgets.map {
            if (it.id == "album_art") it.copy(width = 38, height = 54, x = 36, y = 13) else it
        })
        val received = ThemePackage(edited.portableManifest(), ThemePackage.parseWidgets(edited.toLayoutJson(), 2))
        assertTrue(received.componentRoots.isEmpty())
        val renderer = ThemeCanvasRenderer()
        val screen = Bitmap.createBitmap(460, 196, Bitmap.Config.ARGB_8888)
        val poster = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val track = L31MusicRenderState(
            snapshot = L31MusicSnapshot(hasTrack = true, title = "测试", artist = "演示"),
            coverBitmap = poster, coverRevision = 1L, stateVersion = 1L,
        )
        var playing = track
        renderer.setL31MusicDataSource(object : L31MusicDataSource {
            override fun snapshotMusic() = playing
            override fun musicStateVersion() = playing.stateVersion
        })
        val beforeFrame = BindingFrame.current
        val beforeMedia = ThemeMediaState.current
        try {
            val canvas = Canvas(screen)
            for (dark in listOf(true, false)) {
                val vehicle = StandardVehicleState(themeDark = dark)
                playing = track
                for (theme in listOf(edited, received)) {
                    renderer.preview(canvas, theme, vehicle, elapsedMs = 1000)
                    assertEquals(Color.MAGENTA, screen.getPixel(76, 48))
                    assertTrue(screen.getPixel(35, 48) != Color.MAGENTA)
                }
                playing = L31MusicRenderState(stateVersion = 2)
                renderer.preview(canvas, received, vehicle, elapsedMs = 2000)
                assertTrue(screen.getPixel(76, 48) != Color.MAGENTA)
            }
        } finally {
            BindingFrame.current = beforeFrame
            ThemeMediaState.current = beforeMedia
            renderer.clearCache()
            poster.recycle()
            screen.recycle()
        }
    }
}
