package org.wulingcluster.hub.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.theme.*

/** States, motion and shapes share the node's effects. Edit only the requested fields. */
@Composable
internal fun BehaviorInspector(s: StudioState, n: ThemeWidget) {
    if (!WidgetEffects.supports(n)) return
    val effects = n.effects ?: WidgetEffects()
    var states by remember(n.id) { mutableStateOf(false) }
    var motions by remember(n.id) { mutableStateOf(false) }
    var appearance by remember(n.id) { mutableStateOf(false) }
    fun apply(next: WidgetEffects) {
        s.edit(n.id) { it.copy(effects = next.takeUnless { value -> value.empty }) }
    }
    val label = if (n.type == WidgetType.IMAGE) "多状态图片" else "状态样式"
    Action("$label · ${effects.states.size} 条", Modifier.fillMaxWidth(), selected = effects.states.isNotEmpty()) {
        states = true
    }
    Action("行为 · ${effects.motions.size} 项", Modifier.fillMaxWidth(), selected = effects.motions.isNotEmpty()) {
        motions = true
    }
    val appearanceTitle = if (WidgetEffects.supportsShadow(n)) "镜像与阴影" else "镜像"
    Action(appearanceTitle, Modifier.fillMaxWidth(), selected = effects.mirrorX || effects.mirrorY || effects.shadow != null) {
        appearance = true
    }
    if (appearance) SurfaceEditor(s, n, effects, appearanceTitle, { appearance = false }) {
        apply(it)
        appearance = false
    }
    if (n.binding == "speed_kmh" && n.type == WidgetType.TEXT && !effects.guaranteesSpeed) {
        Text("保留另一处常显置顶车速，或移除会改变车速可见性的样式和行为。", color = BizColors.Warn, fontSize = 14.sp)
    }
    if (states) StateList(s, n, label, effects, { states = false }, ::apply)
    if (motions) MotionInspector(n, effects, { motions = false }, ::apply)
}

/** A single undo operation for the entire appearance edit. The preview is private until confirmation. */
@Composable
private fun SurfaceEditor(
    s: StudioState, n: ThemeWidget, effects: WidgetEffects, title: String,
    close: () -> Unit, save: (WidgetEffects) -> Unit,
) {
    var draft by remember { mutableStateOf(effects) }
    var shadow by remember { mutableStateOf(effects.shadow ?: WidgetShadow()) }
    var enabled by remember { mutableStateOf(effects.shadow != null) }
    val result = draft.copy(shadow = shadow.takeIf { enabled })
    val sample = if (n.type == WidgetType.IMAGE && n.assetDark.isBlank() && n.assetLight.isBlank())
        effects.states.firstOrNull { !it.hidden && (it.assetDark.isNotEmpty() || it.assetLight.isNotEmpty()) }
        else null
    StudioDialog("$title · ${n.label}", close) {
        Row(
            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(.36f).verticalScroll(rememberScrollState())) {
                StatePreview(s, n, result, sample ?: StateStyle(), appearance = true)
                if (sample != null) Text("使用首个可见状态的素材预览。", color = BizColors.TextSecondary, fontSize = 14.sp)
            }
            Column(
                Modifier.weight(.64f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Toggle("水平镜像", draft.mirrorX) { draft = draft.copy(mirrorX = it) }
                Toggle("垂直镜像", draft.mirrorY) { draft = draft.copy(mirrorY = it) }
                if (n.type == WidgetType.TEXT && n.binding == "speed_kmh" && (draft.mirrorX || draft.mirrorY)) {
                    Text("镜像文字不能作为唯一的常显车速。", color = BizColors.Warn, fontSize = 14.sp)
                }
                if (WidgetEffects.supportsShadow(n)) {
                    Toggle("投影", enabled) { enabled = it }
                    if (enabled) {
                        Text("阴影限制在节点内。颜色可用 AARRGGBB 调整透明度。", color = BizColors.TextSecondary, fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Num("偏移 X", shadow.dx, Modifier.weight(1f)) { shadow = shadow.copy(dx = it.coerceIn(-64f, 64f)) }
                            Num("偏移 Y", shadow.dy, Modifier.weight(1f)) { shadow = shadow.copy(dy = it.coerceIn(-64f, 64f)) }
                        }
                        Num("模糊半径", shadow.blur, Modifier.fillMaxWidth()) {
                            shadow = shadow.copy(blur = it.coerceIn(.5f, 32f))
                        }
                        PaintField("日间色", shadow.colorLight) { shadow = shadow.copy(colorLight = it) }
                        PaintField("夜间色", shadow.colorDark) { shadow = shadow.copy(colorDark = it) }
                    }
                }
            }
        }
        Action("保存外观", Modifier.fillMaxWidth(), primary = true) { save(result) }
    }
}

