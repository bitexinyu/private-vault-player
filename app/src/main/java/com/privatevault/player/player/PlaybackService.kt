package com.privatevault.player.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.privatevault.player.storage.BlobStore
import com.privatevault.player.storage.Diag
import com.privatevault.player.storage.LeaseType
import com.privatevault.player.storage.VaultRepository
import com.privatevault.player.storage.VaultSessionManager
import com.privatevault.player.storage.db.PlaybackProgressEntity
import com.privatevault.player.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * 加密媒体后台播放服务（MediaSessionService）。
 *
 * 线程规则（阶段 2.3 真机崩溃后的硬性约束）：
 * - [ExoPlayer] **只能在主线程访问**（创建线程）。本类中所有 player 读写都发生在主线程：
 *   `onCreate`、`onDestroy`、主线程 Handler 定时器、Player.Listener 回调；
 * - 后台协程 [serviceScope] **只写数据库**，不碰 player。
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject lateinit var blobStore: BlobStore
    @Inject lateinit var sessionManager: VaultSessionManager
    @Inject lateinit var repository: VaultRepository

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var leaseHeld = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var progressTicker: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        if (player != null) return

        // 关键：自定义 MediaSource.Factory 必须在创建 ExoPlayer 时一并指定，
        // 否则播放器收到 vault:// 媒体项后无对应数据源（阶段 2.2 的闪退原因之一）。
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                ProgressiveMediaSource.Factory(VaultDataSourceFactory(blobStore), VaultExtractorsFactory()),
            )
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = exo
        PlaybackHolder.register(exo)
        leaseHeld = sessionManager.acquireLease(LeaseType.PLAYBACK)
        Diag.log("playback.attach", "lease=$leaseHeld")

        val activityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mediaSession = MediaSession.Builder(this, exo)
            .setSessionActivity(activityIntent)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // 上一个/下一个/自动连播：让保存进度的目标媒体跟随当前项。
                PlaybackHolder.setPlayingMediaId(mediaItem?.mediaId)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) saveProgressOnMain(ended = true)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveProgressOnMain()
            }
        })

        val ticker = object : Runnable {
            override fun run() {
                val current = player
                if (current != null && current.isPlaying) saveProgressOnMain()
                mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
            }
        }
        progressTicker = ticker
        mainHandler.postDelayed(ticker, PROGRESS_INTERVAL_MS)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val current = player
        if (current == null || (!current.isPlaying && current.playbackState != Player.STATE_BUFFERING)) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        val instance = player
        if (instance != null) {
            runCatching { persistProgressSnapshot() }
        }
        progressTicker?.let { mainHandler.removeCallbacks(it) }
        progressTicker = null
        runCatching { mediaSession?.release() }
        mediaSession = null
        runCatching { instance?.release() }
        player = null
        if (instance != null) PlaybackHolder.unregister(instance)
        PlaybackHolder.setPlayingMediaId(null)
        if (leaseHeld) {
            leaseHeld = false
            sessionManager.releaseLease(LeaseType.PLAYBACK)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    /** 主线程：读 player 进度 → 交给 IO 写库。 */
    private fun saveProgressOnMain(ended: Boolean = false) {
        val snapshot = readProgressSnapshotOnMain(ended = ended) ?: return
        serviceScope.launch {
            runCatching { repository.savePlaybackProgress(snapshot) }
        }
    }

    private fun readProgressSnapshotOnMain(ended: Boolean): PlaybackProgressEntity? {
        val current = player ?: return null
        val mediaId = current.currentMediaItem?.mediaId
            ?: PlaybackHolder.playingMediaId()
            ?: return null
        if (mediaId.isBlank()) return null
        val duration = current.duration
        val position = if (ended || current.playbackState == Player.STATE_ENDED) 0L
        else current.currentPosition.coerceAtLeast(0L)
        return PlaybackProgressEntity(
            mediaId = mediaId,
            positionMs = position,
            durationMs = if (duration > 0L) duration else 0L,
            updatedAt = System.currentTimeMillis(),
        )
    }

    private fun persistProgressSnapshot() {
        val snapshot = readProgressSnapshotOnMain(ended = false) ?: return
        runBlocking(Dispatchers.IO) {
            runCatching { repository.savePlaybackProgress(snapshot) }
        }
    }

    companion object {
        private const val PROGRESS_INTERVAL_MS = 2_000L

        /** 媒体源（独立构建，供测试或直接注入单个媒体项时使用）。 */
        fun mediaSource(blobStore: BlobStore, mediaId: String, blobId: String) =
            ProgressiveMediaSource.Factory(
                VaultDataSourceFactory(blobStore),
                VaultExtractorsFactory(),
            ).createMediaSource(
                MediaItem.Builder()
                    .setMediaId(mediaId)
                    .setUri(Uri.parse("vault://media/$blobId"))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("夜匣 · 私密播放").build())
                    .build(),
            )

        fun ensureStarted(context: Context): Boolean = runCatching {
            context.startService(Intent(context, PlaybackService::class.java))
            true
        }.getOrDefault(false)
    }
}
