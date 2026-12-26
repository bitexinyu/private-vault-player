package com.privatevault.player.crypto

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class PinKdfTest {

    @Test
    fun pbkdf2HmacSha256_matchesPublishedTestVectors() {
        val kdf = Pbkdf2PinKdf()
        val password = "password".toCharArray()
        val salt = "salt".toByteArray(Charsets.UTF_8)

        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            kdf.derive(password, salt, 1).hex(),
        )
        assertEquals(
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            kdf.derive(password, salt, 2).hex(),
        )
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            kdf.derive(password, salt, 4096).hex(),
        )
    }

    @Test
    fun productionIterationCount_is600k() {
        assertEquals(600_000, Pbkdf2PinKdf.DEFAULT_ITERATIONS)
    }

    @Test
    fun pinRules_acceptSixToTwelveDigitsOnly() {
        assertEquals(false, VaultEnvelopes.isValidPin("12345".toCharArray()))
        assertEquals(true, VaultEnvelopes.isValidPin("123456".toCharArray()))
        assertEquals(true, VaultEnvelopes.isValidPin("123456789012".toCharArray()))
        assertEquals(false, VaultEnvelopes.isValidPin("1234567890123".toCharArray()))
        assertEquals(false, VaultEnvelopes.isValidPin("12345a".toCharArray()))
        assertEquals(false, VaultEnvelopes.isValidPin("１２３４５６".toCharArray()))
    }

    private fun ByteArray.hex(): String =
        joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xff) }
}
