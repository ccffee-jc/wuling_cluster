package org.wulingcluster.hub.ui

import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot

internal enum class LyricSample(val label: String) {
    FULL("完整歌词"), SINGLE("仅当前句"), MISSING("无歌词"), LONG("长歌词")
}

/** An immutable, local frame. Comparison renders must see the same position on both sides. */
internal data class StudioMusicSample(
    val lyrics: LyricSample = LyricSample.FULL,
    val positionMs: Long = MIDDLE,
    val playing: Boolean = false,
) : L31MusicDataSource {
    private val state = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            title = "曲目名称示例", artist = "歌手名称示例", hasTrack = true,
            playbackState = if (playing) L31MusicSnapshot.PLAYBACK_PLAYING else L31MusicSnapshot.PLAYBACK_PAUSED,
            positionMs = positionMs, durationMs = DURATION, bridgeAvailable = true,
            // The editor fixes the vehicle clock. Only the local music controls advance position.
            positionCapturedElapsedMs = ComponentSamples.PREVIEW_TIME_MS,
            sourcePkg = "local.preview", lyricsRevision = lyrics.ordinal + 1L,
        ),
        lyrics = when (lyrics) {
            LyricSample.FULL -> full
            LyricSample.SINGLE -> single
            LyricSample.MISSING -> emptyList()
            LyricSample.LONG -> long
        },
        stateVersion = hashCode().toLong(),
    )

    override fun snapshotMusic() = state
    override fun musicStateVersion() = state.stateVersion

    fun seek(ms: Long) = copy(positionMs = ms.coerceIn(0L, DURATION), playing = playing && ms < DURATION)
    fun advance(ms: Long) = if (playing && ms > 0L) seek(positionMs + ms) else this
    fun togglePlayback() = copy(playing = !playing, positionMs = if (positionMs == DURATION) 0L else positionMs)

    companion object {
        const val FIRST = 5_000L
        const val MIDDLE = 90_000L
        const val LAST = 218_000L
        const val DURATION = 225_000L

        private val full = listOf(
            L31LyricLine(FIRST, "第一句 · 曲目开始"),
            L31LyricLine(16_000L, "第二句 · 曲目信息"),
            L31LyricLine(28_000L, "第三句 · 专辑封面"),
            L31LyricLine(40_000L, "第四句 · 行距预览"),
            L31LyricLine(52_000L, "第五句 · 远端文字"),
            L31LyricLine(64_000L, "第六句 · 透明度预览"),
            L31LyricLine(76_000L, "第七句 · 文字颜色"),
            L31LyricLine(84_000L, "上一行歌词示例"),
            L31LyricLine(89_000L, "当前歌词高亮预览"),
            L31LyricLine(94_000L, "下一行歌词示例"),
            L31LyricLine(104_000L, "第十一句 · 字号预览"),
            L31LyricLine(115_000L, "第十二句 · 文本对齐"),
            L31LyricLine(128_000L, "第十三句 · 远端文字"),
            L31LyricLine(145_000L, "第十四句 · 文字宽度"),
            L31LyricLine(169_000L, "第十五句 · 字体预览"),
            L31LyricLine(196_000L, "第十六句 · 即将结束"),
            L31LyricLine(LAST, "最后一句 · 曲目结束"),
        )
        private val single = listOf(L31LyricLine(0L, "仅有当前一句歌词"))
        private val long = full.mapIndexed { index, line ->
            line.copy(text = "第 ${index + 1} 句长文本示例 · 拖动进度查看整句歌词的滚动，在下一句开始时回到行首")
        }
    }
}
