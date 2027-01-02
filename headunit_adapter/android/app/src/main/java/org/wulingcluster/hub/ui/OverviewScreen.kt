package org.wulingcluster.hub.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.provider.Settings
import android.os.SystemClock
import android.view.Surface as OutputSurface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.ClusterPower
import org.wulingcluster.hub.R
import org.wulingcluster.hub.store.StoreRepository
import org.wulingcluster.hub.update.AppUpdates
import org.wulingcluster.hub.AssetClusterIconProvider
import org.wulingcluster.hub.NavPreview
import org.wulingcluster.hub.music.online.OnlineMusicPhase
import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.protocol.TargetRegistry
import org.wulingcluster.protocol.Xg10Protocol
import java.util.Locale
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavPanelSettings
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.*

@Composable
internal fun Action(
    title: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    val bg =
        if (primary) BizColors.Accent else if (selected) BizColors.Selected else BizColors.CardSub
    val fg =
        if (primary) BizColors.OnAccent
        else if (selected) BizColors.Accent else BizColors.TextPrimary
    Surface(
        onClick = click,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (enabled) bg else BizColors.Card,
        contentColor = if (enabled) fg else BizColors.TextSecondary.copy(.45f),
    ) {
        Box(
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
internal fun Bar(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(BizColors.Rail)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
internal fun Title(value: String, modifier: Modifier = Modifier) {
    Text(
        value,
        modifier,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        color = BizColors.TextPrimary,
    )
}

@Composable
internal fun KeyVal(k: String, v: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(k, color = BizColors.TextSecondary, fontSize = 15.sp)
        Spacer(Modifier.width(8.dp))
        Text(v, color = BizColors.TextPrimary, fontSize = 15.sp)
    }
}

@Composable
internal fun Confirm(title: String, detail: String, close: () -> Unit, ok: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Title(title) },
        text = { Text(detail) },
        confirmButton = {
            Action("确认", primary = true) {
                close()
                ok()
            }
        },
        dismissButton = { Action("取消", click = close) },
    )
}

@Composable
internal fun rememberNotice(): (String) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { text ->
            android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
internal fun HubRootShell(themeMode: AppThemeMode, onThemeMode: (AppThemeMode) -> Unit) {
    var route by rememberSaveable { mutableStateOf("home") }
    var project by rememberSaveable { mutableStateOf("") }
    val prefs = LocalContext.current.getSharedPreferences(AppThemeMode.DISPLAY_PREFS, 0)
    var top by remember { mutableIntStateOf(prefs.getInt("top", Hub.platform.topOverlayDp)) }
    val repo = Hub.themeRepo
    val scope = rememberCoroutineScope()
    val notify = rememberNotice()
    var waiting by remember { mutableStateOf(false) }

    var chooseLayout by remember { mutableStateOf<Pair<ThemePackage, Boolean>?>(null) }
    fun startEditor(pkg: ThemePackage, copy: Boolean, variantId: String? = null) {
        if (waiting) return
        waiting = true
        scope.launch {
            try {
                project =
                    withContext(Dispatchers.IO) {
                        val original =
                            if (pkg.manifest.id.isEmpty()) pkg else repo.getTheme(pkg.manifest.id)
                        val source = if (variantId == null) original else original.studioVariant(variantId)
                        val working =
                            if (
                                copy ||
                                    repo.protected(source.manifest.id) ||
                                    source.manifest.schemaVersion < 2
                            )
                                repo.cloneTheme(
                                    source,
                                    if (source.manifest.id.isEmpty()) source.manifest.name
                                    else if (variantId != null) source.manifest.name + " · $variantId 副本"
                                    else source.manifest.name + " · 副本",
                                    author = Hub.defaultThemeAuthor(),
                                )
                            else source
                        Hub.refreshThemes()
                        working.manifest.id
                    }
                route = "studio"
            } catch (e: Exception) {
                notify("打开失败 · ${e.message}")
            } finally {
                waiting = false
            }
        }
    }
    fun open(pkg: ThemePackage, copy: Boolean) {
        // Applied themes may already be resolved to a vehicle. Always offer the original layouts.
        val original = Hub.themes.value.firstOrNull { it.manifest.id == pkg.manifest.id } ?: pkg
        if (original.manifest.variants.isEmpty()) startEditor(original, copy)
        else chooseLayout = original to copy
    }
    chooseLayout?.let { (pkg, copy) ->
        val variants = pkg.manifest.variants.keys.toList()
        Choices("选择编辑布局", listOf("主布局 · 保留各车型独立布局") +
            variants.map { "$it · 复制该车型布局为独立主题" }, { chooseLayout = null }) { index ->
            if (index == 0) startEditor(pkg, copy)
            else startEditor(pkg, true, variants[index - 1])
        }
    }
    var sourceTab by rememberSaveable { mutableStateOf(false) }
    var publishFrom by rememberSaveable { mutableStateOf("library") }
    fun navigate(next: String) {
        if (waiting || next == route) return
        sourceTab = false
        route = next
    }
    fun sourceSettings() {
        sourceTab = true
        route = "settings"
    }
    fun publish(id: String) {
        publishFrom = route
        project = id
        route = "publish"
    }
    BackHandler(route != "home") {
        navigate(when (route) {
            "publish" -> publishFrom
            "studio" -> "library"
            else -> "home"
        })
    }
    Box(
        Modifier.fillMaxSize()
            .background(BizColors.Bg)
            .padding(start = Hub.platform.leftOverlayDp.dp, top = top.dp)
            .imePadding()
    ) {
        Column(Modifier.fillMaxSize()) {
            if (route !in listOf("studio", "publish", "home")) {
                MainNavigation(route, ::navigate)
            }
            when (route) {
                "home" -> OverviewScreen(::navigate) { open(it, false) }
                "library" -> ThemeLibrary(::open, ::publish)
                "store" -> ThemeStoreScreen(::sourceSettings, { navigate("library") }, ::publish)
                "publish" -> key(project) {
                    PublishThemeScreen(project, { navigate(publishFrom) }, ::sourceSettings) { navigate("store") }
                }
                "studio" -> {
                    val list by Hub.themes.collectWhileStarted()
                    val initial = list.find { it.manifest.id == project }
                    if (initial != null && !repo.protected(project))
                        key(project) {
                            ThemeStudioScreen(initial, { navigate("library") }, { navigate("home") })
                        }
                    else LaunchedEffect(project) { navigate("library") }
                }
                else -> SettingsHub(sourceTab, { navigate("store") }, themeMode, onThemeMode, top) {
                    top = it
                    prefs.edit().putInt("top", it).apply()
                }
            }
        }
        if (waiting) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }
    if (!waiting && chooseLayout == null && route in listOf("home", "settings")) {
        UpdateReminder()
    }
}

@Composable
private fun UpdateReminder() {
    val state by AppUpdates.state.collectWhileStarted()
    if (state.dialog && state.parked) AppUpdateDialog(state)
}

@Composable
internal fun CompactChip(
    title: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    val bg = if (selected) BizColors.Selected else BizColors.CardSub
    val fg = if (selected) BizColors.Accent else BizColors.TextPrimary
    Surface(
        onClick = click,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 34.dp),
        shape = RoundedCornerShape(8.dp),
        color = if (enabled) bg else BizColors.Card,
        contentColor = if (enabled) fg else BizColors.TextSecondary.copy(.45f),
        border = BorderStroke(1.dp, if (selected) BizColors.Accent else BizColors.Border),
    ) {
        Box(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

/** Only collect while visible. High-rate feeds can compare just the fields drawn by this control. */
@Composable
internal fun <T> StateFlow<T>.collectWhileStarted(
    equivalent: ((T, T) -> Boolean)? = null,
): State<T> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val source = this
    // Seed once per source. repeatOnLifecycle below is the only ongoing subscription.
    val initial = remember(source) { source.value }
    return produceState(initial, source, lifecycle, equivalent) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val updates = if (equivalent == null) source else source.distinctUntilChanged(equivalent)
            updates.collect { value = it }
        }
    }
}

internal fun sameOverviewLink(a: ClusterLinkSnapshot, b: ClusterLinkSnapshot) =
    a.port10010Connected == b.port10010Connected && a.animDone == b.animDone &&
        a.vehicleFresh == b.vehicleFresh && a.allowDisp == b.allowDisp && a.dispMode == b.dispMode &&
        a.deviceInfo.modelId == b.deviceInfo.modelId && a.deviceInfo.displayName == b.deviceInfo.displayName

internal fun sameOverviewLamps(a: StandardVehicleState, b: StandardVehicleState) =
    a.modelId == b.modelId && a.activeLamps == b.activeLamps &&
        a.adasCollisionState == b.adasCollisionState && a.hdcState == b.hdcState &&
        a.brakeRedActive == b.brakeRedActive &&
        a.driverAssist?.workingIndicator == b.driverAssist?.workingIndicator &&
        a.driverAssist?.setSpeedKmh == b.driverAssist?.setSpeedKmh

internal fun sameOverviewMusic(a: L31MusicSnapshot, b: L31MusicSnapshot) =
    a.bridgeAvailable == b.bridgeAvailable && a.hasTrack == b.hasTrack &&
        a.title == b.title && a.unavailableReason == b.unavailableReason

@Composable
private fun OverviewLamps(link: ClusterLinkSnapshot) {
    if (!link.vehicleFresh) {
        Text("等待实时车况", color = BizColors.TextSecondary, fontSize = 14.sp)
        return
    }
    val vehicle by Hub.vehicle.collectWhileStarted(::sameOverviewLamps)
    val live = link.matches(vehicle)
    val colors = BizColors
    val activeLampEntries = remember(
        colors, live, vehicle.activeLamps, vehicle.adasCollisionState, vehicle.hdcState,
        vehicle.brakeRedActive, vehicle.driverAssist?.workingIndicator, vehicle.driverAssist?.setSpeedKmh,
    ) {
        if (!live) emptyList() else buildList {
            for (lamp in Xg10Protocol.F510S_LAMP_TABLE) {
                if (vehicle.hasLamp(lamp.key)) add(lamp.label to colors.lampTint(lamp.key, vehicle))
            }
            for (key in vehicle.activeLamps) {
                if (Xg10Protocol.F510S_LAMP_TABLE.none { it.key == key }) {
                    val label = if (key == "hv") Xg10Protocol.HV_LAMP.label else key
                    add(label to colors.lampTint(key, vehicle))
                }
            }
            vehicle.driverAssist?.let { assist ->
                if (assist.workingIndicator in 1..5) {
                    add("巡航 · ${assist.indicatorLabel()}" to colors.Accent)
                }
                assist.setSpeedKmh?.let { add("设定 $it km/h" to colors.TextPrimary) }
            }
        }
    }
    val info = when {
        !live -> "等待实时车况"
        activeLampEntries.isEmpty() -> "当前无点亮信号"
        else -> "实时信号  ${activeLampEntries.size}"
    }
    Text(info, color = BizColors.TextSecondary, fontSize = 14.sp)
    activeLampEntries.forEach { (label, tint) -> IndicatorPill(label, tint) }
}

@Composable
private fun OverviewMusic() {
    val music by Hub.musicSnapshot.collectWhileStarted(::sameOverviewMusic)
    val musicLabel = when {
        music.bridgeAvailable && music.hasTrack -> music.title.ifBlank { "已连接" }
        music.bridgeAvailable -> "已连接 · 无曲目"
        music.unavailableReason == "signature_mismatch" -> "签名不匹配"
        music.unavailableReason == "protocol_mismatch" -> "协议不匹配"
        music.unavailableReason == "permission_denied" -> "权限被拒"
        else -> "未连接"
    }
    val musicFg = when {
        music.bridgeAvailable -> BizColors.Ok
        music.unavailableReason == "signature_mismatch" ||
            music.unavailableReason == "permission_denied" -> BizColors.Danger
        else -> BizColors.TextSecondary
    }
    val musicBg = when {
        music.bridgeAvailable -> BizColors.OkSoft
        music.unavailableReason == "signature_mismatch" ||
            music.unavailableReason == "permission_denied" -> BizColors.DangerSoft
        else -> BizColors.CardSub
    }
    Text("音乐桥", color = BizColors.TextSecondary, fontSize = 13.sp)
    BizPill(musicLabel, fg = musicFg, bg = musicBg, border = musicFg)
    if (!music.bridgeAvailable) {
        CompactChip("重连音乐") {
            Hub.reconnectMusicBridgeNow()
        }
    }
}

@Composable
private fun OverviewFps() {
    val link by Hub.link.collectWhileStarted { a, b -> a.outputFps == b.outputFps }
    Text("输出 %.1f FPS".format(Locale.US, link.outputFps), color = BizColors.TextSecondary, fontSize = 13.sp)
}

@Composable
private fun MainNavigation(
    current: String,
    navigate: (String) -> Unit,
    controls: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().background(BizColors.Rail).padding(22.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_logo_mark),
            contentDescription = "五菱仪表基座",
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)),
        )
        listOf("home" to "首页", "library" to "我的主题", "store" to "仪表商店", "settings" to "设置")
            .forEach { (route, label) ->
                Action(label, selected = current == route) { navigate(route) }
            }
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = controls,
        )
    }
    HorizontalDivider(color = BizColors.Border)
}

