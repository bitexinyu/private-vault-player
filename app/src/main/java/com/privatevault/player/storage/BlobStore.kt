package com.privatevault.player.storage

import android.content.Context
import com.privatevault.player.crypto.BlobFormatException
import com.privatevault.player.crypto.BlobHeader
import com.privatevault.player.crypto.BlobIntegrityException
import com.privatevault.player.crypto.BlobTooLargeException
import com.privatevault.player.crypto.BlobType
import com.privatevault.player.crypto.EncryptedBlobReader
import com.privatevault.player.crypto.EncryptedBlobWriter
import com.privatevault.player.crypto.ENVELOPE_SALT_BYTES
import com.privatevault.player.crypto.SecretBytes
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

class VaultLockedException(message: String = "保险库已锁定") : IllegalStateException(message)

/** 导入被用户取消；BlobStore 负责清理尚未完成的暂存文件。 */
class BlobCancelledException : IOException("导入已取消")

/**
 * 加密 Blob 的落盘入口：
 * - 目录位于 noBackupFilesDir/vault 下的 blobs / thumbs / subs / staging；
 * - 磁盘文件名只使用符合 UUID 规范的随机 ID，不出现原始文件名；
 * - 写入先落到 staging 目录下的 .part 文件，fsync 后原子改名；任何失败或取消都会删除暂存文件；
 * - 每次调用都从 VaultSessionManager 取主密钥副本，用完立即清零。
 */
