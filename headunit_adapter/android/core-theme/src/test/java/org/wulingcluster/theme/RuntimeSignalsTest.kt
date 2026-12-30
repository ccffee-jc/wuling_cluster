package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.StandardVehicleState

class RuntimeSignalsTest {
    @Test
    fun lampPrimaryShowsOnlyOneByPriority() {
        val drive = StandardVehicleState(activeLamps = listOf("hv_ready", "low_beam", "side_marker", "avh_work"))
        assertEquals("近光", RuntimeSignals.primaryLamp(drive))
        assertEquals("左转", RuntimeSignals.primaryLamp(drive.copy(activeLamps = drive.activeLamps + "turn_left")))
        assertEquals("P驻车", RuntimeSignals.primaryLamp(StandardVehicleState(activeLamps = listOf("epb_work", "lam_off"))))
        assertEquals("胎压", RuntimeSignals.primaryLamp(StandardVehicleState(activeLamps = listOf("tire_pressure", "low_beam", "hv_ready"))))
        assertEquals("", RuntimeSignals.primaryLamp(StandardVehicleState()))
    }

    @Test
    fun driveModeIsChineseOnly() {
        assertEquals("标准", RuntimeSignals.driveModeText("N"))
        assertEquals("经济", RuntimeSignals.driveModeText("E"))
        assertEquals("经济+", RuntimeSignals.driveModeText("EP"))
        assertEquals("运动", RuntimeSignals.driveModeText("S"))
        assertEquals("标准", RuntimeSignals.driveModeText("?"))
    }

    @Test
    fun faultBitmapCodesAndVisibilityConditions() {
        val clear = StandardVehicleState()
        assertEquals("W1=0x0 W2=0x0", RuntimeSignals.faultCodes(clear))
        assertEquals(0f, RuntimeSignals.faultActive(clear), 0f)
        // 常态节点 lt:vehicle.fault_active:1 命中，高亮节点 gt:vehicle.fault_active:0 不命中
        val normal = ThemeWidget("fault_val", "故障码（常态）", WidgetType.TEXT, 1076, 432, 176, 20, condition = "lt:vehicle.fault_active:1")
        val warn = ThemeWidget("fault_warn", "故障码（高亮）", WidgetType.TEXT, 1076, 432, 176, 20, condition = "gt:vehicle.fault_active:0")
        assertTrue(VisibilityRule(normal).matches(clear))
        assertFalse(VisibilityRule(warn).matches(clear))

        // W1 bit 2 近光与 bit 6 左转向只计入原始灯字。bit 29 ABS 才进入故障位图。
        val lights = clear.copy(lampWord1 = 0x44L)
        assertEquals("W1=0x0 W2=0x0", RuntimeSignals.faultCodes(lights))
        assertEquals(0f, RuntimeSignals.faultActive(lights), 0f)
        assertTrue(VisibilityRule(normal).matches(lights))
        assertFalse(VisibilityRule(warn).matches(lights))
        val fault = clear.copy(lampWord1 = 0x20000044L, lampWord2 = 0x4L)
        assertEquals("W1=0x20000044 W2=0x4", RuntimeSignals.lampWords(fault))
        assertEquals("W1=0x20000000 W2=0x4", RuntimeSignals.faultCodes(fault))
        assertEquals(1f, RuntimeSignals.faultActive(fault), 0f)
        assertFalse(VisibilityRule(normal).matches(fault))
        assertTrue(VisibilityRule(warn).matches(fault))
        // 仅 W2 置位同样视为有故障位
        assertEquals(1f, RuntimeSignals.faultActive(clear.copy(lampWord2 = 0x4L)), 0f)
        assertEquals(0f, Signals.number("fault_active", clear)!!, 0f)
        assertEquals(1f, Signals.number("fault_active", fault)!!, 0f)
    }

    @Test
    fun mediaStateFollowsSnapshotAndLyrics() {
        ThemeMediaState.reset()
        val lyrics = listOf(L31LyricLine(0, "第一句"), L31LyricLine(10_000, "第二句"), L31LyricLine(20_000, "第三句"))
        val playing =
            L31MusicRenderState(
                snapshot =
                    L31MusicSnapshot(
                        title = "夜航星",
                        artist = "林屿",
                        playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
                        positionMs = 12_000,
                        durationMs = 60_000,
                        positionCapturedElapsedMs = 1_000,
                        hasTrack = true,
                    ),
                lyrics = lyrics,
                stateVersion = 1,
            )
        assertTrue(ThemeMediaState.update(playing, nowElapsedMs = 1_000))
        assertEquals("夜航星", ThemeMediaState.text("media_title"))
        assertEquals("林屿", ThemeMediaState.text("media_artist"))
        assertEquals("正在播放", ThemeMediaState.text("media_state"))
        assertEquals("1", ThemeMediaState.text("media_playing"))
        assertEquals(20f, ThemeMediaState.number("media_progress")!!, 0.01f)
        assertEquals("0:12", ThemeMediaState.text("media_position_text"))
        assertEquals("-0:48", ThemeMediaState.text("media_remaining_text"))
        assertEquals("1:00", ThemeMediaState.text("media_duration_text"))
        assertEquals("第一句", ThemeMediaState.text("media_lyric_prev"))
        assertEquals("第二句", ThemeMediaState.text("media_lyric_current"))
        assertEquals("第三句", ThemeMediaState.text("media_lyric_next"))
        // 同一快照再次写入：内容未变返回 false
        assertFalse(ThemeMediaState.update(playing, nowElapsedMs = 1_000))

        // 暂停：lt:media.playing:1 命中（暂停遮罩可见）
        val paused = playing.copy(snapshot = playing.snapshot.copy(playbackState = L31MusicSnapshot.PLAYBACK_PAUSED, positionCapturedElapsedMs = 1_000), stateVersion = 2)
        assertTrue(ThemeMediaState.update(paused, nowElapsedMs = 1_000))
        val scrim = ThemeWidget("paused_scrim", "暂停遮罩", WidgetType.BACKGROUND, 0, 0, 1280, 424, condition = "lt:media.playing:1")
        assertTrue(VisibilityRule(scrim).matches(StandardVehicleState()))
        assertEquals("已暂停", ThemeMediaState.text("media_state"))

        // 无曲目：全部回退
        ThemeMediaState.reset()
        val empty = L31MusicRenderState(snapshot = L31MusicSnapshot(hasTrack = false), stateVersion = 3)
        ThemeMediaState.update(empty, nowElapsedMs = 0)
        assertEquals("--", ThemeMediaState.text("media_title"))
        assertEquals("--", ThemeMediaState.text("media_artist"))
        assertEquals("无音乐", ThemeMediaState.text("media_state"))
        assertEquals("--:--", ThemeMediaState.text("media_position_text"))
        assertEquals("", ThemeMediaState.text("media_lyric_current"))
        assertEquals(0f, ThemeMediaState.number("media_progress")!!, 0.01f)
        // lt:media.playing:1：无曲目（playing=0）同样命中遮罩，与主题预览「无音乐回退占位」一致
        assertTrue(VisibilityRule(scrim).matches(StandardVehicleState()))
    }
}
