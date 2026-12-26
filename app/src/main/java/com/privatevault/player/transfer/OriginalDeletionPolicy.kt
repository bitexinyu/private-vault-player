package com.privatevault.player.transfer

/** 导入来源删除的唯一判定：未请求删除或已取消时永远不能删除来源。 */
object OriginalDeletionPolicy {
    fun canDeleteSource(deleteOriginalsRequested: Boolean, cancelRequested: Boolean): Boolean =
        deleteOriginalsRequested && !cancelRequested
}