@Composable
private fun OverviewScreen(
    navigate: (String) -> Unit,
    edit: (ThemePackage) -> Unit,
) {
    val active by Hub.activeTheme.collectWhileStarted()
    val link by Hub.link.collectWhileStarted(::sameOverviewLink)
    val selection by Hub.targetSelection.collectWhileStarted()
    val mode by Hub.outputMode.collectWhileStarted()
    val waitingExternalVideo = if (mode == ClusterOutputMode.FULL_THEME) false else {
        val layers by Hub.videoLayers.collectWhileStarted { a, b ->
            a.any { it.spec.visible && it.spec.alpha > 0 } == b.any { it.spec.visible && it.spec.alpha > 0 }
        }
        layers.none { it.spec.visible && it.spec.alpha > 0 }
    }
    val fullWidthNavPreview by Hub.fullWidthNavPreview.collectWhileStarted()
    val context = LocalContext.current
    val isNavVector = active?.let { Hub.isNavVectorTheme(it) } == true
    val showL31Panel = active?.let { Hub.supportsL31VisualPrefs(it) } == true
    val customBay = active?.usesNavBay == true
    val isWing = active?.manifest?.id == L31Constants.THEME_ID
    BackHandler(fullWidthNavPreview) { Hub.setFullWidthNavPreview(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var visible = false
        var restoreFullWidth = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    visible = true
                    Hub.setPreviewListenerActive(true)
                    if (restoreFullWidth) Hub.setFullWidthNavPreview(true)
                }
                Lifecycle.Event.ON_STOP -> {
                    visible = false
                    restoreFullWidth = Hub.fullWidthNavPreview.value
                    Hub.setPreviewListenerActive(false)
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            if (visible) Hub.setPreviewListenerActive(false)
        }
    }
    val scope = rememberCoroutineScope()
    val notice = rememberNotice()
    val profile = Hub.platform.profile
    val status =
        when {
            !link.port10010Connected -> "等待仪表"
            !link.animDone -> "仪表启动中"
            !link.vehicleFresh -> "车况失效 · 已暂停投屏"
            waitingExternalVideo ->
                "等待视频 · 原车仪表"
            link.dispMode == 1 -> "欢迎画面"
            link.dispMode in 2..4 -> "投屏中"
            else -> "原车仪表"
        }
    Column(Modifier.fillMaxSize()) {
        MainNavigation("home", navigate) {
            val model = if (link.vehicleFresh) link.deviceInfo.displayName
                else TargetRegistry.byId(selection)?.let { "已选 ${it.displayName}" } ?: "等待识别仪表"
            Column {
                Text(model, color = BizColors.TextSecondary, maxLines = 1)
                val usb by Hub.usbLink.collectWhileStarted()
                if (usb.slow) {
                    Text(
                        "USB 速率低 · ${usb.summary}",
                        color = BizColors.Warn, fontSize = 12.sp, lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                }
            }
            CompactChip("官方导航 · 矢量仪表", selected = isNavVector) {
                scope.launch {
                    val err = withContext(Dispatchers.IO) {
                        runCatching { Hub.selectThemeById(L31Constants.AMAP_NAV_VECTOR_THEME_ID) }.exceptionOrNull()
                    }
                    notice(if (err == null) "已切换至官方导航 · 矢量仪表" else "切换失败 · ${err.message}")
                }
            }
            CompactChip(
                if (fullWidthNavPreview) "退出全宽" else "全宽仪表预览",
                selected = fullWidthNavPreview,
            ) {
                Hub.setFullWidthNavPreview(!fullWidthNavPreview)
            }
            Text(status, color = BizColors.Accent, maxLines = 1)
        }
        if (fullWidthNavPreview) {
            FullWidthNavPreviewContent(
                previewWidth = profile.width,
                previewHeight = profile.height,
                linkVehicleBlocked = link.port10010Connected && !link.vehicleFresh,
                waitingExternalVideo = waitingExternalVideo,
                onRequestSync = {
                    Hub.requestNavInitialSync()
                    notice(
                        if (Hub.navSnapshot.value.broadcastOnly) "正在监听标准广播，导航数据由地图自动推送"
                        else "已请求刷新高德导航连接"
                    )
                },
                onDumpPng = {
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) {
                            NavPreview.capture()
                        }
                        notice(
                            if (saved != null) "已保存 1280×480 原图：${saved.absolutePath}"
                            else "保存原图失败：暂无可用 1280×480 帧",
                        )
                    }
                },
                onExit = { Hub.setFullWidthNavPreview(false) },
            )
            return@Column
        }
        val showAllIconsPreview by Hub.showAllIconsPreview.collectWhileStarted()
        val onlineMusic by Hub.onlineMusicStatus.collectWhileStarted()
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 36.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("当前主题  /  车机预览", color = BizColors.TextSecondary)
                    Title(active?.manifest?.name ?: "等待载入")
                }
                Action("编辑主题") { active?.let(edit) }
                Action("更换主题", primary = true) { navigate("library") }
            }
            BizCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OverviewLamps(link)
                        Spacer(Modifier.width(2.dp))
                        if (!onlineMusic.permissionGranted) {
                            CompactChip("开启自启保活与歌词") {
                                if (!ClusterPower.openNotificationListenerSettings(context)) {
                                    notice("当前系统未提供通知使用权设置页")
                                }
                            }
                        }
                        when {
                            onlineMusic.usingStandard || onlineMusic.usingVendor -> {
                                when (onlineMusic.phase) {
                                    OnlineMusicPhase.LOADING -> BizPill("歌词匹配中", fg = BizColors.TextSecondary, bg = BizColors.CardSub, border = BizColors.CardSub)
                                    OnlineMusicPhase.READY -> BizPill("在线歌词 · ${onlineMusic.provider}", fg = BizColors.Ok, bg = BizColors.OkSoft, border = BizColors.Ok)
                                    OnlineMusicPhase.NOT_FOUND -> BizPill("未找到歌词", fg = BizColors.TextSecondary, bg = BizColors.CardSub, border = BizColors.CardSub)
                                    OnlineMusicPhase.ERROR -> CompactChip("歌词服务不可用") { Hub.reconnectMusicBridgeNow() }
                                    OnlineMusicPhase.IDLE -> Unit
                                }
                            }
                            onlineMusic.permissionGranted -> BizPill("第三方歌词已授权", fg = BizColors.TextSecondary, bg = BizColors.CardSub, border = BizColors.CardSub)
                        }
                    }
                    Row(
                        Modifier.clickable { Hub.setShowAllIconsPreview(!showAllIconsPreview) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text("图标全览", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                color = if (showAllIconsPreview) BizColors.Accent else BizColors.TextPrimary)
                            Text("仅本机示例", fontSize = 12.sp, color = BizColors.TextSecondary)
                        }
                        Switch(
                            checked = showAllIconsPreview,
                            onCheckedChange = { Hub.setShowAllIconsPreview(it) },
                        )
                    }
                }
            }
            if (showL31Panel) {
                val l31Prefs by Hub.l31VisualPrefs.collectWhileStarted()
                BizCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                when {
                                    isNavVector -> "矢量导航"
                                    isWing -> "L3.1 视觉"
                                    else -> "官方组件"
                                },
                                color = BizColors.TextSecondary,
                                fontSize = 13.sp,
                            )
                            CompactChip("流光金", selected = l31Prefs.colorTone == L31ColorTone.GOLD) {
                                Hub.setL31ColorTone(L31ColorTone.GOLD)
                            }
                            CompactChip("极光蓝", selected = l31Prefs.colorTone == L31ColorTone.BLUE) {
                                Hub.setL31ColorTone(L31ColorTone.BLUE)
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("昼夜", color = BizColors.TextSecondary, fontSize = 13.sp)
                            CompactChip("自动", selected = l31Prefs.followVehicleDayNight) {
                                Hub.setL31DayNightMode(followVehicle = true)
                            }
                            CompactChip(
                                "日间",
                                selected = !l31Prefs.followVehicleDayNight && l31Prefs.manualDayMode,
                            ) {
                                Hub.setL31DayNightMode(followVehicle = false, manualDay = true)
                            }
                            CompactChip(
                                "夜间",
                                selected = !l31Prefs.followVehicleDayNight && !l31Prefs.manualDayMode,
                            ) {
                                Hub.setL31DayNightMode(followVehicle = false, manualDay = false)
                            }
                            if (isNavVector || isWing || customBay) {
                                Spacer(Modifier.width(6.dp))
                                SubPanelControls(
                                    l31Prefs.subPanelMode,
                                    if (isNavVector || customBay) l31Prefs.navPanels else null,
                                    customBay,
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OverviewFps()
                            CompactChip("存原图") {
                                val captureName =
                                    when {
                                        isNavVector -> "amap_nav_vector_1280x480.png"
                                        isWing -> "l31_cluster_1280x480.png"
                                        else -> "custom_cluster_1280x480.png"
                                    }
                                scope.launch {
                                    val saved =
                                        withContext(Dispatchers.IO) {
                                            if (isNavVector) {
                                                NavPreview.capture(captureName)
                                            } else {
                                                Hub.dumpLatestFramePng(captureName)
                                            }
                                        }
                                    notice(
                                        if (saved != null) "已保存原图：${saved.absolutePath}"
                                        else "保存原图失败：暂无可用仪表帧",
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            OverviewMusic()
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (link.port10010Connected && !link.vehicleFresh) Title("等待新车况，仪表暂停投屏")
                else if (waitingExternalVideo) Title("等待外部视频，收到新画面后自动恢复")
                else {
                    // Only the icon inspection layer and the 1:1 view need native resolution.
                    key(profile.width, profile.height, showAllIconsPreview) {
                        LivePreview(profile.width, profile.height, fullResolution = showAllIconsPreview)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClusterOutputMode.entries.forEach { option ->
                    Action(
                        listOf("全屏主题", "局部开窗", "HUD 叠加")[option.ordinal],
                        selected = mode == option,
                    ) {
                        if (option != ClusterOutputMode.FULL_THEME && Hub.videoLayers.value.none { it.spec.visible })
                            notice("请先在「设置 · 外部应用」接入视频")
                        else scope.launch(Dispatchers.IO) { Hub.setOutputMode(option) }
                    }
                }
                Spacer(Modifier.width(16.dp))
                Action(
                    if (link.allowDisp) "恢复原车仪表" else "开启投屏",
                    primary = !link.allowDisp,
                    enabled =
                        link.port10010Connected &&
                            link.animDone &&
                            (link.vehicleFresh || link.allowDisp),
                ) {
                    scope.launch(Dispatchers.IO) {
                        Hub.toggleGate(!link.allowDisp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SubPanelControls(current: L31SubPanelMode, settings: NavPanelSettings?, customBay: Boolean) {
    Text("副舱", color = BizColors.TextSecondary, fontSize = 13.sp)
    val auto = L31SubPanelMode.AUTO
    val selected = current.takeUnless { settings != null && it in settings.disabled } ?: auto
    CompactChip(auto.label, selected = selected == auto) { Hub.setL31SubPanelMode(auto) }
    val order = settings?.order ?: listOf(L31SubPanelMode.MUSIC, L31SubPanelMode.TRIP, L31SubPanelMode.TPMS)
    order.forEach { panel ->
        CompactChip(panel.label, selected = selected == panel, enabled = settings == null || panel !in settings.disabled) {
            Hub.setL31SubPanelMode(panel)
        }
    }
    if (settings != null) {
        var editing by remember { mutableStateOf(false) }
        CompactChip("翻页设置") { editing = true }
        if (editing) NavPanelDialog(settings, customBay) { editing = false }
    }
}

@Composable
private fun NavPanelDialog(initial: NavPanelSettings, customBay: Boolean, close: () -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    val fixedPages = draft.order.filter { it.alwaysAvailable }
    val lastEnabled = fixedPages.singleOrNull { it !in draft.disabled }

    fun move(panel: L31SubPanelMode, step: Int) {
        val from = draft.order.indexOf(panel)
        val to = from + step
        if (from < 0 || to !in draft.order.indices) return
        draft = draft.copy(order = draft.order.toMutableList().apply { add(to, removeAt(from)) })
    }

    StudioDialog(if (customBay) "智能副舱 · 翻页设置" else "官方导航 · 副舱翻页设置", close) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (customBay) {
                Text(
                    "与官方导航共用副舱偏好。主题设有分页时，方向盘只切换主题页，可在首页选择副舱内容。",
                    color = BizColors.TextSecondary,
                )
            }
            Text(
                (if (customBay) "未设置主题分页时，" else "") +
                    "方向盘下翻按列表顺序循环，上翻反向循环。无歌曲时跳过音乐，安全告警优先显示。",
                color = BizColors.TextSecondary,
            )
            draft.order.forEachIndexed { index, panel ->
                key(panel) {
                    val checked = panel !in draft.disabled
                    Row(
                        Modifier.fillMaxWidth().background(BizColors.Rail, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${index + 1}   ${panel.label}",
                            Modifier.weight(1f),
                            color = if (checked) BizColors.TextPrimary else BizColors.TextSecondary,
                            fontSize = 18.sp,
                        )
                        Switch(
                            checked = checked,
                            enabled = panel != lastEnabled,
                            modifier = Modifier.semantics { contentDescription = "启用${panel.label}页" },
                            onCheckedChange = { enabled ->
                                draft = draft.copy(
                                    disabled = if (enabled) draft.disabled - panel else draft.disabled + panel,
                                )
                            },
                        )
                        Action(
                            "上移", Modifier.semantics { contentDescription = "上移${panel.label}页" },
                            enabled = index > 0,
                        ) { move(panel, -1) }
                        Action(
                            "下移", Modifier.semantics { contentDescription = "下移${panel.label}页" },
                            enabled = index < draft.order.lastIndex,
                        ) { move(panel, 1) }
                    }
                }
            }
            Text(
                "${fixedPages.joinToString("、") { it.label }}至少保留一项。关闭默认页后，副舱将切换为自动。",
                color = BizColors.TextSecondary,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Action("恢复默认") { draft = NavPanelSettings() }
            Action("保存", primary = true, enabled = fixedPages.any { it !in draft.disabled }) {
                Hub.setNavPanelSettings(draft)
                close()
            }
        }
    }
}

@Composable
private fun FullWidthNavPreviewContent(
    previewWidth: Int,
    previewHeight: Int,
    linkVehicleBlocked: Boolean,
    waitingExternalVideo: Boolean,
    onRequestSync: () -> Unit,
    onDumpPng: () -> Unit,
    onExit: () -> Unit,
) {
    var previewScale by remember(previewWidth, previewHeight) { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
                .onSizeChanged { bounds ->
                    previewScale = if (bounds.width >= previewWidth && bounds.height >= previewHeight) {
                        "原图 1:1"
                    } else {
                        "等比缩放"
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            BusinessClusterTheme(dark = true) {
                NavPreview.Content {
                    if (linkVehicleBlocked) {
                        Title("等待新车况，仪表暂停投屏")
                    } else if (waitingExternalVideo) {
                        Title("等待外部视频，收到新画面后自动恢复")
                    } else {
                        key(previewWidth, previewHeight) {
                            LivePreview(previewWidth, previewHeight, fullResolution = true)
                        }
                    }
                }
            }
        }
        BizCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!linkVehicleBlocked && !waitingExternalVideo && previewScale.isNotEmpty()) {
                        Text(previewScale, color = BizColors.Accent, fontSize = 13.sp)
                    }
                    FullWidthNavSummary()
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NavPreview.Controls()
                    }
                    CompactChip("刷新导航连接", click = onRequestSync)
                    CompactChip("存1280×480原图", click = onDumpPng)
                    CompactChip("退出全宽", click = onExit)
                }
            }
        }
    }
}

private val ClusterNavSnapshot.broadcastOnly: Boolean
    get() = !isDemo && diagnostics.connectionState == NavConnectionState.READY && !diagnostics.aidlBound && !diagnostics.oemAidlBound

// 广播计数包含不支持的协议。只依据归并后尚有效的数据判断是否收到可用导航信息。
internal val ClusterNavSnapshot.navChannelLabel: String
    get() {
        if (isDemo) return "演示数据"
        val broadcast = NavChannelSource.BROADCAST
        val hasData = guide?.source == broadcast || location?.source == broadcast ||
            trafficLight?.source == broadcast || lanes?.source == broadcast ||
            camera?.source == broadcast || safetyAlert?.source == broadcast ||
            tmc?.source == broadcast || routeOverview?.source == broadcast || maneuverVector?.source == broadcast
        return when {
            diagnostics.oemAidlBound && diagnostics.aidlBound -> "官方 + 原车 AIDL"
            diagnostics.oemAidlBound -> if (hasData) "原车 AIDL + 广播" else "原车 AIDL 已连接"
            diagnostics.connectionState == NavConnectionState.STOPPED -> "导航监听未启动"
            diagnostics.connectionState == NavConnectionState.READY && diagnostics.aidlBound ->
                if (hasData) "AIDL + 导航广播" else "AIDL 已连接"
            hasData -> "已收到导航广播"
            broadcastOnly -> "标准广播监听中"
            diagnostics.connectionState == NavConnectionState.BACKOFF -> "导航连接重试中"
            else -> "AIDL 连接中"
        }
    }

@Composable
private fun FullWidthNavSummary() {
    val navSnapshot by Hub.navSnapshot.collectWhileStarted()
    val light = navSnapshot.trafficLight
    val safety = navSnapshot.safetyAlert
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val nowElapsedMs by produceState(SystemClock.elapsedRealtime(), lifecycle, light, safety) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                value = now
                if (light?.hasAnyActiveItem(now) != true && safety?.isValidAt(now) != true) break
                delay(1000L)
            }
        }
    }
    val diag = navSnapshot.diagnostics
    val (connFg, connBg) = when (diag.connectionState) {
        NavConnectionState.READY -> BizColors.Ok to BizColors.OkSoft
        NavConnectionState.BINDING, NavConnectionState.REGISTERING -> BizColors.Accent to BizColors.AccentSoft
        NavConnectionState.BACKOFF -> BizColors.Warn to BizColors.WarnSoft
        NavConnectionState.STOPPED -> BizColors.TextSecondary to BizColors.CardSub
    }
    val guide = navSnapshot.guide
    val roadText = guide?.curRoadName?.ifBlank { "-" } ?: "-"
    val nextDistText = formatNavDistance(guide?.segRemainDis ?: 0)
    val laneCount = if (navSnapshot.lanes?.enabled == true) navSnapshot.lanes?.items?.size ?: 0 else 0
    val lightText = formatTrafficLightSummary(navSnapshot.trafficLight, nowElapsedMs)
    val safetyText = navSnapshot.safetyAlert?.takeIf { it.isValidAt(nowElapsedMs) }?.let {
        formatNavDistance(it.distanceMeters)
    }
    val modeText = when (navSnapshot.mode) {
        NavMode.NAVIGATING -> "NAVIGATING"
        NavMode.CRUISE -> "CRUISE"
        NavMode.STANDBY -> "STANDBY"
    }
    val protoSummaryText = formatCoreProtocolSummary(diag.seenProtocolIds)

    Text("高德导航", color = BizColors.TextSecondary, fontSize = 13.sp)
    BizPill(navSnapshot.navChannelLabel, fg = connFg, bg = connBg, border = connFg)
    when (guide?.source) {
        NavChannelSource.BROADCAST -> BizPill("广播引导")
        NavChannelSource.AIDL -> BizPill("AIDL 引导")
        else -> Unit
    }
    BizPill("AIDL ${diag.aidlPackets} / 广播 ${diag.broadcastPackets}")
    BizPill(protoSummaryText)
    BizPill(
        if (navSnapshot.isSimulation) "$modeText · 模拟" else modeText,
        fg = if (navSnapshot.mode == NavMode.NAVIGATING) BizColors.Accent else BizColors.TextPrimary,
        bg = if (navSnapshot.mode == NavMode.NAVIGATING) BizColors.AccentSoft else BizColors.CardSub,
        border = if (navSnapshot.mode == NavMode.NAVIGATING) BizColors.Accent else BizColors.Border,
    )
    Text("路名 $roadText", color = BizColors.TextPrimary, fontSize = 13.sp, maxLines = 1)
    Text("下转 $nextDistText", color = BizColors.TextPrimary, fontSize = 13.sp, maxLines = 1)
    Text("车道 $laneCount", color = BizColors.TextPrimary, fontSize = 13.sp, maxLines = 1)
    Text("红绿灯 $lightText", color = BizColors.TextPrimary, fontSize = 13.sp, maxLines = 1)
    if (safetyText != null) {
        Text("设施 $safetyText", color = BizColors.Warn, fontSize = 13.sp, maxLines = 1)
    }
}

private val CORE_NAV_PROTOCOL_IDS = listOf(
    10001, 10019, 13012, 13011, 13019, 10065, 10056, 12110, 60073, 60021,
    30407, 30424, 30425, 30426, 30435, 30005, 80189, 80105, 30200, 30201, 80057, 80063,
)

private fun formatTrafficLightSummary(
    light: NavTrafficLightData?,
    nowElapsedMs: Long,
): String {
    if (light == null || light.isExpiredAt(nowElapsedMs)) return "-"
    if (light.items.isNotEmpty()) {
        val parts = ArrayList<String>(light.items.size)
        for (i in 0 until light.items.size) {
            val item = light.items[i]
            val sec = light.itemRemainingSec(item, nowElapsedMs)
            val untimed = item.dir in 1..4 && light.isUntimedGreenActive(nowElapsedMs, item)
            if (item.status != 3 && !untimed && sec <= 0) continue
            val dirPrefix = when (item.dir) {
                1 -> "左"
                2 -> "直"
                3 -> "右"
                4 -> "掉"
                else -> ""
            }
            val body = when {
                item.status == 3 -> "黄"
                untimed -> "绿灯（无读秒）"
                else -> "${sec}s"
            }
            parts.add("$dirPrefix$body")
        }
        return if (parts.isEmpty()) "-" else parts.joinToString("/")
    }
    if (light.status == 3) return "黄"
    if (light.dir in 1..4 && light.isUntimedGreenActive(nowElapsedMs)) return "绿灯（无读秒）"
    val sec = light.effectiveLightRemainingSec(nowElapsedMs)
    return if (sec > 0) "${sec}s" else "-"
}

private fun formatCoreProtocolSummary(seenProtocolIds: List<Int>): String {
    if (seenProtocolIds.isEmpty()) return "协议 [-]"
    val uniqueSeen = seenProtocolIds.distinct()
    val seenSet = uniqueSeen.toHashSet()
    val coreMatched = CORE_NAV_PROTOCOL_IDS.filter { it in seenSet }.take(6)
    return if (coreMatched.isNotEmpty()) {
        "核心[${coreMatched.joinToString(",")}] 共${uniqueSeen.size}种"
    } else {
        "协议[${uniqueSeen.take(6).joinToString(",")}] 共${uniqueSeen.size}种"
    }
}

private fun formatNavDistance(meters: Int): String = when {
    meters <= 0 -> "-"
    meters >= 1000 -> String.format(Locale.US, "%.1fkm", meters / 1000f)
    else -> "${meters}m"
}

internal fun previewBufferSize(
    width: Int, height: Int, viewWidth: Int, viewHeight: Int, fullResolution: Boolean,
): Pair<Int, Int> {
    if (fullResolution) return width to height
    // aspectRatio() already rounded the View to whole pixels. Avoid a second resize (801×300 → 800×300 → 801×300).
    if (viewWidth in 1..width && viewHeight in 1..height &&
        (viewWidth / (width.toFloat() / height)).roundToInt() == viewHeight
    ) return viewWidth to viewHeight
    val scale = minOf(1.0, viewWidth.toDouble() / width, viewHeight.toDouble() / height)
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

@Composable
private fun LivePreview(width: Int, height: Int, fullResolution: Boolean) {
    val nativeWidth = width
    val nativeHeight = height
    AndroidView(
        modifier =
            with(LocalDensity.current) {
                Modifier.sizeIn(maxWidth = width.toDp(), maxHeight = height.toDp())
            }.aspectRatio(width.toFloat() / height)
                .semantics { contentDescription = "车机合成预览" },
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener =
                    object : TextureView.SurfaceTextureListener {
                        private var output: OutputSurface? = null
                        private var bufferSize: Pair<Int, Int>? = null

                        private fun resize(texture: SurfaceTexture, w: Int, h: Int) {
                            val size = previewBufferSize(nativeWidth, nativeHeight, w, h, fullResolution)
                            texture.setDefaultBufferSize(size.first, size.second)
                            if (output != null && size == bufferSize) return
                            // Reattach on a real buffer change so a static scene gets posted again.
                            output?.let { Hub.compositor.detachPreview(it) }
                            bufferSize = size
                            output = OutputSurface(texture).also { Hub.compositor.attachPreview(it) }
                        }

                        override fun onSurfaceTextureAvailable(
                            texture: SurfaceTexture,
                            w: Int,
                            h: Int,
                        ) = resize(texture, w, h)

                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            output?.let { Hub.compositor.detachPreview(it) }
                            output = null
                            return true
                        }

                        override fun onSurfaceTextureSizeChanged(
                            texture: SurfaceTexture,
                            w: Int,
                            h: Int,
                        ) = resize(texture, w, h)

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                    }
            }
        },
    )
}

// 主题库和编辑器沿用首页配色及副舱选择，昼夜仍由预览开关决定。
@Composable
internal fun previewVisualPrefs(pkg: ThemePackage, previewBay: L31SubPanelMode? = null): L31VisualPrefs? {
    if (!pkg.usesOfficialWidgets) return null
    val prefs by Hub.l31VisualPrefs.collectWhileStarted()
    // Only the local simulation can force a panel. Never mutate saved panel visibility or alert state.
    return if (previewBay != null && pkg.usesNavBay)
        prefs.copy(followVehicleDayNight = true, subPanelMode = previewBay, navPanels = NavPanelSettings(),
            manualPanelAlerts = 0L)
    else prefs.copy(followVehicleDayNight = true)
}

@Composable
internal fun ThemeImage(
    pkg: ThemePackage,
    state: StandardVehicleState,
    modifier: Modifier,
    sampleVideo: Boolean = false,
    studioDemo: Boolean = false,
    navPreview: NavigationPreview = NavigationPreview.NAVIGATION,
    previewMusic: Boolean = true,
    previewBay: L31SubPanelMode? = null,
) {
    // 所有主题都可能用车型条件，包括仅有文字、图片或分组的主题。
    val previewState = if (!studioDemo) {
        val link by Hub.link.collectWhileStarted { a, b ->
            a.vehicleFresh == b.vehicleFresh && a.deviceInfo.modelId == b.deviceInfo.modelId
        }
        val selection by Hub.targetSelection.collectWhileStarted()
        val modelId by remember {
            derivedStateOf { if (link.vehicleFresh) link.deviceInfo.modelId else selection }
        }
        remember(state, modelId, pkg.manifest.modelId) {
            val selected = modelId.takeIf { it in ComponentSamples.models }
                ?: pkg.manifest.modelId.takeIf { it in ComponentSamples.models } ?: state.modelId
            ComponentSamples.vehicle(state, selected, state.driveMode, 0, state.carBodyWord)
        }
    } else state
    val assets = LocalContext.current.applicationContext.assets
    val icons = remember(assets) { AssetClusterIconProvider(assets) }
    val customPrefs = previewVisualPrefs(pkg, previewBay)
    val image by
        produceState<Bitmap?>(null, pkg, previewState, sampleVideo, icons, customPrefs, studioDemo, navPreview, previewMusic) {
            value =
                withContext(Dispatchers.Default) {
                    runCatching {
                            val m = pkg.manifest
                            val bmp =
                                Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
                            val now = if (studioDemo) ComponentSamples.PREVIEW_TIME_MS else android.os.SystemClock.elapsedRealtime()
                            ThemeCanvasRenderer().apply {
                                setIconProvider(icons)
                                if (customPrefs != null) setL31VisualPrefs(customPrefs)
                                if (previewMusic && (pkg.usesMusicWidgets || pkg.usesMediaAmbient || pkg.usesMediaCover || pkg.usesNavBay)) {
                                    setL31MusicDataSource(ComponentSamples.music)
                                }
                                showAllIconsPreview = false
                            }.preview(Canvas(bmp), pkg, previewState, sampleVideo = sampleVideo,
                                elapsedMs = now, navSnapshot = if (pkg.usesNavigationWidgets) ComponentSamples.nav(now, navPreview) else null)
                            // The library reuses this static bitmap at much smaller thumbnail sizes.
                            if (!studioDemo) bmp.setHasMipMap(true)
                            bmp
                        }
                        .getOrNull()
                }
        }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        image?.let {
            Image(
                it.asImageBitmap(), pkg.manifest.name, Modifier.fillMaxSize(),
                contentScale = ContentScale.Inside,
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}

@Composable
private fun ThemeLibrary(open: (ThemePackage, Boolean) -> Unit, publish: (String) -> Unit) {
    val store = StoreRepository.get(LocalContext.current)
    val themes by Hub.themes.collectWhileStarted()
    val active by Hub.activeTheme.collectWhileStarted()
    var chosen by remember { mutableStateOf<ThemePackage?>(null) }
    var inspecting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    var import by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<StagedThemeImport?>(null) }
    var dark by rememberSaveable { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose { pendingImport?.discard() }
    }
    val scope = rememberCoroutineScope()
    val notice = rememberNotice()
    val repo = Hub.themeRepo
    val sample =
        remember(dark) {
            StandardVehicleState(
                themeDark = dark,
                powertrainCode = 1, // 样本车身字为有效的全关帧
                speedKmh = 86,
                gear = "D",
                powerPct = 32, powerKw = 18,
                fuelBars = 43, evRangeKm = 86, fuelRangeKm = 315,
                odoKm = 38_276, hevOdoKm = 12_600, tripKm = 38.6,
                clockText = "09:21",
            )
        }
    fun job(block: () -> String) {
        scope.launch {
            notice(
                withContext(Dispatchers.IO) {
                    runCatching(block).getOrElse { "操作失败 · ${it.message}" }
                }
            )
        }
    }
    if (import)
        AssetPicker(
            kind = "themes",
            project = null,
            close = { import = false },
            onLoaded = { result ->
                if (result is StagedThemeImport) {
                    pendingImport?.discard()
                    pendingImport = result
                }
            },
        ) { src ->
            val staged = Hub.stageThemeFromStream(src)
            if (!staged.hasIdConflict) {
                val pkg = Hub.commitStagedThemeImport(staged, overwrite = false)
                "已加入主题库 · ${pkg.manifest.name}"
            } else {
                staged
            }
        }
    pendingImport?.let { staged ->
        ImportThemeConflictDialog(
            staged = staged,
            isActive = active?.manifest?.id == staged.imported.manifest.id,
            dismiss = {
                staged.discard()
                pendingImport = null
            },
            onDone = { message ->
                pendingImport = null
                notice(message)
            },
        )
    }
    Column {
        Bar {
            Title("本地主题 · ${themes.size}")
            Action("＋ 空白主题", primary = true) {
                val p = Hub.platform.profile
                open(
                    ThemePackage(
                        ThemeManifest(
                            "",
                            "新主题",
                            modelId = p.id,
                            width = p.width,
                            height = p.height,
                            author = Hub.defaultThemeAuthor(),
                        ),
                        emptyList(),
                    ),
                    true,
                )
            }
            Action("导入主题") { import = true }
            Action(if (dark) "夜间" else "日间") { dark = !dark }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(360.dp),
            contentPadding = PaddingValues(24.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(themes, key = { it.manifest.id }) { pkg ->
                val m = pkg.manifest
                val using = active?.manifest?.id == m.id
                BizCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ThemeImage(
                            pkg,
                            sample,
                            Modifier.fillMaxWidth()
                                .aspectRatio(8f / 3)
                                .clickable { chosen = pkg },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Title(m.name, Modifier.weight(1f))
                            BizPill("v${m.version}", fg = BizColors.Accent)
                        }
                        val origin = remember(pkg) { store.origin(m.id) }
                        Text(
                            "${m.author}  ·  ${m.modelSummary()}",
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = BizColors.TextSecondary,
                        )
                        if (origin != null) {
                            val host = android.net.Uri.parse(origin.source).host.orEmpty()
                            Text(
                                (if (origin.uploaded) "上次投稿" else "下载自") + "  $host  ·  v${origin.version}",
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontSize = 14.sp, color = BizColors.Accent,
                            )
                        }
                        Text(
                            (if (using) "使用中" else if (m.builtIn) "模板" else "我的主题") +
                                "   ·   ${m.width} × ${m.height}   ·   ${pkg.widgets.size} 节点",
                            color = BizColors.TextSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action(if (repo.protected(m.id)) "复制编辑" else "编辑", selected = true) {
                                open(pkg, false)
                            }
                            Action("预览与管理") { chosen = pkg }
                        }
                    }
                }
            }
        }
    }
    chosen?.let { pkg ->
        val id = pkg.manifest.id
        if (inspecting) {
            BakeDialog(pkg, sample) { inspecting = false }
        } else if (confirm.isNotBlank()) {
            val action = confirm
            Confirm(
                "$action · ${pkg.manifest.name}",
                if (action == "删除") "删除主题及其本地素材。" else "校验通过后切换到该主题。",
                {
                    confirm = ""
                },
            ) {
                chosen = null
                job {
                    if (action == "删除") {
                        check(repo.deleteTheme(id))
                        store.forgetLocal(id)
                        Hub.refreshThemes()
                        "已删除"
                    } else {
                        Hub.selectTheme(id)
                        "已应用 · ${pkg.manifest.name}"
                    }
                }
            }
        } else
            StudioDialog(pkg.manifest.name + "  ·  v" + pkg.manifest.version, { chosen = null }) {
                val m = pkg.manifest
                val minimum = m.minAppVersionName.ifBlank {
                    if (m.minAppVersionCode > 1) "#${m.minAppVersionCode}" else "未指定"
                }
                Text(
                    "${m.author}  ·  ${m.modelSummary()}  ·  格式 V${m.schemaVersion}  ·  运行时 ${m.minRuntime}  ·  最低基座 $minimum",
                    maxLines = 2, overflow = TextOverflow.Ellipsis, color = BizColors.TextSecondary,
                )
                ThemeImage(pkg, sample, Modifier.fillMaxWidth().weight(1f, fill = false).aspectRatio(8f / 3))
                Bar {
                    Action("应用", primary = true, enabled = active?.manifest?.id != id) {
                        confirm = "应用"
                    }
                    Action("复制") {
                        chosen = null
                        open(pkg, true)
                    }
                    Action("性能检查") { inspecting = true }
                    Action("上传云端", selected = true) {
                        chosen = null
                        publish(id)
                    }
                    Action("导出") { job { "已导出 · ${Hub.exportThemeToExternal(id).absolutePath}" } }
                    if (pkg.widgets.any { it.wallpaper != null } || pkg.manifest.variants.isNotEmpty()) {
                        Action("导出静态兼容版") {
                            job { "已导出静态兼容版 · ${Hub.exportThemeToExternal(id, true).absolutePath}" }
                        }
                    }
                    Action("删除", enabled = !repo.protected(id)) { confirm = "删除" }
                }
            }
    }
}

@Composable
private fun ImportThemeConflictDialog(
    staged: StagedThemeImport,
    isActive: Boolean,
    dismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val old = staged.existing?.manifest ?: return
    val incoming = staged.imported.manifest
    val sameVersion = incoming.version.trim() == old.version.trim()
    val initialVersion = remember(staged) {
        val candidate = incoming.version.trim()
        if (!sameVersion && THEME_WORK_VERSION_REGEX.matches(candidate)) candidate
        else nextThemeVersion(old.version)
    }
    var version by remember(staged) { mutableStateOf(initialVersion) }
    var busy by remember(staged) { mutableStateOf(false) }
    var error by remember(staged) { mutableStateOf("") }
    val cleanVersion = version.trim()
    val versionIssue = when {
        !THEME_WORK_VERSION_REGEX.matches(cleanVersion) -> "版本号须为三段数字，例如 1.0.1"
        cleanVersion == old.version.trim() -> "覆盖更新需修改版本号，不能与本地版本 v${old.version} 相同"
        else -> null
    }

    fun commit(overwrite: Boolean) {
        if (busy) return
        if (overwrite && versionIssue != null) return
        busy = true
        error = ""
        scope.launch {
            try {
                val pkg = withContext(Dispatchers.IO) {
                    Hub.commitStagedThemeImport(
                        staged = staged,
                        overwrite = overwrite,
                        versionOverride = if (overwrite) cleanVersion else null,
                    )
                }
                val msg = when {
                    overwrite && isActive -> "已覆盖更新并重新应用 · ${pkg.manifest.name} (v${pkg.manifest.version})"
                    overwrite -> "已覆盖更新 · ${pkg.manifest.name} (v${pkg.manifest.version})"
                    else -> "已新增副本 · ${pkg.manifest.name}"
                }
                onDone(msg)
            } catch (e: Exception) {
                error = e.message ?: "导入失败，请稍后重试"
            } finally {
                busy = false
            }
        }
    }

    StudioDialog("发现同 ID 主题", { if (!busy) dismiss() }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("主题 ID：${old.id}", color = BizColors.TextSecondary, fontSize = 14.sp)
            Text(
                "当前本地：${old.name}  ·  v${old.version}" +
                    if (isActive) "（使用中，覆盖后自动重新应用）" else "",
                color = BizColors.TextPrimary,
            )
            Text(
                "待导入包：${incoming.name}  ·  v${incoming.version}",
                color = BizColors.TextPrimary,
            )
            OutlinedTextField(
                value = version,
                onValueChange = { version = it.trim().take(14) },
                enabled = !busy,
                singleLine = true,
                isError = versionIssue != null,
                label = { Text("覆盖更新后的版本号（例如 1.0.1）") },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = versionIssue
                    ?: if (sameVersion) "待导入包与本地版本号相同，已自动建议递增为 v$cleanVersion，可手动修改。"
                    else "覆盖更新将保留原主题 ID 并使用 v$cleanVersion；选择「新增副本」会保留旧版并另存为新主题。",
                color = if (versionIssue != null) BizColors.Warn else BizColors.TextSecondary,
                fontSize = 14.sp,
            )
            if (error.isNotBlank()) {
                Text(error, color = BizColors.Warn, fontSize = 14.sp)
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("覆盖更新", primary = true, enabled = !busy && versionIssue == null) {
                    commit(overwrite = true)
                }
                Action("新增副本", selected = true, enabled = !busy) {
                    commit(overwrite = false)
                }
                Action("取消", enabled = !busy, click = dismiss)
            }
        }
    }
}

