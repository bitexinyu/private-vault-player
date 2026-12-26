package com.privatevault.player.transfer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.privatevault.player.crypto.BlobType
import com.privatevault.player.storage.BlobStore
import com.privatevault.player.storage.Diag
import com.privatevault.player.storage.db.MediaEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 导出（移动语义）：把加密媒体解密写到用户选择的目标，并**核验目标文件内容一致**。
 * 只有核验通过后调用方才会删除夜匣内副本；核验失败或写入失败都保留夜匣内文件。
 * 不生成明文临时文件；不改动来源 Blob（删除由调用方在核验成功后执行）。
 */
@Singleton
class ExportManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val blobStore: BlobStore,
) {
    suspend fun export(media: MediaEntity, target: Uri): Result<Long> = withContext(Dispatchers.IO) {
        val result = runCatching {
            val resolver = context.contentResolver
            val expected = MessageDigest.getInstance("SHA-256")
            var written = 0L
            val output = resolver.openOutputStream(target, "w")
                ?: throw IOException("无法打开导出目标")
            try {
                blobStore.openReader(BlobType.MEDIA, media.blobId).use { reader ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    try {
                        var position = 0L
                        while (position < reader.plaintextSize) {
                            val count = reader.readAt(position, buffer, 0, buffer.size)
                            if (count <= 0) throw IOException("加密媒体读取不完整")
                            output.write(buffer, 0, count)
                            expected.update(buffer, 0, count)
                            position += count
                            written += count
                        }
                    } finally {
                        buffer.fill(0)
                    }
                }
                output.flush()
            } catch (e: Throwable) {
                runCatching { output.close() }
                // 只清理本次创建且未完成的目标文档；来源 Blob 绝不动。
                runCatching { DocumentsContract.deleteDocument(resolver, target) }
                throw e
            } finally {
                runCatching { output.close() }
            }
            // 写入后重新读取目标文件，按大小 + SHA-256 核验导出结果与明文字节完全一致。
            verifyExported(target, written, expected.digest())
            written
        }
        result.onFailure { Diag.warn("export.failed", it) }
        result
    }

    /**
     * 导出到用户选择的文件夹（SAF 目录树）：在目录下按显示名创建文件（重名自动加序号），
     * 写入并核验一致后返回新文件 Uri。失败时清理本次创建的文件，夜匣原件不动。
     */
    suspend fun exportToTree(media: MediaEntity, treeUri: Uri): Result<Uri> = withContext(Dispatchers.IO) {
        val result = runCatching {
            val dir = DocumentFile.fromTreeUri(context, treeUri)
                ?: throw IOException("无法打开所选保存位置")
            if (!dir.isDirectory || !dir.canWrite()) throw IOException("所选位置不可写")
            val name = uniqueName(dir, media.displayName)
            val mime = media.mimeType.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            val doc = dir.createFile(mime, name) ?: throw IOException("无法在所选位置创建文件")
            val written = export(media, doc.uri)
            if (written.isFailure) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, doc.uri) }
                throw written.exceptionOrNull() ?: IOException("导出失败")
            }
            doc.uri
        }
        result.onFailure { Diag.warn("export.tree_failed", it) }
        result
    }

    /** 目录内重名时生成「名称 (1).ext」。 */
    private fun uniqueName(dir: DocumentFile, rawName: String): String {
        val safe = rawName.filterNot { it.isISOControl() || it == '/' || it == '\\' }
            .trim()
            .take(120)
            .ifBlank { "夜匣导出" }
        val existing = dir.listFiles().mapNotNull { it.name }.toSet()
        if (safe !in existing) return safe
        val dot = safe.lastIndexOf('.')
        val base = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = "$base ($index)$ext"
            if (candidate !in existing) return candidate
            index += 1
        }
    }

    /** 核验导出的文件：大小一致且 SHA-256 与加密内容解密流一致；不一致视为失败（夜匣内保留原文件）。 */
    private fun verifyExported(target: Uri, expectedSize: Long, expectedDigest: ByteArray) {
        val resolver = context.contentResolver
        val actual = MessageDigest.getInstance("SHA-256")
        var total = 0L
        resolver.openInputStream(target)?.use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                actual.update(buffer, 0, count)
                total += count
            }
            buffer.fill(0)
        } ?: throw IOException("无法重新打开导出文件进行核验")
        if (total != expectedSize) throw IOException("导出文件大小不一致（$total/$expectedSize）")
        if (!actual.digest().contentEquals(expectedDigest)) {
            throw IOException("导出文件校验值不一致")
        }
    }

    private companion object {
        const val BUFFER_BYTES = 256 * 1024
    }
}
