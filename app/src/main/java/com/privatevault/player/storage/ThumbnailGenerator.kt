package com.privatevault.player.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import com.privatevault.player.crypto.BlobType
import com.privatevault.player.crypto.EncryptedBlobReader
import com.privatevault.player.storage.db.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class GeneratedMetadata(
    val thumbBlobId: String?,
    val durationMs: Long,
    val width: Int,
    val height: Int,
)

/**
 * 在内存中解密媒体并生成加密缩略图，不向磁盘写任何明文。
 * 缩略图解码或视频抽帧失败时返回空缩略图与 0 尺寸，导入仍可继续。
 */
@Singleton
class ThumbnailGenerator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val blobStore: BlobStore,
) {
    fun generate(
        mediaBlobId: String,
        mediaType: String,
        mimeType: String,
        isCancelled: () -> Boolean = { false },
    ): GeneratedMetadata {
        if (isCancelled()) return GeneratedMetadata(thumbBlobId = null, durationMs = 0L, width = 0, height = 0)
        return try {
            if (mediaType == MediaType.IMAGE) {
                generateForImage(mediaBlobId, isCancelled)
            } else {
                generateForVideo(mediaBlobId, isCancelled)
            }
        } catch (_: Throwable) {
            GeneratedMetadata(thumbBlobId = null, durationMs = 0L, width = 0, height = 0)
        }
    }

    private fun generateForImage(blobId: String, isCancelled: () -> Boolean): GeneratedMetadata {
        if (isCancelled()) return GeneratedMetadata(null, 0L, 0, 0)
        val bytes = blobStore.readAll(BlobType.MEDIA, blobId, MAX_IMAGE_BYTES)
        try {
            if (isCancelled()) return GeneratedMetadata(null, 0L, 0, 0)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val width = bounds.outWidth.coerceAtLeast(0)
            val height = bounds.outHeight.coerceAtLeast(0)
            if (width <= 0 || height <= 0) {
                return GeneratedMetadata(null, 0L, width, height)
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(width, height, THUMB_MAX_EDGE * 2)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: return GeneratedMetadata(null, 0L, width, height)
            if (isCancelled()) {
                decoded.recycle()
                return GeneratedMetadata(null, 0L, 0, 0)
            }
            val scaled = scaleToMaxEdge(decoded, THUMB_MAX_EDGE)
            val thumbId = if (isCancelled()) null else runCatching { writeJpegThumbnail(scaled) }.getOrNull()
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            return GeneratedMetadata(thumbId, 0L, width, height)
        } finally {
            bytes.fill(0)
        }
    }

    private fun generateForVideo(blobId: String, isCancelled: () -> Boolean): GeneratedMetadata {
        val reader = blobStore.openReader(BlobType.MEDIA, blobId)
        val dataSource = EncryptedMediaDataSource(reader)
        val retriever = MediaMetadataRetriever()
        try {
            if (isCancelled()) return GeneratedMetadata(null, 0L, 0, 0)
            retriever.setDataSource(dataSource)
            if (isCancelled()) return GeneratedMetadata(null, 0L, 0, 0)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?.coerceAtLeast(0)
                ?: 0
            var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?.coerceAtLeast(0)
                ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?: 0
            if (rotation == 90 || rotation == 270) {
                val swap = width
                width = height
                height = swap
            }

            val frameTimeUs = when {
                durationMs <= 0L -> 0L
                durationMs > 1500L -> 1_000_000L
                else -> durationMs * 400L
            }
            if (isCancelled()) return GeneratedMetadata(null, 0L, 0, 0)
            val frame = runCatching {
                retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }.getOrNull() ?: runCatching { retriever.frameAtTime }.getOrNull()

            var thumbId: String? = null
            if (frame != null) {
                if (isCancelled()) {
                    frame.recycle()
                    return GeneratedMetadata(null, 0L, 0, 0)
                }
                val scaled = scaleToMaxEdge(frame, THUMB_MAX_EDGE)
                thumbId = if (isCancelled()) null else runCatching { writeJpegThumbnail(scaled) }.getOrNull()
                if (scaled !== frame) scaled.recycle()
                frame.recycle()
            }
            return GeneratedMetadata(thumbId, durationMs, width, height)
        } finally {
            runCatching { retriever.release() }
            runCatching { dataSource.close() }
        }
    }

    private fun writeJpegThumbnail(bitmap: Bitmap): String {
        val bytes = ByteArrayOutputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 82, output)) {
                throw IOException("thumbnail compression failed")
            }
            output.toByteArray()
        }
        val thumbBlobId = UUID.randomUUID().toString()
        try {
            blobStore.writeBytes(BlobType.THUMBNAIL, thumbBlobId, bytes)
        } finally {
            bytes.fill(0)
        }
        return thumbBlobId
    }

    private fun sampleSizeFor(width: Int, height: Int, target: Int): Int {
        var sample = 1
        while (width / sample > target || height / sample > target) {
            sample *= 2
        }
        return sample
    }

    private fun scaleToMaxEdge(source: Bitmap, maxEdge: Int): Bitmap {
        val maxSide = maxOf(source.width, source.height)
        if (maxSide <= maxEdge) return source
        val scale = maxEdge.toFloat() / maxSide.toFloat()
        val targetWidth = (source.width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    /** 让 MediaMetadataRetriever 直接从“边解密边读”的数据源取帧，无需明文临时文件。 */
    private class EncryptedMediaDataSource(
        private val reader: EncryptedBlobReader,
    ) : MediaDataSource() {
        override fun getSize(): Long = reader.plaintextSize

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            return reader.readAt(position, buffer, offset, size)
        }

        override fun close() {
            reader.close()
        }
    }

    private companion object {
        const val THUMB_MAX_EDGE = 360
        const val MAX_IMAGE_BYTES = 96L * 1024L * 1024L
    }
}
