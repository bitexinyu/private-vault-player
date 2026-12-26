package com.privatevault.player

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.atomic.AtomicBoolean

@HiltAndroidApp
class PrivateVaultApp : Application() {

    override fun onCreate() {
        super.onCreate()
        com.privatevault.player.storage.Diag.init(this)
        // 在后台预加载 SQLCipher 原生库，避免解锁后首次打开数据库时在主路径上承担加载耗时。
        if (SQLCIPHER_PRELOADED.compareAndSet(false, true)) {
            Thread({
                runCatching { System.loadLibrary("sqlcipher") }
            }, "vault-sqlcipher-preload").apply { isDaemon = true }.start()
        }
    }

    private companion object {
        val SQLCIPHER_PRELOADED = AtomicBoolean(false)
    }
}
