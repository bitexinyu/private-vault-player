package com.privatevault.player.storage.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaDao {
    @RawQuery(observedEntities = [MediaEntity::class, MediaTagCrossRef::class, TagEntity::class, FolderEntity::class])
    fun observePage(query: SupportSQLiteQuery): Flow<List<MediaEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(media: MediaEntity)

    @Query("SELECT * FROM media WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MediaEntity?

    @Query("SELECT COUNT(*) FROM media WHERE deletedAt IS NULL")
    suspend fun countActive(): Int

    @Query("UPDATE media SET isFavorite = :favorite WHERE id IN (:ids)")
    suspend fun setFavorite(ids: List<String>, favorite: Boolean)

    @Query("UPDATE media SET folderId = :folderId WHERE id IN (:ids)")
    suspend fun setFolder(ids: List<String>, folderId: String?)

    @Query("UPDATE media SET deletedAt = :deletedAt WHERE id IN (:ids)")
    suspend fun softDelete(ids: List<String>, deletedAt: Long)

    @Query("UPDATE media SET deletedAt = :deletedAt WHERE id = :id")
    suspend fun softDeleteOne(id: String, deletedAt: Long)

    @Query("SELECT * FROM media WHERE deletedAt IS NULL AND type = :type ORDER BY createdAt DESC, id ASC")
    suspend fun listByType(type: String): List<MediaEntity>

    @Query("UPDATE media SET displayName = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    @Query("DELETE FROM media WHERE id = :id")
    suspend fun deleteRow(id: String)
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE ASC, createdAt ASC")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): FolderEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(folder: FolderEntity): Long
}

@Dao
interface TagDao {
    @Query("SELECT * FROM tags ORDER BY name COLLATE NOCASE ASC, createdAt ASC")
    fun observeAll(): Flow<List<TagEntity>>

    @Query("SELECT * FROM tags WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): TagEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrossRefs(refs: List<MediaTagCrossRef>)

    @Query("DELETE FROM media_tag WHERE mediaId = :mediaId")
    suspend fun deleteRefsForMedia(mediaId: String)

    @Query(
        "SELECT tagId FROM media_tag WHERE mediaId IN (:mediaIds) " +
            "GROUP BY tagId HAVING COUNT(DISTINCT mediaId) = :mediaCount",
    )
    suspend fun commonTagIds(mediaIds: List<String>, mediaCount: Int): List<String>
}

@Dao
interface SubtitleDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(subtitle: SubtitleEntity)

    @Query("SELECT * FROM subtitles WHERE mediaId = :mediaId ORDER BY isDefault DESC, createdAt ASC")
    suspend fun listForMedia(mediaId: String): List<SubtitleEntity>
}

@Dao
interface PlaylistDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItem(item: PlaylistItemEntity)

    @Query("SELECT * FROM playlists ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<PlaylistEntity>>
}

@Dao
interface PlaybackProgressDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: PlaybackProgressEntity)

    @Query("SELECT * FROM playback_progress WHERE mediaId = :mediaId LIMIT 1")
    suspend fun find(mediaId: String): PlaybackProgressEntity?
}

@Dao
interface TransferDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: TransferEntity)

    @Update
    suspend fun update(task: TransferEntity)

    @Query("UPDATE transfer_tasks SET status = :status, finishedAt = :finishedAt WHERE status = :oldStatus")
    suspend fun markStatus(oldStatus: String, status: String, finishedAt: Long)

    @Query("SELECT * FROM transfer_tasks ORDER BY createdAt DESC LIMIT 1")
    suspend fun latest(): TransferEntity?
}

@Dao
interface SettingDao {
    @Query("SELECT value FROM settings WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(setting: SettingEntity)
}
