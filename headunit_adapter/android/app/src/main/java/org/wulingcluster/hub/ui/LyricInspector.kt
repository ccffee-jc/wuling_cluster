package org.wulingcluster.hub.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.wulingcluster.theme.*

private val relativeLines = (-LyricBindings.MAX_OFFSET..LyricBindings.MAX_OFFSET).associate { offset ->
    LyricBindings.key(offset) to LyricBindings.label(offset)
}

@Composable
private fun LongTextMode(mode: LyricOverflow, active: Boolean, change: (LyricOverflow) -> Unit) {
    val modes = LyricOverflow.entries.filter { active || it != LyricOverflow.SYNC }
    Pick("长文本", mode.name, modes.associate { it.name to it.title }) {
        change(LyricOverflow.valueOf(it))
    }
}

@Composable
internal fun LyricActions(s: StudioState, n: ThemeWidget) {
    if (!LyricLayout.supports(s.doc, n, s.ids)) return
    val offset = n.lyricOffset
    if (offset != null && s.ids.size == 1) {
        Pick("歌词相对位置", n.binding, relativeLines) { key -> s.edit { it.bindText(key) } }
        LongTextMode(n.lyricOverflow, offset == 0) { mode -> s.edit { it.withLyricOverflow(mode) } }
    }
    var layout by remember(s.doc, s.ids) { mutableStateOf<LyricLayout?>(null) }
    Action("歌词排版", Modifier.fillMaxWidth(), selected = true) {
        runCatching { LyricLayout.from(s.doc, s.ids) }.onSuccess { layout = it }
            .onFailure { s.message = it.message ?: "请先选择歌词组" }
    }
    layout?.let { group ->
        LyricLayoutDialog(s, group, close = { layout = null })
    }
}

@Composable
private fun RowCount(title: String, value: Int, limit: Int, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), color = BizColors.TextSecondary)
        Action("−", enabled = value > 0) { change(value - 1) }
        Text(value.toString(), Modifier.widthIn(min = 24.dp))
        Action("＋", enabled = value < limit) { change(value + 1) }
    }
}

