@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.wulingcluster.hub.update.*

@Composable
internal fun AppUpdateCard() {
    val state by AppUpdates.state.collectWhileStarted()
    val release = state.release
    BizCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Arrangement.spacedBy(12.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Title("软件更新")
                    Text(
                        "当前 v${state.installedVersion}  ·  最新 ${release?.tag ?: "待检查"}",
                        color = BizColors.TextSecondary, fontSize = 15.sp,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (release != null && !state.busy) {
                        Action(
                            when {
                                state.stage == UpdateStage.READY -> "安装详情"
                                state.hasUpdate -> "查看新版"
                                else -> "更新日志"
                            },
                            primary = state.hasUpdate, enabled = state.parked, click = AppUpdates::showNotes,
                        )
                    }
                    if (state.stage == UpdateStage.DOWNLOADING) {
                        Action("取消下载", click = AppUpdates::cancel)
                    } else {
                        Action(
                            if (state.stage == UpdateStage.CHECKING) "检查中…" else "检查更新",
                            primary = !state.hasUpdate, enabled = !state.busy, click = AppUpdates::check,
                        )
                    }
                }
            }
            UpdateStatus(state)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.width(200.dp)) {
                    Toggle("每日自动检查更新", state.automatic, AppUpdates::setAutomatic)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("更新线路", Modifier.align(Alignment.CenterVertically), color = BizColors.TextSecondary)
                    UpdateSource.entries.forEach { source ->
                        Action(source.label, selected = state.source == source, enabled = !state.busy) {
                            AppUpdates.setSource(source)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateStatus(state: UpdateState) {
    val total = state.release?.size ?: 0L
    val stage = state.stage
    if (stage == UpdateStage.DOWNLOADING && total > 0) {
        val received = state.received.coerceIn(0L, total)
        val speed = state.bytesPerSecond
        LinearProgressIndicator(progress = { received.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        Text(
            buildList {
                state.activeSource?.let { add(it.label) }
                add("${received * 100 / total}%")
                add("${storeBytes(received)} / ${storeBytes(total)}")
                if (speed > 0) add("${storeBytes(speed)}/s")
                add("剩余 ${storeBytes(total - received)}")
            }.joinToString("  ·  "),
            color = BizColors.Accent, fontSize = 15.sp,
        )
    } else if (state.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    val message = state.message.ifBlank {
        when (stage) {
            UpdateStage.VERIFYING -> "正在校验安装包…"
            UpdateStage.READY -> if (state.canInstall) "校验通过，安装时需在系统窗口确认。"
                else "请在系统设置中允许此应用安装软件，再返回这里继续。"
            else -> ""
        }
    }
    if (message.isNotBlank()) {
        Text(
            message, fontSize = 15.sp,
            color = if (stage == UpdateStage.ERROR) MaterialTheme.colorScheme.error else BizColors.TextSecondary,
        )
    }
    if (!state.parked && state.release != null) {
        Text("请连接仪表并停车挂入 P 挡，再查看详情、下载或安装。", color = BizColors.Warn, fontSize = 15.sp)
    }
}

@Composable
internal fun AppUpdateDialog(state: UpdateState) {
    val release = state.release ?: return
    val context = LocalContext.current
    val title = if (state.hasUpdate) "发现新版本" else "更新日志"
    StudioDialog("$title  ·  ${release.tag}", AppUpdates::dismiss) {
        // Preserve the action row on short displays and reveal progress after scrolling the notes.
        key(release.tag, state.stage) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "当前 v${state.installedVersion}  ·  ${storeBytes(release.size)}  ·  仅更新车机应用",
                    color = BizColors.TextSecondary, fontSize = 15.sp,
                )
                UpdateStatus(state)
                Text(release.notes.ifBlank { "该版本暂无更新说明。" }, fontSize = 16.sp, lineHeight = 25.sp)
            }
        }
        if (state.hasUpdate) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (state.stage) {
                    UpdateStage.DOWNLOADING -> Action("取消下载", click = AppUpdates::cancel)
                    UpdateStage.CHECKING, UpdateStage.VERIFYING -> Unit
                    UpdateStage.READY -> {
                        Action("稍后安装", click = AppUpdates::dismiss)
                        Action(if (state.canInstall) "立即安装" else "开启安装权限", primary = true, enabled = state.parked) {
                            AppUpdates.install(context)
                        }
                    }
                    UpdateStage.IDLE, UpdateStage.ERROR -> {
                        Action("跳过此版本", click = AppUpdates::skip)
                        Action("稍后", click = AppUpdates::dismiss)
                        Action(
                            if (state.stage == UpdateStage.ERROR) "重新下载" else "立即下载",
                            primary = true, enabled = state.parked, click = AppUpdates::download,
                        )
                    }
                }
            }
        }
    }
}
