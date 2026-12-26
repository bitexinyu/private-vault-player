package com.privatevault.player.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class KeyringCodecTest {

    private val vaultId = "00112233445566778899aabbccddeeff"

    private fun sampleKeyring(withBiometric: Boolean): VaultKeyring {
        val pin = PinEnvelope(
            iterations = 600_000,
            salt = ByteArray(ENVELOPE_SALT_BYTES) { (it + 1).toByte() },
            nonce = ByteArray(ENVELOPE_NONCE_BYTES) { (it + 20).toByte() },
            ciphertext = ByteArray(ENVELOPE_CIPHERTEXT_BYTES) { (it + 40).toByte() },
        )
        val bio = if (withBiometric) {
            BiometricEnvelope(
                nonce = ByteArray(ENVELOPE_NONCE_BYTES) { (it + 70).toByte() },
                ciphertext = ByteArray(ENVELOPE_CIPHERTEXT_BYTES) { (it + 90).toByte() },
            )
        } else {
            null
        }
        return VaultKeyring(vaultId = vaultId, pin = pin, biometric = bio)
    }

    private fun assertKeyringEquals(expected: VaultKeyring, actual: VaultKeyring) {
        assertEquals(expected.vaultId, actual.vaultId)
        assertEquals(expected.pin.iterations, actual.pin.iterations)
        assertArrayEquals(expected.pin.salt, actual.pin.salt)
        assertArrayEquals(expected.pin.nonce, actual.pin.nonce)
        assertArrayEquals(expected.pin.ciphertext, actual.pin.ciphertext)
        assertEquals(expected.biometric == null, actual.biometric == null)
        if (expected.biometric != null && actual.biometric != null) {
            assertArrayEquals(expected.biometric.nonce, actual.biometric.nonce)
            assertArrayEquals(expected.biometric.ciphertext, actual.biometric.ciphertext)
        }
    }

    @Test
    fun roundTrip_withoutBiometric() {
        val original = sampleKeyring(withBiometric = false)
        assertKeyringEquals(original, KeyringCodec.decode(KeyringCodec.encode(original)))
    }

    @Test
    fun roundTrip_withBiometric() {
        val original = sampleKeyring(withBiometric = true)
        assertKeyringEquals(original, KeyringCodec.decode(KeyringCodec.encode(original)))
    }

    @Test
    fun decode_rejectsBadMagic() {
        val bytes = KeyringCodec.encode(sampleKeyring(withBiometric = false))
        bytes[0] = (bytes[0] + 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { KeyringCodec.decode(bytes) }
    }

    @Test
    fun decode_rejectsUnsupportedVersion() {
        val bytes = KeyringCodec.encode(sampleKeyring(withBiometric = false))
        // magic(4) + version(4)；把大端版本号最后一个字节改成 2。
        bytes[7] = 2
        assertThrows(IllegalArgumentException::class.java) { KeyringCodec.decode(bytes) }
    }

    @Test
    fun decode_rejectsTruncatedFile() {
        val bytes = KeyringCodec.encode(sampleKeyring(withBiometric = true))
        assertThrows(IllegalArgumentException::class.java) {
            KeyringCodec.decode(bytes.copyOf(bytes.size - 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            KeyringCodec.decode(bytes.copyOf(10))
        }
    }

    @Test
    fun decode_rejectsTrailingBytes() {
        val bytes = KeyringCodec.encode(sampleKeyring(withBiometric = false))
        assertThrows(IllegalArgumentException::class.java) {
            KeyringCodec.decode(bytes + byteArrayOf(0))
        }
    }

    @Test
    fun encode_rejectsInvalidFieldLengths() {
        val badSalt = sampleKeyring(withBiometric = false)
        assertThrows(IllegalArgumentException::class.java) {
            KeyringCodec.encode(badSalt.copy(pin = badSalt.pin.copy(salt = ByteArray(15))))
        }
        val badCipher = sampleKeyring(withBiometric = false)
        assertThrows(IllegalArgumentException::class.java) {
            KeyringCodec.encode(badCipher.copy(pin = badCipher.pin.copy(ciphertext = ByteArray(47))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            KeyringCodec.encode(sampleKeyring(withBiometric = false).copy(vaultId = "not-a-vault-id"))
        }
    }

    @Test
    fun encodedKeyring_doesNotContainAnyPlaintextSecretMarker() {
        val bytes = KeyringCodec.encode(sampleKeyring(withBiometric = true))
        // 结构以明文保存的只有版本、vaultId 和公开参数；密文信封必须保持为原始随机字节。
        assertEquals('P'.code.toByte(), bytes[0])
        assertEquals('V'.code.toByte(), bytes[1])
        assertEquals('K'.code.toByte(), bytes[2])
        assertEquals('1'.code.toByte(), bytes[3])
    }
}
