package org.wulingcluster.hub.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.wulingcluster.hub.store.*

private fun uncertain(version: StoreVersion, device: String) =
    device.isBlank() || version.supportedModels.isEmpty() || version.minAppVersionName.isEmpty()

@Composable
internal fun StoreDetails(
    repo: StoreRepository, info: StoreInfo, theme: StoreTheme, device: String,
    likePending: Boolean, like: () -> Unit, download: (StoreVersion) -> Unit, close: () -> Unit,
) {
    var versions by remember(theme.id) { mutableStateOf(emptyList<StoreVersion>()) }
    var selected by remember(theme.id) { mutableStateOf(theme.latest) }
    var night by remember(selected) { mutableStateOf(!selected.hasDay && selected.hasNight) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    val installed = repo.installed(theme.id)
    val current = installed?.versionId == selected.id
    val problem = remember(selected, device) { repo.incompatibility(selected) }
    val alternative = remember(versions, device, problem) {
        if (problem == null) null else versions.firstOrNull { repo.incompatibility(it) == null }
    }
    LaunchedEffect(theme.id, retry) {
        loading = true
        error = ""
        try {
            versions = repo.versions(theme.id).distinctBy { it.id }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "版本列表加载失败" }
        finally { loading = false }
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(20.dp).widthIn(max = 1310.dp).fillMaxWidth().fillMaxHeight(.95f),
            shape = RoundedCornerShape(20.dp), color = BizColors.Card,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Title(theme.name, Modifier.weight(1f))
                    BizPill("v${selected.version}", BizColors.Accent, BizColors.AccentSoft)
                    Action("关闭", click = close)
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(
                        Modifier.weight(1.25f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        StorePreview(repo, selected, night)
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Action("日间", selected = !night, enabled = selected.hasDay) { night = false }
                            Action("夜间", selected = night, enabled = selected.hasNight) { night = true }
                            StoreLike(theme, info.like, likePending, like)
                            StoreLine("${storeCount(theme.downloads)} 次下载")
                        }
                        StoreLine("作者   ${theme.author}    ·    ${theme.category.ifBlank { "未分类" }}")
                        if (theme.tags.isNotEmpty()) Text(theme.tags.joinToString("   ") { "#$it" }, color = BizColors.Accent)
                        if (theme.description.isNotBlank()) Text(theme.description)
                    }
                    LazyColumn(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            when {
                                problem != null -> Text(problem, color = BizColors.Warn)
                                uncertain(selected, device) -> Text("兼容性待确认，导入时将再次校验", color = BizColors.Warn)
                                else -> Text("当前设备兼容", color = BizColors.Accent)
                            }
                        }
                        if (alternative != null) item {
                            Action("查看可用版本  v${alternative.version}", selected = true) { selected = alternative }
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeyVal("适用车型", storeModelText(selected))
                                KeyVal("最低基座", selected.minAppVersionName.ifBlank {
                                    if (selected.minAppVersionCode > 1) "构建号 ${selected.minAppVersionCode}" else "未声明"
                                })
                                KeyVal("当前基座", repo.appVersionName)
                                KeyVal("主题格式", "V${selected.schemaVersion}   ·   运行时 ${selected.minRuntime}")
                                KeyVal("文件大小", storeBytes(selected.size))
                                KeyVal("发布于", storeDate(selected.publishedAt))
                                if (installed != null) KeyVal("已安装", "v${installed.version}")
                                if (selected.changelog.isNotBlank()) {
                                    StoreLine("更新说明")
                                    Text(selected.changelog)
                                }
                            }
                        }
                        item {
                            HorizontalDivider(color = BizColors.Border, modifier = Modifier.padding(vertical = 8.dp))
                            Title("历史版本")
                        }
                        when {
                            loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            error.isNotEmpty() -> item {
                                Text(error, color = MaterialTheme.colorScheme.error)
                                Action("重新加载") { retry++ }
                            }
                            versions.isEmpty() -> item { StoreLine("暂无其他版本") }
                            else -> items(versions, key = { it.id }) { version ->
                                val reason = repo.incompatibility(version)
                                Surface(
                                    onClick = { selected = version }, modifier = Modifier.fillMaxWidth(),
                                    color = if (selected.id == version.id) BizColors.AccentSoft else BizColors.CardSub,
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row {
                                            Text("v${version.version}", Modifier.weight(1f))
                                            StoreLine(when {
                                                version.id == theme.latest.id -> "当前上架"
                                                installed?.versionId == version.id -> "已安装"
                                                else -> storeDate(version.publishedAt)
                                            })
                                        }
                                        StoreLine(
                                            reason ?: "${storeModelText(version, compactFor = info)}   ·   ${storeBytes(version.size)}",
                                            color = if (reason == null) BizColors.TextSecondary else BizColors.Warn,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    StoreLine("保留旧版本，下载后请在「我的主题」中确认应用。", Modifier.weight(1f))
                    Action(
                        when {
                            !info.download -> "仓库已关闭下载"
                            current -> "已安装"
                            problem != null -> "当前版本不兼容"
                            else -> "下载 v${selected.version}   ·   ${storeBytes(selected.size)}"
                        },
                        primary = true, enabled = info.download && !current && problem == null,
                    ) { download(selected) }
                }
            }
        }
    }
}

@Composable
internal fun StoreDownloadDialog(
    repo: StoreRepository, info: StoreInfo, theme: StoreTheme, version: StoreVersion,
    openLocal: () -> Unit, complete: () -> Unit, close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var progress by remember { mutableFloatStateOf(0f) }
    var cancelling by remember { mutableStateOf(false) }
    val busy = task != null
    val importing = progress >= 1f
    fun start() {
        progress = 0f
        error = ""
        task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                repo.download(theme, version) { progress = it.coerceIn(0f, 1f) }
                done = true
                complete()
            } catch (_: CancellationException) { close() }
            catch (e: Exception) { error = e.message.orEmpty().ifBlank { "下载失败，请重试" } }
            finally { task = null }
        }
        task?.start()
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Title(when {
            done -> "已加入我的主题"
            cancelling -> "正在取消"
            busy && importing -> "正在校验并导入"
            busy -> "正在下载  ${(progress * 100).toInt()}%"
            error.isNotBlank() -> "下载失败"
            else -> "下载主题"
        }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${theme.name}   v${version.version}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                StoreLine("${storeModelText(version, compactFor = info)}   ·   ${storeBytes(version.size)}")
                when {
                    busy && importing -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    busy -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    done -> Text("当前仪表未改变。可在「我的主题」中预览和应用。")
                    error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
                    else -> {
                        if (uncertain(version, repo.model)) Text("车型或最低基座版本待确认。", color = BizColors.Warn)
                        Text("将安装为独立副本，保留原主题和本地修改。请仅从可信仪表源下载。")
                    }
                }
            }
        },
        confirmButton = {
            when {
                done -> Action("我的主题", primary = true, click = openLocal)
                !busy -> Action(if (error.isEmpty()) "确认下载" else "重试", primary = true, click = ::start)
            }
        },
        dismissButton = {
            Action(if (done) "继续浏览" else "取消", enabled = !cancelling && !(busy && importing)) {
                if (!busy) close()
                else {
                    cancelling = true
                    task?.cancel()
                }
            }
        },
    )
}
