package org.wulingcluster.hub.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.wulingcluster.hub.AssetClusterIconProvider
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent
import org.wulingcluster.theme.ThemeCanvasRenderer
import org.wulingcluster.theme.ThemePackage
import org.wulingcluster.theme.ThemeWidget

/** Retain original descendants in both images, including conditionally hidden ones.
 * The comparison intentionally excludes other dashboard layers, even if overlapping. */
internal fun ThemePackage.comparisonScene(id: String): ThemePackage {
    val root = scene.nodes.getValue(id)
    val isolated = widgets.mapNotNull { w ->
        when {
            w.id == id -> w.copy(parentId = "", anchor = 0, x = 0, y = 0,
                visible = true, condition = "", pageFilter = -1)
            scene.isChild(w.id, id) -> w
            else -> null
        }
    }
    // A built-in theme ID would dispatch the entire hard-coded dashboard renderer.
    return ThemePackage(
        manifest.copy(id = "conversion_preview", builtIn = false, variants = emptyMap(),
            width = root.width.coerceIn(32, 4096), height = root.height.coerceIn(32, 2160)),
        isolated, rootDirPath,
    )
}

internal fun conversionSize(width: Int, height: Int): Pair<Int, Int> {
    // Bound the three ARGB images together to roughly 7 MiB on the head unit.
    val k = minOf(1.0, 1280.0 / maxOf(width, height), sqrt(614400.0 / width / height))
    return (width * k).toInt().coerceAtLeast(1) to (height * k).toInt().coerceAtLeast(1)
}

internal class ConversionDifference {
    var changed = 0
        private set
    var beforeVisible = false
        private set
    var afterVisible = false
        private set

    /** Compare alpha as well as RGB. Colour only changed pixels in the heat map. */
    fun row(before: IntArray, after: IntArray, heat: IntArray) {
        for (i in before.indices) {
            val a = before[i]
            val b = after[i]
            val aa = a ushr 24
            val ba = b ushr 24
            if (aa != 0) beforeVisible = true
            if (ba != 0) afterVisible = true
            if (a == b || aa == 0 && ba == 0) {
                heat[i] = 0xff111b29.toInt()
            } else {
                changed++
                val rgb = maxOf(
                    abs((a and 255) - (b and 255)),
                    abs((a ushr 8 and 255) - (b ushr 8 and 255)),
                    abs((a ushr 16 and 255) - (b ushr 16 and 255)),
                )
                val peak = maxOf(abs(aa - ba), rgb)
                heat[i] = 0xffff4300.toInt() + ((peak * 170 / 255) shl 8)
            }
        }
    }

    fun summary(width: Int, height: Int): String = when {
        !beforeVisible && !afterVisible -> "两侧都没有内容，请切换模拟车况再比较"
        !afterVisible -> "转换后没有可见内容，请检查模拟状态与显示条件"
        !beforeVisible -> "原组件在此状态下没有内容，转换后出现可见内容"
        changed == 0 -> "本帧未发现像素差异"
        else -> {
            val pct = changed * 100.0 / (width * height)
            val text = if (pct < .01) "不足 0.01%" else String.format(Locale.ROOT, "%.2f%%", pct)
            "差异 $changed 像素（$text）"
        }
    }
}

private class Comparison(
    val original: Bitmap,
    val result: Bitmap,
    val heat: Bitmap,
    val diff: ConversionDifference,
)

// Serialize pairs, including rapid day/night toggles, instead of queuing large bitmap allocations.
private val previewGate = Mutex()

