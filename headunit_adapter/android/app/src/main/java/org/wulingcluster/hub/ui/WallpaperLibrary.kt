package org.wulingcluster.hub.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.theme.ThemePackage
import org.wulingcluster.theme.WallpaperRule
import org.wulingcluster.theme.WallpaperStyle

private data class LibraryResult(val styles: List<WallpaperStyle>, val messages: List<String>)

@Composable
internal fun WallpaperLibrary(
    pkg: ThemePackage, imports: WallpaperImports, title: String, close: () -> Unit,
    known: List<WallpaperStyle> = emptyList(), maxItems: Int = WallpaperRule.MAX_ITEMS,
    videoOnly: Boolean? = null, onPicked: (List<WallpaperStyle>) -> Unit,
) {
    val context = LocalContext.current
    val root = remember(pkg.rootDirPath) { File(pkg.rootDirPath) }
    val videos = remember(pkg, known) {
        WallpaperVideoDefaults(pkg.widgets.flatMap { w -> w.wallpaper?.rules.orEmpty().flatMap { it.styles } } + known)
    }
    val posters = videos.posters
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf<List<WallpaperMedia>?>(null) }
    var showStock by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf("") }
    var optimizeVideos by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<Job?>(null) }
    var review by remember { mutableStateOf<LibraryResult?>(null) }
    val selected = remember { mutableStateListOf<WallpaperMedia>() }
    val ready = progress.isEmpty() && files != null
    LaunchedEffect(root, revision) {
        files = null
        try {
            val found = withContext(Dispatchers.IO) {
                val folders = listOf("images", "videos").flatMap { Hub.platform.folders(it) }
                scanWallpaperMedia(root, folders).filter { videoOnly == null || it.video == videoOnly }
            }
            selected.retainAll(found.toSet())
            files = found
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            files = emptyList()
            message = "扫描失败，请检查存储权限或用系统选取"
        }
    }

    fun submit(documents: List<Uri> = emptyList()) {
        if (progress.isNotEmpty()) return
        val local = if (maxItems == 1 && documents.isNotEmpty()) emptyList() else selected.toList()
        val sources = files.orEmpty()
        val count = local.size + documents.size
        if (count == 0) return
        if (count > maxItems) {
            message = "本次最多选 $maxItems 项，当前已勾选 ${local.size} 项"
            return
        }
        message = ""
        progress = "准备素材"
        val optimize = optimizeVideos && videoOnly != false
        importing = scope.launch {
            val staged = WallpaperImports(root)
            var accepted = false
            val report = try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    var copies = 0
                    var unchanged = 0
                    val batch = WallpaperBatch(root, sources, optimize) { media ->
                        job.ensureActive()
                        require(videoOnly == null || media.video == videoOnly) {
                            if (videoOnly == true) "请选择 MP4 视频" else "请选择图片"
                        }
                        if (optimize && media.video) {
                            withWallpaperVideoCopy(media.file, context.cacheDir, { job.ensureActive() }) { copy ->
                                job.ensureActive()
                                if (copy == null) {
                                    media.useForWallpaper(pkg, videos, staged).also { unchanged++ }
                                } else {
                                    WallpaperMedia(copy).useForWallpaper(pkg, videos, staged)
                                        .copy(fps = WallpaperCopyTiming.FPS).also { copies++ }
                                }
                            }
                        } else media.useForWallpaper(pkg, videos, staged)
                    }
                    val problems = mutableListOf<String>()
                    for (i in 0 until count) {
                        withContext(Dispatchers.Main) {
                            val task = if (optimize) "检查素材并生成 30 帧视频副本" else "读取素材"
                            progress = "$task  ${i + 1} / $count"
                        }
                        val entry = local.getOrNull(i)
                        try {
                            if (entry != null) batch.add(entry)
                            else {
                                val uri = documents[i - local.size]
                                requireNotNull(context.contentResolver.openInputStream(uri)) { "文件不可读" }
                                    .use { it.withWallpaperFile(context.cacheDir, batch::add) }
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (e: Exception) {
                            val why = (e as? IllegalArgumentException)?.message
                                ?: "无法读取，请检查文件和剩余空间"
                            problems += "${entry?.file?.name ?: "第 ${i + 1} 项"} · $why"
                        }
                    }
                    val unique = batch.styles
                    val repeated = count - problems.size - unique.size
                    if (copies > 0) problems += "已生成 $copies 个 30 帧副本，原视频未更改。"
                    if (unchanged > 0) problems += "$unchanged 个视频无需降帧，已按原方式导入。"
                    if (repeated > 0) problems += "已合并 $repeated 项重复素材"
                    val bytes = unique.flatMap { listOf(it.asset, it.poster) }.filter { it.isNotEmpty() }
                        .distinct().sumOf { File(root, it).length() }
                    if (bytes >= (88L shl 20)) problems += "所选素材达到 88 MiB。若需导出主题，请减少素材或压缩文件。"
                    LibraryResult(unique, problems)
                }.also {
                    staged.transferTo(imports)
                    accepted = true
                }
            } catch (cancel: CancellationException) {
                message = "已取消导入"
                throw cancel
            } catch (_: Exception) {
                message = "无法读取素材，请重新扫描并检查存储权限"
                return@launch
            } finally {
                if (!accepted) withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { staged.close() }
                }
                importing = null
                progress = ""
            }
            if (report.messages.isEmpty()) onPicked(report.styles) else review = report
        }
    }

    val acceptDocuments: (List<Uri>) -> Unit = { uris -> if (uris.isNotEmpty()) submit(uris.distinct()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), acceptDocuments)
    // Some head units ship a file manager with GET_CONTENT but no DocumentsUI.
    val fallback = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents(), acceptDocuments)
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) revision++ else message = "未获得权限，仍可从应用目录或系统选取"
    }
    val groups = remember(files, posters) {
        val posterFiles = posters.values.toSet()
        files.orEmpty().groupBy {
            when {
                it.asset.isEmpty() -> "本机和 U 盘"
                it.stock || it.asset in posterFiles -> "主题图片和封面"
                else -> "已导入"
            }
        }
    }
    val noLocal = groups["本机和 U 盘"].isNullOrEmpty() && groups["已导入"].isNullOrEmpty()
    StudioDialog(title, { if (progress.isEmpty()) close() }) {
        if (progress.isNotEmpty()) {
            Text(progress)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Action("取消导入", enabled = importing?.isActive == true) {
                progress = "正在取消导入…"
                importing?.cancel()
            }
            return@StudioDialog
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(if (maxItems == 1) "系统选择" else "系统多选", enabled = ready) {
                    val types = when (videoOnly) {
                        true -> arrayOf("video/mp4")
                        false -> arrayOf("image/*")
                        null -> arrayOf("image/*", "video/mp4")
                    }
                    runCatching { picker.launch(types) }
                        .recoverCatching { fallback.launch(types.singleOrNull() ?: "*/*") }
                        .onFailure { message = "此车机没有系统选择器，请从下方列表选取" }
                }
                if (Build.VERSION.SDK_INT <= 32 && context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                    Action("读取下载与 U 盘", enabled = ready) {
                        runCatching { grant.launch(Manifest.permission.READ_EXTERNAL_STORAGE) }
                            .onFailure { message = "无法申请权限，请从应用目录选取" }
                    }
                }
                Action("重新扫描", enabled = ready) { message = ""; revision++ }
                if (selected.isNotEmpty()) Action("清空选择", enabled = ready) { selected.clear(); message = "" }
            }
            val label = when (selected.size) {
                0 -> "请选择素材"
                1 -> "使用此素材"
                else -> "下一步 · 已选 ${selected.size} 项"
            }
            Action(label, enabled = ready && selected.isNotEmpty(), primary = true) { submit() }
        }
        if (videoOnly != false) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Switch(checked = optimizeVideos, onCheckedChange = { optimizeVideos = it })
                Column(Modifier.weight(1f)) {
                    Text("为高帧率视频生成 30 帧副本")
                    Text("仅处理超过 30 帧的视频。保留原文件，副本无声，重编码可能影响画质。",
                        color = BizColors.TextSecondary, fontSize = 14.sp)
                }
            }
        }
        when {
            !ready -> {
                Text(progress.ifEmpty { "正在查找图片和视频…" })
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            message.isNotEmpty() -> Text(message, color = BizColors.Warn)
            maxItems == 1 -> Text("点缩略图选择一项，再点「使用此素材」。", color = BizColors.TextSecondary)
            noLocal -> Text("将 JPG、PNG、WebP 或 MP4 放到下载目录或 U 盘，再点「重新扫描」。")
            else -> Text("图片和 MP4 可混选。多选后可分配到不同场景，也能按点选顺序轮播。",
                color = BizColors.TextSecondary)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(138.dp), modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (group in listOf("已导入", "本机和 U 盘", "主题图片和封面")) {
                val entries = groups[group] ?: continue
                val collapsed = group == "主题图片和封面" && !noLocal
                item(key = group, span = { GridItemSpan(maxLineSpan) }) {
                    if (collapsed) Action("${if (showStock) "收起" else "展开"} $group  ·  ${entries.size}") {
                        showStock = !showStock
                    } else Text("$group  ·  ${entries.size}", color = BizColors.TextSecondary, fontSize = 14.sp)
                }
                if (collapsed && !showStock) continue
                items(entries, key = { it.file.absolutePath }) { entry ->
                    val order = selected.indexOf(entry) + 1
                    val cover = posters[entry.asset]?.let { File(root, it) }
                    WallpaperTile(entry, cover, order, ready) {
                        message = ""
                        when {
                            order > 0 -> selected.remove(entry)
                            maxItems == 1 -> { selected.clear(); selected.add(entry) }
                            selected.size >= maxItems ->
                                message = "本次最多选 $maxItems 项，再点已选素材可取消"
                            else -> selected.add(entry)
                        }
                    }
                }
            }
        }
    }
    review?.let { result ->
        fun back() {
            review = null
            revision++
        }
        AlertDialog(onDismissRequest = ::back,
            title = { Text("可用素材 ${result.styles.size} 项") },
            text = {
                Text(result.messages.joinToString("\n"), Modifier.verticalScroll(rememberScrollState()))
            },
            dismissButton = { Action("重新选择", click = ::back) },
            confirmButton = {
                if (result.styles.isNotEmpty()) Action("继续使用", primary = true) {
                    review = null
                    onPicked(result.styles)
                }
            },
        )
    }
}

