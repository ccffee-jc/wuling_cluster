package org.wulingcluster.renderer

import org.wulingcluster.protocol.Xg10Protocol

/**
 * 有时间预算的 JPEG 质量自适应控制器（纯 JVM 实现，无 Android 依赖）。
 *
 * 规则：
 * - 每帧按当前有效质量 [effectiveQuality]（初始/上限为目标质量，钳位 50..95）编码一次；
 * - 支持按帧传入可选严格独占字节上限 [maxBytesExclusive]（默认 [DEFAULT_MAX_BYTES_EXCLUSIVE] 即 `<= 393_216`，
 *   导航矢量主题可传 `384_000` 保证严格 `< 384_000`）；
 * - 若首编结果达到或超出上限，仅当本帧已耗时 < [retryBudgetMs]（默认 28ms）且仍可降质时，
 *   以 `(effectiveQuality - 12).coerceAtLeast(50)` 最多重编 1 次；
 * - 触发降质后，后续帧直接沿用保守质量；连续 [recoveryFrameStreak]（15）帧输出
 *   `<= 300_000` 字节后，再每次 `+4` 缓步恢复至目标质量；
 * - 编码失败时跳过本帧，由合成器重试。这里不管理投屏会话。
 */
class JpegBudgetController(
    initialBaseQuality: Int = DEFAULT_QUALITY,
    private val maxJpegBytes: Int = Xg10Protocol.MAX_JPEG_BYTES,
    private val retryBudgetMs: Long = DEFAULT_RETRY_BUDGET_MS,
    private val minQuality: Int = MIN_QUALITY,
    private val maxQuality: Int = MAX_QUALITY,
    private val dropStep: Int = QUALITY_DROP_STEP,
    private val recoveryStep: Int = QUALITY_RECOVERY_STEP,
    private val recoverySafeBytes: Int = RECOVERY_SAFE_BYTES,
    private val recoveryFrameStreak: Int = RECOVERY_FRAME_STREAK,
) {
    private val defaultMaxBytesExclusive: Int =
        (maxJpegBytes.toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    private var baseQuality: Int = initialBaseQuality.coerceIn(minQuality, maxQuality)
    private var effectiveQuality: Int = baseQuality
    private var safeStreak: Int = 0
    private var consecutiveFailures: Int = 0

    data class EncodeOutcome(
        val bytes: ByteArray?,
        val qualityUsed: Int,
        val attempts: Int,
        val retried: Boolean,
        val failureReason: String?,
        val consecutiveFailures: Int,
    )

    data class LengthEncodeOutcome(
        val ok: Boolean,
        val length: Int,
        val qualityUsed: Int,
        val attempts: Int,
        val retried: Boolean,
        val failureReason: String?,
        val consecutiveFailures: Int,
    )

    // One worker owns the snapshot until the compositor accepts that frame's outcome.
    internal fun snapshot() = JpegBudgetController(
        baseQuality, maxJpegBytes, retryBudgetMs, minQuality, maxQuality, dropStep,
        recoveryStep, recoverySafeBytes, recoveryFrameStreak,
    ).also {
        it.effectiveQuality = effectiveQuality
        it.safeStreak = safeStreak
        it.consecutiveFailures = consecutiveFailures
    }

    fun currentBaseQuality(): Int = baseQuality

    fun currentEffectiveQuality(): Int = effectiveQuality

    fun currentSafeStreak(): Int = safeStreak

    /** A conventional fallback can fit even when the mixed-quality frame did not.
     * Keep that valid frame, then make room for the lamps on the next update. */
    internal fun priorityOverflow(qualityUsed: Int) {
        effectiveQuality = minOf(effectiveQuality, (qualityUsed - dropStep).coerceAtLeast(minQuality))
        safeStreak = 0
    }

    fun currentConsecutiveFailures(): Int = consecutiveFailures

    /** 仅清零连续失败计数，保留当前保守质量以便恢复后稳定出帧。 */
    fun resetFailureStreak() {
        consecutiveFailures = 0
    }

    /** 重置目标质量与全部自适应状态。 */
    fun reset(targetQuality: Int = baseQuality) {
        baseQuality = targetQuality.coerceIn(minQuality, maxQuality)
        effectiveQuality = baseQuality
        safeStreak = 0
        consecutiveFailures = 0
    }

    /** 同步外部目标质量：下调立即生效；上调时若正处于保守降质状态则仅抬高恢复上限。 */
    fun syncBaseQuality(targetQuality: Int) {
        val clamped = targetQuality.coerceIn(minQuality, maxQuality)
        if (clamped == baseQuality) return
        val wasTrackingBase = effectiveQuality >= baseQuality
        baseQuality = clamped
        if (clamped < effectiveQuality) {
            effectiveQuality = clamped
            safeStreak = 0
        } else if (wasTrackingBase) {
            effectiveQuality = clamped
            safeStreak = 0
        }
    }

    /** 将前置编码失败（如 NV21 转换失败）统一纳入连续失败计数。 */
    fun recordFailure(reason: String = "ENCODE_ERROR"): EncodeOutcome {
        safeStreak = 0
        consecutiveFailures++
        return EncodeOutcome(
            bytes = null,
            qualityUsed = effectiveQuality,
            attempts = 0,
            retried = false,
            failureReason = reason,
            consecutiveFailures = consecutiveFailures,
        )
    }

    /**
     * 执行带时间预算的 JPEG 编码决策。
     *
     * @param targetQuality 当前配置的目标质量（自动钳位到 [minQuality]..[maxQuality]）
     * @param elapsedMsProvider 返回本帧从开始合成到当前时刻已消耗的毫秒数
     * @param maxBytesExclusive 可选严格独占字节上限（要求输出 `< maxBytesExclusive`；默认兼容 `<= maxJpegBytes`）
     * @param encodeOnce 以指定质量编码一次；返回 null 表示编码失败，抛异常会被捕获并计为失败
     */
    fun encodeFrame(
        targetQuality: Int,
        elapsedMsProvider: () -> Long,
        maxBytesExclusive: Int = defaultMaxBytesExclusive,
        encodeOnce: (quality: Int) -> ByteArray?,
    ): EncodeOutcome {
        syncBaseQuality(targetQuality)
        val effectiveMaxBytesExclusive = maxBytesExclusive.coerceAtMost(defaultMaxBytesExclusive)
        val firstQuality = effectiveQuality
        val firstAttempt = tryEncode(encodeOnce, firstQuality)

        if (firstAttempt.error != null || firstAttempt.bytes == null) {
            return handleFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = firstAttempt.error ?: "ENCODE_RETURNED_NULL",
            )
        }

        val firstBytes = firstAttempt.bytes
        if (firstBytes.size < MIN_VALID_JPEG_BYTES) {
            return handleFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = "JPEG_TOO_SMALL_${firstBytes.size}",
            )
        }

        if (firstBytes.size < effectiveMaxBytesExclusive) {
            consecutiveFailures = 0
            onFrameSucceeded(firstBytes.size)
            return EncodeOutcome(
                bytes = firstBytes,
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                failureReason = null,
                consecutiveFailures = 0,
            )
        }

        // 首编超限：无论本帧是否来得及重编，后续帧均先切入保守质量，防止反复击穿预算
        val retryQuality = (firstQuality - dropStep).coerceAtLeast(minQuality)
        effectiveQuality = retryQuality
        safeStreak = 0

        val elapsedMs = elapsedMsProvider()
        if (elapsedMs >= retryBudgetMs) {
            return handleFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = "OVER_BUDGET_TIMEOUT_${elapsedMs}MS",
            )
        }

        // 已处于最低质量时同质量重编无意义，直接按超限失败处理
        if (retryQuality >= firstQuality) {
            return handleFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = "OVER_BUDGET_AT_MIN_QUALITY",
            )
        }

        val retryAttempt = tryEncode(encodeOnce, retryQuality)
        if (retryAttempt.error != null || retryAttempt.bytes == null) {
            return handleFailure(
                qualityUsed = retryQuality,
                attempts = 2,
                retried = true,
                reason = retryAttempt.error ?: "RETRY_ENCODE_RETURNED_NULL",
            )
        }

        val retryBytes = retryAttempt.bytes
        if (retryBytes.size < MIN_VALID_JPEG_BYTES) {
            return handleFailure(
                qualityUsed = retryQuality,
                attempts = 2,
                retried = true,
                reason = "RETRY_JPEG_TOO_SMALL_${retryBytes.size}",
            )
        }

        if (retryBytes.size >= effectiveMaxBytesExclusive) {
            return handleFailure(
                qualityUsed = retryQuality,
                attempts = 2,
                retried = true,
                reason = "RETRY_OVER_BUDGET_${retryBytes.size}",
            )
        }

        // 刚触发降质的当帧不计入 15 帧恢复计数，从下一帧开始严格沿用保守质量观察
        consecutiveFailures = 0
        return EncodeOutcome(
            bytes = retryBytes,
            qualityUsed = retryQuality,
            attempts = 2,
            retried = true,
            failureReason = null,
            consecutiveFailures = 0,
        )
    }

    /**
     * 长度感知的零拷贝编码决策重载（适配 [FrameEncoder] 复用的固定容量字节缓冲）。
     * 通过有效编码长度 [length] 而非底层数组容量判超限，避免每帧额外拷贝字节数组。
     *
     * @param targetQuality 当前配置的目标质量（自动钳位到 [minQuality]..[maxQuality]）
     * @param elapsedMsProvider 返回本帧从开始合成到当前时刻已消耗的毫秒数
     * @param maxBytesExclusive 可选严格独占字节上限（要求有效长度 `< maxBytesExclusive`）
     * @param encodeOnce 以指定质量编码一次并返回有效字节长度；返回 `<= 0` 表示编码失败，抛异常会被捕获并计为失败
     */
    fun encodeWithLength(
        targetQuality: Int,
        elapsedMsProvider: () -> Long,
        maxBytesExclusive: Int = defaultMaxBytesExclusive,
        encodeOnce: (quality: Int) -> Int,
    ): LengthEncodeOutcome {
        syncBaseQuality(targetQuality)
        val effectiveMaxBytesExclusive = maxBytesExclusive.coerceAtMost(defaultMaxBytesExclusive)
        val firstQuality = effectiveQuality
        val firstAttempt = tryEncodeLength(encodeOnce, firstQuality)

        if (firstAttempt.error != null || firstAttempt.length <= 0) {
            return handleLengthFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = firstAttempt.error ?: "ENCODE_FAILED_${firstAttempt.length}",
            )
        }

        val firstLength = firstAttempt.length
        if (firstLength < MIN_VALID_JPEG_BYTES) {
            return handleLengthFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = "JPEG_TOO_SMALL_$firstLength",
            )
        }

        if (firstLength < effectiveMaxBytesExclusive) {
            consecutiveFailures = 0
            onFrameSucceeded(firstLength)
            return LengthEncodeOutcome(
                ok = true,
                length = firstLength,
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                failureReason = null,
                consecutiveFailures = 0,
            )
        }

        // 首编超限：无论本帧是否来得及重编，后续帧均先切入保守质量，防止反复击穿预算
        val retryQuality = (firstQuality - dropStep).coerceAtLeast(minQuality)
        effectiveQuality = retryQuality
        safeStreak = 0

        val elapsedMs = elapsedMsProvider()
        if (elapsedMs >= retryBudgetMs) {
            return handleLengthFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = "OVER_BUDGET_TIMEOUT_${elapsedMs}MS",
            )
        }

        if (retryQuality >= firstQuality) {
            return handleLengthFailure(
                qualityUsed = firstQuality,
                attempts = 1,
                retried = false,
                reason = "OVER_BUDGET_AT_MIN_QUALITY",
            )
        }

        val retryAttempt = tryEncodeLength(encodeOnce, retryQuality)
        if (retryAttempt.error != null || retryAttempt.length <= 0) {
            return handleLengthFailure(
                qualityUsed = retryQuality,
                attempts = 2,
                retried = true,
                reason = retryAttempt.error ?: "RETRY_ENCODE_FAILED_${retryAttempt.length}",
            )
        }

        val retryLength = retryAttempt.length
        if (retryLength < MIN_VALID_JPEG_BYTES) {
            return handleLengthFailure(
                qualityUsed = retryQuality,
                attempts = 2,
                retried = true,
                reason = "RETRY_JPEG_TOO_SMALL_$retryLength",
            )
        }

        if (retryLength >= effectiveMaxBytesExclusive) {
            return handleLengthFailure(
                qualityUsed = retryQuality,
                attempts = 2,
                retried = true,
                reason = "RETRY_OVER_BUDGET_$retryLength",
            )
        }

        // 刚触发降质的当帧不计入 15 帧恢复计数，从下一帧开始严格沿用保守质量观察
        consecutiveFailures = 0
        return LengthEncodeOutcome(
            ok = true,
            length = retryLength,
            qualityUsed = retryQuality,
            attempts = 2,
            retried = true,
            failureReason = null,
            consecutiveFailures = 0,
        )
    }

    private fun onFrameSucceeded(sizeBytes: Int) {
        if (effectiveQuality >= baseQuality) {
            safeStreak = 0
            return
        }
        if (sizeBytes <= recoverySafeBytes) {
            safeStreak++
            if (safeStreak >= recoveryFrameStreak) {
                effectiveQuality = (effectiveQuality + recoveryStep).coerceAtMost(baseQuality)
                safeStreak = 0
            }
        } else {
            safeStreak = 0
        }
    }

    private fun handleFailure(
        qualityUsed: Int,
        attempts: Int,
        retried: Boolean,
        reason: String,
    ): EncodeOutcome {
        safeStreak = 0
        consecutiveFailures++
        return EncodeOutcome(
            bytes = null,
            qualityUsed = qualityUsed,
            attempts = attempts,
            retried = retried,
            failureReason = reason,
            consecutiveFailures = consecutiveFailures,
        )
    }

    private fun handleLengthFailure(
        qualityUsed: Int,
        attempts: Int,
        retried: Boolean,
        reason: String,
    ): LengthEncodeOutcome {
        safeStreak = 0
        consecutiveFailures++
        return LengthEncodeOutcome(
            ok = false,
            length = 0,
            qualityUsed = qualityUsed,
            attempts = attempts,
            retried = retried,
            failureReason = reason,
            consecutiveFailures = consecutiveFailures,
        )
    }

    private data class AttemptResult(
        val bytes: ByteArray?,
        val error: String?,
    )

    private data class LengthAttemptResult(
        val length: Int,
        val error: String?,
    )

    private fun tryEncode(encodeOnce: (Int) -> ByteArray?, quality: Int): AttemptResult =
        try {
            AttemptResult(bytes = encodeOnce(quality), error = null)
        } catch (t: Throwable) {
            AttemptResult(
                bytes = null,
                error = "ENCODE_EXCEPTION:${t.message ?: t::class.java.simpleName}",
            )
        }

    private fun tryEncodeLength(encodeOnce: (Int) -> Int, quality: Int): LengthAttemptResult =
        try {
            LengthAttemptResult(length = encodeOnce(quality), error = null)
        } catch (t: Throwable) {
            LengthAttemptResult(
                length = -1,
                error = "ENCODE_EXCEPTION:${t.message ?: t::class.java.simpleName}",
            )
        }

    companion object {
        const val DEFAULT_QUALITY = 90
        const val MIN_QUALITY = 50
        const val MAX_QUALITY = 95
        const val MIN_VALID_JPEG_BYTES = 16
        const val DEFAULT_MAX_BYTES_EXCLUSIVE = Xg10Protocol.MAX_JPEG_BYTES + 1
        const val DEFAULT_RETRY_BUDGET_MS = 28L
        const val QUALITY_DROP_STEP = 12
        const val QUALITY_RECOVERY_STEP = 4
        const val RECOVERY_SAFE_BYTES = 300_000
        const val RECOVERY_FRAME_STREAK = 15
    }
}
