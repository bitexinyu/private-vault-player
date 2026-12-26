package com.privatevault.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedSystemFlowGuardTest {

    private var now = 1_000L
    private val guard = TrustedSystemFlowGuard(clock = { now }, ttlMs = 5_000L)

    @Test
    fun normalStop_withoutTrustedFlow_isNeverSuppressed() {
        assertFalse(guard.shouldSuppressLockOnStop())
        assertFalse(guard.shouldLockOnResume())
        assertEquals(TrustedPickerResult.NOT_ACTIVE, guard.complete())
    }

    @Test
    fun trustedFlow_suppressesExactlyOneStopWithinTtl_andCompletesAccepted() {
        guard.begin()
        assertTrue(guard.shouldSuppressLockOnStop())
        // 第二次 onStop 不再豁免
        assertFalse(guard.shouldSuppressLockOnStop())
        // 上面第二次 onStop 已经把 active 失效；重新发起一次完整流程验证接受路径
        guard.begin()
        assertTrue(guard.shouldSuppressLockOnStop())
        now += 1_000L
        assertEquals(TrustedPickerResult.ACCEPTED, guard.complete())
        // 流程结束后不再豁免
        assertFalse(guard.shouldSuppressLockOnStop())
        assertFalse(guard.shouldLockOnResume())
    }

    @Test
    fun returningWithoutPickerResult_locksOnResume_andClearsWhenCallerLocks() {
        guard.begin()
        assertTrue(guard.shouldSuppressLockOnStop())
        assertTrue(guard.shouldLockOnResume())
        // 调用方随后 lockNow()->clear()，guard 恢复普通状态
        guard.clear()
        assertFalse(guard.shouldLockOnResume())
        assertFalse(guard.shouldSuppressLockOnStop())
    }

    @Test
    fun longStayInPicker_expiresAndResultIsRejected() {
        guard.begin()
        now += 5_001L
        assertEquals(TrustedPickerResult.EXPIRED, guard.complete())
        assertFalse(guard.shouldSuppressLockOnStop())
        assertFalse(guard.shouldLockOnResume())
    }

    @Test
    fun expiredFlow_alsoCannotSuppressStop() {
        guard.begin()
        now += 5_001L
        assertFalse(guard.shouldSuppressLockOnStop())
        assertEquals(TrustedPickerResult.NOT_ACTIVE, guard.complete())
    }

    @Test
    fun beginWithoutAnyStop_stillAllowsResultButResumeBeforeExpiryDoesNotLock() {
        guard.begin()
        assertFalse("permission-dialog style pause without onStop must not lock",
            guard.shouldLockOnResume())
        assertEquals(TrustedPickerResult.ACCEPTED, guard.complete())
    }
}
