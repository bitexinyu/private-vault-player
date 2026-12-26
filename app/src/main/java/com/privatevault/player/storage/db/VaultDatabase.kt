package com.privatevault.player.storage.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        MediaEntity::class,
        FolderEntity::class,
        TagEntity::class,
        MediaTagCrossRef::class,
        SubtitleEntity::class,
        PlaylistEntity::class,
        PlaylistItemEntity::class,
        PlaybackProgressEntity::class,
        TransferEntity::class,
        SettingEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class VaultDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun folderDao(): FolderDao
    abstract fun tagDao(): TagDao
    abstract fun subtitleDao(): SubtitleDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun playbackProgressDao(): PlaybackProgressDao
    abstract fun transferDao(): TransferDao
    abstract fun settingDao(): SettingDao
}