private fun ThemeManifest.modelSummary(): String {
    val models = supportedModels.ifEmpty { listOf(modelId) + variants.keys }
    if (supportedModels.toSet() == storeModels.keys) return "全部车型"
    val names = models.distinct().joinToString(" / ") {
        storeModels[it] ?: if (it == "MULTI_XG10") "通用" else it
    }
    return if (supportedModels.isEmpty()) "$names 布局" else names
}

@Composable
private fun ThemeModeSelector(mode: AppThemeMode, onSelect: (AppThemeMode) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("主题色", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = BizColors.TextPrimary)
            Text("仅调整应用界面，仪表投屏和主题预览保持原设置。", fontSize = 14.sp, color = BizColors.TextSecondary)
        }
        Row(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppThemeMode.entries.forEach { option ->
                val selected = mode == option
                val shape = RoundedCornerShape(10.dp)
                Row(
                    Modifier.weight(1f)
                        .clip(shape)
                        .background(if (selected) BizColors.Selected else BizColors.Card)
                        .border(1.dp, if (selected) BizColors.Accent else BizColors.Border, shape)
                        .selectable(selected, role = Role.RadioButton, onClick = { onSelect(option) })
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Text(
                        option.label, color = if (selected) BizColors.Accent else BizColors.TextPrimary,
                        fontSize = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsHub(
    showSource: Boolean,
    openStore: () -> Unit,
    themeMode: AppThemeMode,
    onThemeMode: (AppThemeMode) -> Unit,
    top: Int,
    onTop: (Int) -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(if (showSource) 2 else 0) }
    val startOnBoot by Hub.startOnBoot.collectWhileStarted()
    val persist by Hub.persistEnabled.collectWhileStarted()
    val autoResume by Hub.pagingAutoResume.collectWhileStarted()
    val gestureResume by Hub.pagingGestureResume.collectWhileStarted()
    val safetyOverlay by Hub.safetyOverlay.collectWhileStarted()
    val aboveNormal by Hub.widgetsAboveVideo.collectWhileStarted()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val notify = rememberNotice()
    var listenerGranted by remember { mutableStateOf(ClusterPower.hasNotificationListenerAccess(context)) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                listenerGranted = ClusterPower.hasNotificationListenerAccess(context)
                Hub.onStandardMediaAccessChanged()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Column {
        Bar {
            listOf("关于", "显示偏好", "仪表源", "外部应用", "车况数据", "连接诊断").forEachIndexed { i, name ->
                Action(name, selected = i == tab) { tab = i }
            }
        }
        when (tab) {
            0 -> AboutEcosystemScreen()
            2 -> StoreSourceSettings(openStore)
            3 -> VideoLayersScreen()
            4 -> DataBusScreen()
            5 -> SettingsScreen()
            else ->
                Column(
                    Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ThemeModeSelector(themeMode, onThemeMode)
                    Toggle("开机自启动", startOnBoot, Hub::setStartOnBoot)
                    Text("开机或休眠唤醒后在后台启动仪表服务。可在「连接诊断 → 开机与唤醒」查看记录。", color = BizColors.TextSecondary)
                    if (startOnBoot) {
                        if (listenerGranted) {
                            Text(
                                "自启保活已就绪 · 已授权通知使用权（防熄火强停，同时支持第三方歌词）。",
                                color = BizColors.Ok, fontSize = 14.sp,
                            )
                        } else {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    "车机熄火休眠时会强制停止普通后台应用，导致下次上电无法自启。建议开启「通知使用权」（自启保活与第三方歌词），无需 Root 即可由系统自动恢复自启。",
                                    Modifier.weight(1f), color = BizColors.Warn, fontSize = 14.sp,
                                )
                                Action("去开启通知使用权", primary = true) {
                                    if (!ClusterPower.openNotificationListenerSettings(context)) {
                                        notify("当前系统未提供通知使用权设置页")
                                    }
                                }
                            }
                        }
                    }
                    Toggle("上电恢复投屏", persist) { Hub.setPersistence(it) }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("五连翻返回原车后", color = BizColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        Toggle("停止翻页 5 秒后自动恢复投屏", autoResume) {
                            Hub.setPagingRecovery(autoResume = it)
                        }
                        Toggle("在原车界面五连翻恢复投屏", gestureResume) {
                            Hub.setPagingRecovery(gestureResume = it)
                        }
                        Text(
                            when {
                                autoResume && gestureResume -> "翻页会重新计时。等 1 秒后，2.5 秒内同向翻 5 次可提前恢复。"
                                autoResume -> "翻页会重新计时，五连翻也不会提前恢复投屏。"
                                gestureResume -> "保持原车界面。等 1 秒后，2.5 秒内同向翻 5 次可恢复投屏。"
                                else -> "保持原车界面。要恢复投屏，请在首页点「开启投屏」。"
                            },
                            color = BizColors.TextSecondary,
                        )
                    }
                    Toggle("车速和告警显示在普通视频上方", aboveNormal, Hub::setWidgetsAboveVideo)
                    Text("顶层视频可覆盖车速、告警和 45 灯顶栏。", color = BizColors.TextSecondary)
                    Toggle("传统/V2 主题叠加官方状态灯栏（45 灯，已有顶栏时不重复显示）", safetyOverlay) {
                        Hub.setSafetyOverlay(it)
                    }
                    Text("额外顶部留白 · $top dp", color = BizColors.TextPrimary)
                    Slider(
                        top.toFloat(),
                        { onTop(it.toInt()) },
                        valueRange = 0f..120f,
                        modifier = Modifier.widthIn(max = 480.dp),
                    )
                }
        }
    }
}
