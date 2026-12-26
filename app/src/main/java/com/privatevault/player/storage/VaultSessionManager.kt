package com.privatevault.player.storage

import com.privatevault.player.crypto.MASTER_KEY_BYTES
import com.privatevault.player.crypto.SecretBytes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

enum class LeaseType {
    PLAYBACK,
    TRANSFER,
}

data class SessionSnapshot(
    val uiUnlocked: Boolean = false,
    val activeLeases: Int = 0,
)

/** 主密钥被清零时同步回调；数据库持有者与缩略图内存缓存用它关闭资源。 */
fun interface KeyClearListener {
    fun onKeysCleared()
}

/**
 * 会话密钥与锁定状态的唯一持有者。
 *
 * - UI 解锁：unlockForUi() 保存一份副本；lockUi() 立即把界面标记为锁定。
 * - 后台租约：播放/传输服务通过 acquireLease() 持有租约。只要租约仍在，主密钥就保留，
 *   服务可在界面锁定时继续工作；最后一个租约释放且界面锁定时，主密钥被清零并通知监听者。
 * - copyMasterKeyFor*() 只返回副本，调用方用完必须 SecretBytes.zero()。
 */
@Singleton
class VaultSessionManager @Inject constructor() {
    private val lock = Any()
    private var masterKey: ByteArray? = null
    private var uiUnlocked = false
    private val leaseCounts = IntArray(LeaseType.entries.size)
    private val keyClearListeners = CopyOnWriteArrayList<KeyClearListener>()

    private val _state = MutableStateFlow(SessionSnapshot())
    val state: StateFlow<SessionSnapshot> = _state.asStateFlow()

    fun addKeyClearListener(listener: KeyClearListener) {
        keyClearListeners.addIfAbsent(listener)
    }

    fun removeKeyClearListener(listener: KeyClearListener) {
        keyClearListeners.remove(listener)
    }

    fun unlockForUi(key: ByteArray) {
        require(key.size == MASTER_KEY_BYTES) { "主密钥必须为 32 字节" }
        synchronized(lock) {
            val copy = key.copyOf()
            SecretBytes.zero(masterKey)
            masterKey = copy
            uiUnlocked = true
            publishLocked()
        }
    }

    fun lockUi() {
        val cleared: Boolean
        synchronized(lock) {
            uiUnlocked = false
            cleared = reapIfIdleLocked()
            publishLocked()
        }
        if (cleared) notifyKeysCleared()
    }

    /** 只有当前进程已持有主密钥时才能取得租约。服务在冷启动且已锁定时会得到 false。 */
    fun acquireLease(type: LeaseType): Boolean {
        synchronized(lock) {
            if (masterKey == null) return false
            leaseCounts[type.ordinal] += 1
            publishLocked()
            return true
        }
    }

    fun releaseLease(type: LeaseType) {
        val cleared: Boolean
        synchronized(lock) {
            val index = type.ordinal
            if (leaseCounts[index] > 0) leaseCounts[index] -= 1
            cleared = reapIfIdleLocked()
            publishLocked()
        }
        if (cleared) notifyKeysCleared()
    }

    /** 仅当界面处于解锁状态时返回主密钥副本；调用方负责清零。 */
    fun copyMasterKeyForUnlockedUi(): ByteArray? = synchronized(lock) {
        if (uiUnlocked) masterKey?.copyOf() else null
    }

    /** 仅当至少存在一个活动租约时返回主密钥副本；调用方负责清零。 */
    fun copyMasterKeyForLease(): ByteArray? = synchronized(lock) {
        if (activeLeaseCountLocked() > 0) masterKey?.copyOf() else null
    }

    /**
     * 供 BlobStore / 数据库持有者使用：只要主密钥仍在本进程（界面解锁或存在服务租约）就返回副本。
     * 界面锁定且没有租约时 masterKey 已被清零，本方法返回 null。
     */
    fun copyMasterKeyForStorage(): ByteArray? = synchronized(lock) {
        masterKey?.copyOf()
    }

    internal fun hasMasterKeyForTesting(): Boolean = synchronized(lock) { masterKey != null }

    private fun reapIfIdleLocked(): Boolean {
        if (!uiUnlocked && activeLeaseCountLocked() == 0 && masterKey != null) {
            SecretBytes.zero(masterKey)
            masterKey = null
            return true
        }
        return false
    }

    private fun activeLeaseCountLocked(): Int = leaseCounts.sum()

    private fun publishLocked() {
        _state.value = SessionSnapshot(
            uiUnlocked = uiUnlocked,
            activeLeases = activeLeaseCountLocked(),
        )
    }

    private fun notifyKeysCleared() {
        for (listener in keyClearListeners) {
            runCatching { listener.onKeysCleared() }
        }
    }
}