private val ThemeWidget.canSwapImage: Boolean
    get() = type == WidgetType.IMAGE || type == WidgetType.BACKGROUND && effects?.shape == null

private fun stateChoices(lamps: Map<String, String>): Map<String, String> = buildMap {
    for ((op, text) in Signals.comparisons) put(op, "数值${text}阈值")
    putAll(Signals.presence)
    putAll(Signals.conditions.filterKeys { it.isNotBlank() })
    for ((key, label) in lamps + ("hv" to "HV 高压指示")) {
        put("on:$key", "亮 · $label")
        put("off:$key", "灭 · $label")
    }
}

private fun stateConditionName(value: String, choices: Map<String, String>): String {
    val op = value.substringBefore(':')
    val wire = value.substringAfter(':').substringBefore(':')
    val field = Signals.names[Signals.legacy(wire)] ?: wire
    return when (op) {
        in Signals.comparisons -> field + Signals.comparisons[op] + value.substringAfterLast(':')
        in Signals.presence -> "$field · ${Signals.presence[op]}"
        else -> choices[value] ?: value
    }
}

@Composable
private fun StateList(
    s: StudioState, n: ThemeWidget, title: String, effects: WidgetEffects,
    close: () -> Unit, apply: (WidgetEffects) -> Unit,
) {
    val lamps = Hub.platform.profile.lamps
    val choices = remember(lamps) { stateChoices(lamps) }
    val items = effects.states
    val list = rememberLazyListState()
    var editing by remember { mutableStateOf<Int?>(null) }
    var remove by remember { mutableStateOf<Int?>(null) }
    val selected = editing
    if (selected != null) {
        StateEntry(s, n, selected, effects, choices, { editing = null }) {
            apply(it)
            editing = null
        }
        return
    }
    remove?.let { index ->
        Confirm("删除状态 ${index + 1}？", "其他状态的匹配顺序会保留。", { remove = null }) {
            apply(effects.copy(states = items.toMutableList().apply { removeAt(index) }))
        }
    }
    fun move(index: Int, to: Int) {
        apply(effects.copy(states = items.toMutableList().apply { add(to, removeAt(index)) }))
    }
    StudioDialog("$title · ${n.label}", close) {
        Text("从上到下使用第一条满足全部条件的状态。把更具体的组合放在前面。", color = BizColors.TextSecondary)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Action("＋ 添加状态", primary = true, enabled = items.size < 64) { editing = items.size }
            Box(Modifier.weight(1f)) {
                Toggle("未匹配时隐藏", effects.hideDefault) { apply(effects.copy(hideDefault = it)) }
            }
        }
        if (!effects.hideDefault) {
            val path = if (s.dark) n.assetDark.ifBlank { n.assetLight } else n.assetLight.ifBlank { n.assetDark }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (n.canSwapImage && path.isNotBlank()) AssetThumb(File(s.doc.rootDirPath, path), false)
                when {
                    n.dynamic == DYNAMIC_COVER -> Text("未匹配时使用实时专辑封面。", color = BizColors.TextSecondary)
                    n.type == WidgetType.IMAGE && path.isBlank() ->
                        Text("当前没有默认图片。可回到节点属性选择日间图或夜间图。", color = BizColors.Warn)
                    else -> Text("未匹配时沿用节点的默认外观。", color = BizColors.TextSecondary)
                }
            }
        }
        if (items.isEmpty()) Text("可按门灯、挡位、导航、数值等条件切换外观。", color = BizColors.TextSecondary)
        LazyColumn(
            Modifier.weight(1f, fill = false).heightIn(max = 440.dp),
            state = list,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(items) { index, item ->
                Column(Modifier.fillMaxWidth().background(BizColors.Rail).padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BizPill("${index + 1}", fg = BizColors.Accent)
                        val picture = item.assetDark.ifBlank { item.assetLight }
                        if (picture.isNotEmpty() && !item.hidden) AssetThumb(File(s.doc.rootDirPath, picture), false)
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.conditions.joinToString(" 且 ") { stateConditionName(it, choices) }.ifBlank { "始终匹配" },
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            if (item.hidden) Text("隐藏节点", color = BizColors.TextSecondary)
                            else if (item.blinkMs > 0) Text("闪烁周期 ${item.blinkMs} ms", color = BizColors.TextSecondary)
                            if (items.take(index).any { item.conditions.containsAll(it.conditions) }) {
                                Text("前面的状态会优先匹配，请上移或调整条件。", color = BizColors.Warn, fontSize = 14.sp)
                            }
                        }
                        Action("编辑") { editing = index }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        CompactChip("上移", enabled = index > 0) { move(index, index - 1) }
                        CompactChip("下移", enabled = index < items.lastIndex) { move(index, index + 1) }
                        CompactChip("复制", enabled = items.size < 64) {
                            apply(effects.copy(states = items.toMutableList().apply { add(index + 1, item) }))
                        }
                        CompactChip("删除") { remove = index }
                    }
                }
            }
        }
    }
}

