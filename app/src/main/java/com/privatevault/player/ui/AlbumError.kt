package com.privatevault.player.ui

import com.privatevault.player.crypto.BlobFormatException
import com.privatevault.player.crypto.BlobIntegrityException
import com.privatevault.player.crypto.BlobTooLargeException
import com.privatevault.player.storage.VaultLockedException
import java.io.IOException

/** 相册层异常到用户提示的统一映射，不暴露路径、文件名、密钥或底层细节。 */
object AlbumError {
    fun message(error: Throwable): String {
        if (error is VaultLockedException) return "保险库已锁定，请重新解锁后重试"
        val chain = generateSequence<Throwable>(error) { it.cause }
            .take(8)
            .joinToString(" ") { it.javaClass.name }
        return when {
            chain.contains("sqlite", ignoreCase = true) ||
                chain.contains("sqlcipher", ignoreCase = true) ->
                "无法打开保险库数据库，请重试；如仍失败请保留数据并联系维护者"

            error is BlobIntegrityException || error is BlobFormatException ||
                error is BlobTooLargeException ->
                "保险库数据校验失败，请勿删除数据并重试"

            error is IOException -> "读取保险库失败，请重试"
            else -> "加载私密相册失败，请重试"
        }
    }
}
