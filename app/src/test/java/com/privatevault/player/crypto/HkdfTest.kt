package com.privatevault.player.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Locale

class HkdfTest {

    @Test
    fun rfc5869_case1_matchesPublishedOkm() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val expected = hex(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865",
        )
        assertArrayEquals(expected, Hkdf.deriveSha256(ikm, salt, info, 42))
    }

    @Test
    fun databasePassphrase_isDeterministicHexOfDatabaseKey() {
        val master = ByteArray(32) { (it + 1).toByte() }
        val vaultId = "00112233445566778899aabbccddeeff"
        val key = VaultKeyDerivation.deriveDatabaseKey(master, vaultId)
        val passphrase = VaultKeyDerivation.deriveDatabasePassphrase(master, vaultId)
        assertEquals(32, key.size)
        assertEquals(64, passphrase.size)
        assertEquals(key.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xff) }, String(passphrase, Charsets.US_ASCII))
        assertFalse(key.contentEquals(master))
        assertFalse(passphrase.contentEquals(master))
    }

    @Test
    fun differentVaultIdOrDomain_producesDifferentKeys() {
        val master = ByteArray(32) { 7 }
        val id1 = "00000000000000000000000000000001"
        val id2 = "00000000000000000000000000000002"
        assertFalse(
            VaultKeyDerivation.deriveDatabaseKey(master, id1)
                .contentEquals(VaultKeyDerivation.deriveDatabaseKey(master, id2)),
        )

        val salt = ByteArray(16) { 3 }
        val fileIdA = ByteArray(16) { 1 }
        val fileIdB = ByteArray(16) { 2 }
        val kA = VaultKeyDerivation.deriveBlobKey(master, salt, fileIdA)
        val kB = VaultKeyDerivation.deriveBlobKey(master, salt, fileIdB)
        assertFalse(kA.contentEquals(kB))
        assertEquals(32, kA.size)
        // 数据库密钥与 Blob 文件密钥也必须域分离。
        assertFalse(kA.contentEquals(VaultKeyDerivation.deriveDatabaseKey(master, "00000000000000000000000000000001")))
    }

    private fun hex(value: String): ByteArray {
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(value[i * 2], 16) shl 4) or Character.digit(value[i * 2 + 1], 16)).toByte()
        }
        return out
    }
}