@Composable
private fun StateEntry(
    s: StudioState, n: ThemeWidget, index: Int, effects: WidgetEffects, choices: Map<String, String>,
    close: () -> Unit, save: (WidgetEffects) -> Unit,
) {
    var draft by remember { mutableStateOf(effects.states.getOrNull(index) ?: StateStyle()) }
    var tab by remember { mutableIntStateOf(0) }
    val next = effects.copy(states = effects.states.toMutableList().apply {
        if (index == size) add(draft) else set(index, draft)
    })
    val problem = remember(n, next) {
        runCatching { next.validate(n.copy(effects = next)) }.exceptionOrNull()?.message
    }
    StudioDialog("状态 ${index + 1} · ${n.label}", close) {
        Bar {
            CompactChip("条件 · ${draft.conditions.size}", tab == 0) { tab = 0 }
            CompactChip(if (n.canSwapImage) "图片与外观" else "外观", tab == 1) { tab = 1 }
            CompactChip("位置与尺寸", tab == 2, enabled = !draft.hidden) { tab = 2 }
        }
        Row(
            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(.32f).verticalScroll(rememberScrollState())) {
                if (problem == null) StatePreview(s, n, effects, draft)
                else Text(problem, color = BizColors.Warn)
            }
            key(tab) {
                Column(
                    Modifier.weight(.68f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tab) {
                        0 -> StateConditions(draft.conditions, choices) { draft = draft.copy(conditions = it) }
                        1 -> StateAppearance(s, n, draft) { draft = it }
                        else -> StateGeometry(n, draft) { draft = it }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                if (draft.conditions.isEmpty()) "未指定条件，会匹配所有状态。" else "保存后可用「模拟车况」检查联动。",
                Modifier.weight(1f), color = if (draft.conditions.isEmpty()) BizColors.Warn else BizColors.TextSecondary,
            )
            if (tab == 0) Action("配置外观") { tab = 1 }
            Action("保存状态", primary = true, enabled = problem == null) { save(next) }
        }
    }
}

@Composable
private fun StateConditions(values: List<String>, options: Map<String, String>, set: (List<String>) -> Unit) {
    var choose by remember { mutableStateOf<Int?>(null) }
    fun update(index: Int, value: String) {
        set(values.toMutableList().apply { if (index == size) add(value) else set(index, value) })
    }
    choose?.let { index ->
        val keys = options.keys.toList()
        Choices("选择条件", options.map { (k, v) -> "$v · $k" }, { choose = null }) {
            val key = keys[it]
            val prev = values.getOrNull(index)
            val old = prev?.substringBefore(':').orEmpty()
            val field = prev?.substringAfter(':')?.substringBefore(':')
            val wire = field.takeIf { old in Signals.comparisons || old in Signals.presence } ?: "battery.soc"
            val condition = when (key) {
                in Signals.comparisons -> {
                    val numeric = wire.takeIf { id -> Signals.legacy(id) in Signals.numeric } ?: "battery.soc"
                    val limit = prev?.substringAfterLast(':')?.takeIf { old in Signals.comparisons } ?: "20"
                    "$key:$numeric:$limit"
                }
                in Signals.presence -> "$key:$wire"
                else -> key
            }
            update(index, condition)
        }
    }
    Action("＋ 添加条件", Modifier.fillMaxWidth(), enabled = values.size < 16) { choose = values.size }
    values.forEachIndexed { index, value ->
        val op = value.substringBefore(':')
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(stateConditionName(value, options), Modifier.weight(1f), selected = true) { choose = index }
            CompactChip("移除") { set(values.toMutableList().apply { removeAt(index) }) }
        }
        if (op in Signals.comparisons || op in Signals.presence) {
            val wire = value.substringAfter(':').substringBefore(':')
            val threshold = value.substringAfterLast(':')
            val comparison = op in Signals.comparisons
            val sources = remember(comparison) {
                if (comparison) Signals.names.filterKeys { it in Signals.numeric } else Signals.names
            }
            Pick("信号", Signals.legacy(wire), sources) {
                update(index, "$op:${Signals.wire(it)}" + if (comparison) ":$threshold" else "")
            }
            if (comparison) Num("阈值", threshold.toFloat(), Modifier.fillMaxWidth()) {
                update(index, "$op:$wire:$it")
            }
        }
    }
}

