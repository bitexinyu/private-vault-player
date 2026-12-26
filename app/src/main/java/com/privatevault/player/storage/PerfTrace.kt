package com.privatevault.player.storage

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log

/**
 * 仅调试包启用的性能埋点，只输出阶段耗时，不输出 PIN、密钥、文件名或路径。
 * 在 Redmi K70 上可用 `adb logcat -s VaultPerf:I` 查看各阶段毫秒数。
 */
object PerfTrace {
    private const val TAG = "VaultPerf"

    fun log(context: Context, event: String, details: String) {
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        runCatching { Log.i(TAG, "$event $details") }
    }

    fun ms(startNanos: Long, endNanos: Long): Long = (endNanos - startNanos) / 1_000_000L
}
