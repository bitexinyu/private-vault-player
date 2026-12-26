package com.privatevault.player.storage

import android.content.Context
import com.privatevault.player.crypto.KeyringLoadResult
import com.privatevault.player.crypto.SecretBytes
import com.privatevault.player.crypto.VaultCredentialStore
import com.privatevault.player.crypto.VaultKeyDerivation
import com.privatevault.player.storage.db.VaultDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SQLCipher + Room 数据库持有者：
 * - 首次访问时从会话主密钥派生 SQLCipher 口令并打开加密数据库；
 * - 数据库文件位于应用私有 databases/ 目录，由 SQLCipher 整库加密；
 * - 监听 VaultSessionManager：界面锁定且没有任何租约时，主密钥被清零后同步关闭数据库并清零口令；
 * - 下次解锁后第一次访问会重新派生口令并打开同一个数据库。
 */
@Singleton
class VaultDatabaseHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val session: VaultSessionManager,
    private val credentialStore: VaultCredentialStore,
    private val blobStore: BlobStore,
) {
    private val lock = Any()
    private var database: VaultDatabase? = null
    private var passphrase: ByteArray? = null
    private var stagingCleaned = false

    private val clearListener = KeyClearListener { close() }

    init {
        session.addKeyClearListener(clearListener)
    }

    fun database(): VaultDatabase {
        synchronized(lock) {
            database?.let { existing ->
                if (existing.isOpen) return existing
            }
            closeLocked()

            val masterKey = session.copyMasterKeyForStorage()
                ?: throw VaultLockedException("保险库已锁定，无法打开数据库")
            val keyring = try {
                (credentialStore.load() as? KeyringLoadResult.Ready)?.keyring
                    ?: throw VaultLockedException("保险库密钥环不可用")
            } catch (t: Throwable) {
                SecretBytes.zero(masterKey)
                throw t
            }

            val pass = try {
                VaultKeyDerivation.deriveDatabasePassphrase(masterKey, keyring.vaultId)
            } finally {
                SecretBytes.zero(masterKey)
            }

            var created: VaultDatabase? = null
            val openStartedAt = System.nanoTime()
            try {
                created = VaultDatabaseOpener.open(context, DATABASE_NAME, pass)
                database = created
                passphrase = pass
                if (!stagingCleaned) {
                    stagingCleaned = true
                    runCatching { blobStore.cleanupStaging() }
                }
                PerfTrace.log(
                    context,
                    "db_open",
                    "result=ok total_ms=${PerfTrace.ms(openStartedAt, System.nanoTime())}",
                )
                return created
            } catch (t: Throwable) {
                PerfTrace.log(
                    context,
                    "db_open",
                    "result=fail total_ms=${PerfTrace.ms(openStartedAt, System.nanoTime())} error=${t.javaClass.simpleName}",
                )
                runCatching { created?.close() }
                SecretBytes.zero(pass)
                throw t
            }
        }
    }

    /** 不要求当前已解锁；可被会话清理回调或测试直接调用。 */
    fun close() {
        synchronized(lock) {
            closeLocked()
        }
    }

    private fun closeLocked() {
        val current = database
        database = null
        if (current != null) {
            runCatching { current.close() }
        }
        SecretBytes.zero(passphrase)
        passphrase = null
    }

    private companion object {
        const val DATABASE_NAME = "vault.db"
    }
}