@Composable
private fun StateAppearance(s: StudioState, n: ThemeWidget, item: StateStyle, change: (StateStyle) -> Unit) {
    Toggle("匹配时隐藏节点", item.hidden) { change(item.copy(hidden = it)) }
    if (item.hidden) return

    if (n.canSwapImage) {
        var chooseNight by remember { mutableStateOf<Boolean?>(null) }
        fun use(night: Boolean, path: String) {
            change(if (night) item.copy(assetDark = path) else item.copy(assetLight = path))
        }
        chooseNight?.let { night ->
            val id = s.doc.manifest.id
            AssetPicker("images", s.doc, { chooseNight = null }, { use(night, it) }, { use(night, it) }) {
                Hub.themeRepo.addAsset(id, false, it)
            }
        }
        Text("只选一张图时日夜共用。两张都留空则沿用节点素材。", color = BizColors.TextSecondary, fontSize = 14.sp)
        for (night in listOf(false, true)) {
            val name = if (night) "夜间图" else "日间图"
            val path = if (night) item.assetDark else item.assetLight
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (path.isNotBlank()) AssetThumb(File(s.doc.rootDirPath, path), false)
                Action("$name · " + (if (path.isBlank()) "选图" else "替换"), Modifier.weight(1f)) { chooseNight = night }
                if (path.isNotBlank()) CompactChip("清除") { use(night, "") }
            }
        }
    }
    if (n.type != WidgetType.IMAGE) {
        val accent = n.type != WidgetType.BACKGROUND && (n.type != WidgetType.TEXT || n.modeTint ||
            n.binding in listOf("gear", "gear_strip", "powertrain_mode"))
        val dark = if (accent) n.accentColor else n.colorDark
        val light = if (accent) n.accentColor else n.colorLight
        val color = item.colorDark.isNotEmpty() || item.colorLight.isNotEmpty()
        Toggle(if (accent) "更改强调色" else "更改颜色", color) {
            change(if (it) item.copy(colorDark = dark, colorLight = light) else item.copy(colorDark = "", colorLight = ""))
        }
        if (color) {
            PaintField("日间色", item.colorLight.ifEmpty { item.colorDark }) { change(item.copy(colorLight = it)) }
            PaintField("夜间色", item.colorDark.ifEmpty { item.colorLight }) { change(item.copy(colorDark = it)) }
        }
    }
    StateValue("保留原不透明度 %", item.opacity, 100) { change(item.copy(opacity = it?.toInt()?.coerceIn(0, 100))) }
    if (n.effects?.motions?.any { it.kind == EffectKind.BLINK } == true) {
        Text("节点已启用全局闪烁。移除该行为后可按状态设置闪烁。", color = BizColors.TextSecondary, fontSize = 14.sp)
    } else {
        Toggle("匹配时闪烁", item.blinkMs > 0) { change(item.copy(blinkMs = if (it) 1000 else 0)) }
        if (item.blinkMs > 0) {
            Num("闪烁周期 ms", item.blinkMs, Modifier.fillMaxWidth()) {
                change(item.copy(blinkMs = it.toInt().coerceIn(100, 600_000)))
            }
            Text("周期包含亮起和熄灭两段。转向灯应跟随车辆信号，请保持此开关关闭。", color = BizColors.TextSecondary, fontSize = 14.sp)
        }
    }
    if (n.type == WidgetType.TEXT) {
        StateValue("字号", item.fontSize, n.fontSize) { change(item.copy(fontSize = it?.coerceIn(1f, 512f))) }
        // These built-in formatters return complete strings, regardless of the format field.
        if (n.binding in listOf("gear_strip", "odo_trip", "soc_range", "odo_short", "powertrain_mode", "page_label")) return
        val label = if (n.binding.isBlank()) "文字" else "格式 · %s 为数据"
        var editing by remember { mutableStateOf(false) }
        if (editing) TextEntry(label, item.format ?: n.format, { editing = false }) {
            change(item.copy(format = it))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("$label · " + (item.format ?: n.format), Modifier.weight(1f)) { editing = true }
            if (item.format != null) CompactChip("恢复默认") { change(item.copy(format = null)) }
        }
    }
}

