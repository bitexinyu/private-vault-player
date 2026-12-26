package com.privatevault.player.storage

/** 连续 PIN 失败状态。时间使用本机墙上时钟的 epoch 毫秒。 */
data class LockoutState(
    val failedAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L,
)

/**
 * 纯策略：前 4 次错误不延时；第 5 次错误锁 30 秒；此后每多错一次翻倍，封顶 15 分钟。
 * 成功解锁后重置为初始状态。
 */
object LockoutPolicy {
    const val FREE_ATTEMPTS = 5
    const val BASE_DELAY_MS = 30_000L
    const val MAX_DELAY_MS = 15 * 60_000L

    fun onFailure(previous: LockoutState, nowEpochMs: Long): LockoutState {
        val failures = if (previous.failedAttempts >= 1_000_000) {
            previous.failedAttempts
        } else {
            previous.failedAttempts + 1
        }
        val delayMs = delayAfterFailures(failures)
        return LockoutState(
            failedAttempts = failures,
            lockoutUntilEpochMs = if (delayMs > 0L) nowEpochMs + delayMs else 0L,
        )
    }

    fun onSuccess(): LockoutState = LockoutState()

    fun remainingMillis(state: LockoutState, nowEpochMs: Long): Long =
        (state.lockoutUntilEpochMs - nowEpochMs).coerceAtLeast(0L)

    fun remainingSeconds(state: LockoutState, nowEpochMs: Long): Long {
        val millis = remainingMillis(state, nowEpochMs)
        return if (millis == 0L) 0L else (millis + 999L) / 1000L
    }

    fun isLocked(state: LockoutState, nowEpochMs: Long): Boolean =
        remainingMillis(state, nowEpochMs) > 0L

    fun delayAfterFailures(failures: Int): Long {
        if (failures < FREE_ATTEMPTS) return 0L
        var delay = BASE_DELAY_MS
        val doublings = (failures - FREE_ATTEMPTS).coerceAtMost(10)
        repeat(doublings) {
            if (delay < MAX_DELAY_MS) delay = (delay * 2).coerceAtMost(MAX_DELAY_MS)
        }
        return delay.coerceAtMost(MAX_DELAY_MS)
    }
}
