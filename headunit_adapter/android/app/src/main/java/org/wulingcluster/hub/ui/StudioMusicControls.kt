package org.wulingcluster.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.wulingcluster.sdk.L31SubPanelMode

internal fun StudioState.openMusicSimulation() {
    if (doc.usesNavBay) previewBay = L31SubPanelMode.MUSIC
    showMusicControls = true
}

/** Keep the canvas visible during playback and scrubbing. Never drive the actual player. */
@Composable
internal fun StudioMusicControls(s: StudioState) {
    val sample = s.musicDemo
    var seeking by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ticking = s.previewMusic && sample.playing && !seeking && s.drawer.isEmpty() &&
        (s.popup.isEmpty() || s.popup == "preview")
    LaunchedEffect(s, lifecycle, ticking) {
        if (ticking) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                delay(100L)
                val now = android.os.SystemClock.elapsedRealtime()
                s.musicDemo = s.musicDemo.advance(now - last)
                last = now
            }
        }
    }

    fun choose(mode: LyricSample, position: Long = sample.positionMs) {
        s.previewMusic = true
        s.musicDemo = sample.copy(lyrics = mode).seek(position)
    }
    Column(Modifier.fillMaxWidth().background(BizColors.Rail).padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (mode in LyricSample.entries) {
                    CompactChip(mode.label, s.previewMusic && sample.lyrics == mode) { choose(mode) }
                }
                CompactChip("无音乐", !s.previewMusic) {
                    s.previewMusic = false
                    s.musicDemo = sample.copy(playing = false)
                }
                for ((title, point) in listOf("首句" to StudioMusicSample.FIRST,
                    "中段" to StudioMusicSample.MIDDLE, "末句" to StudioMusicSample.LAST)) {
                    CompactChip(title) {
                        choose(if (sample.lyrics == LyricSample.LONG) LyricSample.LONG else LyricSample.FULL, point)
                    }
                }
            }
            CompactChip("收起") {
                s.musicDemo = sample.copy(playing = false)
                s.showMusicControls = false
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactChip(if (sample.playing) "暂停模拟" else "模拟播放", sample.playing, s.previewMusic) {
                s.musicDemo = sample.togglePlayback()
            }
            if (s.previewMusic) {
                val seconds = sample.positionMs / 1000L
                Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", fontSize = 14.sp)
                Slider(sample.positionMs.toFloat(), {
                    seeking = true
                    s.musicDemo = s.musicDemo.seek(it.toLong())
                }, Modifier.weight(1f), valueRange = 0f..StudioMusicSample.DURATION.toFloat(),
                    onValueChangeFinished = { seeking = false })
                Text("3:45", fontSize = 14.sp)
            } else {
                Text("未模拟曲目。选择歌词示例恢复音乐。", color = BizColors.TextSecondary, fontSize = 14.sp)
            }
        }
    }
}
