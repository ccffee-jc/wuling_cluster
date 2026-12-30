package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Test
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot

class NavBayLyricsTest {
    private fun playing(lines: List<L31LyricLine>): L31MusicRenderState = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            sourceEpoch = 1L,
            trackRevision = 1L,
            title = "长歌词测试",
            artist = "测试",
            playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
            positionMs = 0L,
            durationMs = 60_000L,
            positionCapturedElapsedMs = 0L,
            hasTrack = true,
            bridgeAvailable = true,
            lyricsRevision = 1L,
        ),
        lyrics = lines,
    )

    @Test
    fun secondRowIsCurrentWithOnePreviousAndThreeFollowingLines() {
        val lyrics = NavBayLyrics()
        lyrics.select(
            playing(
                listOf(
                    L31LyricLine(0L, "上一句"),
                    L31LyricLine(1_000L, "当前句"),
                    L31LyricLine(5_000L, "下一句"),
                    L31LyricLine(9_000L, "后两句"),
                    L31LyricLine(13_000L, "后三句"),
                    L31LyricLine(17_000L, "后四句"),
                )
            ),
            elapsedMs = 2_000L,
        )
        assertEquals("上一句", lyrics.lineAt(-1))
        assertEquals("当前句", lyrics.lineAt(0))
        assertEquals("下一句", lyrics.lineAt(1))
        assertEquals("后两句", lyrics.lineAt(2))
        assertEquals("后三句", lyrics.lineAt(3))
    }

    @Test
    fun doubleSpeedHalvesTheTimeNeededToMoveAnOverflowingLine() {
        val lyrics = NavBayLyrics()
        lyrics.select(
            playing(
                listOf(
                    L31LyricLine(0L, "第一句"),
                    L31LyricLine(1_000L, "这是一句很长需要横向滚动的当前歌词用来测试滚动速度"),
                    L31LyricLine(11_000L, "下一句"),
                )
            ),
            elapsedMs = 5_000L,
        )
        val normal = lyrics.offsetPx(overflow = 240f, frozen = false, speedScale = 1f)
        val double = lyrics.offsetPx(overflow = 240f, frozen = false, speedScale = 2f)
        assertEquals(2f, double / normal, 0.0001f)
    }
}
