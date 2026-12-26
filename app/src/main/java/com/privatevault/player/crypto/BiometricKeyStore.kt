package com.privatevault.player.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import androidx.biometric.BiometricManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

enum class BiometricAvailability {
    READY,
    NOT_ENROLLED,
    UNSUPPORTED,
    UNAVAILABLE,
}

/**
 * 管理 Android Keystore 中“每次使用都要生物识别”的 AES-256-GCM 密钥。
 *
 * - 创建/替换信封：调用 prepareEncrypt()，把返回的 Cipher 交给 BiometricPrompt；
 *   认证成功后调用 completeEncrypt() 生成 BiometricEnvelope。
 * - 解锁：调用 prepareDecrypt(nonce)，认证成功后调用 completeDecrypt()。
 * - 系统新增/删除生物特征后，密钥可能失效；prepareDecrypt 会抛出 KeyPermanentlyInvalidatedException。
 * - 优先使用 StrongBox，设备没有 StrongBox 时回退到 TEE。
 */
@Singleton
class BiometricKeyStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun availability(): BiometricAvailability {
        val result = BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        return when (result) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.READY
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NOT_ENROLLED
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricAvailability.UNSUPPORTED
            else -> BiometricAvailability.UNAVAILABLE
        }
    }

    fun deleteKey() {
        keyStore().deleteEntry(KEY_ALIAS)
    }

    /** 重新生成密钥（若旧别名存在会先删除）并返回一个已初始化、等待生物识别授权的加密 Cipher。 */
    @Synchronized
    fun prepareFreshEncrypt(): Cipher {
        deleteKey()
        val key = generateKey()
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
    }

    /** 返回一个等待生物识别授权的解密 Cipher；密钥失效时由 init 抛出 KeyPermanentlyInvalidatedException。 */
    fun prepareDecrypt(nonce: ByteArray): Cipher {
        require(nonce.size == ENVELOPE_NONCE_BYTES) { "生物识别 nonce 长度异常" }
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
            ?: throw IllegalStateException("生物识别密钥不存在")
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, nonce))
        }
    }

    /** 必须在 BiometricPrompt 认证成功后调用；返回的 nonce 是 Keystore 在加密初始化时生成的。 */
    fun completeEncrypt(cipher: Cipher, masterKey: ByteArray, aad: ByteArray): BiometricEnvelope {
        require(masterKey.size == MASTER_KEY_BYTES) { "主密钥长度异常" }
        cipher.updateAAD(aad)
        val nonce = cipher.iv ?: throw IllegalStateException("未取得 GCM nonce")
        val ciphertext = cipher.doFinal(masterKey)
        val envelope = BiometricEnvelope(nonce = nonce, ciphertext = ciphertext)
        require(VaultEnvelopes.validateBiometricEnvelope(envelope)) { "生成的生物识别信封长度异常" }
        return envelope
    }

    /** 必须在 BiometricPrompt 认证成功后调用；标签错误时抛出 AEADBadTagException。 */
    fun completeDecrypt(cipher: Cipher, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun generateKey(): SecretKey {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            generateStrongBoxKeyOrNull()?.let { return it }
        }
        return generateKeyWithSpec(strongBox = false)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun generateStrongBoxKeyOrNull(): SecretKey? {
        return try {
            generateKeyWithSpec(strongBox = true)
        } catch (_: Exception) {
            // 没有 StrongBox、StrongBox 被占用或驱动拒绝时，退回 TEE（普通 Keystore）。
            null
        }
    }

    private fun generateKeyWithSpec(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pvault_biometric_wrap_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