private suspend fun compareFrames(
    doc: ThemePackage, converted: ThemePackage, source: ThemeWidget, state: StandardVehicleState,
    icons: AssetClusterIconProvider, prefs: L31VisualPrefs?, navPreview: NavigationPreview, music: Boolean,
): Comparison = withContext(Dispatchers.Default) {
    previewGate.withLock {
        val (width, height) = conversionSize(source.width, source.height)
        val now = ComponentSamples.PREVIEW_TIME_MS
        val date = LocalDate.now().format(DateTimeFormatter.ofPattern("MM/dd", Locale.ROOT))
        val nav = ComponentSamples.nav(now, navPreview)
        fun render(layout: ThemePackage): Bitmap {
            val pkg = layout.comparisonScene(source.id)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            // Theme manifests have a 32 px minimum and are capped at 4096 × 2160.
            // Undo that clamping so tiny and oversized controls fill the same crop.
            canvas.scale(pkg.manifest.width.toFloat() / source.width, pkg.manifest.height.toFloat() / source.height)
            val renderer = ThemeCanvasRenderer()
            try {
                renderer.setIconProvider(icons)
                if (prefs != null) renderer.setL31VisualPrefs(prefs)
                if (music) renderer.setL31MusicDataSource(ComponentSamples.music)
                renderer.showAllIconsPreview = false
                renderer.preview(canvas, pkg, state, elapsedMs = now, navSnapshot = nav,
                    navRoadFrozenPhase = 0f, fixedDateText = date)
                return bitmap
            } finally {
                renderer.clearCache()
            }
        }
        val before = render(doc)
        ensureActive()
        val after = render(converted)
        ensureActive()
        val heat = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val diff = ConversionDifference()
        val a = IntArray(width)
        val b = IntArray(width)
        val row = IntArray(width)
        repeat(height) { y ->
            before.getPixels(a, 0, width, 0, y, width, 1)
            after.getPixels(b, 0, width, 0, y, width, 1)
            diff.row(a, b, row)
            heat.setPixels(row, 0, width, 0, y, width, 1)
        }
        Comparison(before, after, heat, diff)
    }
}

@Composable
internal fun ConversionPreview(s: StudioState, source: ThemeWidget, converted: ThemePackage, model: String) {
    val doc = s.doc
    val assets = LocalContext.current.applicationContext.assets
    val icons = remember(assets) { AssetClusterIconProvider(assets) }
    var dark by remember(source.id) { mutableStateOf(s.dark) }
    var showHeat by remember(source.id) { mutableStateOf(false) }
    val state by remember(s, dark, model) { derivedStateOf { s.preview.copy(themeDark = dark, modelId = model) } }
    val prefs = previewVisualPrefs(doc, s.previewBay)
    val nav = s.navPreview
    val music = s.previewMusic
    val result by key(doc, converted, source, state, prefs, nav, music) {
        produceState<Result<Comparison>?>(null) {
            value = try {
                Result.success(compareFrames(doc, converted, source, state, icons, prefs, nav, music))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
    val frame = result?.getOrNull()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactChip("日间", !dark) { dark = false }
            CompactChip("夜间", dark) { dark = true }
            CompactChip("差异图", showHeat) { showHeat = !showHeat }
            val status = when {
                frame != null -> frame.diff.summary(frame.original.width, frame.original.height)
                result == null -> "正在计算像素差异…"
                else -> "无法比较，" + (result?.exceptionOrNull()?.message ?: "请检查组件素材")
            }
            Text(status, fontSize = 14.sp, color = when {
                frame == null && result == null -> BizColors.TextSecondary
                frame == null || !frame.diff.afterVisible || !frame.diff.beforeVisible -> BizColors.Warn
                else -> BizColors.TextPrimary
            })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val images = listOf("原组件" to frame?.original, "转换后" to frame?.result) +
                if (showHeat) listOf("亮色为差异" to frame?.heat) else emptyList()
            for ((label, bitmap) in images) {
                Column(Modifier.weight(1f)) {
                    Text(label, color = BizColors.TextSecondary, fontSize = 14.sp)
                    Box(Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (dark) Color(0xff101c2b) else Color(0xffedf2f6))) {
                        if (bitmap != null) Image(bitmap.asImageBitmap(), label, Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
                    }
                }
            }
        }
        val (w, h) = conversionSize(source.width, source.height)
        val size = if (w == source.width && h == source.height) "$w × $h" else "缩至 $w × $h"
        Text("$model · ${state.speedKmh} km/h · $size · 仅比较当前模拟帧。单独预览组件，忽略外层显隐和分页，保留子项条件。",
            color = BizColors.TextSecondary, fontSize = 13.sp)
        if (source.component == ClusterComponent.NAV_LEFT_WING)
            Text("左翼请核对刻度数字、功率百分比和巡航状态。字体和光效可能有差异。",
                color = BizColors.TextSecondary, fontSize = 13.sp)
    }
}
