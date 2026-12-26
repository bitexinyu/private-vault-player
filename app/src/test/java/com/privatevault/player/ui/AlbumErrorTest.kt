package com.privatevault.player.ui

import com.privatevault.player.storage.VaultLockedException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AlbumErrorTest {

    private class FakeSqliteException : RuntimeException("fake")

    @Test
    fun lockedVaultGetsLockedMessage() {
        assertTrue(AlbumError.message(VaultLockedException()).contains("已锁定"))
    }

    @Test
    fun sqlcipherOrSqliteFailureInChainGetsDatabaseMessageWithoutSensitiveDetails() {
        val cause = FakeSqliteException()
        val wrapper = IllegalStateException("secret path /data/user/0/xxx", cause)
        val message = AlbumError.message(wrapper)
        assertTrue(message.contains("数据库"))
        assertFalse(message.contains("secret path"))
        assertFalse(message.contains("/data"))
    }

    @Test
    fun ioFailureAndUnknownFailureHaveGenericSafeMessages() {
        assertTrue(AlbumError.message(IOException("x")).contains("读取"))
        val unknown = IllegalArgumentException("private filename.jpg")
        val message = AlbumError.message(unknown)
        assertTrue(message.contains("加载"))
        assertFalse(message.contains("filename"))
    }
}
