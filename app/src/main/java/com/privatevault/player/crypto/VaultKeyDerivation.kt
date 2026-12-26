package com.privatevault.player.crypto

/** 从主密钥派生数据库与 Blob 的专用子密钥，不同用途之间用 info 域分离。 */
object VaultKeyDerivation {
    private val DB_INFO = "pvault:db:v2".toByteArray(Charsets.UTF_8)
    private val BLOB_INFO_PREFIX = "pvault:blob:v2".toByteArray(Charsets.UTF_8)
    private const val HEX = "0123456789abcdef"

    /** 32 字节数据库密钥；salt 使用随保险库生成的 16 字节 vaultId。 */
    fun deriveDatabaseKey(masterKey: ByteArray, vaultIdHex: String): ByteArray {
        require(masterKey.size == MASTER_KEY_BYTES) { "master key must be 32 bytes" }
        val salt = hexToBytes(vaultIdHex)
        require(salt.size == VAULT_ID_BYTES) { "vault id must be 16 bytes" }
        return Hkdf.deriveSha256(masterKey, salt, DB_INFO, MASTER_KEY_BYTES)
    }

    /**
     * SQLCipher 的 32 字节口令（64 个十六进制 ASCII 字符）。SQLCipher 会对它再做自身的口令 KDF；
     * 使用十六进制形式避免把任意二进制字节交给 C 层口令接口。
     */
    fun deriveDatabasePassphrase(masterKey: ByteArray, vaultIdHex: String): ByteArray {
        val key = deriveDatabaseKey(masterKey, vaultIdHex)
        try {
            val out = ByteArray(key.size * 2)
            for (i in key.indices) {
                val value = key[i].toInt() and 0xff
                out[i * 2] = HEX[value ushr 4].code.toByte()
                out[i * 2 + 1] = HEX[value and 0x0f].code.toByte()
            }
            return out
        } finally {
            SecretBytes.zero(key)
        }
    }

    /** 每个媒体独立的 32 字节文件密钥：HKDF(M, salt=文件头随机 salt, info="pvault:blob:v2"||fileId)。 */
    fun deriveBlobKey(masterKey: ByteArray, fileSalt: ByteArray, fileId: ByteArray): ByteArray {
        require(masterKey.size == MASTER_KEY_BYTES) { "master key must be 32 bytes" }
        require(fileSalt.size == ENVELOPE_SALT_BYTES) { "file salt must be 16 bytes" }
        require(fileId.size == VAULT_ID_BYTES) { "file id must be 16 bytes" }
        val info = ByteArray(BLOB_INFO_PREFIX.size + fileId.size)
        System.arraycopy(BLOB_INFO_PREFIX, 0, info, 0, BLOB_INFO_PREFIX.size)
        System.arraycopy(fileId, 0, info, BLOB_INFO_PREFIX.size, fileId.size)
        return Hkdf.deriveSha256(masterKey, fileSalt, info, MASTER_KEY_BYTES)
    }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex length must be even" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "invalid hex" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
