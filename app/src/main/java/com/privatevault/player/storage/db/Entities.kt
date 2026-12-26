package com.privatevault.player.storage.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object MediaType {
    const val IMAGE = "IMAGE"
    const val VIDEO = "VIDEO"
}

object TransferStatus {
    const val RUNNING = "RUNNING"
    const val COMPLETED = "COMPLETED"
    const val CANCELLED = "CANCELLED"
    const val FAILED = "FAILED"
    const val INTERRUPTED = "INTERRUPTED"
}

@Entity(
    tableName = "folders",
    indices = [Index(value = ["name"], unique = true)],
)
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "media",
    indices = [
        Index("folderId"),
        Index("createdAt"),
        Index("deletedAt"),
        Index("isFavorite"),
        Index("type"),
    ],
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
)
data class MediaEntity(
    @PrimaryKey val id: String,
    val type: String,
    val displayName: String,
    val mimeType: String,
    val blobId: String,
    val thumbBlobId: String?,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val folderId: String?,
    val isFavorite: Boolean,
    val createdAt: Long,
    val deletedAt: Long?,
)

@Entity(
    tableName = "tags",
    indices = [Index(value = ["name"], unique = true)],
)
data class TagEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "media_tag",
    primaryKeys = ["mediaId", "tagId"],
    indices = [Index("tagId")],
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MediaTagCrossRef(
    val mediaId: String,
    val tagId: String,
)

@Entity(
    tableName = "subtitles",
    indices = [Index("mediaId")],
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class SubtitleEntity(
    @PrimaryKey val id: String,
    val mediaId: String,
    val displayName: String,
    val blobId: String,
    val format: String,
    val isDefault: Boolean,
    val createdAt: Long,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_items",
    primaryKeys = ["playlistId", "mediaId"],
    indices = [Index("mediaId")],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PlaylistItemEntity(
    val playlistId: String,
    val mediaId: String,
    val position: Int,
)

@Entity(
    tableName = "playback_progress",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PlaybackProgressEntity(
    @PrimaryKey val mediaId: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
)

@Entity(tableName = "transfer_tasks")
data class TransferEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val status: String,
    val totalFiles: Int,
    val doneFiles: Int,
    val failedFiles: Int,
    val importedSubtitles: Int,
    val skippedSubtitles: Int,
    val deleteFailed: Int,
    val errorMessage: String?,
    val createdAt: Long,
    val finishedAt: Long?,
)

@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)
