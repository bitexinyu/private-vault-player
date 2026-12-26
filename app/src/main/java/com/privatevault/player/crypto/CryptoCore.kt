package com.privatevault.player.crypto

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** 安全随机数与字节数组清理。Java 无法保证内存不被复制，这里是尽力而为的清理。 */
object SecretBytes {
    private val secureRandom = SecureRandom()

    fun random(size: Int): ByteArray {
        require(size > 0) { "size must be positive" }
        return ByteArray(size).also(secureRandom::nextBytes)
    }

    fun zero(bytes: ByteArray?) {
        bytes?.fill(0)
    }
}

/** AES-256-GCM 的基础封装；密文输出包含 16 字节认证标签。 */
object AesGcm {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == 32) { "AES-256 key must be 32 bytes" }
        require(nonce.size == ENVELOPE_NONCE_BYTES) { "GCM nonce must be 12 bytes" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    /** 标签不匹配时抛出 [javax.crypto.AEADBadTagException]（[GeneralSecurityException] 的子类）。 */
    fun open(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == 32) { "AES-256 key must be 32 bytes" }
        require(nonce.size == ENVELOPE_NONCE_BYTES) { "GCM nonce must be 12 bytes" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }
}

/** PIN 密钥派生接口，便于在纯 JVM 单元测试中替换或降低迭代次数。 */
interface PinKdf {
    fun derive(
        pin: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int = MASTER_KEY_BYTES,
    ): ByteArray
}

/** 生产实现：PBKDF2-HMAC-SHA256，600,000 次迭代，输出 32 字节。 */
class Pbkdf2PinKdf : PinKdf {
    override fun derive(
        pin: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int,
    ): ByteArray {
        require(pin.isNotEmpty()) { "PIN must not be empty" }
        require(salt.isNotEmpty()) { "salt must not be empty" }
        require(iterations in 1..MAX_ITERATIONS) { "invalid iteration count" }
        require(keyLengthBytes == MASTER_KEY_BYTES) { "derive exactly 32 bytes" }

        val spec = PBEKeySpec(pin, salt, iterations, keyLengthBytes * 8)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val encoded = factory.generateSecret(spec).encoded
            if (encoded.size != keyLengthBytes) {
                SecretBytes.zero(encoded)
                throw IllegalStateException("PBKDF2 returned an unexpected key length")
            }
            return encoded
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException("PBKDF2-HMAC-SHA256 is unavailable", e)
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        const val DEFAULT_ITERATIONS = 600_000
        const val SALT_BYTES = 16
        const val MAX_ITERATIONS = 5_000_000
    }
}

/**
 * 主密钥信封的纯算法部分：
 * - PIN 信封：PBKDF2(PIN, salt, iterations) -> K_pin，AES-GCM(K_pin, M, AAD)。
 * - 生物识别信封的加解密由 Android Keystore 的 Cipher 完成，这里只定义 AAD。
 */
object VaultEnvelopes {
    private const val PIN_AAD_PREFIX = "pvault:pin-envelope:v1:"
    private const val BIO_AAD_PREFIX = "pvault:bio-envelope:v1:"
    private const val HEX_DIGITS = "0123456789abcdef"

    fun newMasterKey(): ByteArray = SecretBytes.random(MASTER_KEY_BYTES)

    fun newVaultId(): String = SecretBytes.random(VAULT_ID_BYTES).toHex()

    fun pinAad(vaultId: String): ByteArray =
        (PIN_AAD_PREFIX + vaultId).toByteArray(Charsets.UTF_8)

    fun bioAad(vaultId: String): ByteArray =
        (BIO_AAD_PREFIX + vaultId).toByteArray(Charsets.UTF_8)

    fun isValidVaultId(vaultId: String): Boolean =
        vaultId.length == VAULT_ID_BYTES * 2 && vaultId.all { it in HEX_DIGITS }

    fun isValidPin(pin: CharArray): Boolean =
        pin.size in PIN_MIN_LENGTH..PIN_MAX_LENGTH && pin.all { it in '0'..'9' }

    fun sealPin(
        pin: CharArray,
        masterKey: ByteArray,
        vaultId: String,
        kdf: PinKdf,
        iterations: Int = Pbkdf2PinKdf.DEFAULT_ITERATIONS,
    ): PinEnvelope {
        require(isValidPin(pin)) { "PIN must be 6-12 digits" }
        require(masterKey.size == MASTER_KEY_BYTES) { "master key must be 32 bytes" }
        require(isValidVaultId(vaultId)) { "invalid vault id" }
        require(iterations in 1..Pbkdf2PinKdf.MAX_ITERATIONS) { "invalid iteration count" }

        val salt = SecretBytes.random(ENVELOPE_SALT_BYTES)
        val nonce = SecretBytes.random(ENVELOPE_NONCE_BYTES)
        val derivedKey = kdf.derive(pin, salt, iterations)
        try {
            val ciphertext = AesGcm.seal(derivedKey, nonce, masterKey, pinAad(vaultId))
            return PinEnvelope(
                iterations = iterations,
                salt = salt,
                nonce = nonce,
                ciphertext = ciphertext,
            )
        } finally {
            SecretBytes.zero(derivedKey)
        }
    }

    /** PIN 错误、信封字段异常或认证标签失败时返回 null；返回的数组由调用方负责清零。 */
    fun openPin(
        pin: CharArray,
        envelope: PinEnvelope,
        vaultId: String,
        kdf: PinKdf,
    ): ByteArray? {
        if (!isValidPin(pin) || !isValidVaultId(vaultId)) return null
        if (envelope.iterations !in 1..Pbkdf2PinKdf.MAX_ITERATIONS) return null
        if (envelope.salt.size != ENVELOPE_SALT_BYTES) return null
        if (envelope.nonce.size != ENVELOPE_NONCE_BYTES) return null
        if (envelope.ciphertext.size != ENVELOPE_CIPHERTEXT_BYTES) return null

        val derivedKey = kdf.derive(pin, envelope.salt, envelope.iterations)
        var opened: ByteArray? = null
        try {
            opened = try {
                AesGcm.open(derivedKey, envelope.nonce, envelope.ciphertext, pinAad(vaultId))
            } catch (_: GeneralSecurityException) {
                null
            }
            if (opened != null && opened.size == MASTER_KEY_BYTES) {
                return opened
            }
            SecretBytes.zero(opened)
            return null
        } finally {
            SecretBytes.zero(derivedKey)
        }
    }

    fun validateBiometricEnvelope(envelope: BiometricEnvelope): Boolean =
        envelope.nonce.size == ENVELOPE_NONCE_BYTES &&
            envelope.ciphertext.size == ENVELOPE_CIPHERTEXT_BYTES
}

internal fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val value = this[i].toInt() and 0xff
        out[i * 2] = digits[value ushr 4]
        out[i * 2 + 1] = digits[value and 0x0f]
    }
    return String(out)
}
