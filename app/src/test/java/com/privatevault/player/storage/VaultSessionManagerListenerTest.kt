package com.privatevault.player.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VaultSessionManagerListenerTest {

    @Test
    fun listener_isNotCalledWhileLeaseKeepsKeyAlive_andCalledOnceWhenLastLeaseReleases() {
        val session = VaultSessionManager()
        val notifications = AtomicInteger(0)
        session.addKeyClearListener { notifications.incrementAndGet() }

        session.unlockForUi(ByteArray(32) { 5 })
        assertTrue(session.acquireLease(LeaseType.TRANSFER))
        session.lockUi()
        assertEquals(0, notifications.get())
        assertNotNull(session.copyMasterKeyForStorage())

        session.releaseLease(LeaseType.TRANSFER)
        assertEquals(1, notifications.get())
        assertNull(session.copyMasterKeyForStorage())
        assertFalse(session.hasMasterKeyForTesting())

        // 没有密钥时再次锁定或释放不会重复通知
        session.lockUi()
        session.releaseLease(LeaseType.TRANSFER)
        assertEquals(1, notifications.get())
    }

    @Test
    fun listener_isCalledOnDirectLockWithoutLease() {
        val session = VaultSessionManager()
        var notifications = 0
        session.addKeyClearListener { notifications += 1 }
        session.unlockForUi(ByteArray(32) { 9 })
        session.lockUi()
        assertEquals(1, notifications)
        session.lockUi()
        assertEquals(1, notifications)
    }

    @Test
    fun listenerException_doesNotPreventOtherListenersOrKeyClearing() {
        val session = VaultSessionManager()
        val second = AtomicInteger(0)
        session.addKeyClearListener { throw IllegalStateException("boom") }
        session.addKeyClearListener { second.incrementAndGet() }
        session.unlockForUi(ByteArray(32) { 1 })
        session.lockUi()
        assertEquals(1, second.get())
        assertFalse(session.hasMasterKeyForTesting())
    }

    @Test
    fun copyMasterKeyForStorage_returnsIndependentCopyZeroableByCaller() {
        val session = VaultSessionManager()
        val original = ByteArray(32) { (it + 3).toByte() }
        session.unlockForUi(original)
        val copy = session.copyMasterKeyForStorage()
        assertNotNull(copy)
        copy!!.fill(0)
        val second = session.copyMasterKeyForStorage()
        assertNotNull(second)
        assertEquals(3.toByte(), second!![0])
        assertTrue(second.any { it.toInt() != 0 })
    }
}
