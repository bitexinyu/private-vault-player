package com.privatevault.player.crypto

const val MASTER_KEY_BYTES = 32
const val ENVELOPE_SALT_BYTES = 16
const val ENVELOPE_NONCE_BYTES = 12
const val GCM_TAG_BITS = 128
const val GCM_TAG_BYTES = 16
const val ENVELOPE_CIPHERTEXT_BYTES = MASTER_KEY_BYTES + GCM_TAG_BYTES
const val VAULT_ID_BYTES = 16
const val PIN_MIN_LENGTH = 6
const val PIN_MAX_LENGTH = 12

/** PIN 派生密钥后，用 AES-256-GCM 包裹主密钥 M 的结果。 */
data class PinEnvelope(
    val iterations: Int,
    val salt: ByteArray,
    val nonce: ByteArray,
    val ciphertext: ByteArray,
)

/** Android Keystore 生物识别密钥用 AES-256-GCM 包裹主密钥 M 的结果。 */
data class BiometricEnvelope(
    val nonce: ByteArray,
    val ciphertext: ByteArray,
)

/** 落盘的密钥环：只包含随机 vaultId 和两个密文信封，不包含主密钥明文。 */
data class VaultKeyring(
    val vaultId: String,
    val pin: PinEnvelope,
    val biometric: BiometricEnvelope?,
)
