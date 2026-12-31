package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.wulingcluster.theme.*

internal class ComponentSession(
    val initial: ThemePackage,
    val local: Boolean,
    val replaceId: String? = null,
) {
    val rootId = initial.widgets.single { it.parentId.isEmpty() }.id
}

/** Isolated edit stack for both a component in this theme and an item from My Components. */
@Composable
internal fun ComponentWindow(parent: StudioState, session: ComponentSession, applied: () -> Unit) {
    val context = LocalContext.current
    val library = remember { ComponentLibrary(context.filesDir) }
    val editor = remember(session) {
        StudioState(session.initial, session.rootId).also {
            it.dark = parent.dark
            it.vehicleModel = parent.vehicleModel
            it.scenario = parent.scenario
            it.driving = parent.driving
            it.page = parent.page
            it.navPreview = parent.navPreview
            it.previewMusic = parent.previewMusic
            it.musicDemo = parent.musicDemo
            it.showMusicControls = parent.showMusicControls
            it.previewBay = parent.previewBay
            it.electric = parent.electric
            it.demoGear = parent.demoGear
            it.assistPreview = parent.assistPreview
            it.bodyWord = parent.bodyWord
            it.lamps = parent.lamps
            it.speed = parent.speed
            it.sample = parent.sample
        }
    }
    val notice = rememberNotice()
    val scope = rememberCoroutineScope()
    DisposableEffect(session) {
        onDispose {
            if (session.local) library.discardWorkspace(session.initial)
        }
    }
    fun close() {
        parent.session = null
        if (session.local) {
            parent.showMyComponents = true
            parent.popup = "new"
        }
    }
    fun done() {
        if (editor.saving) return
        val doc = editor.doc
        if (!session.local) {
            runCatching { parent.doc.applyComponentScope(doc) }
                .onSuccess { parent.change(it, setOf(session.rootId)); close() }
                .onFailure { editor.message = it.message ?: "组件未保存" }
            return
        }
        editor.saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    library.save(doc, session.rootId, doc.manifest.name, session.replaceId)
                }
                notice("已保存到我的组件")
                close()
            } catch (e: Exception) {
                editor.message = e.message ?: "保存失败"
            } finally { editor.saving = false }
        }
    }
    StudioContent(editor, ::close, applied, ::done)
}

@Composable
internal fun ComponentActions(s: StudioState, n: ThemeWidget) {
    val root = n.id == s.scopeRoot
    val isComponent = n.id in s.doc.componentRoots
    if (isComponent) {
        if (!root) Action("编辑组件", Modifier.fillMaxWidth(), primary = true) { s.openComponent(n.id) }
        Bar {
            Action("适应内容") { s.command { s.doc.fitComponentRoot(n.id, root) } }
            if (!root) Action("展开为普通节点") { s.expand(n.id) }
        }
        Pick("调整尺寸", s.resizeMode.name, mapOf("FIT" to "等比缩放", "STRETCH" to "自由缩放", "FRAME" to "仅容器")) {
            s.resizeMode = ComponentResize.valueOf(it)
        }
    } else if (OfficialTemplates.canConvert(n)) {
        Action("转换为可编辑组件", Modifier.fillMaxWidth(), primary = true) { s.popup = "convert" }
    }
    if (!root) Bar {
        if (!isComponent || s.ids.size > 1) Action("合成为组件") { s.popup = "combine" }
        if (s.ids.size == 1) Action("保存到我的组件") { s.popup = "librarySave" }
    }
}

