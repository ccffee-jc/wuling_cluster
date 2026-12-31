package org.wulingcluster.theme

import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot

/** Relative lines are ordinary text signals, including in visibility and state conditions. */
object LyricBindings {
    const val MAX_OFFSET = 4
    private val offsets = -MAX_OFFSET..MAX_OFFSET
    private val keysByOffset = offsets.associateWith { offset ->
        when {
            offset == 0 -> "media_lyric_current"
            offset < 0 -> "media_lyric_prev" + if (offset == -1) "" else "_${-offset}"
            else -> "media_lyric_next" + if (offset == 1) "" else "_$offset"
        }
    }
    private val byName = buildMap {
        for ((offset, name) in keysByOffset) {
            put(name, offset)
            put(wire(name), offset)
        }
    }

    internal fun wire(name: String) = name.replaceFirst("media_", "media.")
    fun key(offset: Int): String = keysByOffset.getValue(offset)
    fun offset(key: String): Int? = byName[key]
    fun label(offset: Int): String {
        if (offset == 0) return "当前歌词"
        val distance = "零一两三四"[kotlin.math.abs(offset)]
        return (if (offset < 0) "上" else "下") + distance + "句歌词"
    }
}

/**
 * Immutable cursor shared by all lyric bindings in a frame. Keep the source row number
 * for older themes even when blank rows or simultaneous timestamps are collapsed for display.
 */
internal class LyricWindow private constructor(
    private val source: List<L31LyricLine>,
    private val snapshot: L31MusicSnapshot?,
    private val rows: List<Row>,
    private val index: Int,
) {
    private class Row(val timeMs: Long, val text: String, val number: Int)

    val hasLines get() = rows.isNotEmpty()
    val sourceCount get() = source.size
    val sourceNumber get() = rows.getOrNull(index)?.number
    val startMs get() = rows.getOrNull(index)?.timeMs
    val nextMs get() = if (index < 0) null else rows.getOrNull(index + 1)?.timeMs
    val single get() = rows.size == 1 && rows.first().timeMs == 0L

    // During the intro show the first line but don't start the line clock or scrolling yet.
    fun text(offset: Int) = rows.getOrNull(maxOf(0, index) + offset)?.text.orEmpty()

    fun select(music: L31MusicRenderState?, positionMs: Long): LyricWindow {
        if (music == null || !music.snapshot.hasTrack || music.lyrics.isEmpty()) return EMPTY
        val next = music.snapshot
        val same = snapshot != null && snapshot.sourceEpoch == next.sourceEpoch &&
            snapshot.trackRevision == next.trackRevision && snapshot.sourcePkg == next.sourcePkg &&
            snapshot.lyricsRevision == next.lyricsRevision && source == music.lyrics
        if (same && (index < 0 || rows[index].timeMs <= positionMs) &&
            (index + 1 == rows.size || rows[index + 1].timeMs > positionMs)) return this
        val timeline = if (same) rows else normalize(music.lyrics)
        var lo = 0
        var hi = timeline.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (timeline[mid].timeMs <= positionMs) lo = mid + 1 else hi = mid
        }
        return LyricWindow(music.lyrics, next, timeline, lo - 1)
    }

    private fun normalize(raw: List<L31LyricLine>): List<Row> {
        val result = ArrayList<Row>(raw.size)
        raw.forEachIndexed { i, item ->
            val text = item.text.trim()
            if (text.isNotEmpty()) result.add(Row(item.timeMs.coerceAtLeast(0L), text, i + 1))
        }
        result.sortBy { it.timeMs }
        // Stable sort, last non-empty row at a timestamp wins, just like the original bay.
        var count = 0
        for (i in result.indices) {
            val item = result[i]
            if (count > 0 && result[count - 1].timeMs == item.timeMs) count--
            result[count++] = item
        }
        if (count < result.size) result.subList(count, result.size).clear()
        return result
    }

    companion object {
        val EMPTY = LyricWindow(emptyList(), null, emptyList(), -1)
    }
}
