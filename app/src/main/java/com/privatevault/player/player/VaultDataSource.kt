package com.privatevault.player.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.privatevault.player.crypto.BlobType
import com.privatevault.player.storage.BlobStore
import com.privatevault.player.storage.Diag
import java.io.EOFException
import java.io.IOException

/**
 * vault://media/<blobId> → 直接从加密 Blob 解密读取的 Media3 DataSource。
 *
 * 关键约束（ExoPlayer 契约）：
 * - [open] 返回**本次可读取长度**，并使用带 subrange 的 [transferStarted]；
 * - 用完剩余长度后返回 [C.RESULT_END_OF_INPUT]，越界抛 [IOException]；
 * - 读取失败先关闭 reader，保证下次 open 是干净状态；
 * - 同一时刻只允许一个 open（ExoPlayer 会复用实例，必须支持按新位置重新 open）。
 */
@UnstableApi
class VaultDataSource(
    private val blobStore: BlobStore,
) : BaseDataSource(false) {

    private var reader: com.privatevault.player.crypto.EncryptedBlobReader? = null
    private var position = 0L
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        // 复用实例二次 open：先把上一次的 reader 关掉，否则会泄漏文件句柄。
        reader?.let { runCatching { it.close() } }
        reader = null
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val blobId = dataSpec.uri.lastPathSegment ?: throw IOException("缺少媒体标识")
        val opened = blobStore.openReader(BlobType.MEDIA, blobId)
        try {
            val size = opened.plaintextSize
            val start = dataSpec.position
            if (start < 0L || start > size) throw IOException("媒体读取位置越界")
            var length = size - start
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                length = minOf(length, dataSpec.length)
            }
            if (length < 0L || length > Int.MAX_VALUE) throw IOException("媒体长度异常")
            reader = opened
            position = start
            bytesRemaining = length
            transferStarted(dataSpec)
            return length
        } catch (t: Throwable) {
            runCatching { opened.close() }
            reader = null
            bytesRemaining = C.LENGTH_UNSET.toLong()
            Diag.warn("datasource.open_failed", t)
            throw t
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val current = reader ?: throw IOException("媒体读取器未就绪")
        val want = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }
        val count = try {
            current.readAt(position, buffer, offset, want)
        } catch (e: IOException) {
            Diag.warn("datasource.read_failed", e)
            Log.w(TAG, "读取加密媒体失败，关闭当前读取器", e)
            runCatching { current.close() }
            reader = null
            throw e
        }
        position += count.toLong()
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= count.toLong()
        }
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val current = reader
        reader = null
        uri = null
        bytesRemaining = C.LENGTH_UNSET.toLong()
        if (current != null) {
            transferEnded()
            runCatching { current.close() }
        }
    }

    private companion object {
        const val TAG = "VaultDataSource"
    }
}

@UnstableApi
class VaultDataSourceFactory(
    private val blobStore: BlobStore,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = VaultDataSource(blobStore)
}