@Composable
internal fun ComponentDialogs(s: StudioState) {
    val library = rememberComponentLibrary()
    val scope = rememberCoroutineScope()
    val notice = rememberNotice()
    fun close() { s.popup = "" }
    when (s.popup) {
        "combine" -> TextEntry("合成为组件", if (s.ids.size == 1) s.current?.label.orEmpty() else "新组件", ::close) {
            s.combine(it)
        }
        "librarySave" -> s.current?.let { n ->
            TextEntry("保存到我的组件", n.label, ::close) { name ->
                val doc = s.doc
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { library.save(doc, n.id, name) } }
                        .onSuccess { notice("已保存到我的组件 · " + it.manifest.name) }
                        .onFailure { s.message = it.message ?: "保存失败" }
                }
            }
        }
        "convert" -> s.current?.let { n ->
            val doc = s.doc
            val car = n.component == ClusterComponent.CAR && n.carSkin?.custom != true
            var model by remember { mutableStateOf(s.vehicleModel) }
            val supported = !car || model == "F510S" || model == "F510C"
            val preview by key(doc, model, n.id) {
                produceState<Result<OfficialTemplates.Preview>?>(null) {
                    if (!supported) return@produceState
                    // Assign on the worker, so cancellation during I/O also releases staged car files.
                    var prepared: OfficialTemplates.Preview? = null
                    try {
                        withContext(Dispatchers.IO) { prepared = OfficialTemplates.prepare(doc, n.id, model) }
                        value = Result.success(checkNotNull(prepared))
                        awaitCancellation()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        value = Result.failure(error)
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { prepared?.close() }
                    }
                }
            }
            StudioDialog("转换 · " + n.label, ::close) {
                val prepared = preview?.getOrNull()
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val vehicle = n.component == ClusterComponent.CAR
                    Text(if (vehicle) "按车身和门灯分层，保留位置、分页和显示条件。转换后可撤销。"
                        else "展开当前布局中的子节点，可逐项编辑。保留位置、分页和显示条件，支持撤销。",
                        color = BizColors.TextSecondary)
                    if (vehicle && doc.scene.world.getValue(n.id).opacity in 1..99) {
                        Text("当前组件为半透明。转换后每层分别应用透明度，重叠处可能变深。", color = BizColors.Warn)
                    }
                    n.gaugeConversionNote()?.let { Text(it, color = BizColors.TextSecondary) }
                    if (car) {
                        Text("逐层复制原始门灯素材和阴影，固定为所选车身。云海和云朵可保留内置车模，或先在自定义车模中套用内置素材再转换。")
                        Bar {
                            for (id in listOf("F510S", "F510C"))
                                Action(id, selected = model == id) { model = id }
                        }
                    }
                    if (prepared != null) {
                        Text("新增 ${prepared.layout.widgets.size - doc.widgets.size} 个子节点", color = BizColors.Accent)
                        ConversionPreview(s, n, prepared.layout, model)
                    } else if (supported && preview == null) Text("正在准备转换预览…")
                    preview?.exceptionOrNull()?.let { Text(it.message.orEmpty(), color = BizColors.Warn) }
                }
                Action("确认转换", Modifier.fillMaxWidth(), primary = true,
                    enabled = !s.saving && prepared != null) {
                    if (prepared != null && s.doc === doc) {
                        s.change(prepared.layout, setOf(n.id))
                        if (n.id in s.doc.componentRoots) {
                            prepared.keep()
                            s.revealContents(n.id)
                            close()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberComponentLibrary(): ComponentLibrary {
    val context = LocalContext.current.applicationContext
    return remember(context) { ComponentLibrary(context.filesDir) }
}

@Composable
internal fun StudioChooser(s: StudioState, key: String, close: () -> Unit, scope: CoroutineScope) {
    val library = rememberComponentLibrary()
    val parent = if (key == "child") s.current?.id.orEmpty() else s.scopeRoot
    val base = s.doc
    fun <T> load(task: () -> T, done: (T) -> Unit) {
        s.saving = true
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { runCatching(task) }
            } finally { s.saving = false }
            result.onSuccess(done).onFailure { s.message = it.message ?: "组件操作失败" }
        }
    }
    fun insert(kind: ClusterComponent? = null, template: () -> ThemePackage) {
        load({
            val result = library.insert(base, template(), parent)
            // Native 1280x480 official sections have specific default positions.
            if (kind == null || parent.isNotEmpty()) result else {
                val m = base.manifest
                val root = result.widgets[base.widgets.size]
                val position = kind.create(root.id, m.width, m.height)
                result.copy(widgets = result.widgets.map {
                    if (it.id == root.id) root.copy(x = position.x, y = position.y) else it
                })
            }
        }) { s.inserted(it, base.widgets.size) }
    }
    ComponentChooser(key, close, s,
        onChoose = { type, kind ->
            if (type == null) s.speedGroup()
            else s.create(type, parent, replace = key == "component", kind = kind)
            if (s.drawer.isNotEmpty()) s.drawer = "props"
        },
        onShape = { id ->
            val m = base.manifest
            val item = if (id == "state.image") component(WidgetType.IMAGE, m.width, m.height)
                .copy(label = "多状态图片", effects = WidgetEffects(hideDefault = true))
            else createShape(id, m.width, m.height)
            s.create(item.type, parent, replace = key == "component", supplied = item)
            if (s.drawer.isNotEmpty()) s.drawer = "props"
        },
        onTemplate = { kind -> insert(kind) { OfficialTemplates.create(kind) } },
        onInsertPackage = { template -> insert { template } },
        onEditLibrary = { template ->
            load({ library.workspace(template) }) {
                s.session = ComponentSession(it, local = true, replaceId = template?.manifest?.id)
            }
        },
    )
}
