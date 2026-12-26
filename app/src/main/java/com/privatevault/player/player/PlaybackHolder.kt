package com.privatevault.player.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * 进程内播放器句柄：PlaybackService 在 onCreate 注册它持有的 ExoPlayer，界面直接使用同一个对象。
 *
 * 为什么不用 MediaController：阶段 2.2 通过 MediaController（Binder 会话）把 MediaItem 交给服务端
 * ExoPlayer，服务端在 DefaultMediaSourceFactory 推断媒体源失败时会抛出
 * IllegalStateException，而界面侧的 prepare()/play() 没有 try/catch，异常直接抛到主线程协程，
 * 表现就是“点击视频整个应用闪退”。改用同进程共享 ExoPlayer 后：界面与通知控制同一个播放器，
 * 媒体源由服务端用 ProgressiveMediaSource 显式构建（不依赖 MIME 推断），所有调用都在 try/catch 内，
 * 单次失败只显示错误提示，不再崩溃。
 */
@UnstableApi
object PlaybackHolder {
    @Volatile
    private var player: ExoPlayer? = null

    @Volatile
    private var playingMediaId: String? = null

    fun register(instance: ExoPlayer) {
        player = instance
    }

    fun unregister(instance: ExoPlayer) {
        if (player === instance) player = null
    }

    fun player(): ExoPlayer? = player

    fun setPlayingMediaId(mediaId: String?) {
        playingMediaId = mediaId
    }

    fun playingMediaId(): String? = playingMediaId
}