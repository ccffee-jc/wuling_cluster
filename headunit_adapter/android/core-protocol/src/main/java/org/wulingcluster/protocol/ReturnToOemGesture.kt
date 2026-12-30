package org.wulingcluster.protocol

/**
 * 补齐原生五个不同页手势无法覆盖的 F510C 三页和 EQ100 两页、三页。
 * 从第一个有效页开始计数，不等待普通分页学习满两圈。
 * 与 VehicleFreshness 一样，由适配器锁保护。
 */
internal class ReturnToOemGesture {
    private var previous: VehicleSample? = null
    private var device: AdapterDeviceInfo? = null
    private var session: Int? = null
    private var extended = false
    private var direction = 0
    private val ticks = LongArray(5)
    private var count = 0
    private var firedSession: Int? = null
    private var firedAtMs: Long? = null

    fun disconnect() {
        extended = false
        resetSequence()
    }

    fun resetSequence() {
        previous = null
        count = 0
    }

    /** fullSession 仅在全屏会话已确认、显示许可和动画状态均就绪时非空。 */
    fun observe(
        sample: VehicleSample,
        info: AdapterDeviceInfo,
        fullSession: Int?,
        savedExtendedCycle: Boolean,
        fromOem: Boolean = false,
    ): Boolean {
        val state = sample.state
        val page = state.curPage
        val eq100 = state.modelId == "EQ100"
        // 原车界面或启动阶段看到的扩展页也有效，不能在短暂超时、换档案或切主题后遗忘。
        if (!eq100 && (savedExtendedCycle || page in 3..15)) extended = true
        val eligible = if (fromOem) {
            fullSession == null && !state.allowDisp && state.dispMode == 0
        } else {
            fullSession != null && fullSession != firedSession && state.animDone && state.allowDisp && state.dispMode == 2
        }
        // 云朵的页制来自本帧 0x36，不能套用其他车型的扩展页缓存。
        val supported = if (eq100) {
            state.powertrainCode == 0 && state.pageStatusWord != null && (!state.eq100TwoPages || page != 1)
        } else {
            state.modelId == "F510C" && !extended && (state.powertrainCode == 0 || state.powertrainCode == 1)
        }
        if (!supported || !eligible || page !in 0..2 || info.modelId != state.modelId) {
            resetSequence()
            return false
        }

        val old = previous
        previous = sample
        if (old == null || old.generation != sample.generation || fullSession != session ||
            device != info || old.state.swVersion != state.swVersion ||
            old.state.powertrainCode != state.powertrainCode || old.state.eq100TwoPages != state.eq100TwoPages
        ) {
            device = info
            session = fullSession
            count = 0
            return false
        }
        if (old.state.curPage == page) return false
        val step = if (eq100) Eq100Decoder.direction(old.state.curPage, page, state.eq100TwoPages)
            else TargetRegistry.pageDirection(old.state.curPage, page, threePages = true)
        if (step == null || !confirmedModel(info, state.swVersion) ||
            firedAtMs?.let { sample.receivedAtMs - it < COOLDOWN_MS } == true
        ) {
            count = 0
            return false
        }
        if (direction != step) {
            direction = step
            count = 0
        }
        // 仪表的无符号毫秒计数可回绕；用原始时间避免 TCP 积压后集中到达造成误判。
        if (count == ticks.size) {
            ticks.copyInto(ticks, startIndex = 1)
            count--
        }
        ticks[count++] = state.uptimeMs
        if (count < ticks.size || ((state.uptimeMs - ticks[0]) and 0xffffffffL) > WINDOW_MS) return false
        firedSession = fullSession
        firedAtMs = sample.receivedAtMs
        resetSequence()
        return true
    }

    /** 单靠用户选择档案不足以启用手势，声明和软件号冲突时也禁用。 */
    private fun confirmedModel(info: AdapterDeviceInfo, software: String): Boolean {
        val model = TargetRegistry.detectBySw(software)
        if (model != null && model.id != info.modelId) return false
        if (info.detectedBy != DEVICE_INFO_SOURCE) return model?.id == info.modelId
        val declared = TargetRegistry.detectBySw(info.swVersion)
        return declared == null || declared.id == info.modelId
    }

    private companion object {
        const val WINDOW_MS = 2500L
        const val COOLDOWN_MS = 1000L
    }
}
