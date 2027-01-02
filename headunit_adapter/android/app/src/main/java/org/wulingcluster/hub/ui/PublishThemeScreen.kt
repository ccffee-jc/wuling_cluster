package org.wulingcluster.hub.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.store.*
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage

private const val UPLOAD_PAGE = 50
// These are work versions, independent of the Android versionCode and theme runtime.
private fun versionOrder(version: String): Long =
    if (workVersion.matches(version)) version.split('.').fold(0L) { n, part -> n * 10000 + part.toLong() }
    else -1L

private fun suggestedVersion(local: String, previous: StoreUpload?): String {
    if (previous == null) return local.takeIf(workVersion::matches) ?: "1.0.0"
    val last = versionOrder(previous.version)
    if (versionOrder(local) > last) return local
    if (previous.status == "rejected" || previous.status == "withdrawn") return previous.version
    val next = last + 1
    return "${next / 100000000}.${next / 10000 % 10000}.${next % 10000}"
}

private data class Publication(
    val source: String,
    val info: StoreInfo,
    val categories: List<String>,
    val uploads: List<StoreUpload>,
    val origin: StoreRecord?,
    val local: ThemePackage,
    val manifest: ThemeManifest,
)

@Composable
internal fun PublishThemeScreen(
    themeId: String,
    back: () -> Unit,
    openSettings: () -> Unit,
    openStore: () -> Unit,
) {
    val store = StoreRepository.get(LocalContext.current)
    val source by store.source.collectWhileStarted()
    var attempt by remember { mutableIntStateOf(0) }
    BackHandler(onBack = back)
    key(source, themeId, attempt) {
        var publication by remember { mutableStateOf<Publication?>(null) }
        var error by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            try {
                require(source.isNotBlank()) { "请先在设置中填写有效的仪表源地址。" }
                val info = store.info()
                require(info.upload) { "「${info.name}」暂未开放投稿。" }
                val repo = Hub.themeRepo
                val (local, manifest) = withContext(Dispatchers.IO) {
                    repo.getTheme(themeId) to repo.storeManifest(themeId)
                }
                val origin = store.origin(themeId)?.takeIf {
                    it.uploaded && it.source == source && it.repositoryId == info.repositoryId
                }
                require(info.models.any { it in storeModels }) { "当前仪表源没有开放本机支持的车型。" }
                val recent = store.uploads(pageSize = UPLOAD_PAGE)
                // An author's previous submission may be outside the first page.
                val linked = origin?.takeIf { record ->
                    recent.none { it.themeId == record.themeId }
                }?.let { store.submission(it.versionId) }
                val previous = if (linked == null) recent else recent + linked
                publication = Publication(
                    source, info, info.categories, previous, origin?.takeIf { record ->
                        previous.any { it.themeId == record.themeId }
                    }, local, manifest,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "暂时无法加载投稿信息"
            }
        }
        val data = publication
        if (data != null) PublicationEditor(data, store, back, openStore)
        else Column {
            Bar {
                Action("‹ 返回", click = back)
                Title("发布仪表主题")
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (error.isEmpty()) {
                    CircularProgressIndicator()
                    Text("正在读取仪表源和主题信息…")
                } else {
                    Text(error, color = BizColors.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (source.isNotBlank()) Action("重试") { attempt++ }
                        Action("仪表源设置", primary = true, click = openSettings)
                    }
                }
            }
        }
    }
}

private fun ThemeManifest.minimumApp() =
    minAppVersionName.ifBlank { if (minAppVersionCode > 1) "构建号 $minAppVersionCode" else "未指定" }

