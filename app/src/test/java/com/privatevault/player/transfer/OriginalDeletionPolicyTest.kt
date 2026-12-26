package com.privatevault.player.transfer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalDeletionPolicyTest {

    @Test
    fun cancellationAlwaysWinsOverDeletionRequest() {
        assertTrue(OriginalDeletionPolicy.canDeleteSource(deleteOriginalsRequested = true, cancelRequested = false))
        assertFalse(OriginalDeletionPolicy.canDeleteSource(deleteOriginalsRequested = true, cancelRequested = true))
        assertFalse(OriginalDeletionPolicy.canDeleteSource(deleteOriginalsRequested = false, cancelRequested = false))
        assertFalse(OriginalDeletionPolicy.canDeleteSource(deleteOriginalsRequested = false, cancelRequested = true))
    }
}
