package com.privatevault.player.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

/**
 * 密钥环二进制编码（版本 1）。文件很小、无 JSON 依赖，便于纯 JVM 单测。
 *
 * 结构：
 * magic "PVK1" | version(int) | vaultId(blob) | iterations(int) | pinSalt(blob) |
 * pinNonce(blob) | pinCipher(blob) | hasBio(boolean) | [bioNonce(blob) | bioCipher(blob)]
 */
object KeyringCodec {
    private val MAGIC = byteArrayOf(0x50, 0x56, 0x4B, 0x31) // "PVK1"
    private const val VERSION = 1
    private const val MAX_BLOB_BYTES = 4096
    private const val MAX_FILE_BYTES = 4096

    fun encode(keyring: VaultKeyring): ByteArray {
        validate(keyring)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.write(MAGIC)
            out.writeInt(VERSION)
            out.writeBlob(keyring.vaultId.toByteArray(Charsets.UTF_8))
            out.writeInt(keyring.pin.iterations)
            out.writeBlob(keyring.pin.salt)
            out.writeBlob(keyring.pin.nonce)
            out.writeBlob(keyring.pin.ciphertext)
            val bio = keyring.biometric
            out.writeBoolean(bio != null)
            if (bio != null) {
                out.writeBlob(bio.nonce)
                out.writeBlob(bio.ciphertext)
            }
        }
        return bytes.toByteArray()
    }

    /**
     * 解析并严格校验。任何截断、尾随数据、版本不支持或字段长度异常都会抛出
     * [IllegalArgumentException]，调用方据此判定密钥文件损坏，不应覆盖原文件。
     */
    fun decode(encoded: ByteArray): VaultKeyring {
        require(encoded.size in 8..MAX_FILE_BYTES) { "密钥文件长度异常" }
        try {
            val input = DataInputStream(ByteArrayInputStream(encoded))
            val magic = ByteArray(MAGIC.size)
            input.readFully(magic)
            require(magic.contentEquals(MAGIC)) { "密钥文件标识不匹配" }

            val version = input.readInt()
            require(version == VERSION) { "当前版本只支持密钥环版本 $VERSION" }

            val vaultId = String(input.readBlob(), Charsets.UTF_8)
            val iterations = input.readInt()
            val pin = PinEnvelope(
                iterations = iterations,
                salt = input.readBlob(),
                nonce = input.readBlob(),
                ciphertext = input.readBlob(),
            )
            val hasBio = input.readBoolean()
            val bio = if (hasBio) {
                BiometricEnvelope(
                    nonce = input.readBlob(),
                    ciphertext = input.readBlob(),
                )
            } else {
                null
            }
            require(input.available() == 0) { "密钥文件包含多余数据" }

            val keyring = VaultKeyring(vaultId = vaultId, pin = pin, biometric = bio)
            validate(keyring)
            return keyring
        } catch (e: EOFException) {
            throw IllegalArgumentException("密钥文件不完整", e)
        } catch (e: IOException) {
            throw IllegalArgumentException("密钥文件读取失败", e)
        }
    }

    private fun validate(keyring: VaultKeyring) {
        require(VaultEnvelopes.isValidVaultId(keyring.vaultId)) { "vaultId 非法" }
        require(keyring.pin.iterations in 1..Pbkdf2PinKdf.MAX_ITERATIONS) { "迭代次数越界" }
        require(keyring.pin.salt.size == ENVELOPE_SALT_BYTES) { "PIN salt 长度异常" }
        require(keyring.pin.nonce.size == ENVELOPE_NONCE_BYTES) { "PIN nonce 长度异常" }
        require(keyring.pin.ciphertext.size == ENVELOPE_CIPHERTEXT_BYTES) { "PIN 密文长度异常" }
        keyring.biometric?.let {
            require(VaultEnvelopes.validateBiometricEnvelope(it)) { "生物识别信封长度异常" }
        }
    }

    private fun DataOutputStream.writeBlob(value: ByteArray) {
        require(value.size in 1..MAX_BLOB_BYTES) { "blob 长度异常" }
        writeShort(value.size)
        write(value)
    }

    private fun DataInputStream.readBlob(): ByteArray {
        val length = readUnsignedShort()
        require(length in 1..MAX_BLOB_BYTES) { "blob 长度异常" }
        val value = ByteArray(length)
        readFully(value)
        return value
    }
}
