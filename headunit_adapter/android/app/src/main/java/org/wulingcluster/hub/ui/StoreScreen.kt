package org.wulingcluster.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.store.*

private const val PAGE_SIZE = 12
private val sorts = linkedMapOf(
    "recommended" to "推荐", "newest" to "最近上新", "likes" to "最多点赞",
    "downloads" to "最多下载", "updated" to "最近更新", "hot" to "近期热门",
)

private enum class Section(val label: String) {
    ALL("发现"), LIKES("我的点赞"), UPLOADS("我的投稿")
}

private data class Search(
    val text: String = "",
    val model: String = "",
    val category: String = "",
    val sort: String = "recommended",
    val compatible: Boolean = false,
    val page: Int = 1,
)

@Composable
fun ThemeStoreScreen(openSettings: () -> Unit, openLocal: () -> Unit, publish: (String) -> Unit) {
    val repo = StoreRepository.get(LocalContext.current)
    val source by repo.source.collectWhileStarted()
    if (source.isEmpty()) {
        StorePlaceholder("尚未配置仪表源", "请在设置中填写有效的仪表源地址，即可浏览和下载更多主题。") {
            Action("前往设置", primary = true, click = openSettings)
        }
        return
    }
    // All results, dialogs and in-flight requests are scoped to the selected repository.
    key(source) {
        var info by remember { mutableStateOf<StoreInfo?>(null) }
        var problem by remember { mutableStateOf("") }
        var retry by remember { mutableIntStateOf(0) }
        LaunchedEffect(retry) {
            problem = ""
            try {
                info = repo.info()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message.orEmpty().ifBlank { "请检查网络和仪表源地址。" } }
        }
        val connected = info
        when {
            connected != null -> StoreCatalog(repo, connected, openLocal, publish, openSettings)
            problem.isNotEmpty() -> StorePlaceholder("仪表源暂时不可用", problem) {
                Action("前往设置", click = openSettings)
                Action("重新连接", primary = true) { retry++ }
            }
            else -> StoreLoading("正在连接仪表源")
        }
    }
}

