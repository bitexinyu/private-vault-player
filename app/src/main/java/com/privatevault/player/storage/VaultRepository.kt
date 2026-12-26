package com.privatevault.player.storage

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.privatevault.player.storage.db.FolderEntity
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaTagCrossRef
import com.privatevault.player.storage.db.PlaybackProgressEntity
import com.privatevault.player.storage.db.SettingEntity
import com.privatevault.player.storage.db.TagEntity
import com.privatevault.player.storage.db.TransferEntity
import com.privatevault.player.storage.db.TransferStatus
import com.privatevault.player.storage.db.VaultDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VaultRepository @Inject constructor(
    private val databaseHolder: VaultDatabaseHolder,
    private val blobStore: com.privatevault.player.storage.BlobStore,
) {
    /**
     * 每次重新订阅都会在 IO 线程打开（或取得）当前解锁会话对应的数据库；
     * 数据库首次打开包含 SQLCipher 原生库加载与口令 KDF，不占用主线程。
     */
    fun observeMediaPage(filter: MediaFilter, sort: MediaSort, limit: Int): Flow<List<MediaEntity>> {
        val query = MediaQueryBuilder.build(filter, sort, limit)
        return flow {
            val dao = databaseHolder.database().mediaDao()
            emitAll(dao.observePage(SimpleSQLiteQuery(query.sql, query.args)))
        }.flowOn(Dispatchers.IO)
    }

    fun observeFolders(): Flow<List<FolderEntity>> = flow {
        emitAll(databaseHolder.database().folderDao().observeAll())
    }.flowOn(Dispatchers.IO)

    fun observeTags(): Flow<List<TagEntity>> = flow {
        emitAll(databaseHolder.database().tagDao().observeAll())
    }.flowOn(Dispatchers.IO)

    suspend fun createFolder(rawName: String): FolderEntity? {
        val name = normalizeFolderName(rawName) ?: return null
        return withDb { db ->
            db.folderDao().findByName(name)?.let { return@withDb it }
            val entity = FolderEntity(
                id = UUID.randomUUID().toString(),
                name = name,
                createdAt = System.currentTimeMillis(),
            )
            val rowId = db.folderDao().insert(entity)
            if (rowId >= 0L) entity else db.folderDao().findByName(name)
        }
    }

    suspend fun createTag(rawName: String): TagEntity? {
        val name = normalizeTagName(rawName) ?: return null
        return withDb { db ->
            db.tagDao().findByName(name)?.let { return@withDb it }
            val entity = TagEntity(
                id = UUID.randomUUID().toString(),
                name = name,
                createdAt = System.currentTimeMillis(),
            )
            val rowId = db.tagDao().insert(entity)
            if (rowId >= 0L) entity else db.tagDao().findByName(name)
        }
    }

    suspend fun setFavorite(ids: List<String>, favorite: Boolean) {
        if (ids.isEmpty()) return
        withDb { it.mediaDao().setFavorite(ids, favorite) }
    }

    suspend fun moveToFolder(ids: List<String>, folderId: String?) {
        if (ids.isEmpty()) return
        withDb { it.mediaDao().setFolder(ids, folderId) }
    }

    suspend fun softDelete(ids: List<String>) {
        if (ids.isEmpty()) return
        withDb { it.mediaDao().softDelete(ids, System.currentTimeMillis()) }
    }

    suspend fun softDeleteOne(id: String) {
        withDb { it.mediaDao().softDeleteOne(id, System.currentTimeMillis()) }
    }

    suspend fun listByType(type: String): List<MediaEntity> =
        withDb { it.mediaDao().listByType(type) }

    suspend fun getPlaybackProgress(mediaId: String): PlaybackProgressEntity? =
        withDb { it.playbackProgressDao().find(mediaId) }

    suspend fun savePlaybackProgress(entity: PlaybackProgressEntity) {
        withDb { it.playbackProgressDao().upsert(entity) }
    }

    /** 只改显示名，不动加密内容与 blobId 关联。返回 false 表示名称非法或记录不存在。 */
    suspend fun renameMedia(mediaId: String, rawName: String): Boolean {
        val name = normalizeMediaName(rawName) ?: return false
        return withDb { db ->
            val existing = db.mediaDao().findById(mediaId) ?: return@withDb false
            if (existing.displayName == name) return@withDb true
            db.mediaDao().rename(mediaId, name)
            true
        }
    }

    /** 真正删除：先删加密文件（原媒体/缩略图/字幕），再删数据库记录，避免留下孤儿密文。 */
    suspend fun deleteMediaPermanently(media: MediaEntity): Boolean {
        return withDb { db ->
            val subtitles = runCatching { db.subtitleDao().listForMedia(media.id) }.getOrDefault(emptyList())
            blobStore.delete(com.privatevault.player.crypto.BlobType.MEDIA, media.blobId)
            media.thumbBlobId?.let { blobStore.delete(com.privatevault.player.crypto.BlobType.THUMBNAIL, it) }
            subtitles.forEach { subtitle ->
                blobStore.delete(com.privatevault.player.crypto.BlobType.SUBTITLE, subtitle.blobId)
            }
            db.mediaDao().deleteRow(media.id)
            true
        }
    }

    suspend fun commonTagIds(mediaIds: List<String>): List<String> {
        if (mediaIds.isEmpty()) return emptyList()
        return withDb { it.tagDao().commonTagIds(mediaIds, mediaIds.size) }
    }

    /** 把所选媒体现有的标签整体替换为 [tagIds]：先删除旧关联，再写入新关联，单事务完成。 */
    suspend fun replaceTags(mediaIds: List<String>, tagIds: List<String>) {
        if (mediaIds.isEmpty()) return
        withDb { db ->
            db.withTransaction {
                val uniqueTagIds = tagIds.distinct()
                for (mediaId in mediaIds) {
                    db.tagDao().deleteRefsForMedia(mediaId)
                    if (uniqueTagIds.isNotEmpty()) {
                        db.tagDao().insertCrossRefs(uniqueTagIds.map { MediaTagCrossRef(mediaId, it) })
                    }
                }
            }
        }
    }

    suspend fun getSetting(key: String): String? = withDb { it.settingDao().get(key) }

    suspend fun putSetting(key: String, value: String) {
        withDb { it.settingDao().put(SettingEntity(key, value)) }
    }

    suspend fun createTransferTask(task: TransferEntity) {
        withDb { it.transferDao().insert(task) }
    }

    suspend fun updateTransferTask(task: TransferEntity) {
        withDb { it.transferDao().update(task) }
    }

    suspend fun markStaleTransfersInterrupted() {
        withDb {
            it.transferDao().markStatus(
                oldStatus = TransferStatus.RUNNING,
                status = TransferStatus.INTERRUPTED,
                finishedAt = System.currentTimeMillis(),
            )
        }
    }

    suspend fun latestTransferTask(): TransferEntity? = withDb { it.transferDao().latest() }

    private suspend fun <T> withDb(block: suspend (VaultDatabase) -> T): T =
        withContext(Dispatchers.IO) { block(databaseHolder.database()) }

    companion object {
        private const val MAX_FOLDER_NAME = 30
        private const val MAX_TAG_NAME = 24
        private const val MAX_MEDIA_NAME = 120

        /** 媒体显示名：保留扩展名，去掉路径分隔符与控制字符；不允许空名。 */
        fun normalizeMediaName(raw: String): String? {
            val name = raw.trim().replace(Regex("[\\\\/\\p{Cntrl}]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (name.isEmpty() || name.length > MAX_MEDIA_NAME) return null
            return name
        }

        fun normalizeFolderName(raw: String): String? {
            val name = raw.trim().replace(Regex("\\s+"), " ")
            if (name.isEmpty() || name.length > MAX_FOLDER_NAME) return null
            if (name.any { it.isISOControl() }) return null
            return name
        }

        fun normalizeTagName(raw: String): String? {
            val name = raw.trim().removePrefix("#").trim().replace(Regex("\\s+"), " ")
            if (name.isEmpty() || name.length > MAX_TAG_NAME) return null
            if (name.any { it.isISOControl() }) return null
            return name
        }
    }
}
