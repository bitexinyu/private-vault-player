package com.privatevault.player.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockoutPolicyTest {

    @Test
    fun firstFourFailures_doNotLock() {
        var state = LockoutState()
        val now = 1_000_000L
        repeat(4) {
            state = LockoutPolicy.onFailure(state, now)
            assertEquals(0L, state.lockoutUntilEpochMs)
            assertFalse(LockoutPolicy.isLocked(state, now))
        }
        assertEquals(4, state.failedAttempts)
    }

    @Test
    fun fifthFailure_locksFor30Seconds() {
        var state = LockoutState()
        val now = 5_000_000L
        repeat(5) { state = LockoutPolicy.onFailure(state, now) }
        assertEquals(5, state.failedAttempts)
        assertEquals(now + 30_000L, state.lockoutUntilEpochMs)
        assertTrue(LockoutPolicy.isLocked(state, now + 29_999L))
        assertFalse(LockoutPolicy.isLocked(state, now + 30_000L))
    }

    @Test
    fun delaysDoubleAfterEveryFurtherFailure_andCapAt15Minutes() {
        val expected = mapOf(
            1 to 0L,
            4 to 0L,
            5 to 30_000L,
            6 to 60_000L,
            7 to 120_000L,
            8 to 240_000L,
            9 to 480_000L,
            10 to 900_000L,
            11 to 900_000L,
            12 to 900_000L,
            30 to 900_000L,
        )
        expected.forEach { (failures, delay) ->
            assertEquals("failures=$failures", delay, LockoutPolicy.delayAfterFailures(failures))
        }

        var state = LockoutState()
        val start = 2_000_000L
        repeat(26) { state = LockoutPolicy.onFailure(state, start) }
        assertEquals(26, state.failedAttempts)
        assertEquals(start + LockoutPolicy.MAX_DELAY_MS, state.lockoutUntilEpochMs)
    }

    @Test
    fun success_resetsFailuresAndDelay() {
        var state = LockoutState()
        repeat(6) { state = LockoutPolicy.onFailure(state, 1_000L) }
        assertEquals(6, state.failedAttempts)

        state = LockoutPolicy.onSuccess()
        assertEquals(LockoutState(), state)
        assertFalse(LockoutPolicy.isLocked(state, 999_999_999_999L))
    }

    @Test
    fun remainingTime_roundsUpToWholeSeconds() {
        val state = LockoutState(failedAttempts = 5, lockoutUntilEpochMs = 1_000_000L + 30_000L)
        assertEquals(30_000L, LockoutPolicy.remainingMillis(state, 1_000_000L))
        assertEquals(30L, LockoutPolicy.remainingSeconds(state, 1_000_000L))
        assertEquals(1L, LockoutPolicy.remainingSeconds(state, 1_000_000L + 29_500L))
        assertEquals(1L, LockoutPolicy.remainingSeconds(state, 1_000_000L + 29_001L))
        assertEquals(0L, LockoutPolicy.remainingSeconds(state, 1_000_000L + 30_000L))
        assertEquals(0L, LockoutPolicy.remainingSeconds(state, 1_000_000L + 99_000L))
    }
}
