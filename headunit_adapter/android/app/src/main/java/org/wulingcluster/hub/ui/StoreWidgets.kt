package org.wulingcluster.hub.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import org.wulingcluster.hub.store.*
import org.wulingcluster.hub.themeVehicleModels
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal val storeModels = themeVehicleModels
internal val workVersion = Regex("""(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){2}""")

internal fun storeDate(utc: String): String =
    runCatching { Instant.parse(utc).atZone(ZoneId.systemDefault()).toLocalDate().toString() }
        .getOrDefault("未提供")

internal fun storeCount(count: Int) =
    if (count >= 10_000) String.format(Locale.ROOT, "%.1f万", count / 10_000.0) else count.toString()

internal fun storeBytes(size: Long): String = when {
    size < 1024 -> "$size B"
    size < 1024 * 1024 -> "${(size + 1023) / 1024} KiB"
    else -> String.format(Locale.ROOT, "%.1f MiB", size / 1048576.0)
}

internal fun storeModelText(version: StoreVersion, compactFor: StoreInfo? = null): String {
    val models = version.supportedModels
    return when {
        models.isEmpty() -> "车型待确认"
        // Older repositories can advertise only the original three models.
        compactFor != null && models.toSet() == storeModels.keys &&
            compactFor.models.toSet() == storeModels.keys -> "全车型通用"
        else -> models.joinToString(" / ") { storeModels[it] ?: it }
    }
}

@Composable
internal fun StoreLine(text: String, modifier: Modifier = Modifier, color: Color = BizColors.TextSecondary) {
    Text(text, modifier, fontSize = 15.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun StoreLoading(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            StoreLine(text)
        }
    }
}

@Composable
internal fun StorePlaceholder(title: String, text: String, actions: @Composable RowScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(20.dp).widthIn(max = 640.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val colors = BizColors
            Canvas(Modifier.size(74.dp)) {
                val stroke = Stroke(5.dp.toPx(), cap = StrokeCap.Round)
                drawArc(colors.Border, 142f, 256f, false, style = stroke)
                drawArc(colors.Accent, 142f, 172f, false, style = stroke)
                drawCircle(colors.Accent, 6.dp.toPx())
                drawLine(colors.Accent, center, center + Offset(size.width * .23f, -size.height * .23f),
                    4.dp.toPx(), StrokeCap.Round)
            }
            Title(title)
            Text(text, color = BizColors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), content = actions)
        }
    }
}

@Composable
internal fun StorePager(page: Int, more: Boolean, label: String, go: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (page > 1 || more) Action("上一页", enabled = page > 1) { go(page - 1) }
        StoreLine(label)
        if (page > 1 || more) Action("下一页", enabled = more) { go(page + 1) }
    }
}

@Composable
internal fun StoreLike(theme: StoreTheme, allowed: Boolean, busy: Boolean, click: () -> Unit) {
    if (allowed) {
        Action(
            (if (theme.liked) "♥ " else "♡ ") + storeCount(theme.likes),
            Modifier.semantics { contentDescription = if (theme.liked) "取消点赞" else "点赞" },
            selected = theme.liked, enabled = !busy, click = click,
        )
    } else StoreLine("♥ ${storeCount(theme.likes)}")
}

@Composable
internal fun StorePreview(repo: StoreRepository, version: StoreVersion, night: Boolean, thumb: Boolean = false) {
    var image by remember(version.id, night) { mutableStateOf<Bitmap?>(null) }
    val hasPreview = if (night) version.hasNight else version.hasDay
    var busy by remember(version.id, night) { mutableStateOf(hasPreview) }
    LaunchedEffect(version.id, night) {
        if (hasPreview) {
            try { image = repo.preview(version.id, night, thumb) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { image = null }
            finally { busy = false }
        }
    }
    Box(
        Modifier.fillMaxWidth().aspectRatio(8f / 3).clip(RoundedCornerShape(10.dp)).background(BizColors.Bg),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        when {
            bitmap != null -> Image(
                bitmap.asImageBitmap(), if (night) "夜间预览" else "日间预览",
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            )
            busy -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else -> StoreLine(if (hasPreview) "预览加载失败" else "暂无预览图")
        }
    }
}
