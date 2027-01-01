package org.wulingcluster.hub.ui

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.theme.SignalReadings
import org.wulingcluster.theme.Signals

private val sources = linkedMapOf("" to "全部", "vehicle" to "车况", "alert" to "告警", "bay" to "副舱",
    "lamp" to "灯位", "nav" to "高德",
    "media" to "媒体", "battery" to "电量", "fuel" to "燃油", "system" to "系统", "app" to "应用")

@Composable
internal fun SignalBrowser() {
    var open by remember { mutableStateOf(false) }
    BizOutlineButton("查看主题数据（" + Signals.names.size + " 项）", onClick = { open = true })
    if (!open) return
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var availableOnly by remember { mutableStateOf(false) }
    val keys = remember(query, source) {
        val term = query.trim()
        Signals.names.filter { (key, title) ->
            val id = Signals.wire(key)
            (source.isEmpty() || id.substringBefore('.') == source) &&
                (title.contains(term, true) || id.contains(term, true) || key.contains(term, true))
        }.keys.toList()
    }
    // The job exists only while the dialog is open. Do not request navigation or start a music service.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val rows by produceState<List<SignalReadings.Reading>>(emptyList(), keys, lifecycle) {
        value = emptyList()
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = withContext(Dispatchers.Default) {
                    val state = Hub.vehicle.value
                    val vehicle = if (Hub.link.value.matches(state)) state else state.copy(vehicleFresh = false)
                    SignalReadings.sample(vehicle, Hub.navSnapshot.value, Hub.onlineMusicClient.snapshotMusic(),
                        SystemClock.elapsedRealtime(), keys, Hub.l31VisualPrefs.value)
                }
                delay(1000)
            }
        }
    }
    val visible = remember(availableOnly, rows) {
        if (availableOnly) rows.filter { it.value != null } else rows
    }
    StudioDialog("主题数据 · 每秒取样", { open = false }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("搜索中文名或字段名") }, modifier = Modifier.weight(1f))
            CompactChip("仅看有值", selected = availableOnly) { availableOnly = !availableOnly }
            Text(visible.size.toString() + " 项", color = BizColors.TextSecondary)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((prefix, title) in sources) CompactChip(title, selected = prefix == source) { source = prefix }
        }
        Text("— 表示当前无有效数据。高德和音乐取自已有连接，数据可能来自预览。", fontSize = 12.sp,
            color = BizColors.TextSecondary)
        if (visible.isEmpty()) Text("没有符合条件的数据", color = BizColors.TextSecondary)
        else LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(visible, key = { it.id }) { reading ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1.3f)) {
                        Text(reading.title, color = BizColors.TextPrimary, fontSize = 15.sp)
                        Text(reading.id, color = BizColors.TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    Text(if (reading.numeric) "数值" else "文本", fontSize = 12.sp, color = BizColors.TextSecondary)
                    Text(reading.value ?: "—", modifier = Modifier.weight(1f), fontSize = 16.sp,
                        color = if (reading.value == null) BizColors.TextSecondary else BizColors.Accent)
                }
            }
        }
    }
}
