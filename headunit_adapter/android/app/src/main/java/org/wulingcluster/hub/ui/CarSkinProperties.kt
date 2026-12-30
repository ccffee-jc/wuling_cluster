package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.theme.CarSkin
import org.wulingcluster.theme.ThemeWidget

@Composable
internal fun CarSkinProperties(s: StudioState, node: ThemeWidget) {
    val skin = node.carSkin ?: return
    val id = s.doc.manifest.id
    var manage by remember { mutableStateOf(false) }
    var importSet by remember { mutableStateOf(false) }
    fun update(next: CarSkin) {
        s.setCarSkin(node.id, next)
    }
    Title("车模来源")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("内置", Modifier.weight(1f), selected = !skin.custom) {
            if (skin.custom) update(skin.withSource(false))
        }
        Action("自定义", Modifier.weight(1f), selected = skin.custom) {
            if (!skin.custom) update(skin.withSource(true))
        }
    }
    if (!skin.custom) {
        Text("按车型档案匹配星光、星光 S、宝骏云海或云朵。切回自定义可继续使用已选图片。", color = BizColors.TextSecondary, fontSize = 14.sp)
        return
    }
    if (skin.needsBody) {
        Text("先选一张车身底图，门灯图片可选。", color = BizColors.Warn, fontSize = 14.sp)
    }
    Action("车模图片 · 已配 ${skin.images.size} 层", Modifier.fillMaxWidth(), selected = true) { manage = true }
    Action("套用内置素材 / 导入 ZIP", Modifier.fillMaxWidth()) { importSet = true }
    if (importSet) {
        AssetPicker("cars", null, { importSet = false }, onLoaded = ::update) {
            Hub.themeRepo.addCarSkin(id, it)
        }
    }
    if (manage) SkinLayers(s, skin, { manage = false }, ::update)
}

@Composable
private fun SkinLayers(s: StudioState, skin: CarSkin, close: () -> Unit, update: (CarSkin) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    var combining by remember { mutableStateOf(false) }
    val list = key(tab) { rememberLazyListState() }
    val slot = editing
    if (slot != null) {
        val id = s.doc.manifest.id
        val reference = skin.images.entries.firstOrNull { it.key != slot }?.value
        fun assign(path: String) = update(skin.withImage(slot, path))
        AssetPicker(
            "images", s.doc, { editing = null }, ::assign, ::assign,
            validateExisting = { path -> Hub.themeRepo.checkCarImage(id, path, reference) },
        ) { Hub.themeRepo.addAsset(id, false, it, matchCanvasOf = reference) }
        return
    }
    if (combining) {
        CombinationPicker({ combining = false }) { key ->
            combining = false
            editing = key
        }
        return
    }
    StudioDialog("车模图片", close) {
        Bar {
            listOf("车身和车门", "车灯", "组合图").forEachIndexed { i, title ->
                CompactChip(title, selected = tab == i) { tab = i }
            }
        }
        val keys = when (tab) {
            0 -> CarSkin.baseNames.keys.filterNot { it in CarSkin.lightNames }
            1 -> CarSkin.lightNames.keys.toList()
            else -> skin.images.keys.filter { '+' in it }.sorted()
        }
        if (tab == 2) {
            Text("按开门状态替换车身或某一盏灯。多条匹配时优先使用条件更多的图，未匹配时沿用普通图。")
            Action("＋ 添加组合图") { combining = true }
        } else {
            Text("所有图片画布尺寸须一致，保留透明边距。文件名可用于整套导入。", color = BizColors.TextSecondary)
        }
        LazyColumn(
            state = list, modifier = Modifier.heightIn(max = 410.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(keys, key = { it }) { key ->
                val path = skin.images[key]
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (path != null) AssetThumb(File(s.doc.rootDirPath, path), false)
                    Column(Modifier.weight(1f)) {
                        Text(CarSkin.label(key), color = BizColors.TextPrimary)
                        Text("$key.png", color = BizColors.TextSecondary, fontSize = 13.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Action(if (path == null) "选图" else "替换") { editing = key }
                    if (path != null) Action("清除") { update(skin.withImage(key, null)) }
                }
            }
        }
    }
}

@Composable
private fun CombinationPicker(close: () -> Unit, choose: (String) -> Unit) {
    var base by remember { mutableStateOf("brake") }
    var open by remember { mutableStateOf(setOf("tail")) }
    val key = (listOf(base) + CarSkin.doorNames.keys.filter { it in open }).joinToString("+")
    StudioDialog("组合图 · 指定打开的车门", close) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Pick("替换图层", base, mapOf(CarSkin.BODY to "车身底图") + CarSkin.lightNames) { base = it }
            for ((door, name) in CarSkin.doorNames) {
                Toggle(name, door in open) { open = if (it) open + door else open - door }
            }
            Text(if (open.isEmpty()) "请至少选择一扇门" else "$key.png", color = BizColors.TextSecondary)
            Spacer(Modifier.height(10.dp))
            Action("选择图片", primary = true, enabled = open.isNotEmpty()) { choose(key) }
        }
    }
}