@Composable
private fun StateValue(label: String, value: Number?, inherited: Number, change: (Float?) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Num(label, value ?: inherited, Modifier.weight(1f)) { change(it) }
        if (value != null) CompactChip("恢复默认") { change(null) }
        else Text("沿用节点", color = BizColors.TextSecondary, fontSize = 14.sp)
    }
}

@Composable
private fun StateGeometry(n: ThemeWidget, item: StateStyle, change: (StateStyle) -> Unit) {
    Text("仅调整当前节点，相对原位置偏移，单位为画布像素。", color = BizColors.TextSecondary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Num("偏移 X", item.dx, Modifier.weight(1f)) { change(item.copy(dx = it.toInt().coerceIn(-8192, 8192))) }
        Num("偏移 Y", item.dy, Modifier.weight(1f)) { change(item.copy(dy = it.toInt().coerceIn(-8192, 8192))) }
    }
    StateValue("宽", item.width, n.width) { change(item.copy(width = it?.toInt()?.coerceIn(1, 8192))) }
    StateValue("高", item.height, n.height) { change(item.copy(height = it?.toInt()?.coerceIn(1, 8192))) }
    Action("恢复原位置和尺寸", Modifier.fillMaxWidth()) {
        change(item.copy(dx = 0, dy = 0, width = null, height = null))
    }
}

/** Force only this rule in a local scene. The theme, global preview conditions and animation stay intact. */
@Composable
private fun StatePreview(
    s: StudioState, n: ThemeWidget, effects: WidgetEffects, item: StateStyle, appearance: Boolean = false,
) {
    var night by remember { mutableStateOf(s.dark) }
    Text(if (appearance) "外观预览" else "匹配外观预览", color = BizColors.TextPrimary, fontSize = 16.sp)
    Spacer(Modifier.height(8.dp))
    val demoTime = ComponentSamples.PREVIEW_TIME_MS
    val nav = remember(s.navPreview) { ComponentSamples.nav(demoTime, s.navPreview) }
    val music = if (s.previewMusic) ComponentSamples.music else null
    val renderer = remember(music) {
        ThemeCanvasRenderer().apply { setL31MusicDataSource(music) }
    }
    DisposableEffect(renderer) { onDispose { renderer.clearCache() } }
    val sample = s.preview.copy(themeDark = night)
    val preview = remember(n, effects, item, night, nav, music) {
        val forced = effects.copy(
            states = listOf(item.copy(conditions = emptyList(), dx = 0, dy = 0, blinkMs = 0)),
            motions = emptyList(), hideDefault = false,
        )
        val single = n.copy(
            x = 0, y = 0, parentId = "", anchor = 0, visible = true,
            pageFilter = -1, condition = "", effects = forced,
        )
        val theme = ThemePackage(s.doc.manifest, listOf(single), s.doc.rootDirPath)
        EditorScene(theme.scene, sample, emptySet(), LampView.SIMULATED, emptySet(),
            nav = nav, music = music?.snapshotMusic(), now = demoTime)
    }
    val w = item.width ?: n.width
    val h = item.height ?: n.height
    val previewColors = bizPalette(night)
    Box(
        Modifier.fillMaxWidth().height(136.dp).background(previewColors.Bg),
        contentAlignment = Alignment.Center,
    ) {
        if (item.hidden || item.opacity == 0) {
            Text("隐藏", color = previewColors.TextSecondary)
        } else {
            Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                val fit = minOf(size.width / w, size.height / h)
                val c = drawContext.canvas.nativeCanvas
                val saved = c.save()
                try {
                    c.translate((size.width - w * fit) / 2f, (size.height - h * fit) / 2f)
                    c.scale(fit, fit)
                    c.clipRect(0, 0, w, h)
                    renderer.renderEditor(c, preview, false, nav, demoTime)
                } finally {
                    c.restoreToCount(saved)
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CompactChip("日间", selected = !night) { night = false }
        CompactChip("夜间", selected = night) { night = true }
    }
    Text(if (appearance) "$w × $h px" else "$w × $h px · 仅查看此状态", color = BizColors.TextSecondary, fontSize = 14.sp)
}
