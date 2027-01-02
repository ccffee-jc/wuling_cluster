package org.wulingcluster.hub.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.themeVehicleModels
import org.wulingcluster.theme.*

@Composable
internal fun StudioDialog(
    title: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = BizColors.Card,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.padding(20.dp).widthIn(max = 860.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Title(title, Modifier.weight(1f))
                    Action("关闭", click = close)
                }
                content()
            }
        }
    }
}

@Composable
internal fun Toggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!value) }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = BizColors.TextPrimary, fontSize = 16.sp)
        Switch(value, onCheckedChange = onChange)
    }
}

@Composable
internal fun AssetThumb(file: File, font: Boolean) {
    if (font) {
        val face by
            produceState<Typeface?>(null, file) {
                value =
                    withContext(Dispatchers.IO) { runCatching { FontAsset.load(file) }.getOrNull() }
            }
        Text("086 km/h 星光", fontFamily = face?.let { FontFamily(it) }, fontSize = 20.sp)
    } else {
        val bitmap by
            produceState<android.graphics.Bitmap?>(null, file) {
                value =
                    withContext(Dispatchers.IO) {
                        val o =
                            BitmapFactory.Options().apply {
                                inJustDecodeBounds = true
                                inSampleSize = 1
                            }
                        BitmapFactory.decodeFile(file.path, o)
                        o.inSampleSize = 1
                        o.inJustDecodeBounds = false
                        while (maxOf(o.outHeight, o.outWidth) / o.inSampleSize > 180) o
                            .inSampleSize *= 2
                        runCatching { BitmapFactory.decodeFile(file.path, o) }.getOrNull()
                    }
            }
        Box(
            Modifier.size(80.dp, 58.dp).background(BizColors.Bg),
            contentAlignment = Alignment.Center,
        ) {
            bitmap?.let { Image(it.asImageBitmap(), null) }
        }
    }
}

