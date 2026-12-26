package com.privatevault.player.ui

import com.privatevault.player.storage.db.MediaEntity

/** 系统文件/文件夹选择器目标。 */
enum class PickerTarget {
    DOCUMENTS,
    TREE,
}

/** 选择器类型（不带删除意图，删除意图由 deleteOriginals 单独表达）。 */
enum class PickerKind {
    DOCUMENTS,
    TREE,
}

/** 等待用户完成通知权限请求后再执行的选文件动作（保存在 ViewModel，跨组合/旋转不丢失）。 */
data class PendingPickerAction(
    val target: PickerTarget,
    val deleteOriginals: Boolean,
)

/** Activity 级选择器宿主向界面暴露的动作。 */
interface ImportPickerActions {
    fun pickDocuments(deleteOriginals: Boolean)
    fun pickTree(deleteOriginals: Boolean)
    fun exportMedia(media: MediaEntity)

    /** 多选后导出：选一个目标文件夹，逐个导出并核验，成功后从夜匣移除。 */
    fun exportSelection(media: List<MediaEntity>)

    /** Android 11+ 删除 MediaStore 原件需要系统弹窗确认；返回 true 表示已发起授权流程。 */
    fun requestDeleteOriginals(uris: List<android.net.Uri>): Boolean
}
