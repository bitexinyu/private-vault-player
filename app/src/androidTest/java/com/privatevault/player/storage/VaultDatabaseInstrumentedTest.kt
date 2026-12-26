package com.privatevault.player.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.privatevault.player.storage.db.FolderEntity
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType
import com.privatevault.player.storage.db.SettingEntity
import com.privatevault.player.storage.db.VaultDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 真实 SQLCipher + Room 仪器化测试：使用生产 [VaultDatabaseOpener] 打开隔离的临时测试库，
 * 绝不接触用户真实 vault.db / keyring。
 */
@RunWith(AndroidJUnit4::class)
class VaultDatabaseInstrumentedTest {

    private lateinit var context: Context
    private lateinit var dbName: String
    private val passphrase = ByteArray(32) { (it * 5 + 3).toByte() }
    private val marker = "PLAINTEXT_MARKER_Z9Q8X7W6"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "vault-instrumented-${UUID.randomUUID()}.db"
    }

    @After
    fun tearDown() {
        val dbFile = context.getDatabasePath(dbName)
        context.deleteDatabase(dbName)
        runCatching { dbFile.delete() }
        for (suffix in listOf("-journal", "-wal", "-shm")) {
            runCatching { File(dbFile.path + suffix).delete() }
        }
    }

    private fun seed(db: VaultDatabase) = runBlocking {
        val now = 1_700_000_000_000L
        db.folderDao().insert(FolderEntity(id = "folder-1", name = "测试文件夹", createdAt = now))
        db.mediaDao().insert(
            MediaEntity(
                id = "media-1",
                type = MediaType.IMAGE,
                displayName = marker,
                mimeType = "image/jpeg",
                blobId = "blob-1",
                thumbBlobId = null,
                sizeBytes = 1234L,
                durationMs = 0L,
                width = 100,
                height = 80,
                folderId = "folder-1",
                isFavorite = true,
                createdAt = now,
                deletedAt = null,
            ),
        )
        db.settingDao().put(SettingEntity(key = "test-key", value = "test-value"))
    }

    @Test
    fun openWriteCloseReopen_fileIsEncryptedAndDataPersists() = runBlocking {
        var db = VaultDatabaseOpener.open(context, dbName, passphrase.copyOf())
        try {
            seed(db)
            val read = db.mediaDao().findById("media-1")
            assertNotNull(read)
            assertEquals(marker, read!!.displayName)
            assertEquals(true, read.isFavorite)
        } finally {
            db.close()
        }

        val dbFile = context.getDatabasePath(dbName)
        assertTrue("database file must exist", dbFile.isFile)
        assertTrue("database file must not be empty", dbFile.length() > 0L)

        val bytes = dbFile.readBytes()
        val header = bytes.copyOfRange(0, minOf(16, bytes.size))
        val plainSqliteHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        assertFalse("database header must not be plaintext SQLite", header.contentEquals(plainSqliteHeader))
        assertFalse(
            "plaintext marker must not appear in the encrypted database file",
            String(bytes, Charsets.ISO_8859_1).contains(marker),
        )

        db = VaultDatabaseOpener.open(context, dbName, passphrase.copyOf())
        try {
            val row = db.mediaDao().findById("media-1")
            assertNotNull("data must survive close/reopen", row)
            assertEquals(marker, row!!.displayName)
            assertEquals("test-value", db.settingDao().get("test-key"))
            assertEquals(1, db.mediaDao().countActive())
        } finally {
            db.close()
        }
    }

    @Test
    fun wrongPassphraseFails_databaseIsNotModifiedOrDeleted_correctPassphraseStillOpens() = runBlocking {
        val db = VaultDatabaseOpener.open(context, dbName, passphrase.copyOf())
        try {
            seed(db)
        } finally {
            db.close()
        }
        val dbFile = context.getDatabasePath(dbName)
        val before = dbFile.readBytes()

        val wrong = ByteArray(32) { (it * 7 + 1).toByte() }
        var failed = false
        try {
            val bad = VaultDatabaseOpener.open(context, dbName, wrong)
            try {
                // 某些 SQLCipher 配置可能延迟到首次查询才报错，这里主动查询迫使认证发生。
                bad.mediaDao().countActive()
            } finally {
                runCatching { bad.close() }
            }
        } catch (_: Throwable) {
            failed = true
        }
        assertTrue("wrong passphrase must fail to open/query the database", failed)
        assertTrue("database file must still exist after failed wrong-passphrase open", dbFile.isFile)
        assertTrue(
            "database file must not be deleted/rebuilt/modified by failed wrong-passphrase open",
            before.contentEquals(dbFile.readBytes()),
        )

        val reopened = VaultDatabaseOpener.open(context, dbName, passphrase.copyOf())
        try {
            val row = reopened.mediaDao().findById("media-1")
            assertNotNull("correct passphrase must still open after wrong-passphrase failure", row)
            assertEquals(marker, row!!.displayName)
        } finally {
            reopened.close()
        }
    }
}
