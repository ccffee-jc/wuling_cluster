package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot

/** 逐句时间轴。只在歌词变化时整理顺序，每帧从播放位置定位，跳播、倍速和暂停都沿用播放器时钟。 */
internal class NavBayLyrics {
    private var lyrics = LyricWindow.EMPTY
    private var snapshot: L31MusicSnapshot? = null
    private var previousFrame = 0L
    private var singleElapsed = 0L
    private var position = 0L

    val prev get() = lyrics.text(-1)
    val current get() = lyrics.text(0)
    val next get() = lyrics.text(1)
    @Volatile var isScrolling = false
        private set

    fun reset() {
        lyrics = LyricWindow.EMPTY
        snapshot = null
        singleElapsed = 0L
        isScrolling = false
    }

    fun select(music: L31MusicRenderState, elapsedMs: Long) {
        val old = snapshot
        val snap = music.snapshot
        val newTrack = old == null || old.sourceEpoch != snap.sourceEpoch || old.trackRevision != snap.trackRevision ||
            old.sourcePkg != snap.sourcePkg || old.title != snap.title || old.artist != snap.artist
        val now = elapsedMs.coerceAtLeast(0L)
        position = snap.estimatePositionMs(now)
        val previous = lyrics
        lyrics = previous.select(music, position)
        // Single-line sources always report time zero. Measure from observation instead.
        if (newTrack || !lyrics.single || !previous.single || previous.text(0) != current) {
            singleElapsed = 0L
        } else if (old?.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING) {
            val delta = (now - previousFrame).coerceIn(0L, MAX_SPAN)
            singleElapsed = (singleElapsed + delta).coerceAtMost(MAX_SPAN)
        }
        previousFrame = now
        snapshot = snap
        isScrolling = false
    }

    /** 返回向左平移的像素数。无下一时间戳时以约 48 px/s 匀速移动并限制最长滚动时间。 */
    fun offsetPx(overflow: Float, frozen: Boolean): Float {
        isScrolling = false
        val snap = snapshot ?: return 0f
        if (!overflow.isFinite() || overflow <= 0f) return 0f
        val start = lyrics.startMs ?: return 0f
        val single = lyrics.single
        val elapsed = if (single) singleElapsed else position - start
        if (elapsed < 0L) return 0f
        val following = lyrics.nextMs
        val span = if (following != null) {
            (following - start).coerceAtMost(MAX_SPAN)
        } else {
            (overflow * (1000f / 48f) + 900f).toLong().coerceIn(1800L, MAX_SPAN)
        }
        // 下一时间戳可能落在歌曲结束之后，播放器时钟到达上限时不能再等待后续进度。
        val duration = if (single || snap.durationMs <= 0L) span else minOf(span, snap.durationMs - start)
        if (duration <= 0L) return 0f
        val hold = minOf(duration / 6L, 450L)
        val end = duration - hold
        if (elapsed >= end) return overflow
        isScrolling = !frozen && snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING
        if (elapsed <= hold) return 0f
        return overflow * ((elapsed - hold).toFloat() / (end - hold))
    }

    private companion object {
        const val MAX_SPAN = 12_000L
    }
}

/** 每种歌词容器使用自己的原生坐标。邻句缩略，当前句按原始文本宽度横移。 */
internal enum class NavLyricLayout(
    val left: Float, val width: Float,
    val previousY: Float, val currentY: Float, val nextY: Float,
    val previousSize: Float, val currentSize: Float, val nextSize: Float,
    val clipTop: Float, val clipBottom: Float,
    val centered: Boolean,
) {
    BAY(L31AuroraWingLogic.SUB_BAY_X, L31AuroraWingLogic.SUB_BAY_W,
        358f, 395f, 429f, 17f, 24f, 18f, 365f, 405f, false),
    STANDALONE(2f, 416f, 20f, 55f, 86f, 16f, 23f, 16f, 26f, 65f, true),
    CARD(16f, 428f, 131f, 157f, 182f, 15f, 20f, 15f, 136f, 165f, true),
}