private fun WallpaperMedia.useForWallpaper(
    pkg: ThemePackage, videos: WallpaperVideoDefaults, imports: WallpaperImports,
): WallpaperStyle {
    val id = pkg.manifest.id
    if (!video) {
        val path = asset.ifEmpty {
            file.inputStream().use { imports.added(Hub.themeRepo.addAsset(id, false, it)) }
        }
        return WallpaperStyle(asset = path)
    }
    if (asset.isNotEmpty()) {
        val poster = videos.posters[asset]?.takeIf { File(pkg.rootDirPath, it).isFile }
            ?: imports.added(Hub.themeRepo.addWallpaperPoster(id, asset, 0L))
        return videos.restore(asset, poster)
    }
    return file.inputStream().use { Hub.themeRepo.addWallpaperVideo(id, it) }.also {
        imports.added(it.asset)
        imports.added(it.poster)
    }
}

// Keep thumbnail extraction from occupying several hardware video decoders while scrolling.
private val previews = Semaphore(1)

private fun thumbnail(file: File): Bitmap? {
    if (file.extension.equals("mp4", true)) {
        if (file.length() !in 12L..(16L shl 20)) return null
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            val w = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if (minOf(w, h) !in 1..1088 || maxOf(w, h) > 1920) return null
            return reader.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 300, 160)
        } finally {
            reader.release()
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 360) options.inSampleSize *= 2
    return BitmapFactory.decodeFile(file.path, options)
}