@Composable
private fun StoreCatalog(
    repo: StoreRepository,
    info: StoreInfo,
    openLocal: () -> Unit,
    publish: (String) -> Unit,
    openSettings: () -> Unit,
) {
    var section by remember { mutableStateOf(Section.ALL) }
    var search by remember { mutableStateOf(Search()) }
    var page by remember { mutableStateOf<StorePage?>(null) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf<StoreTheme?>(null) }
    var download by remember { mutableStateOf<Pair<StoreTheme, StoreVersion>?>(null) }
    var likePending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val notice = rememberNotice()
    val grid = rememberLazyGridState()

    // Never refresh on the high-rate speed or lamp data stream.
    val link by Hub.link.collectWhileStarted { a, b ->
        a.vehicleFresh == b.vehicleFresh && a.deviceInfo.modelId == b.deviceInfo.modelId
    }
    val selection by Hub.targetSelection.collectWhileStarted()
    val device = remember(link, selection) { repo.model }
    val sourceModels = remember(info.models) { storeModels.filterKeys { it in info.models } }
    val filterModel = if (search.compatible && device in storeModels) device else search.model
    val unsupported = filterModel.isNotBlank() && filterModel !in sourceModels

    LaunchedEffect(section, search) { grid.scrollToItem(0) }
    LaunchedEffect(section, search, retry, filterModel, unsupported) {
        if (section == Section.UPLOADS) return@LaunchedEffect
        page = null
        error = ""
        if (unsupported) return@LaunchedEffect
        val query = search
        try {
            val result = repo.themes(
                q = query.text, model = filterModel, category = query.category, sort = query.sort,
                compatible = query.compatible, liked = section == Section.LIKES,
                page = query.page, pageSize = PAGE_SIZE,
            )
            if (result.items.isEmpty() && query.page > 1) search = query.copy(page = query.page - 1)
            else page = result.copy(items = result.items.distinctBy { it.id })
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message.orEmpty().ifBlank { "请稍后重试" } }
    }

    fun choose(next: Section) {
        if (section == next) return
        section = next
        search = Search()
    }

    fun like(theme: StoreTheme) {
        if (!info.like || likePending) return
        likePending = true
        scope.launch {
            try {
                val (liked, total) = repo.like(theme.id, !theme.liked)
                val updated = theme.copy(liked = liked, likes = total)
                if (active?.id == theme.id) active = updated
                if (section == Section.LIKES) retry++
                else page = page?.let { p -> p.copy(items = p.items.map { if (it.id == theme.id) updated else it }) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice(e.message ?: "点赞操作失败") }
            finally { likePending = false }
        }
    }

    BackHandler(section != Section.ALL) { choose(Section.ALL) }
    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
        StoreToolbar(info, section, ::choose, search.text, { search = search.copy(text = it, page = 1) }) { retry++ }
        if (section == Section.UPLOADS) {
            StoreUploads(repo, info, retry, openLocal, publish) { active = it }
        } else {
            StoreFilters(search, device, info.categories, sourceModels) { search = it.copy(page = 1) }
            val result = page
            when {
                unsupported -> StorePlaceholder(
                    "当前仪表源未声明支持${storeModels[filterModel] ?: filterModel}",
                    "可清除筛选浏览其他车型的主题，或切换到支持当前车型的仪表源。",
                ) {
                    Action("清除筛选", primary = true) { search = Search() }
                    Action("仪表源设置", click = openSettings)
                }
                error.isNotBlank() -> StorePlaceholder("主题列表加载失败", error) {
                    Action("仪表源设置", click = openSettings)
                    Action("重试", primary = true) { retry++ }
                }
                result == null -> StoreLoading("正在加载主题")
                result.items.isEmpty() -> {
                    val filtered = search.copy(sort = "recommended") != Search()
                    val likes = section == Section.LIKES
                    StorePlaceholder(
                        when { filtered -> "没有匹配的主题"; likes -> "还没有点赞"; else -> "暂无上架主题" },
                        when {
                            filtered -> "试试其他关键词或清除筛选条件。"
                            likes -> "在仪表商店点击心形按钮，喜欢的主题就会出现在这里。"
                            info.upload -> "从「我的主题」选择作品，打开「预览与管理」即可投稿。"
                            else -> "主题发布后会出现在这里。"
                        },
                    ) {
                        when {
                            filtered -> Action("清除筛选", primary = true) { search = Search() }
                            likes -> Action("浏览主题", primary = true) { choose(Section.ALL) }
                            info.upload -> Action("我的主题", primary = true, click = openLocal)
                        }
                    }
                }
                else -> LazyVerticalGrid(
                    GridCells.Adaptive(336.dp), Modifier.fillMaxSize(), state = grid,
                    contentPadding = PaddingValues(top = 12.dp, bottom = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(result.items, key = { it.id }) { theme ->
                        StoreCard(repo, info, theme, device, likePending, { like(theme) },
                            { active = theme }, { download = theme to theme.latest })
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        val pages = (result.total - 1).coerceAtLeast(0) / PAGE_SIZE + 1
                        StorePager(search.page, search.page < pages, "共 ${result.total} 款   ·   ${search.page} / $pages") {
                            search = search.copy(page = it)
                        }
                    }
                }
            }
        }
    }
    active?.let { theme ->
        StoreDetails(repo, info, theme, device, likePending, { like(theme) },
            { download = theme to it }, { active = null })
    }
    download?.let { (theme, version) ->
        StoreDownloadDialog(repo, info, theme, version, openLocal, {
            active = active?.let { it.copy(downloads = it.downloads + 1) }
            retry++
        }, { download = null })
    }
}

@Composable
private fun StoreToolbar(
    info: StoreInfo,
    section: Section,
    choose: (Section) -> Unit,
    query: String,
    search: (String) -> Unit,
    refresh: () -> Unit,
) {
    var draft by remember(section, query) { mutableStateOf(query) }
    val focus = LocalFocusManager.current
    fun submit() {
        focus.clearFocus()
        search(draft.trim())
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        val wide = maxWidth >= 920.dp
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (wide) {
                Title(info.name, Modifier.widthIn(max = 220.dp))
                Spacer(Modifier.width(4.dp))
            }
            Section.entries.forEach {
                if (it != Section.LIKES || info.like) {
                    Action(it.label, selected = it == section) { choose(it) }
                }
            }
            if (section != Section.UPLOADS) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(80) },
                    modifier = Modifier.weight(1f).semantics { contentDescription = "搜索主题" },
                    placeholder = { Text("主题、作者或关键词", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    trailingIcon = if (draft.isEmpty()) null else ({
                        TextButton(onClick = { draft = ""; search(""); focus.clearFocus() }) { Text("清空") }
                    }),
                )
                Action("搜索", primary = true, click = ::submit)
            } else Spacer(Modifier.weight(1f))
            Action("刷新", click = refresh)
        }
    }
}