@Singleton
class BlobStore @Inject constructor(
    @ApplicationContext context: Context,
    private val session: VaultSessionManager,
) {
    private val vaultDir = File(context.noBackupFilesDir, "vault")
    private val stagingDir = File(vaultDir, "staging")
    private val mediaDir = File(vaultDir, BlobType.MEDIA.dirName)
    private val thumbDir = File(vaultDir, BlobType.THUMBNAIL.dirName)
    private val subtitleDir = File(vaultDir, BlobType.SUBTITLE.dirName)

    fun writeFromStream(
        kind: BlobType,
        blobId: String,
        expectedSize: Long,
        input: InputStream,
        chunkSize: Int = BlobHeader.DEFAULT_CHUNK_SIZE,
        onBytesRead: (Long) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): Long {
        require(expectedSize > 0L) { "empty files are not stored" }
        val uuid = requireBlobId(blobId)
        val dir = directoryFor(kind)
        ensureDirectory(stagingDir)
        ensureDirectory(dir)
        val finalFile = File(dir, fileNameFor(blobId))
        val stagingFile = File(stagingDir, "$blobId.part")

        val masterKey = requireMasterKey()
        var writer: EncryptedBlobWriter? = null
        var moved = false
        try {
            val salt = SecretBytes.random(ENVELOPE_SALT_BYTES)
            val header = BlobHeader.create(
                type = kind,
                fileId = uuidToBytes(uuid),
                salt = salt,
                plaintextSize = expectedSize,
                chunkSize = chunkSize,
            )
            writer = EncryptedBlobWriter(stagingFile, header, masterKey)

            val buffer = ByteArray(chunkSize)
            var total = 0L
            try {
                while (total < expectedSize) {
                    if (isCancelled()) throw BlobCancelledException()
                    val want = minOf(chunkSize.toLong(), expectedSize - total).toInt()
                    var filled = 0
                    while (filled < want) {
                        if (isCancelled()) throw BlobCancelledException()
                        val count = input.read(buffer, filled, want - filled)
                        if (count < 0) throw IOException("来源文件提前结束")
                        if (count == 0) continue
                        filled += count
                    }
                    if (isCancelled()) throw BlobCancelledException()
                    val chunk = if (filled == buffer.size) buffer else buffer.copyOf(filled)
                    try {
                        writer.writeNextChunk(chunk)
                    } finally {
                        // 明文块不再需要：full-sized chunk 就是 buffer 本身，短块另有副本。
                        chunk.fill(0)
                        if (chunk !== buffer) buffer.fill(0)
                    }
                    total += filled
                    onBytesRead(total)
                }
            } finally {
                buffer.fill(0)
            }
            // 来源声明的大小必须与实际一致；多出的字节说明来源在导入期间发生变化。
            if (input.read() != -1) throw IOException("来源文件长度与声明不一致")
            writer.finish()
            writer.close()
            writer = null

            try {
                Files.move(
                    stagingFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    stagingFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            moved = true
            return total
        } catch (e: Throwable) {
            throw e
        } finally {
            SecretBytes.zero(masterKey)
            runCatching { writer?.close() }
            if (!moved) {
                stagingFile.delete()
            }
        }
    }

    /** 小对象（缩略图、标准化字幕）直接加密写入。返回写入的明文长度。 */
    fun writeBytes(
        kind: BlobType,
        blobId: String,
        plaintext: ByteArray,
        chunkSize: Int = BlobHeader.DEFAULT_CHUNK_SIZE,
    ): Long {
        if (plaintext.isEmpty()) throw IOException("empty blob is not allowed")
        return writeFromStream(
            kind = kind,
            blobId = blobId,
            expectedSize = plaintext.size.toLong(),
            input = ByteArrayInputStream(plaintext),
            chunkSize = chunkSize,
        )
    }

    fun openReader(kind: BlobType, blobId: String): EncryptedBlobReader {
        val uuid = requireBlobId(blobId)
        val file = File(directoryFor(kind), fileNameFor(blobId))
        if (!file.isFile) throw BlobFormatException("加密文件不存在")
        val masterKey = requireMasterKey()
        try {
            return EncryptedBlobReader.open(file, uuid, kind, masterKey)
        } finally {
            SecretBytes.zero(masterKey)
        }
    }

    /** 读取整个明文；超过 [maxBytes] 时抛出 [BlobTooLargeException]，防止大文件撑爆内存。 */
    fun readAll(kind: BlobType, blobId: String, maxBytes: Long = DEFAULT_READ_LIMIT): ByteArray {
        openReader(kind, blobId).use { reader ->
            val size = reader.plaintextSize
            if (size > maxBytes || size > Int.MAX_VALUE.toLong()) throw BlobTooLargeException()
            val output = ByteArray(size.toInt())
            var offset = 0
            while (offset < output.size) {
                val count = reader.readAt(offset.toLong(), output, offset, output.size - offset)
                if (count <= 0) throw BlobIntegrityException("读取长度不完整")
                offset += count
            }
            return output
        }
    }

    fun exists(kind: BlobType, blobId: String): Boolean {
        return try {
            File(directoryFor(kind), fileNameFor(blobId)).isFile
        } catch (_: BlobFormatException) {
            false
        }
    }

    fun delete(kind: BlobType, blobId: String) {
        val uuid = try {
            requireBlobId(blobId)
        } catch (_: BlobFormatException) {
            return
        }
        File(directoryFor(kind), fileNameFor(uuid.toString())).delete()
        File(stagingDir, "${uuid}.part").delete()
    }

    /** 应用解锁后清理异常中断遗留的 staging 临时文件（只含密文或半截密文）。 */
    fun cleanupStaging() {
        val files = stagingDir.listFiles() ?: return
        for (file in files) {
            if (file.isFile) file.delete()
        }
    }

    private fun requireMasterKey(): ByteArray =
        session.copyMasterKeyForStorage() ?: throw VaultLockedException()

    private fun directoryFor(kind: BlobType): File = when (kind) {
        BlobType.MEDIA -> mediaDir
        BlobType.THUMBNAIL -> thumbDir
        BlobType.SUBTITLE -> subtitleDir
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建加密目录")
        }
    }

    private fun fileNameFor(blobId: String): String = "${blobId.lowercase(Locale.ROOT)}.pvb"

    private fun requireBlobId(blobId: String): UUID {
        val uuid = try {
            UUID.fromString(blobId)
        } catch (_: IllegalArgumentException) {
            throw BlobFormatException("非法的 Blob ID")
        }
        if (uuid.toString() != blobId.lowercase(Locale.ROOT)) {
            throw BlobFormatException("非法的 Blob ID")
        }
        return uuid
    }

    private fun uuidToBytes(uuid: UUID): ByteArray {
        val buffer = java.nio.ByteBuffer.allocate(16)
        buffer.putLong(uuid.mostSignificantBits)
        buffer.putLong(uuid.leastSignificantBits)
        return buffer.array()
    }

    companion object {
        const val DEFAULT_READ_LIMIT = 96L * 1024L * 1024L
    }
}