@Composable
private fun WallpaperTile(entry: WallpaperMedia, cover: File?, order: Int, enabled: Boolean, pick: () -> Unit) {
    val image by produceState<Bitmap?>(null, entry.file, cover) {
        value = withContext(Dispatchers.IO) {
            previews.withPermit { runCatching { thumbnail(cover?.takeIf { it.isFile } ?: entry.file) }.getOrNull() }
        }
    }
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.clip(shape).background(BizColors.CardSub)
        .border(if (order > 0) 2.dp else 1.dp, if (order > 0) BizColors.Accent else BizColors.Border, shape)
        .clickable(enabled = enabled, onClick = pick).padding(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.9f).clip(RoundedCornerShape(6.dp)).background(BizColors.Bg)) {
            image?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            if (entry.video) Text("MP4", Modifier.align(Alignment.BottomStart).background(BizColors.Bg)
                .padding(horizontal = 6.dp), color = BizColors.TextPrimary, fontSize = 13.sp)
            if (order > 0) Text(" $order ", Modifier.align(Alignment.TopEnd)
                .background(BizColors.Accent, RoundedCornerShape(6.dp)).padding(3.dp), color = BizColors.Bg)
        }
        Text(entry.file.name, Modifier.padding(3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (order > 0) BizColors.Accent else BizColors.TextSecondary, fontSize = 14.sp)
    }
}