internal class NavBayLyricCanvas(private val layout: NavLyricLayout = NavLyricLayout.BAY) {
    private val lyrics = NavBayLyrics()
    private val left = layout.left
    private val width = layout.width
    private val anchor = if (layout.centered) left + width * .5f else left
    private val align = if (layout.centered) Paint.Align.CENTER else Paint.Align.LEFT
    val isScrolling: Boolean get() = lyrics.isScrolling
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private var previous = ""
    private var current = ""
    private var next = ""
    private var previousLabel = ""
    private var nextLabel = ""
    private var overflow = 0f
    private var edgeColor = 0
    private var edgeMask = 0
    private var edgeFade: Shader? = null

    fun reset() {
        lyrics.reset()
        previous = ""
        current = ""
        next = ""
        previousLabel = ""
        nextLabel = ""
        overflow = 0f
        edgeFade = null
        edgeMask = 0
    }

    // 只淡出仍有内容在窗口外的一端。画笔着色不需要创建离屏图层。
    private fun fade(color: Int, offset: Float): Shader? {
        if (overflow <= 0f) return null
        val mask = (if (offset > 0f) 1 else 0) or (if (offset < overflow) 2 else 0)
        if (mask != edgeMask || color != edgeColor) {
            val clear = color and 0x00ffffff
            val start = if (mask and 1 != 0) clear else color
            val end = if (mask and 2 != 0) clear else color
            edgeFade = LinearGradient(left, 0f, left + width, 0f, intArrayOf(start, color, color, end),
                floatArrayOf(0f, 16f / width, 1f - 16f / width, 1f), Shader.TileMode.CLAMP)
            edgeColor = color
            edgeMask = mask
        }
        return edgeFade
    }

    fun draw(canvas: Canvas, music: L31MusicRenderState, elapsedMs: Long, frozen: Boolean, p: M5Tokens) {
        lyrics.select(music, elapsedMs)
        paint.typeface = Typeface.DEFAULT
        paint.color = p.sub
        paint.textSize = layout.previousSize
        paint.textAlign = align
        if (lyrics.current.isEmpty()) {
            canvas.drawText("暂无歌词", anchor, layout.currentY, paint)
            return
        }
        if (previous != lyrics.prev) {
            previous = lyrics.prev
            previousLabel = fit(previous)
        }
        if (previousLabel.isNotEmpty()) canvas.drawText(previousLabel, anchor, layout.previousY, paint)
        paint.textSize = layout.nextSize
        if (next != lyrics.next) {
            next = lyrics.next
            nextLabel = fit(next)
        }
        if (nextLabel.isNotEmpty()) canvas.drawText(nextLabel, anchor, layout.nextY, paint)

        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = layout.currentSize
        if (music.snapshot.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING) paint.color = p.lyric
        if (current != lyrics.current) {
            current = lyrics.current
            overflow = (paint.measureText(current) - width).coerceAtLeast(0f)
        }
        val offset = lyrics.offsetPx(overflow, frozen)
        val save = canvas.save()
        try {
            canvas.clipRect(left, layout.clipTop, left + width, layout.clipBottom)
            if (overflow > 0f) paint.textAlign = Paint.Align.LEFT
            paint.shader = fade(paint.color, offset)
            canvas.drawText(current, if (overflow > 0f) left - offset else anchor, layout.currentY, paint)
        } finally {
            paint.shader = null
            canvas.restoreToCount(save)
        }
    }

    private fun fit(text: String): String {
        if (text.isEmpty() || paint.measureText(text) <= width) return text
        var n = paint.breakText(text, true, width - paint.measureText("…"), null)
        if (n > 0 && text[n - 1].isHighSurrogate()) n--
        return text.substring(0, n).trimEnd() + "…"
    }
}
