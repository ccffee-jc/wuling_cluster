package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot

/** 逐句时间轴。只在歌词变化时整理顺序，每帧从播放位置定位，跳播、倍速和暂停都沿用播放器时钟。 */
internal class NavBayLyrics {
    private var source: List<L31LyricLine>? = null
    private var lines: List<L31LyricLine> = emptyList()
    private var snapshot: L31MusicSnapshot? = null
    private var previousFrame = 0L
    private var singleElapsed = 0L
    private var single = false
    private var active = -1
    private var position = 0L

    val prev get() = lines.getOrNull(active - 1)?.text.orEmpty()
    val current get() = lines.getOrNull(active)?.text.orEmpty()
    val next get() = lines.getOrNull(active + 1)?.text.orEmpty()
    /** 0 为当前句，负数为更早的句子，正数为后续句子；越过列表首尾时返回空串。 */
    fun lineAt(offset: Int): String = if (active < 0) "" else lines.getOrNull(active + offset)?.text.orEmpty()
    @Volatile var isScrolling = false
        private set

    fun reset() {
        source = null
        lines = emptyList()
        snapshot = null
        active = -1
        singleElapsed = 0L
        single = false
        isScrolling = false
    }

    fun select(music: L31MusicRenderState, elapsedMs: Long) {
        val old = snapshot
        val snap = music.snapshot
        val newTrack = old == null || old.sourceEpoch != snap.sourceEpoch || old.trackRevision != snap.trackRevision ||
            old.sourcePkg != snap.sourcePkg || old.title != snap.title || old.artist != snap.artist
        val now = elapsedMs.coerceAtLeast(0L)
        if (newTrack || source != music.lyrics || old?.lyricsRevision != snap.lyricsRevision) {
            val previousSingle = if (single) current else ""
            lines = normalize(music.lyrics)
            single = lines.size == 1 && lines[0].timeMs == 0L
            // 厂商单句回退的时间固定为 0，不能把整首进度当成本句进度。
            if (newTrack || !single || previousSingle != lines[0].text) {
                singleElapsed = 0L
                previousFrame = now
            }
        }
        source = music.lyrics
        if (single && old?.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING) {
            val delta = (now - previousFrame).coerceIn(0L, MAX_SPAN)
            singleElapsed = (singleElapsed + delta).coerceAtMost(MAX_SPAN)
        }
        previousFrame = now
        snapshot = snap
        isScrolling = false
        position = snap.estimatePositionMs(now)
        if (lines.isEmpty()) {
            active = -1
            return
        }
        var lo = 0
        var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= position) lo = mid + 1 else hi = mid
        }
        // 前奏期间先显示首句，等到时间戳后再滚动。
        active = maxOf(0, lo - 1)
    }

    /** 返回向左平移的像素数。无下一时间戳时以约 48 px/s 匀速移动并限制最长滚动时间。 */
    fun offsetPx(overflow: Float, frozen: Boolean, speedScale: Float = 1f): Float {
        isScrolling = false
        val snap = snapshot ?: return 0f
        if (active < 0 || !overflow.isFinite() || overflow <= 0f) return 0f
        val scale = if (speedScale.isFinite() && speedScale > 0f) speedScale else 1f
        val start = lines[active].timeMs
        val elapsed = if (single) singleElapsed else position - start
        if (elapsed < 0L) return 0f
        val following = lines.getOrNull(active + 1)
        val span = if (following != null) {
            (following.timeMs - start).coerceAtMost(MAX_SPAN)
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
        val moved = (elapsed - hold) * scale
        if (moved >= end - hold) {
            isScrolling = false
            return overflow
        }
        return overflow * (moved.toFloat() / (end - hold))
    }

    private fun normalize(raw: List<L31LyricLine>): List<L31LyricLine> {
        if (raw.isEmpty()) return emptyList()
        val result = ArrayList<L31LyricLine>(raw.size)
        for (item in raw) {
            val text = item.text.trim()
            if (text.isNotEmpty()) result.add(L31LyricLine(item.timeMs.coerceAtLeast(0L), text))
        }
        result.sortBy { it.timeMs }
        // 同一时间的最后一条与现有歌词选择规则一致，邻句必须有不同的时间戳。
        var count = 0
        for (i in result.indices) {
            val item = result[i]
            if (count > 0 && result[count - 1].timeMs == item.timeMs) count--
            result[count++] = item
        }
        if (count < result.size) result.subList(count, result.size).clear()
        return result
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

/**
 * 副舱音乐页可选五行歌词。只改变 BAY 的音乐页排版，不读取、不改写行程/胎压页。
 *
 * 五行音乐页使用展开纵向视口（原生 y=230..570）：第一行是上一句，第二行是当前句，后三行是后续三句。
 * 五行共用同一字号与字重，仅以颜色深浅区分当前句；当前句仍保留逐句时钟横移、两端淡出与可选的滚动倍速。
 * 整组歌词首尾位置沿用 diy3，按同一字号重新均分行距；末行仍与小计里程基线对齐，宽度始终不越出 304px。
 */
internal class NavBayFiveLineCanvas {
    private val lyrics = NavBayLyrics()
    private val left = L31AuroraWingLogic.SUB_BAY_X
    private val width = L31AuroraWingLogic.SUB_BAY_W
    private val offsets = intArrayOf(-1, 0, 1, 2, 3)
    private val baselines = floatArrayOf(397.57f, 439.14f, 480.71f, 522.28f, 563.85f)
    private val sizes = floatArrayOf(20.5f, 20.5f, 20.5f, 20.5f, 20.5f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private var current = ""
    private var overflow = 0f
    private var edgeColor = 0
    private var edgeMask = 0
    private var edgeFade: Shader? = null

    val isScrolling: Boolean get() = lyrics.isScrolling

    fun reset() {
        lyrics.reset()
        current = ""
        overflow = 0f
        edgeFade = null
        edgeMask = 0
    }

    fun draw(canvas: Canvas, music: L31MusicRenderState, elapsedMs: Long, frozen: Boolean, p: M5Tokens) {
        lyrics.select(music, elapsedMs)
        paint.textAlign = Paint.Align.LEFT
        paint.shader = null
        if (lyrics.current.isEmpty()) {
            current = ""
            overflow = 0f
            edgeFade = null
            edgeMask = 0
            paint.typeface = Typeface.DEFAULT
            paint.textSize = sizes[1]
            paint.color = p.sub
            canvas.drawText("暂无歌词", left, baselines[1], paint)
            return
        }

        // 邻句先画：全部单行省略，永远保持五行固定槽位，不会因首尾缺句而上下跳动。
        paint.typeface = Typeface.DEFAULT
        for (i in offsets.indices) {
            if (offsets[i] == 0) continue
            val text = lyrics.lineAt(offsets[i])
            if (text.isEmpty()) continue
            paint.textSize = sizes[i]
            paint.color = p.sub
            canvas.drawText(fit(text, paint), left, baselines[i], paint)
        }

        // 当前句与邻句同字号、同字重，仅切换颜色；正在播放时使用更亮的 p.lyric。
        paint.typeface = Typeface.DEFAULT
        paint.textSize = sizes[1]
        paint.color = if (music.snapshot.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING) p.lyric else p.sub
        if (current != lyrics.current) {
            current = lyrics.current
            overflow = (paint.measureText(current) - width).coerceAtLeast(0f)
            edgeFade = null
            edgeMask = 0
        }
        val offset = lyrics.offsetPx(overflow, frozen, speedScale = 2f)
        val save = canvas.save()
        try {
            canvas.clipRect(left, 370f, left + width, 570f)
            if (overflow > 0f) paint.textAlign = Paint.Align.LEFT
            paint.shader = fade(paint.color, offset)
            canvas.drawText(current, if (overflow > 0f) left - offset else left, baselines[1], paint)
        } finally {
            paint.shader = null
            canvas.restoreToCount(save)
        }
    }

    private fun fit(text: String, paint: Paint): String {
        if (paint.measureText(text) <= width) return text
        var n = paint.breakText(text, true, width - paint.measureText("…"), null)
        if (n > 0 && text[n - 1].isHighSurrogate()) n--
        return text.substring(0, n).trimEnd() + "…"
    }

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
}
