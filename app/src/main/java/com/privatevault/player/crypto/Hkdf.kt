package com.privatevault.player.crypto

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 5869 HKDF-HMAC-SHA256。 */
object Hkdf {
    private const val HASH_LEN = 32
    private const val ALGORITHM = "HmacSHA256"

    fun extract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(HASH_LEN) else salt
        return hmacSha256(actualSalt, ikm)
    }

    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(prk.isNotEmpty()) { "PRK must not be empty" }
        require(length in 1..(255 * HASH_LEN)) { "invalid output length" }
        val output = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance(ALGORITHM)
            mac.init(SecretKeySpec(prk, ALGORITHM))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            val block = mac.doFinal()
            SecretBytes.zero(previous)
            previous = block
            val take = minOf(block.size, length - offset)
            System.arraycopy(block, 0, output, offset, take)
            offset += take
            counter += 1
        }
        SecretBytes.zero(previous)
        return output
    }

    fun deriveSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val prk = extract(salt, ikm)
        try {
            return expand(prk, info, length)
        } finally {
            SecretBytes.zero(prk)
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(key, ALGORITHM))
        return mac.doFinal(data)
    }
}