@Composable
private fun LyricLayoutDialog(s: StudioState, layout: LyricLayout, close: () -> Unit) {
    var options by remember(layout) { mutableStateOf(layout.initial) }
    var dark by remember { mutableStateOf(s.dark) }
    val plan = remember(layout, options) { runCatching { layout.arrange(options, s.scopeRoot) } }
    val proposed = plan.getOrNull()
    val group = proposed?.let { it.doc.scene.nodes.getValue(it.groupId) }
    val count = options.before + 1 + options.after
    StudioDialog("歌词排版 · ${count} 行", close) {
        Row(Modifier.weight(1f, fill = false).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in 0..LyricBindings.MAX_OFFSET) {
                        CompactChip("${n * 2 + 1} 行", options.before == n && options.after == n) {
                            options = options.copy(before = n, after = n)
                        }
                    }
                }
                RowCount("上方行数", options.before, LyricBindings.MAX_OFFSET) { options = options.copy(before = it) }
                RowCount("下方行数", options.after, LyricBindings.MAX_OFFSET) { options = options.copy(after = it) }
                RowCount("间距（px）", options.gap, 32) { options = options.copy(gap = it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("固定区域", Modifier.weight(1f), selected = !options.grow) { options = options.copy(grow = false) }
                    Action("向下扩展", Modifier.weight(1f), selected = options.grow) { options = options.copy(grow = true) }
                }
                val current = layout.current
                Title("当前歌词")
                Num("字号", options.currentSize ?: current.fontSize, Modifier.fillMaxWidth()) {
                    options = options.copy(currentSize = it.coerceIn(1f, 512f))
                }
                Toggle("粗体", options.bold ?: current.bold) { options = options.copy(bold = it) }
                LongTextMode(options.currentMode ?: current.lyricOverflow, true) { options = options.copy(currentMode = it) }
                PaintField("夜间", options.activeDark ?: current.colorDark) { options = options.copy(activeDark = it) }
                PaintField("日间", options.activeLight ?: current.colorLight) { options = options.copy(activeLight = it) }
                if (count > 1) {
                    val other = layout.neighbour ?: current
                    Title("其他歌词")
                    Num("统一字号", options.otherSize ?: other.fontSize, Modifier.fillMaxWidth()) {
                        options = options.copy(otherSize = it.coerceIn(1f, 512f))
                    }
                    PaintField("夜间", options.otherDark ?: other.colorDark) { options = options.copy(otherDark = it) }
                    PaintField("日间", options.otherLight ?: other.colorLight) { options = options.copy(otherLight = it) }
                    Pick("透明度", options.fade.toString(), mapOf("null" to "保留原值", "true" to "远端渐隐", "false" to "完全不透明")) {
                        options = options.copy(fade = it.toBooleanStrictOrNull())
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Title("排版预览", Modifier.weight(1f))
                    CompactChip("日间", !dark) { dark = false }
                    CompactChip("夜间", dark) { dark = true }
                }
                if (proposed == null || group == null) {
                    Text(plan.exceptionOrNull()?.message ?: "布局无效", color = BizColors.Warn)
                } else {
                    LyricPreview(s, proposed.doc, group, dark)
                    Text("${group.width} × ${group.height} px　新增 ${proposed.added} 行　移除 ${proposed.removed} 行",
                        color = if (proposed.removed != 0) BizColors.Warn else BizColors.TextSecondary)
                    if (proposed.naturalHeight > group.height) {
                        Text("原字号需 ${proposed.naturalHeight} px，当前会缩小至最小 %.1f px。可减少行数或向下扩展。"
                            .format(proposed.minSize), color = BizColors.Warn)
                    }
                    if (proposed.overflowParent && group.id != s.scopeRoot)
                        Text("将超出上级区域，请检查画布边界和下方内容。", color = BizColors.Warn)
                    if (layout.grouped) Text("会将同级歌词整理为独立分组。", color = BizColors.TextSecondary)
                    Text("使用模拟歌词。仅收到当前句时，前后行自动留空。应用后每句仍可单独编辑。", fontSize = 14.sp,
                        color = BizColors.TextSecondary)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Action("重置") { options = layout.initial }
            Action("应用排版", Modifier.weight(1f), primary = true, enabled = proposed != null && !s.saving) {
                if (proposed != null) {
                    s.change(proposed.doc, setOf(proposed.groupId))
                    if (proposed.groupId in s.scene.nodes) s.revealContents(proposed.groupId)
                    close()
                }
            }
        }
    }
}

/** Isolate text just as conversion preview does, including custom fonts but no surrounding dashboard. */
@Composable
private fun LyricPreview(s: StudioState, doc: ThemePackage, group: ThemeWidget, dark: Boolean) {
    val vehicle = s.preview.copy(themeDark = dark)
    val image by produceState<Result<Bitmap>?>(null, doc, dark) {
        value = null
        value = try {
            Result.success(withContext(Dispatchers.Default) {
                val isolated = doc.comparisonScene(group.id)
                val (w, h) = conversionSize(group.width, group.height)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.scale(isolated.manifest.width.toFloat() / group.width, isolated.manifest.height.toFloat() / group.height)
                val renderer = ThemeCanvasRenderer()
                try {
                    renderer.setL31MusicDataSource(StudioMusicSample(playing = true))
                    renderer.preview(canvas, isolated, vehicle, elapsedMs = ComponentSamples.PREVIEW_TIME_MS)
                } finally {
                    renderer.clearCache()
                }
                bitmap
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 240.dp)
        .background(if (dark) Color(0xFF111B26) else Color(0xFFEAF1F5), RoundedCornerShape(10.dp))
        .padding(10.dp), contentAlignment = Alignment.Center) {
        image?.getOrNull()?.let { Image(it.asImageBitmap(), "同步歌词", Modifier.fillMaxWidth().aspectRatio(group.width.toFloat() / group.height)) }
            ?: Text(if (image == null) "等待歌词预览" else "预览失败，请检查文字样式", color = Color.Gray)
    }
}
