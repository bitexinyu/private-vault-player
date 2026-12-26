package com.privatevault.player.crypto

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.GeneralSecurityException
import java.util.UUID

/**
 * 顺序写入一个加密 Blob：文件头 + 逐块 [nonce 12B][ciphertext + tag]。
 * 每个块使用新的 SecureRandom nonce；AAD 绑定头全文、块序号、末块标记与本块明文长度。
 * 构造与析构不会读取或写入任何明文临时文件。
 */
class EncryptedBlobWriter(
    file: File,
    val header: BlobHeader,
    masterKey: ByteArray,
) : Closeable {
    private val headerBytes: ByteArray = header.encode()
    private val fileKey: ByteArray = VaultKeyDerivation.deriveBlobKey(masterKey, header.salt, header.fileId)
    private val output = FileOutputStream(file, false)
    private var nextChunkIndex = 0
    private var writtenPlainBytes = 0L
    private var closed = false

    var finished: Boolean = false
        private set

    init {
        try {
            output.write(headerBytes)
        } catch (e: IOException) {
            runCatching { output.close() }
            SecretBytes.zero(fileKey)
            throw e
        }
    }

    @Synchronized
    fun writeNextChunk(plain: ByteArray) {
        check(!closed) { "writer is closed" }
        check(!finished) { "writer is already finished" }
        if (nextChunkIndex >= header.chunkCount) throw BlobFormatException("写入的块数超过文件头声明")
        val expectedLength = header.chunkPlaintextLength(nextChunkIndex)
        if (plain.size != expectedLength) throw BlobFormatException("分块明文长度与文件头不一致")

        val isFinal = nextChunkIndex == header.chunkCount - 1
        val nonce = SecretBytes.random(BlobHeader.NONCE_BYTES)
        val aad = BlobAad.build(headerBytes, nextChunkIndex, isFinal, expectedLength)
        val ciphertext = try {
            AesGcm.seal(fileKey, nonce, plain, aad)
        } catch (e: GeneralSecurityException) {
            throw IOException("分块加密失败", e)
        }
        output.write(nonce)
        output.write(ciphertext)
        writtenPlainBytes += expectedLength
        nextChunkIndex += 1
    }

    /** 所有块写完后调用：校验数量与长度并 fsync。 */
    @Synchronized
    fun finish() {
        check(!closed) { "writer is closed" }
        if (finished) return
        if (nextChunkIndex != header.chunkCount || writtenPlainBytes != header.plaintextSize) {
            throw BlobFormatException("加密没有写完全部数据")
        }
        output.flush()
        output.fd.sync()
        finished = true
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            output.close()
        } finally {
            SecretBytes.zero(fileKey)
        }
    }
}

/**
 * 已加密 Blob 的随机读取器。构造时校验文件头、fileId、类型与文件总长度；
 * 读取任意区间时按需只解密覆盖到的分块，并在内存中缓存最近一块。
 */
