package com.privatevault.player.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultEnvelopesTest {

    private val kdf = Pbkdf2PinKdf()
    private val vaultId = VaultEnvelopes.newVaultId()
    private val pin = "123456".toCharArray()

    @Test
    fun newVaultId_is32LowercaseHexChars() {
        assertEquals(32, vaultId.length)
        assertTrue(vaultId.all { it in "0123456789abcdef" })
        assertTrue(VaultEnvelopes.isValidVaultId(vaultId))
    }

    @Test
    fun sealAndOpenPin_roundTripsMasterKey() {
        val master = SecretBytes.random(MASTER_KEY_BYTES)
        val opened = try {
            val envelope = VaultEnvelopes.sealPin(pin.copyOf(), master, vaultId, kdf, iterations = 500)
            assertEquals(500, envelope.iterations)
            assertEquals(ENVELOPE_SALT_BYTES, envelope.salt.size)
            assertEquals(ENVELOPE_NONCE_BYTES, envelope.nonce.size)
            assertEquals(ENVELOPE_CIPHERTEXT_BYTES, envelope.ciphertext.size)
            // 信封中不包含主密钥明文。
            assertFalse(envelope.ciphertext.copyOfRange(0, MASTER_KEY_BYTES).contentEquals(master))
            VaultEnvelopes.openPin(pin.copyOf(), envelope, vaultId, kdf)
        } finally {
            SecretBytes.zero(master)
        }
        assertNotNull(opened)
        assertEquals(MASTER_KEY_BYTES, opened!!.size)
        SecretBytes.zero(opened)
    }

    @Test
    fun wrongPin_returnsNull() {
        val master = ByteArray(MASTER_KEY_BYTES) { (it + 1).toByte() }
        val envelope = VaultEnvelopes.sealPin(pin.copyOf(), master, vaultId, kdf, iterations = 200)
        assertNull(VaultEnvelopes.openPin("654321".toCharArray(), envelope, vaultId, kdf))
        master.fill(0)
    }

    @Test
    fun openingWithDifferentVaultId_failsBecauseAadIsBound() {
        val master = ByteArray(MASTER_KEY_BYTES) { 7 }
        val otherVaultId = VaultEnvelopes.newVaultId()
        val envelope = VaultEnvelopes.sealPin(pin.copyOf(), master, vaultId, kdf, iterations = 200)
        assertNull(VaultEnvelopes.openPin(pin.copyOf(), envelope, otherVaultId, kdf))
        master.fill(0)
    }

    @Test
    fun tamperedSaltNonceOrCiphertext_failsAuthentication() {
        val master = ByteArray(MASTER_KEY_BYTES) { 9 }
        val envelope = VaultEnvelopes.sealPin(pin.copyOf(), master, vaultId, kdf, iterations = 200)

        val badSalt = envelope.copy(salt = envelope.salt.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val badNonce = envelope.copy(nonce = envelope.nonce.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val badCipher = envelope.copy(
            ciphertext = envelope.ciphertext.copyOf().also { bytes ->
                bytes[bytes.lastIndex] = (bytes[bytes.lastIndex] + 1).toByte()
            },
        )
        val truncated = envelope.copy(ciphertext = envelope.ciphertext.copyOf(envelope.ciphertext.size - 1))

        assertNull(VaultEnvelopes.openPin(pin.copyOf(), badSalt, vaultId, kdf))
        assertNull(VaultEnvelopes.openPin(pin.copyOf(), badNonce, vaultId, kdf))
        assertNull(VaultEnvelopes.openPin(pin.copyOf(), badCipher, vaultId, kdf))
        assertNull(VaultEnvelopes.openPin(pin.copyOf(), truncated, vaultId, kdf))
        master.fill(0)
    }

    @Test
    fun sealingTwice_usesFreshSaltAndNonce() {
        val master = ByteArray(MASTER_KEY_BYTES) { 3 }
        val first = VaultEnvelopes.sealPin(pin.copyOf(), master, vaultId, kdf, iterations = 200)
        val second = VaultEnvelopes.sealPin(pin.copyOf(), master, vaultId, kdf, iterations = 200)
        assertFalse(first.salt.contentEquals(second.salt))
        assertFalse(first.nonce.contentEquals(second.nonce))
        assertFalse(first.ciphertext.contentEquals(second.ciphertext))
        master.fill(0)
    }

    @Test
    fun malformedEnvelope_isRejectedWithoutThrowing() {
        val envelope = PinEnvelope(
            iterations = 0,
            salt = ByteArray(ENVELOPE_SALT_BYTES),
            nonce = ByteArray(ENVELOPE_NONCE_BYTES),
            ciphertext = ByteArray(ENVELOPE_CIPHERTEXT_BYTES),
        )
        assertNull(VaultEnvelopes.openPin(pin.copyOf(), envelope, vaultId, kdf))
        assertNull(
            VaultEnvelopes.openPin(
                pin.copyOf(),
                envelope.copy(iterations = 500, salt = ByteArray(3)),
                vaultId,
                kdf,
            ),
        )
        assertNull(
            VaultEnvelopes.openPin(
                pin.copyOf(),
                envelope.copy(iterations = 500, nonce = ByteArray(1)),
                vaultId,
                kdf,
            ),
        )
    }

    @Test
    fun biometricEnvelopeValidation_checksLengths() {
        assertFalse(VaultEnvelopes.validateBiometricEnvelope(BiometricEnvelope(ByteArray(11), ByteArray(48))))
        assertFalse(VaultEnvelopes.validateBiometricEnvelope(BiometricEnvelope(ByteArray(12), ByteArray(47))))
        assertTrue(VaultEnvelopes.validateBiometricEnvelope(BiometricEnvelope(ByteArray(12), ByteArray(48))))
    }
}
