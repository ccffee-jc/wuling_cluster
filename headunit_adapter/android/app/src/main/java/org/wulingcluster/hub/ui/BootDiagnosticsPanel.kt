package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.wulingcluster.hub.BootDiagnostics
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.ClusterPower
import org.wulingcluster.hub.IpoMembership
import org.wulingcluster.hub.clusterPort
import org.wulingcluster.hub.requestManualStart

@Composable
internal fun BootDiagnosticsPanel() {
    var visible by rememberSaveable { mutableStateOf(false) }
    CompactChip("开机与唤醒") { visible = true }
    if (!visible) return

    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val notify = rememberNotice()
    var refresh by remember { mutableIntStateOf(0) }
    var ipo by remember { mutableStateOf<IpoMembership?>(null) }
    var listenerGranted by remember { mutableStateOf(ClusterPower.hasNotificationListenerAccess(app)) }
    DisposableEffect(lifecycle, app) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                listenerGranted = ClusterPower.hasNotificationListenerAccess(app)
                Hub.onStandardMediaAccessChanged()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(app, refresh) {
        ipo = null
        listenerGranted = ClusterPower.hasNotificationListenerAccess(app)
        BootDiagnostics.load(app)
        ipo = withContext(Dispatchers.IO) { BootDiagnostics.readIpo(app.packageName) }
    }
    StudioDialog("开机与唤醒诊断", { visible = false }) {
        val history by BootDiagnostics.history.collectWhileStarted()
        val boot by Hub.startOnBoot.collectWhileStarted()
        val restore by Hub.persistEnabled.collectWhileStarted()
        val link by Hub.link.collectWhileStarted { a, b ->
            sameOverviewLink(a, b) && a.port10011Connected == b.port10011Connected &&
                a.sessionReady == b.sessionReady
        }
        val running by Hub.serviceState.collectWhileStarted()
        val status = when {
            !running -> "服务未运行"
            !link.port10010Connected -> "等待仪表连接"
            !link.port10011Connected -> "等待车况通道"
            !link.animDone -> "仪表启动中"
            !link.vehicleFresh -> "等待有效车况"
            !link.allowDisp -> "仪表未开放投屏"
            !link.sessionReady -> "等待投屏会话"
            else -> "投屏会话已建立"
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(status, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                color = if (running && link.sessionReady && link.vehicleFresh) BizColors.Ok else BizColors.Warn)
            if (!running && !app.packageName.endsWith(".storetest")) {
                CompactChip("重试启动") { requestManualStart(app) }
            }
            CompactChip("刷新检测", enabled = ipo != null) { refresh++ }
        }
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KeyVal("开机自启动 / 上电恢复投屏", "${onOff(boot)} / ${onOff(restore)}")
            KeyVal("仪表服务", if (running) "运行中" else "未运行")
            KeyVal("控制通道 ${app.clusterPort(10010)} / 车况通道 ${app.clusterPort(10011)}",
                "${connected(link.port10010Connected)} / ${connected(link.port10011Connected)}")
            KeyVal(
                "通知使用权（防熄火强停）",
                if (listenerGranted) "已开启（推荐）" else "未开启（熄火后可能无法自启）",
            )
            if (!listenerGranted) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "开启「自启保活与第三方歌词」通知使用权后，无需 Root 或修改系统名单即可在熄火强停后自动恢复自启。",
                        Modifier.weight(1f), color = BizColors.Warn, fontSize = 14.sp,
                    )
                    CompactChip("去开启") {
                        if (!ClusterPower.openNotificationListenerSettings(context)) {
                            notify("当前系统未提供通知使用权设置页")
                        }
                    }
                }
            }
            KeyVal("熄火保活（IPO 扩展名单）", ipo?.label ?: "检测中…")
            Text(
                "开启上方「通知使用权」或列入 IPO 名单满足其一即可防熄火断启。",
                color = BizColors.TextSecondary, fontSize = 14.sp,
            )
            Text("最近 ${BootDiagnostics.LIMIT} 条启动与唤醒记录", fontWeight = FontWeight.SemiBold,
                color = BizColors.TextPrimary, fontSize = 16.sp)
            val entries = history
            when {
                entries == null -> Text("读取中…", color = BizColors.TextSecondary)
                entries.isEmpty() -> Text("暂无记录", color = BizColors.TextSecondary)
                else -> entries.forEach { Text(it, color = BizColors.TextPrimary, fontSize = 14.sp) }
            }
        }
    }
}

private fun onOff(enabled: Boolean) = if (enabled) "开启" else "关闭"
private fun connected(up: Boolean) = if (up) "已连接" else "未连接"
