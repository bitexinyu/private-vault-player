package com.privatevault.player.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.privatevault.player.R
import com.privatevault.player.storage.LeaseType
import com.privatevault.player.storage.VaultSessionManager
import com.privatevault.player.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 阶段 2 的导入前台服务（dataSync 类型）：
 * - 在拿到 TRANSFER 租约后调用 ImportManager；界面锁定时租约让密钥与数据库保持可用；
 * - 通知栏只显示通用进度，不显示文件名；
 * - 完成/取消/失败后释放租约并停止前台；不实现断点续跑与 6 小时超时回调（按精简版约定）。
 */
@AndroidEntryPoint
class TransferService : Service() {

    @Inject
    lateinit var transferManager: TransferManager

    @Inject
    lateinit var importManager: ImportManager

    @Inject
    lateinit var sessionManager: VaultSessionManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workerJob: Job? = null
    private var notificationJob: Job? = null
    private var running = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                transferManager.requestCancel()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                if (running) return START_NOT_STICKY
                val request = transferManager.takePending()
                if (request == null) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }

                running = true
                val initialNotification = buildNotification(transferManager.progress.value)
                val started = try {
                    startForegroundCompat(initialNotification)
                    true
                } catch (_: Throwable) {
                    false
                }
                if (!started) {
                    running = false
                    transferManager.finish {
                        it.copy(
                            status = TransferOutcomeStatus.FAILED,
                            message = "无法启动前台导入服务，请重试",
                        )
                    }
                    stopSelf(startId)
                    return START_NOT_STICKY
                }

                if (!sessionManager.acquireLease(LeaseType.TRANSFER)) {
                    running = false
                    transferManager.finish {
                        it.copy(
                            status = TransferOutcomeStatus.FAILED,
                            message = "保险库已锁定，导入已中止",
                        )
                    }
                    stopForegroundCompat()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }

                notificationJob = serviceScope.launch {
                    transferManager.progress.collect { progress ->
                        if (progress != null && progress.active) {
                            val manager = getSystemService(NotificationManager::class.java)
                            runCatching { manager?.notify(NOTIFICATION_ID, buildNotification(progress)) }
                        }
                    }
                }

                workerJob = serviceScope.launch {
                    try {
                        importManager.run(request)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        transferManager.finish {
                            it.copy(
                                status = TransferOutcomeStatus.FAILED,
                                message = "导入失败，请重试",
                            )
                        }
                    } finally {
                        withContext(NonCancellable) {
                            notificationJob?.cancel()
                            notificationJob = null
                            sessionManager.releaseLease(LeaseType.TRANSFER)
                            running = false
                            withContext(Dispatchers.Main) {
                                stopForegroundCompat()
                                stopSelf()
                            }
                        }
                    }
                }
                return START_NOT_STICKY
            }

            else -> {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    /**
     * Android 15+（API 35）dataSync 前台服务累计运行达到系统上限时触发。
     * 立即取消当前导入：ImportManager 会把任务落库为 INTERRUPTED、保留已入库媒体、
     * 清理 staging，并在 worker 的 finally 中释放租约/停止前台。
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        transferManager.requestCancel()
        val job = workerJob
        if (job != null) {
            notificationJob?.cancel()
            job.cancel(CancellationException("dataSync foreground service timeout"))
        } else {
            stopForegroundCompat()
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        workerJob?.cancel()
        notificationJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "导入进度",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "加密导入照片和视频时的进度提示"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(progress: TransferProgress?): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TransferService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val text = when {
            progress == null -> "正在准备…"
            progress.phase == TransferPhase.SCANNING -> "正在读取所选文件…"
            progress.phase == TransferPhase.IMPORTING ->
                "已处理 ${progress.doneFiles}/${progress.totalFiles}，正在加密保存"

            else -> progress.message.ifBlank { "导入结束" }
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_import)
            .setContentTitle("夜匣 · 私密导入")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (progress != null && progress.phase == TransferPhase.IMPORTING && progress.totalFiles > 0) {
            val percent = ((progress.doneFiles.toLong() * 100L) / progress.totalFiles.toLong())
                .coerceIn(0L, 100L)
                .toInt()
            builder.setProgress(100, percent, false)
            if (progress.active) builder.addAction(0, "取消", cancelIntent)
        } else {
            builder.setProgress(0, 0, progress?.active == true)
        }
        return builder.build()
    }

    companion object {
        const val ACTION_START = "com.privatevault.player.transfer.action.START_IMPORT"
        const val ACTION_CANCEL = "com.privatevault.player.transfer.action.CANCEL_IMPORT"
        private const val CHANNEL_ID = "vault_import_progress"
        private const val NOTIFICATION_ID = 4101
    }
}
