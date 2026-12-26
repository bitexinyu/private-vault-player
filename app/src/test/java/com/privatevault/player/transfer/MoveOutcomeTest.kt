package com.privatevault.player.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只测试可在 JVM 直接运行的纯逻辑：
 * - 移动成功判定；
 * - 取消优先级；
 * - MediaStore 媒体 URI 的路径判定（[OriginalDeleter.isMediaStorePath]，JVM 不依赖 android.net.Uri）。
 * 需要真实 Uri/ContentResolver 的部分在真机验收清单中验证。
 */
class MoveOutcomeTest {

    @Test
    fun moveComplete_requiresAllSelectedOriginalsDeleted() {
        assertTrue(MoveOutcome.isMoveComplete(totalFiles = 3, originalsDeleted = 3))
        assertFalse(MoveOutcome.isMoveComplete(totalFiles = 3, originalsDeleted = 2))
        assertFalse(MoveOutcome.isMoveComplete(totalFiles = 0, originalsDeleted = 0))
    }

    @Test
    fun cancellationNeverAllowsDeletingOriginals() {
        assertTrue(OriginalDeletionPolicy.canDeleteSource(true, false))
        assertFalse(OriginalDeletionPolicy.canDeleteSource(true, true))
        assertFalse(OriginalDeletionPolicy.canDeleteSource(false, false))
    }

    @Test
    fun mediaStoreMediaPathsRequireSystemConsent() {
        assertTrue(OriginalDeleter.isMediaStorePath("/external/images/media/12345"))
        assertTrue(OriginalDeleter.isMediaStorePath("/external/video/media/678"))
        assertTrue(OriginalDeleter.isMediaStorePath("/external_primary/images/media/1"))
        assertTrue(OriginalDeleter.isMediaStorePath("/external_primary/video/media/2"))
        assertFalse(OriginalDeleter.isMediaStorePath("/external/images/media/delete_request"))
        assertFalse(OriginalDeleter.isMediaStorePath("/tree/primary%3ADCIM/document/primary%3ADCIM%2Fa.jpg"))
    }
}