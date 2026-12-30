package org.wulingcluster.hub

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.wulingcluster.hub.ui.BusinessClusterTheme
import org.wulingcluster.hub.ui.HubRootShell
import org.wulingcluster.hub.update.AppUpdates

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startClusterHubService(this)
        AppUpdates.init(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { AppUpdates.whileResumed() }
        }
        setContent {
            BusinessClusterTheme {
                HubRootShell()
            }
        }
    }
}
