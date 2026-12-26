package com.privatevault.player.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultSessionManagerTest {

    private fun sampleKey(seed: Int = 1): ByteArray =
        ByteArray(32) { index -> (seed + index).toByte() }

    @Test
    fun unlockForUi_copiesKey_andLockClearsItWhenNoLeaseExists() {
        val session = VaultSessionManager()
        val key = sampleKey()
        session.unlockForUi(key)
        // 调用方清零自己的数组后，会话中的副本仍应可用。
        key.fill(0)

        assertTrue(session.state.value.uiUnlocked)
        assertEquals(0, session.state.value.activeLeases)
        assertTrue(session.hasMasterKeyForTesting())

        val copy = session.copyMasterKeyForUnlockedUi()
        assertNotNull(copy)
        assertArrayEquals(sampleKey(), copy)
        copy!!.fill(0)

        session.lockUi()
        assertFalse(session.state.value.uiUnlocked)
        assertFalse(session.hasMasterKeyForTesting())
        assertNull(session.copyMasterKeyForUnlockedUi())
        assertNull(session.copyMasterKeyForLease())
    }

    @Test
    fun playbackLease_keepsKeyAliveWhileUiIsLocked_untilLastLeaseIsReleased() {
        val session = VaultSessionManager()
        session.unlockForUi(sampleKey())

        assertTrue(session.acquireLease(LeaseType.PLAYBACK))
        assertTrue(session.acquireLease(LeaseType.PLAYBACK))
        session.releaseLease(LeaseType.PLAYBACK)
        assertEquals(1, session.state.value.activeLeases)

        session.lockUi()
        assertFalse(session.state.value.uiUnlocked)
        assertTrue(session.hasMasterKeyForTesting())
        assertNull(session.copyMasterKeyForUnlockedUi())

        val leasedKey = session.copyMasterKeyForLease()
        assertNotNull(leasedKey)
        assertArrayEquals(sampleKey(), leasedKey)
        leasedKey!!.fill(0)

        session.releaseLease(LeaseType.PLAYBACK)
        assertEquals(0, session.state.value.activeLeases)
        assertFalse(session.hasMasterKeyForTesting())
        assertNull(session.copyMasterKeyForLease())
    }

    @Test
    fun transferLease_acquiredWhileUnlocked_survivesUiLock() {
        val session = VaultSessionManager()
        session.unlockForUi(sampleKey(seed = 5))
        assertTrue(session.acquireLease(LeaseType.TRANSFER))

        session.lockUi()
        assertTrue(session.hasMasterKeyForTesting())
        assertArrayEquals(sampleKey(seed = 5), session.copyMasterKeyForLease())
        assertNull(session.copyMasterKeyForUnlockedUi())

        session.releaseLease(LeaseType.TRANSFER)
        assertFalse(session.hasMasterKeyForTesting())
    }

    @Test
    fun leaseCannotBeAcquired_whenNoKeyIsHeld() {
        val session = VaultSessionManager()
        assertFalse(session.acquireLease(LeaseType.PLAYBACK))
        assertFalse(session.acquireLease(LeaseType.TRANSFER))
        assertEquals(0, session.state.value.activeLeases)
        assertNull(session.copyMasterKeyForLease())

        // 多余的 release 不会让计数变成负数。
        session.releaseLease(LeaseType.PLAYBACK)
        assertEquals(0, session.state.value.activeLeases)
    }

    @Test
    fun unlockRejectsWrongKeyLength_withoutChangingLockedState() {
        val session = VaultSessionManager()
        assertThrows(IllegalArgumentException::class.java) {
            session.unlockForUi(ByteArray(31))
        }
        assertFalse(session.state.value.uiUnlocked)
        assertFalse(session.hasMasterKeyForTesting())
    }

    @Test
    fun lockUi_isIdempotent_andCannotReviveClearedKey() {
        val session = VaultSessionManager()
        session.unlockForUi(sampleKey())
        session.lockUi()
        session.lockUi()
        assertFalse(session.state.value.uiUnlocked)
        assertFalse(session.hasMasterKeyForTesting())
        assertFalse(session.acquireLease(LeaseType.PLAYBACK))
    }
}
