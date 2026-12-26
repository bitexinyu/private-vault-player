package com.privatevault.player.ui

/**
 * 受控外部系统流程（SAF 文件/文件夹选择器）的自动锁定守卫。
 *
 * 规则：
 * - begin() 后的第一次 onStop 允许跳过一次自动锁定（仅限这个受控流程）；
 * - 结果回调 complete() 若发生在 TTL 内则 ACCEPTED；超时则 EXPIRED；
 * - 没有结果就回到前台（onResume）时必须由调用方锁定并清理；
 * - 任何其他 onStop 都没有豁免。
 */
class TrustedSystemFlowGuard(
    private val clock: () -> Long,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private var active = false
    private var deadlineMs = 0L
    private var stopSkipped = false

    @Synchronized
    fun begin() {
        active = true
        deadlineMs = clock() + ttlMs
        stopSkipped = false
    }

    /** Activity.onStop 调用；仅受控流程的第一次、且在时限内的 onStop 返回 true。 */
    @Synchronized
    fun shouldSuppressLockOnStop(): Boolean {
        if (!active) return false
        val expired = clock() > deadlineMs
        if (stopSkipped || expired) {
            active = false
            stopSkipped = false
            return false
        }
        stopSkipped = true
        return true
    }

    /** Activity.onResume 调用；若外部流程没有回调结果就回到前台，应锁定。 */
    @Synchronized
    fun shouldLockOnResume(): Boolean {
        if (!active) return false
        val expired = clock() > deadlineMs
        return stopSkipped || expired
    }

    /** ActivityResult 回调最先调用；清理受控流程并返回结果是否可被接受。 */
    @Synchronized
    fun complete(): TrustedPickerResult {
        if (!active) return TrustedPickerResult.NOT_ACTIVE
        val expired = clock() > deadlineMs
        active = false
        stopSkipped = false
        return if (expired) TrustedPickerResult.EXPIRED else TrustedPickerResult.ACCEPTED
    }

    @Synchronized
    fun clear() {
        active = false
        stopSkipped = false
    }

    @Synchronized
    fun isActive(): Boolean = active && clock() <= deadlineMs

    companion object {
        /** 选择器停留超过 3 分钟即视为过期，返回时必须重新解锁。 */
        const val DEFAULT_TTL_MS = 180_000L
    }
}

enum class TrustedPickerResult {
    ACCEPTED,
    EXPIRED,
    NOT_ACTIVE,
}
