package com.privatevault.player.storage

import android.util.Log

/**
 * 轻量诊断日志：只输出“发生了什么”，不输出文件名、媒体 id、路径、PIN、密钥。
 * 仅在 debuggable 包生效；正式包不产生任何日志。
 */
object Diag {
    private const val TAG = "YexiaDiag"

    @Volatile
    private var enabled: Boolean = false

    /** 由 Application.onCreate 调用；只有 debuggable 包才输出日志。 */
    fun init(context: android.content.Context) {
        enabled = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    fun log(event: String, detail: String = "") {
        if (!enabled) return
        runCatching { Log.i(TAG, if (detail.isEmpty()) event else "$event $detail") }
    }

    fun warn(event: String, detail: String = "") {
        if (!enabled) return
        runCatching { Log.w(TAG, if (detail.isEmpty()) event else "$event $detail") }
    }

    /** 仅输出异常类型名，不输出 message（message 可能含路径）。 */
    fun warn(event: String, t: Throwable) {
        if (!enabled) return
        runCatching { Log.w(TAG, "$event ${t.javaClass.simpleName}") }
    }
}