package com.privatevault.player.storage

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.privatevault.player.crypto.BlobType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 加密缩略图的内存 LRU 缓存。磁盘上只有加密缩略图 Blob；
 * 主密钥被清零时同步清空全部内存位图。
 */
@Singleton
class ThumbnailLoader @Inject constructor(
    private val blobStore: BlobStore,
    session: VaultSessionManager,
) {
    private val cache = LruCache<String, ImageBitmap>(CACHE_ENTRIES)

    init {
        session.addKeyClearListener(KeyClearListener { cache.evictAll() })
    }

    fun peek(thumbBlobId: String): ImageBitmap? = cache.get(thumbBlobId)

    fun clear() {
        cache.evictAll()
    }

    suspend fun load(thumbBlobId: String): ImageBitmap? {
        cache.get(thumbBlobId)?.let { return it }
        return withContext(Dispatchers.IO) {
            val image = runCatching {
                val bytes = blobStore.readAll(BlobType.THUMBNAIL, thumbBlobId, MAX_THUMB_BYTES)
                try {
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: return@runCatching null
                    bitmap.asImageBitmap()
                } finally {
                    bytes.fill(0)
                }
            }.getOrNull() ?: return@withContext null
            cache.put(thumbBlobId, image)
            image
        }
    }

    private companion object {
        const val CACHE_ENTRIES = 48
        const val MAX_THUMB_BYTES = 4L * 1024L * 1024L
    }
}