class EncryptedBlobReader private constructor(
    file: File,
    val header: BlobHeader,
    private val headerBytes: ByteArray,
    fileKey: ByteArray,
) : Closeable {
    private val fileKey: ByteArray = fileKey
    private val channel: FileChannel = FileChannel.open(
        file.toPath(),
        StandardOpenOption.READ,
    )

    private var closed = false
    private var cachedIndex = -1
    private var cachedPlain: ByteArray? = null

    val plaintextSize: Long get() = header.plaintextSize
    val chunkCount: Int get() = header.chunkCount

    /**
     * 从明文位置 [position] 开始读取最多 [length] 字节到 [buffer] 的 [offset]。
     * 到达文件末尾返回 -1；跨块读取会循环解密；任何分块认证失败抛出 [BlobIntegrityException]。
     */
    @Synchronized
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        check(!closed) { "reader is closed" }
        if (position < 0L) throw BlobFormatException("读取位置为负数")
        if (offset < 0 || length < 0 || offset > buffer.size - length) {
            throw IndexOutOfBoundsException("buffer range invalid")
        }
        if (position >= header.plaintextSize) return -1
        if (length == 0) return 0

        val wanted = minOf(length.toLong(), header.plaintextSize - position).toInt()
        var copied = 0
        var cursor = position
        while (copied < wanted) {
            val chunkIndex = (cursor / header.chunkSize).toInt()
            val inChunk = (cursor % header.chunkSize).toInt()
            val plain = plaintextOfChunk(chunkIndex)
            val take = minOf(plain.size - inChunk, wanted - copied)
            System.arraycopy(plain, inChunk, buffer, offset + copied, take)
            copied += take
            cursor += take
        }
        return copied
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        SecretBytes.zero(cachedPlain)
        cachedPlain = null
        cachedIndex = -1
        try {
            channel.close()
        } finally {
            SecretBytes.zero(fileKey)
        }
    }

    private fun plaintextOfChunk(chunkIndex: Int): ByteArray {
        cachedPlain?.let { cached ->
            if (cachedIndex == chunkIndex) return cached
        }
        val plain = decryptChunk(chunkIndex)
        if (cachedIndex == chunkIndex) {
            // 同一块重新解密后替换旧引用，避免两个副本同时驻留。
            cachedPlain = plain
        } else {
            SecretBytes.zero(cachedPlain)
            cachedPlain = plain
            cachedIndex = chunkIndex
        }
        return plain
    }

    private fun decryptChunk(chunkIndex: Int): ByteArray {
        val plainLength = header.chunkPlaintextLength(chunkIndex)
        val recordLength = BlobHeader.NONCE_BYTES + plainLength + BlobHeader.TAG_BYTES
        val record = ByteBuffer.allocate(recordLength)
        readFully(record, header.recordOffset(chunkIndex))
        record.flip()

        val nonce = ByteArray(BlobHeader.NONCE_BYTES)
        record.get(nonce)
        val ciphertext = ByteArray(plainLength + BlobHeader.TAG_BYTES)
        record.get(ciphertext)
        val isFinal = chunkIndex == header.chunkCount - 1
        val aad = BlobAad.build(headerBytes, chunkIndex, isFinal, plainLength)

        val plain = try {
            AesGcm.open(fileKey, nonce, ciphertext, aad)
        } catch (_: GeneralSecurityException) {
            throw BlobIntegrityException("分块认证失败，文件可能被篡改或损坏")
        }
        if (plain.size != plainLength) {
            SecretBytes.zero(plain)
            throw BlobIntegrityException("分块明文长度异常")
        }
        return plain
    }

    private fun readFully(target: ByteBuffer, filePosition: Long) {
        var position = filePosition
        while (target.hasRemaining()) {
            val count = channel.read(target, position)
            if (count < 0) throw BlobFormatException("加密文件被截断")
            if (count == 0) throw BlobFormatException("加密文件读取失败")
            position += count
        }
    }

    companion object {
        /**
         * 打开并校验文件头，再用 [masterKey] 派生文件密钥。调用方仍负责清零 masterKey。
         * 文件被截断、追加多余字节、fileId/用途不匹配时抛出 [BlobFormatException]。
         */
        fun open(
            file: File,
            expectedFileId: UUID,
            expectedType: BlobType,
            masterKey: ByteArray,
        ): EncryptedBlobReader {
            val headerBytes = readHeaderBytes(file)
            val header = BlobHeader.parse(headerBytes)
            if (!header.fileId.contentEquals(expectedFileId.toBytes())) {
                throw BlobFormatException("文件头 ID 与记录不匹配")
            }
            if (header.type != expectedType) throw BlobFormatException("文件用途与记录不匹配")
            val actualLength = file.length()
            val expectedLength = header.expectedFileLength()
            if (actualLength != expectedLength) {
                throw BlobFormatException("加密文件长度异常，可能被截断或追加了数据")
            }
            val fileKey = VaultKeyDerivation.deriveBlobKey(masterKey, header.salt, header.fileId)
            return try {
                EncryptedBlobReader(
                    file = file,
                    header = header,
                    headerBytes = headerBytes,
                    fileKey = fileKey,
                )
            } catch (t: Throwable) {
                SecretBytes.zero(fileKey)
                throw t
            }
        }

        private fun readHeaderBytes(file: File): ByteArray {
            if (!file.isFile) throw BlobFormatException("加密文件不存在")
            if (file.length() < BlobHeader.HEADER_SIZE) throw BlobFormatException("加密文件过短")
            FileInputStream(file).use { input ->
                val bytes = ByteArray(BlobHeader.HEADER_SIZE)
                var offset = 0
                while (offset < bytes.size) {
                    val count = input.read(bytes, offset, bytes.size - offset)
                    if (count < 0) throw BlobFormatException("加密文件头不完整")
                    offset += count
                }
                return bytes
            }
        }
    }
}
