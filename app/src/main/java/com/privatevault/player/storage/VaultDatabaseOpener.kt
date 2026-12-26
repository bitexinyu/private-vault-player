package com.privatevault.player.storage

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.privatevault.player.storage.db.VaultDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * 真实 SQLCipher + Room 开库入口。生产路径（VaultDatabaseHolder）与仪器化测试共用，
 * 从而保证测试覆盖的是实际的 SQLCipher/Room 打开方式。
 */
object VaultDatabaseOpener {
    fun open(
        context: Context,
        databaseName: String,
        passphrase: ByteArray,
    ): VaultDatabase {
        // sqlcipher-android 的原生库需要显式加载；重复调用安全。
        System.loadLibrary("sqlcipher")
        val factory = SupportOpenHelperFactory(passphrase)
        val db = Room.databaseBuilder(
            context.applicationContext,
            VaultDatabase::class.java,
            databaseName,
        )
            .openHelperFactory(factory)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            // 立即触发打开，确保口令错误或原生库异常在本次调用中暴露。
            db.openHelper.writableDatabase
        } catch (t: Throwable) {
            runCatching { db.close() }
            throw t
        }
        return db
    }
}
