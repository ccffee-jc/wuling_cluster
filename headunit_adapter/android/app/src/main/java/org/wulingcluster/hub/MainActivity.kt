package org.wulingcluster.hub

import android.Manifest
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.wulingcluster.hub.ui.AppThemeMode
import org.wulingcluster.hub.ui.BizColors
import org.wulingcluster.hub.ui.BusinessClusterTheme
import org.wulingcluster.hub.ui.HubRootShell
import org.wulingcluster.hub.update.AppUpdates

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUpdates.init(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { AppUpdates.whileResumed() }
        }
        val prefs = getSharedPreferences(AppThemeMode.DISPLAY_PREFS, MODE_PRIVATE)
        setContent {
            var ready by remember { mutableStateOf(ClusterHubRuntime.runtimeReady) }
            var retry by remember { mutableStateOf(0) }
            var failed by remember { mutableStateOf(false) }
            var autoLocationPrompted by remember { mutableStateOf(false) }
            var handledPermSeq by remember { mutableStateOf(0) }
            val navMapNeedsPermission by ClusterHubRuntime.navMapNeedsPermission.collectAsState()
            val navMapPermSeq by ClusterHubRuntime.navMapPermissionRequestSeq.collectAsState()
            val locationPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions(),
            ) {
                ClusterHubRuntime.onLocationPermissionResult()
            }
            LaunchedEffect(ready, navMapNeedsPermission, navMapPermSeq) {
                val manualTrigger = navMapPermSeq > handledPermSeq
                if (ready && (manualTrigger || (navMapNeedsPermission && !autoLocationPrompted))) {
                    if (manualTrigger) handledPermSeq = navMapPermSeq else autoLocationPrompted = true
                    locationPermLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }
            }
            LaunchedEffect(retry) {
                failed = false
                requestManualStart(applicationContext)
                try {
                    withContext(Dispatchers.IO) { ClusterHubRuntime.init(applicationContext) }
                    ready = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    BootDiagnostics.record(applicationContext, "界面初始化失败 · ${e.javaClass.simpleName}")
                    return@LaunchedEffect
                }
                // 保留设置页可用，让用户能够查看启动失败的原因并手动重试。
                if (!packageName.endsWith(".storetest") &&
                    withTimeoutOrNull(10_000) { ClusterHubRuntime.serviceState.first { it } } == null &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    Toast.makeText(applicationContext,
                        "仪表服务尚未启动，请在设置 → 连接诊断 → 开机与唤醒中查看并重试",
                        Toast.LENGTH_LONG).show()
                }
            }
            var mode by remember {
                mutableStateOf(AppThemeMode.fromKey(prefs.getString(AppThemeMode.PREFERENCE_KEY, null)))
            }
            val dark = mode.isDark(isSystemInDarkTheme())
            BusinessClusterTheme(dark) {
                val rail = BizColors.Rail.toArgb()
                SideEffect {
                    window.statusBarColor = rail
                    window.navigationBarColor = rail
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                if (!ready) {
                    Surface(Modifier.fillMaxSize(), color = BizColors.Bg) {
                        Box(contentAlignment = Alignment.Center) {
                            if (failed) Button(onClick = { retry++ }) { Text("初始化失败，点击重试") }
                            else CircularProgressIndicator()
                        }
                    }
                } else HubRootShell(mode) { selected ->
                    if (selected != mode) {
                        mode = selected
                        prefs.edit().putString(AppThemeMode.PREFERENCE_KEY, selected.key).apply()
                    }
                }
            }
        }
    }
}
