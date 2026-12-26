package com.privatevault.player.crypto

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

sealed interface KeyringLoadResult {
    data object Missing : KeyringLoadResult
    data class Ready(val keyring: VaultKeyring) : KeyringLoadResult
    data object Corrupted : KeyringLoadResult
}

/**
 * 密钥环保存在 noBackupFilesDir/vault/keyring.bin。
 * noBackupFilesDir 不参与系统自动备份；写入使用“临时文件 + fsync + 原子改名”。
 */
@Singleton
class VaultCredentialStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val vaultDir = File(context.noBackupFilesDir, "vault")
    private val keyringFile = File(vaultDir, "keyring.bin")
    private val tempFile = File(vaultDir, "keyring.bin.tmp")

    @Synchronized
    fun load(): KeyringLoadResult {
        if (!keyringFile.exists()) return KeyringLoadResult.Missing
        if (!keyringFile.isFile || keyringFile.length() == 0L) return KeyringLoadResult.Corrupted
        return try {
            KeyringLoadResult.Ready(KeyringCodec.decode(keyringFile.readBytes()))
        } catch (_: IOException) {
            KeyringLoadResult.Corrupted
        } catch (_: IllegalArgumentException) {
            KeyringLoadResult.Corrupted
        }
    }

    @Synchronized
    fun save(keyring: VaultKeyring) {
        val encoded = KeyringCodec.encode(keyring)
        if (!vaultDir.exists() && !vaultDir.mkdirs()) {
            throw IOException("无法创建保险库目录")
        }
        try {
            FileOutputStream(tempFile).use { output ->
                output.write(encoded)
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    keyringFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    keyringFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (e: IOException) {
            tempFile.delete()
            throw IOException("写入密钥环失败", e)
        }
    }
}
