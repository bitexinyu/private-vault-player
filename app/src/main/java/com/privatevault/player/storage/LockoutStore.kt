package com.privatevault.player.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

interface LockoutStore {
    fun load(): LockoutState

    /** 写入失败时抛出异常；调用方应在内存中继续执行锁定倒计时。 */
    fun save(state: LockoutState)
}

/**
 * 把 PIN 失败计数与解锁时间保存到 noBackupFilesDir/vault/lockout.bin。
 *
 * 使用一个“无需生物识别、保存在 Android Keystore 中”的 AES-256-GCM 密钥加密，
 * 以便应用重启后仍能恢复倒计时。该文件只包含失败次数和解锁时间，不包含任何媒体元数据。
 * 文件损坏或密钥不可用时回退到初始状态，避免把用户永久锁死。
 */
@Singleton
class EncryptedLockoutStore @Inject constructor(
    @ApplicationContext context: Context,
) : LockoutStore {
    private val dir = File(context.noBackupFilesDir, "vault")
    private val file = File(dir, "lockout.bin")
    private val tempFile = File(dir, "lockout.bin.tmp")
    private val aad = "pvault:lockout:v1".toByteArray(Charsets.UTF_8)

    @Synchronized
    override fun load(): LockoutState {
        if (!file.isFile) return LockoutState()
        return try {
            val blob = file.readBytes()
            require(blob.size > NONCE_BYTES + TAG_BYTES && blob[0].toInt() == BLOB_VERSION)
            val nonce = blob.copyOfRange(1, 1 + NONCE_BYTES)
            val ciphertext = blob.copyOfRange(1 + NONCE_BYTES, blob.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(ciphertext)
            DataInputStream(ByteArrayInputStream(plain)).use { input ->
                val version = input.readInt()
                val failures = input.readInt()
                val until = input.readLong()
                require(version == PLAIN_VERSION)
                require(failures in 0..1_000_000)
                require(until >= 0L)
                require(input.available() == 0)
                LockoutState(failedAttempts = failures, lockoutUntilEpochMs = until)
            }
        } catch (_: Exception) {
            LockoutState()
        }
    }

    @Synchronized
    override fun save(state: LockoutState) {
        if (!dir.exists() && !dir.mkdirs()) throw java.io.IOException("无法创建保险库目录")

        val plain = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(PLAIN_VERSION)
                output.writeInt(state.failedAttempts)
                output.writeLong(state.lockoutUntilEpochMs)
            }
            bytes.toByteArray()
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plain)
        plain.fill(0)
        val nonce = cipher.iv
        require(nonce.size == NONCE_BYTES)

        val blob = byteArrayOf(BLOB_VERSION.toByte()) + nonce + ciphertext
        try {
            FileOutputStream(tempFile).use { output ->
                output.write(blob)
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (e: java.io.IOException) {
            tempFile.delete()
            throw e
        }
    }

    @Volatile
    private var cachedKey: SecretKey? = null

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            cachedKey = existing
            return existing
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey().also { cachedKey = it }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pvault_lockout_wrap_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
        const val BLOB_VERSION = 1
        const val PLAIN_VERSION = 1
    }
}