@Composable
private fun StoreFilters(
    search: Search, device: String, categories: List<String>, sourceModels: Map<String, String>,
    set: (Search) -> Unit,
) {
    var choices by remember { mutableStateOf("") }
    val models = listOf("") + sourceModels.keys
    val labels = listOf("全部车型") + sourceModels.values
    val deviceSelected = search.compatible && device in storeModels
    val model = if (deviceSelected) device else search.model
    val categoryTitle = search.category.ifBlank { "全部分类" }
    val modelTitle = storeModels[model] ?: "全部车型"
    when (choices) {
        "model" -> Choices("适用车型", labels, { choices = "" }) {
            set(search.copy(model = models[it], compatible = search.compatible && (!deviceSelected || device == models[it])))
        }
        "category" -> Choices("选择分类", listOf("全部分类") + categories, { choices = "" }) {
            set(search.copy(category = if (it == 0) "" else categories[it - 1]))
        }
        "sort" -> Choices("排列方式", sorts.values.toList(), { choices = "" }) {
            set(search.copy(sort = sorts.keys.elementAt(it)))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 1080.dp
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (wide) sorts.forEach { (key, label) ->
                Action(label, selected = search.sort == key) { set(search.copy(sort = key)) }
            } else Action("${sorts[search.sort]}  ▾", selected = true) { choices = "sort" }
            Spacer(Modifier.width(4.dp))
            Action("$modelTitle  ▾", selected = model.isNotBlank()) { choices = "model" }
            if (categories.isNotEmpty()) {
                Action("$categoryTitle  ▾", Modifier.widthIn(max = 188.dp), selected = search.category.isNotBlank()) {
                    choices = "category"
                }
            }
            Action(if (search.compatible) "✓ 仅看兼容" else "仅看兼容", selected = search.compatible) {
                set(search.copy(compatible = !search.compatible))
            }
        }
    }
}

@Composable
private fun StoreCard(
    repo: StoreRepository, info: StoreInfo, theme: StoreTheme, device: String,
    likePending: Boolean, like: () -> Unit, detail: () -> Unit, download: () -> Unit,
) {
    val version = theme.latest
    val installed = repo.installed(theme.id)
    val problem = remember(version, device) { repo.incompatibility(version) }
    val current = installed?.versionId == version.id
    val canDownload = info.download && !current && problem == null
    BizCard(Modifier.fillMaxWidth()) {
        Column(Modifier.clickable(onClickLabel = "查看主题详情", onClick = detail).padding(12.dp)) {
            StorePreview(repo, version, night = !version.hasDay, thumb = true)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Title(theme.name, Modifier.weight(1f))
                BizPill("v${version.version}", BizColors.Accent, BizColors.AccentSoft)
            }
            Row(Modifier.padding(vertical = 6.dp)) {
                StoreLine(theme.author, Modifier.weight(1f, fill = false))
                StoreLine("   ·   ${storeModelText(version, compactFor = info)}")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StoreLike(theme, info.like, likePending, like)
                StoreLine("↓ ${storeCount(theme.downloads)}   ·   ${storeBytes(version.size)}", Modifier.weight(1f))
                Action(
                    when {
                        !info.download -> "详情"
                        problem != null -> "兼容详情"
                        current -> "已安装"
                        installed != null -> "更新"
                        else -> "下载"
                    }, primary = canDownload,
                    click = if (canDownload) download else detail,
                )
            }
        }
    }
}
