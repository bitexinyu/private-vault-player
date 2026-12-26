package com.privatevault.player.transfer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore

/** 删除来源文件的结果。 */
enum class OriginalDeleteResult {
    DELETED,
    /** Android 11+ 的 MediaStore 媒体，必须由用户在系统弹窗中确认。 */
    NEEDS_USER_CONSENT,
    FAILED,
}

/**
 * 删除普通相册/文件管理器中的来源文件。
 *
 * 规则：
 * - 只有调用方（ImportManager）确认“夜匣内部已入库且核验通过”后才允许调用；
 * - Android 11+ 的 MediaStore 媒体（content://media/...）属于“非本应用所有”，系统要求
 *   `MediaStore.createDeleteRequest` 由用户确认，这里返回 [OriginalDeleteResult.NEEDS_USER_CONSENT]，
 *   由界面走系统授权流程，不尝试绕过；
 * - 其他 SAF 文档先尝试 DocumentsContract.deleteDocument，再退到 ContentResolver.delete；
 * - 任何失败都返回 FAILED，调用方必须保留“已导入但原文件仍在”的提示。
 */
object OriginalDeleter {
    fun delete(context: Context, uri: Uri): OriginalDeleteResult {
        if (isMediaStoreMedia(uri) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return OriginalDeleteResult.NEEDS_USER_CONSENT
        }
        val resolver = context.contentResolver
        val viaDocuments = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
        if (viaDocuments) return OriginalDeleteResult.DELETED
        val viaResolver = runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
        return if (viaResolver) OriginalDeleteResult.DELETED else OriginalDeleteResult.FAILED
    }

    /** 是否是 MediaStore 里的图片/视频/音频条目（需要用户确认才能删除）。 */
    fun isMediaStoreMedia(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        // 系统文件选择器返回的相册媒体是 media documents provider 的 document URI，
        // 删除同样需要 MediaStore.createDeleteRequest 的用户确认（Android 11+）。
        if (uri.authority == MEDIA_DOCUMENTS_AUTHORITY &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        ) {
            return true
        }
        if (uri.authority != MediaStore.AUTHORITY) return false
        return isMediaStorePath(uri.path.orEmpty())
    }

    /** 纯路径判定，便于 JVM 单测；删除请求 URI（.../delete_request）不算媒体条目。 */
    fun isMediaStorePath(path: String): Boolean {
        if (path.endsWith("/delete_request")) return false
        return path.startsWith("/external/images/") ||
            path.startsWith("/external/video/") ||
            path.startsWith("/external/audio/") ||
            path.startsWith("/external_primary/images/") ||
            path.startsWith("/external_primary/video/") ||
            path.startsWith("/external_primary/audio/")
    }

    private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"
}