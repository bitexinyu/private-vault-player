package com.privatevault.player.crypto

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

open class BlobFormatException(message: String) : IOException(message)

class BlobIntegrityException(message: String = "加密文件校验失败") : IOException(message)

class BlobTooLargeException(message: String = "文件超过内存读取上限") : IOException(message)

/** 加密 Blob 的用途；目录名与文件头中的 type 字节一一对应。 */
enum class BlobType(val code: Byte, val dirName: String) {
    MEDIA(1, "blobs"),
    THUMBNAIL(2, "thumbs"),
    SUBTITLE(3, "subs");

    companion object {
        fun fromCode(code: Byte): BlobType? = entries.firstOrNull { it.code == code }
    }
}

/**
 * 固定 64 字节的 Blob 头，整段头作为每个分块 AAD 的前缀：
 *
 * magic(4) | version(1) | type(1) | flags(2) | fileId(16) | salt(16) |
 * chunkSize(4) | chunkCount(4) | plaintextSize(8) | reserved(8)
 */
data class BlobHeader(
    val type: BlobType,
    val fileId: ByteArray,
    val salt: ByteArray,
    val chunkSize: Int,
    val chunkCount: Int,
    val plaintextSize: Long,
) {
    fun encode(): ByteArray {
        validate()
        val buffer = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.put(VERSION)
        buffer.put(type.code)
        buffer.putShort(0)
        buffer.put(fileId)
        buffer.put(salt)
        buffer.putInt(chunkSize)
        buffer.putInt(chunkCount)
        buffer.putLong(plaintextSize)
        buffer.putLong(0L)
        return buffer.array()
    }

    fun chunkPlaintextLength(index: Int): Int {
        require(index in 0 until chunkCount) { "chunk index out of range" }
        return if (index == chunkCount - 1) {
            (plaintextSize - (chunkCount - 1).toLong() * chunkSize).toInt()
        } else {
            chunkSize
        }
    }

    fun recordOffset(index: Int): Long {
        require(index in 0 until chunkCount) { "chunk index out of range" }
        return HEADER_SIZE + index.toLong() * (NONCE_BYTES + chunkSize + TAG_BYTES)
    }

    fun expectedFileLength(): Long = HEADER_SIZE + plaintextSize + chunkCount.toLong() * (NONCE_BYTES + TAG_BYTES)

    private fun validate() {
        require(type in BlobType.entries) { "invalid blob type" }
        require(fileId.size == VAULT_ID_BYTES) { "fileId must be 16 bytes" }
        require(salt.size == ENVELOPE_SALT_BYTES) { "salt must be 16 bytes" }
        require(plaintextSize > 0L) { "plaintext size must be positive" }
        require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) { "invalid chunk size" }
        val expectedCount = expectedChunkCount(plaintextSize, chunkSize)
        require(chunkCount.toLong() == expectedCount) { "chunk count mismatch" }
    }

    companion object {
        const val HEADER_SIZE = 64
        const val VERSION: Byte = 1
        const val DEFAULT_CHUNK_SIZE = 1 shl 20 // 1 MiB
        const val MIN_CHUNK_SIZE = 256
        const val MAX_CHUNK_SIZE = 16 shl 20
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
        val MAGIC = byteArrayOf(0x50, 0x56, 0x42, 0x32) // "PVB2"

        fun expectedChunkCount(plaintextSize: Long, chunkSize: Int): Long {
            require(plaintextSize > 0L) { "plaintext size must be positive" }
            require(chunkSize > 0) { "chunk size must be positive" }
            return (plaintextSize - 1L) / chunkSize.toLong() + 1L
        }

        fun create(
            type: BlobType,
            fileId: ByteArray,
            salt: ByteArray,
            plaintextSize: Long,
            chunkSize: Int = DEFAULT_CHUNK_SIZE,
        ): BlobHeader {
            require(plaintextSize > 0L) { "plaintext size must be positive" }
            require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) { "invalid chunk size" }
            require(chunkSize.toLong() <= Long.MAX_VALUE - plaintextSize) { "file too large" }
            val countLong = expectedChunkCount(plaintextSize, chunkSize)
            require(countLong in 1L..Int.MAX_VALUE.toLong()) { "too many chunks" }
            val header = BlobHeader(
                type = type,
                fileId = fileId.copyOf(),
                salt = salt.copyOf(),
                chunkSize = chunkSize,
                chunkCount = countLong.toInt(),
                plaintextSize = plaintextSize,
            )
            header.validate()
            return header
        }

        fun parse(bytes: ByteArray): BlobHeader {
            if (bytes.size != HEADER_SIZE) throw BlobFormatException("Blob 头长度异常")
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val magic = ByteArray(MAGIC.size)
            buffer.get(magic)
            if (!magic.contentEquals(MAGIC)) throw BlobFormatException("Blob 标识不匹配")
            val version = buffer.get()
            if (version != VERSION) throw BlobFormatException("不支持的 Blob 版本")
            val type = BlobType.fromCode(buffer.get()) ?: throw BlobFormatException("未知的 Blob 类型")
            val flags = buffer.short.toInt()
            if (flags != 0) throw BlobFormatException("不支持的 Blob 标志位")
            val fileId = ByteArray(VAULT_ID_BYTES)
            buffer.get(fileId)
            val salt = ByteArray(ENVELOPE_SALT_BYTES)
            buffer.get(salt)
            val chunkSize = buffer.int
            val chunkCount = buffer.int
            val plaintextSize = buffer.long
            val reserved = buffer.long
            if (reserved != 0L) throw BlobFormatException("Blob 保留字段异常")
            if (plaintextSize <= 0L) throw BlobFormatException("Blob 明文长度异常")
            if (chunkSize !in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) throw BlobFormatException("Blob 分块大小异常")
            val expectedCount = expectedChunkCount(plaintextSize, chunkSize)
            if (expectedCount !in 1L..Int.MAX_VALUE.toLong() || chunkCount.toLong() != expectedCount) {
                throw BlobFormatException("Blob 分块数量与长度不匹配")
            }
            if (chunkSize.toLong() > Long.MAX_VALUE - plaintextSize) throw BlobFormatException("Blob 长度越界")
            return BlobHeader(type, fileId, salt, chunkSize, chunkCount, plaintextSize)
        }
    }
}

/** AAD = Blob 头全文 || 块序号(4B, 大端) || 末块标记(1B) || 本块明文长度(4B, 大端)。 */
object BlobAad {
    fun build(headerBytes: ByteArray, chunkIndex: Int, isFinal: Boolean, plaintextLength: Int): ByteArray {
        val out = ByteArray(headerBytes.size + 9)
        System.arraycopy(headerBytes, 0, out, 0, headerBytes.size)
        ByteBuffer.wrap(out, headerBytes.size, 9).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(chunkIndex)
            put(if (isFinal) 1 else 0)
            putInt(plaintextLength)
        }
        return out
    }
}

internal fun UUID.toBytes(): ByteArray {
    val buffer = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
    buffer.putLong(mostSignificantBits)
    buffer.putLong(leastSignificantBits)
    return buffer.array()
}

internal fun ByteArray.toUuid(): UUID {
    require(size == 16) { "uuid bytes must be 16" }
    val buffer = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
    return UUID(buffer.long, buffer.long)
}