@Composable
private fun PublishPreview(data: Publication, reviewRequired: Boolean, modifier: Modifier) {
    var night by rememberSaveable { mutableStateOf(false) }
    val sample = remember(night) {
        StandardVehicleState(themeDark = night, powertrainCode = 1, gear = "D", speedKmh = 86, powerPct = 32, clockText = "09:21")
    }
    BizCard(modifier) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Title("本地预览", Modifier.weight(1f))
                CompactChip("日间", !night) { night = false }
                CompactChip("夜间", night) { night = true }
            }
            ThemeImage(data.local, sample, Modifier.fillMaxWidth().aspectRatio(8f / 3).clip(RoundedCornerShape(8.dp)))
            if (data.local.manifest.id == L31Constants.THEME_ID) {
                Text(
                    "流光翼境使用内置专用绘制效果。发布包仅保留可编辑组件，外观会有差异，请核对提交前的日夜预览。",
                    color = BizColors.Warn, fontSize = 14.sp,
                )
            }
            Title(data.local.manifest.name)
            with(data.manifest) {
                KeyVal("主题格式", "V$schemaVersion  ·  运行时 $minRuntime")
                KeyVal("最低基座版本", minimumApp())
                KeyVal("画布", "$width × $height")
            }
            HorizontalDivider(color = BizColors.Border)
            Text("发布到", color = BizColors.TextSecondary, fontSize = 14.sp)
            Text(data.info.name, color = BizColors.Accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(data.source, color = BizColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            BizPill(if (reviewRequired) "审核通过后上架" else "校验通过后上架")
            Text(
                "投稿仅发送主题包、模拟预览图和填写的发布信息。修改发布信息不会更改本地主题。",
                color = BizColors.TextSecondary, fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun PublishField(
    title: String,
    value: String,
    limit: Int,
    modifier: Modifier = Modifier,
    multiline: Boolean = false,
    password: Boolean = false,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value, { if (it.length <= limit || it.length < value.length) change(it) },
        modifier = modifier.fillMaxWidth(),
        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = !multiline,
        minLines = if (multiline) 2 else 1,
        maxLines = if (multiline) 6 else 1,
        keyboardOptions = if (password) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        shape = RoundedCornerShape(10.dp),
    )
}

private class CheckedPackage(val size: Long, val day: ByteArray, val night: ByteArray) {
    val consent = CompletableDeferred<Unit>()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublicationEditor(
    data: Publication,
    store: StoreRepository,
    back: () -> Unit,
    openStore: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cache = LocalContext.current.cacheDir
    val focus = LocalFocusManager.current
    val local = data.manifest
    var uploads by remember { mutableStateOf(data.uploads) }
    var uploadPage by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(data.uploads.size >= UPLOAD_PAGE) }
    var loadingMore by remember { mutableStateOf(false) }
    val works = remember(uploads) { uploads.distinctBy { it.themeId } }
    var target by rememberSaveable { mutableStateOf(data.origin?.themeId.orEmpty()) }
    val reviewRequired = if (target.isBlank()) data.info.reviewRequired else data.info.updateReviewRequired
    val availableModels = remember(data) { storeModels.keys.filter { it in data.info.models } }
    val prior = works.firstOrNull { it.themeId == target }
    val origin = data.origin?.takeIf { it.themeId == target }
    val remoteVersion = uploads.filter {
        it.themeId == target && it.status in listOf("published", "offline", "pending")
    }.maxByOrNull { versionOrder(it.version) }
    var selectWork by remember { mutableStateOf(false) }
    var selectCategory by remember { mutableStateOf(false) }
    var name by rememberSaveable(target) { mutableStateOf(prior?.name ?: origin?.name ?: local.name) }
    var author by rememberSaveable(target) {
        mutableStateOf(Hub.preferredPublishAuthor(local.author, origin?.author))
    }
    var version by rememberSaveable(target) {
        mutableStateOf(suggestedVersion(local.version, prior))
    }
    var category by rememberSaveable(target) {
        mutableStateOf(origin?.category?.takeIf { it in data.categories }.orEmpty())
    }
    var tags by rememberSaveable(target) { mutableStateOf(origin?.tags?.joinToString("，").orEmpty()) }
    var description by rememberSaveable(target) { mutableStateOf(origin?.description ?: local.description) }
    var changes by rememberSaveable(target) { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var selected by rememberSaveable(target, availableModels) {
        mutableStateOf(availableModels)
    }
    val modelIds = availableModels.filter { it in selected }
    val tagList = tags.split(',', '，', '、').map { it.trim() }.filter { it.isNotBlank() }.distinct()
    val manifest = local.copy(
        name = name.trim(), author = author.trim(), version = version.trim(),
        description = description.trim(), supportedModels = modelIds,
    )
    val issue = when {
        prior?.status == "pending" -> "此作品已有待审核版本，请先前往「我的投稿」查看"
        manifest.name.length !in 1..100 -> "请填写 1 至 100 字的主题名称"
        manifest.author.length !in 1..64 -> "请填写 1 至 64 字的作者昵称"
        !workVersion.matches(manifest.version) -> "请填写有效版本号，例如 1.0.0，每段最多四位"
        remoteVersion != null && versionOrder(manifest.version) <= versionOrder(remoteVersion.version) ->
            "新版本号须大于 ${remoteVersion.version}"
        modelIds.isEmpty() -> "请选择已确认适用的车型"
        tagList.size > 8 || tagList.any { it.length > 24 } -> "最多填写 8 个标签，每个不超过 24 字"
        manifest.description.length > 2000 -> "请将主题介绍缩短至 2000 字以内"
        data.info.inviteRequired && invite.isBlank() -> "请输入仓库邀请码"
        else -> null
    }

    var task by remember { mutableStateOf<Job?>(null) }
    var checked by remember { mutableStateOf<CheckedPackage?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var failure by remember { mutableStateOf("") }
    var failureTitle by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf<StoreUpload?>(null) }

    // Keep the ZIP private and scoped to a single attempt, including the confirmation
    // step. A dismissal, route change or network failure reaches the same cleanup.
    fun prepare() {
        if (task != null || issue != null) return
        focus.clearFocus()
        progress = -1f
        task = scope.launch {
            val folder = File(cache, "store-posts")
            val zip = File(folder, "${UUID.randomUUID()}.wctheme.zip")
            try {
                val payload = withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    // Remove orphaned uploads after process death, never active posts.
                    folder.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }
                        ?.forEach { it.delete() }
                    val (day, night) = Hub.themeRepo.exportForStore(local.id, zip, manifest)
                    require(zip.length() in 1..data.info.maxUploadBytes) {
                        "主题包 ${storeBytes(zip.length())}，超过仪表源上限 ${storeBytes(data.info.maxUploadBytes)}"
                    }
                    CheckedPackage(zip.length(), day, night)
                }
                checked = payload
                payload.consent.await()
                checked = null
                check(store.source.value == data.source) { "仪表源已切换，请重新提交" }
                progress = 0f
                submitted = store.upload(
                    localId = local.id, manifest = manifest, category = category, tags = tagList,
                    changelog = changes.trim(), themeId = target, inviteCode = invite.trim(),
                    file = zip, day = payload.day, night = payload.night,
                ) { progress = it.coerceIn(0f, 1f) }
                Hub.rememberThemeAuthor(manifest.author)
                invite = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failureTitle = if (progress < 0) "主题校验未通过" else "投稿失败"
                failure = e.message ?: "未能提交，请稍后再试"
            } finally {
                zip.delete()
                checked = null
                task = null
            }
        }
    }

    if (selectWork) {
        val labels = listOf("发布为新作品") + works.map { "${it.name}  ·  v${it.version}" }
        val choices = if (more) labels + "加载更早的投稿…" else labels
        Choices("选择要更新的作品", choices, { selectWork = false }) { index ->
            if (index < labels.size) target = works.getOrNull(index - 1)?.themeId.orEmpty()
            else scope.launch {
                loadingMore = true
                try {
                    val next = store.uploads(page = uploadPage + 1, pageSize = UPLOAD_PAGE)
                    val merged = (uploads + next).distinctBy { it.id }
                    more = next.size == UPLOAD_PAGE && merged.size > uploads.size
                    uploads = merged
                    uploadPage++
                    selectWork = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failureTitle = "加载投稿失败"
                    failure = e.message ?: "无法加载较早的投稿"
                } finally {
                    loadingMore = false
                }
            }
        }
    }
    if (selectCategory) {
        Choices("主题分类", listOf("不分类") + data.categories, { selectCategory = false }) {
            category = data.categories.getOrNull(it - 1).orEmpty()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Bar {
            Action("‹ 返回", click = back)
            Title(if (target.isEmpty()) "发布仪表主题" else "发布新版本")
            if (loadingMore) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else if (works.isNotEmpty() || target.isNotEmpty()) {
                Action(if (target.isEmpty()) "更新已有作品" else "切换作品") { selectWork = true }
            }
            if (target.isNotEmpty()) {
                Text("更新「${prior?.name ?: origin?.name}」", color = BizColors.Accent, maxLines = 1)
            }
        }
        Row(
            Modifier.weight(1f).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PublishPreview(data, reviewRequired, Modifier.weight(.38f).fillMaxHeight())
            BizCard(Modifier.weight(.62f).fillMaxHeight()) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PublishField("主题名称", name, 100) { name = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PublishField("作者昵称", author, 64, Modifier.weight(1f)) { author = it }
                        PublishField("版本号  ·  例如 1.0.0", version, 14, Modifier.weight(1f)) { version = it }
                    }
                    Text("适用车型 · 默认全选，请取消不适用的车型", color = BizColors.TextSecondary, fontSize = 15.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val all = modelIds.size == availableModels.size
                        Action("全部车型", selected = all) {
                            selected = if (all) emptyList() else availableModels
                        }
                        storeModels.forEach { (id, label) ->
                            Action(label, selected = id in selected, enabled = id in availableModels) {
                                selected = if (id in selected) selected - id else selected + id
                            }
                        }
                    }
                    if (data.categories.isNotEmpty()) {
                        Action("主题分类    ${category.ifBlank { "未选择" }}  ▾") { selectCategory = true }
                    }
                    PublishField("标签  ·  用逗号分隔，最多 8 个", tags, 240) { tags = it }
                    PublishField("主题介绍", description, 2000, multiline = true) { description = it }
                    PublishField("更新说明", changes, 1500, multiline = true) { changes = it }
                    if (data.info.inviteRequired) {
                        PublishField("仓库邀请码", invite, 128, password = true) { invite = it }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().background(BizColors.Rail).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                issue ?: "确认日夜预览和分享权限后再提交",
                Modifier.weight(1f), color = if (issue != null) BizColors.Warn else BizColors.TextSecondary,
            )
            if (prior?.status == "pending") Action("仪表商店", click = openStore)
            else Action("校验并预览", primary = true, enabled = issue == null && task == null && !loadingMore) { prepare() }
        }
    }

    val result = submitted
    val preview = checked
    val cancel = { task?.cancel(); Unit }
    when {
        result != null -> AlertDialog(
            onDismissRequest = back,
            title = { Title(if (result.status == "published") "主题已发布" else "投稿已提交") },
            text = {
                val state = if (result.status == "pending") "等待审核" else "可在「我的投稿」查看"
                Text("${result.name}  ·  v${result.version}\n$state")
            },
            confirmButton = { Action("仪表商店", primary = true, click = openStore) },
            dismissButton = { Action("返回", click = back) },
        )
        failure.isNotBlank() -> AlertDialog(
            onDismissRequest = { failure = "" },
            title = { Title(failureTitle) },
            text = { Text(failure) },
            confirmButton = { Action("知道了") { failure = "" } },
        )
        preview != null -> ConfirmPublication(data, manifest, reviewRequired, preview, cancel)
        task != null -> StudioDialog("发布仪表主题", cancel) {
            if (progress in 0f..0.9999f) {
                Text("正在上传  ${(progress * 100).toInt()}%")
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else {
                Text(if (progress < 0) "正在校验主题并生成日夜预览图…" else "等待服务器校验…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Action("取消", click = cancel)
        }
    }
}

@Composable
private fun ConfirmPublication(
    data: Publication,
    manifest: ThemeManifest,
    reviewRequired: Boolean,
    payload: CheckedPackage,
    dismiss: () -> Unit,
) {
    var permits by remember(payload) { mutableStateOf(false) }
    StudioDialog("确认投稿  ·  ${manifest.name}  v${manifest.version}", dismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf("日间" to payload.day, "夜间" to payload.night).forEach { (mode, bytes) ->
                    val preview = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(mode, color = BizColors.TextSecondary)
                        Image(preview, "$mode 预览图", Modifier.fillMaxWidth().aspectRatio(8f / 3))
                    }
                }
            }
            Text("发布到 ${data.info.name}  ·  ${storeBytes(payload.size)}  ·  本地校验通过", color = BizColors.Accent)
            Text(data.source, color = BizColors.TextSecondary)
            Text("适用车型  ${manifest.supportedModels.mapNotNull(storeModels::get).joinToString(" / ")}")
            Text("最低基座版本  ${manifest.minimumApp()}  ·  主题运行时 ${manifest.minRuntime}")
            Row(
                Modifier.fillMaxWidth().toggleable(permits, role = Role.Checkbox) { permits = it }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = permits, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                Text("我确认拥有该主题及素材的分享权限")
            }
            Action(
                if (reviewRequired) "提交审核" else "确认发布",
                Modifier.fillMaxWidth(), primary = true, enabled = permits,
            ) { payload.consent.complete(Unit) }
        }
    }
}