/** A car ROM can supply neither a chooser nor a document provider. Local files always work. */
@Composable
internal fun <T> AssetPicker(
    kind: String,
    project: ThemePackage?,
    close: () -> Unit,
    useExisting: ((String) -> Unit)? = null,
    onLoaded: (T) -> Unit = {},
    validateExisting: ((String) -> Unit)? = null,
    loadExisting: ((String) -> T)? = null,
    load: (InputStream) -> T,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notify = rememberNotice()
    var revision by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val carZip = kind == "cars"
    val zip = kind == "themes" || carZip
    val font = kind == "fonts"
    val video = kind == "videos"
    val folder = when {
        font -> "fonts"
        video -> "videos"
        else -> "assets"
    }
    val local = project?.rootDirPath?.let { File(it, folder) }
    val dirs = remember(kind, revision) { Hub.platform.folders(kind) }
    val files by
        produceState<List<File>>(emptyList(), revision, kind) {
            value =
                withContext(Dispatchers.IO) {
                    val exts =
                        when {
                            carZip -> listOf("zip")
                            zip -> listOf("zip", "wctheme")
                            font -> listOf("ttf", "otf")
                            video -> listOf("mp4")
                            else -> listOf("png", "jpg", "jpeg", "webp")
                        }
                    (listOfNotNull(local) + dirs)
                        .flatMap { base ->
                            base
                                .walkTopDown()
                                .maxDepth(if (base == local) 12 else 2)
                                .filter {
                                    it.isFile && it.extension.lowercase() in exts && it.canRead()
                                }
                                .take(500)
                                .toList()
                                .sortedBy { it.name }
                        }
                        .distinct()
                }
        }
    fun read(opener: () -> InputStream?) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                val result =
                    withContext(Dispatchers.IO) { requireNotNull(opener()) { "文件不可读" }.use(load) }
                onLoaded(result)
                if (kind == "themes" && result is String && result.isNotBlank()) notify(result)
                close()
            } catch (e: Exception) {
                error =
                    when {
                        (carZip || validateExisting != null) && e is IllegalArgumentException ->
                            e.message ?: "请检查车模图片和画布尺寸"
                        carZip -> "请检查车模 ZIP 和图片格式"
                        video -> e.message?.takeIf { e is IllegalArgumentException }
                            ?: "视频无法读取，请选用支持的 MP4"
                        font -> "无法导入 · 请选择可解析的 TTF 或 OTF 字体"
                        !zip -> "无法导入 · 请检查图片格式和尺寸"
                        e is IllegalArgumentException && e.message?.contains('/') == false ->
                            "无法导入 · ${e.message}"
                        else -> "无法导入 · 请检查主题包格式、清单和资源是否完整"
                    }
            } finally {
                loading = false
            }
        }
    }
    val chooser =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) read { context.contentResolver.openInputStream(uri) }
        }
    val access =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) revision++ else error = "未获授权，可继续使用应用目录。"
        }
    val mime =
        when {
            zip -> "application/zip"
            font -> "*/*"
            video -> "video/mp4"
            else -> "image/*"
        }
    val canPick =
        remember(mime) {
            Intent(Intent.ACTION_GET_CONTENT)
                .setType(mime)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .resolveActivity(context.packageManager) != null
        }
    val title = when {
        carZip -> "导入整套车模"
        zip -> "导入主题包"
        font -> "字体库"
        video -> "视频库 · MP4"
        else -> "图片库"
    }
    StudioDialog(title, { if (!loading) close() }) {
        if (carZip) {
            Text("选一个内置车模生成可编辑副本，或导入等尺寸图片 ZIP（含 body.png）。会替换本组件的素材，可撤销。")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((id, name) in themeVehicleModels) {
                    Action("$name · $id", enabled = !loading) { read { carSkinTemplate(id) } }
                }
            }
        }
        Text("本机导入目录  ·  ${dirs.first().absolutePath}", color = BizColors.TextSecondary)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Action("重新扫描") { revision++ }
            if (canPick)
                Action("系统选择器") {
                    runCatching { chooser.launch(mime) }.onFailure { error = "系统选择器不可用，请从下方选择文件。" }
                }
            if (
                Build.VERSION.SDK_INT <= 32 &&
                    context.checkSelfPermission(
                        android.Manifest.permission.READ_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
            )
                Action("读取下载与 U 盘") {
                    runCatching { access.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE) }
                        .onFailure { error = "系统不支持请求权限，请用应用目录。" }
                }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotEmpty()) Text(error, color = BizColors.Warn)
        if (files.size > 8)
            OutlinedTextField(
                query,
                { query = it },
                singleLine = true,
                placeholder = { Text("按文件名搜索") },
                modifier = Modifier.fillMaxWidth(),
            )
        if (files.isEmpty()) Text("暂无可用文件。将文件放入导入目录，然后重新扫描。", color = BizColors.TextSecondary)
        LazyColumn(
            Modifier.heightIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                files
                    .filter { it.name.contains(query, true) }
                    .sortedBy { local != null && it.toPath().startsWith(local.toPath()) },
                key = { it.absolutePath },
            ) { file ->
                val existing = local != null && file.toPath().startsWith(local.toPath())
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(BizColors.CardSub)
                        .clickable(enabled = !loading) {
                            if (existing && (useExisting != null || loadExisting != null)) {
                                loading = true
                                scope.launch {
                                    try {
                                        if (font)
                                            withContext(Dispatchers.IO) { FontAsset.load(file) }
                                        val path = file.relativeTo(File(project!!.rootDirPath)).invariantSeparatorsPath
                                        if (validateExisting != null) {
                                            withContext(Dispatchers.IO) { validateExisting(path) }
                                        }
                                        if (loadExisting != null) {
                                            onLoaded(withContext(Dispatchers.IO) { loadExisting(path) })
                                        } else requireNotNull(useExisting)(path)
                                        close()
                                    } catch (e: IllegalArgumentException) {
                                        error = e.message ?: "素材不可用，请重新导入"
                                    } catch (_: Exception) {
                                        error = "素材不可用，请重新导入"
                                    } finally {
                                        loading = false
                                    }
                                }
                            } else read { file.inputStream() }
                        }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (video) BizPill("MP4") else if (!zip) AssetThumb(file, font)
                    Column(Modifier.weight(1f)) {
                        Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (video) "${file.length() / 1024} KiB  ·  " else "") +
                                if (existing) "当前主题" else file.parent.orEmpty(),
                            color = BizColors.TextSecondary,
                            fontSize = 13.sp,
                        )
                    }
                    Text(if (existing) "使用" else "导入", color = BizColors.Accent)
                }
            }
        }
    }
}
