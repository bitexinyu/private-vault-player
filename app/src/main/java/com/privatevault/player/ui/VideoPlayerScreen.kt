package com.privatevault.player.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.privatevault.player.player.PlaybackHolder
import com.privatevault.player.player.PlaybackService
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 全屏视频播放器（阶段 2.3 重写连接方式）：
 * - 不再使用 MediaController：界面直接操作 PlaybackService 持有的同一个 ExoPlayer（PlaybackHolder），
 *   彻底移除跨进程 prepare/play 抛异常导致闪退的路径；
 * - 所有 prepare/play/seek 调用都包裹 try/catch，单次失败只显示错误提示；
 * - 播放/暂停、进度拖动、上一个/下一个、横屏全屏、退出释放；
 * - 亮度/音量沿用系统与播放器音量，不做多余手势层（避免误触和复杂度）。
 */
@UnstableApi
@Composable
internal fun VideoPlayerScreen(
    startMediaId: String,
    viewModel: AlbumViewModel,
    pickerActions: ImportPickerActions,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val window = activity?.window

    var items by remember { mutableStateOf<List<MediaEntity>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var currentIndex by remember { mutableIntStateOf(0) }
    var playerReady by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var playbackState by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var dragPositionMs by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var menuMedia by remember { mutableStateOf<MediaEntity?>(null) }
    var renameTarget by remember { mutableStateOf<MediaEntity?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    var confirmDeleteMedia by remember { mutableStateOf<MediaEntity?>(null) }
    var activeMediaId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val currentMedia = items.getOrNull(currentIndex)

    /* ---------- 加载视频列表 ---------- */
    LaunchedEffect(startMediaId) {
        val loaded = runCatching { viewModel.viewerItems(MediaType.VIDEO) }.getOrDefault(emptyList())
        items = loaded
        currentIndex = loaded.indexOfFirst { it.id == startMediaId }.coerceAtLeast(0)
        loading = false
    }

    /* ---------- 横屏全屏：进入播放器后按视频方向切换，退出恢复 ---------- */
    DisposableEffect(activity) {
        val previousOrientation = activity?.requestedOrientation
        runCatching {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            runCatching {
                activity?.requestedOrientation =
                    previousOrientation?.takeIf { it != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
                        ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    /* ---------- 确保服务启动并取得共享播放器 ---------- */
    LaunchedEffect(Unit) {
        val started = PlaybackService.ensureStarted(context)
        if (!started) com.privatevault.player.storage.Diag.warn("playback.service_start_failed")
        PlaybackHolder.player()?.let { player ->
            playerReady = true
        }
        if (!playerReady) {
            // 冷启动时服务可能尚未创建完成，短暂等待再取一次。
            repeat(20) {
                delay(100L)
                if (playerReady) return@repeat
                PlaybackHolder.player()?.let {
                    playerReady = true
                }
            }
        }
        if (!playerReady) message = "播放服务启动失败，请重试"
        com.privatevault.player.storage.Diag.log("playback.ready", "ok=$playerReady")
    }

    /* ---------- 监听播放器状态 ---------- */
    val listener = remember {
        object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                isPlaying = player.isPlaying
                playbackState = player.playbackState
                positionMs = player.currentPosition.coerceAtLeast(0L)
                durationMs = player.duration.takeIf { it > 0L } ?: 0L
            }

            override fun onPlayerError(error: PlaybackException) {
                com.privatevault.player.storage.Diag.log("playback.player_error", "code=${error.errorCodeName}")
                message = "无法播放该视频，请确认文件未损坏"
            }
        }
    }

    DisposableEffect(playerReady) {
        val player = PlaybackHolder.player()
        if (player != null) {
            player.addListener(listener)
        }
        onDispose {
            PlaybackHolder.player()?.removeListener(listener)
        }
    }

    /* ---------- 进度轮询 ---------- */
    LaunchedEffect(playerReady) {
        while (true) {
            PlaybackHolder.player()?.let { player ->
                isPlaying = player.isPlaying
                playbackState = player.playbackState
                positionMs = player.currentPosition.coerceAtLeast(0L)
                durationMs = player.duration.takeIf { it > 0L } ?: 0L
                // 播放器自己切到上/下一个或连播时，让界面当前索引跟随。
                // 进度由 PlaybackService 的定时保存负责，这里只更新 UI 索引，不改写上一项的进度。
                if (player.currentMediaItemIndex in items.indices &&
                    player.currentMediaItemIndex != currentIndex &&
                    items.isNotEmpty()
                ) {
                    currentIndex = player.currentMediaItemIndex
                    activeMediaId = items[currentIndex].id
                    PlaybackHolder.setPlayingMediaId(items[currentIndex].id)
                }
            }
            if (!playerReady) break
            delay(300L)
        }
    }

    /* ---------- 切换媒体：用 MediaItem 队列，播放器自己切，避免 stop→prepare 的竞态 ---------- */
    LaunchedEffect(playerReady, items.size) {
        val media = currentMedia ?: return@LaunchedEffect
        var player = PlaybackHolder.player()
        if (player == null) {
            PlaybackService.ensureStarted(context)
            repeat(10) {
                delay(100L)
                if (player != null) return@repeat
                player = PlaybackHolder.player()
            }
        }
        if (player == null) {
            message = "播放器未就绪，请退出后重试"
            return@LaunchedEffect
        }
        if (activeMediaId == media.id) return@LaunchedEffect
        playerReady = true
        message = null
        val startMs = viewModel.loadPlaybackPosition(media.id)
        try {
            PlaybackHolder.setPlayingMediaId(media.id)
            activeMediaId = media.id
            // 一次性把整组视频交给播放器：上一个/下一个/自动连播都走播放器内部切换，不会重建数据源。
            val sources = items.map {
                PlaybackService.mediaSource(viewModel.blobStore, it.id, it.blobId)
            }
            player.setMediaSources(sources, currentIndex, startMs.coerceAtLeast(0L))
            player.prepare()
            player.playWhenReady = true
            player.play()
        } catch (t: Throwable) {
            com.privatevault.player.storage.Diag.warn("playback.switch_failed", t)
            message = "无法播放该视频（${t.javaClass.simpleName}）"
        }
    }

    LaunchedEffect(message) {
        if (message != null) {
            delay(2_500L)
            message = null
        }
    }

    fun safePlayer(): ExoPlayer? = PlaybackHolder.player()

    fun saveCurrentPosition() {
        val player = safePlayer() ?: return
        val media = currentMedia ?: return
        val ended = player.playbackState == Player.STATE_ENDED
        viewModel.savePlaybackPosition(
            mediaId = media.id,
            positionMs = if (ended) 0L else player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.coerceAtLeast(0L),
        )
    }

    fun switchTo(index: Int) {
        if (index !in items.indices || index == currentIndex) return
        saveCurrentPosition()
        try {
            val player = safePlayer() ?: return
            player.seekToDefaultPosition(index)
            player.playWhenReady = true
            player.play()
        } catch (t: Throwable) {
            com.privatevault.player.storage.Diag.warn("playback.switch_failed", t)
            message = "切换视频失败，请重试"
        }
    }

    fun closePlayer() {
        saveCurrentPosition()
        runCatching {
            safePlayer()?.let { player ->
                player.stop()
                player.clearMediaItems()
            }
        }
        PlaybackHolder.setPlayingMediaId(null)
        runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
        onClose()
    }

    BackHandler { closePlayer() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val player = PlaybackHolder.player()
        when {
            loading -> CircularProgressIndicator(color = VaultTeal, modifier = Modifier.align(Alignment.Center))
            items.isEmpty() || currentMedia == null -> Text(
                text = "视频不存在或已删除",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
            else -> {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.BLACK)
                            setKeepContentOnPlayerReset(true)
                        }
                    },
                    update = { view ->
                        view.player = player
                        view.useController = false
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                // 点击画面显示/隐藏控件
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { controlsVisible = !controlsVisible },
                )

                if (controlsVisible) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .statusBarsPadding()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = ::closePlayer) {
                            Text("返回", color = Color.White, fontSize = 14.sp)
                        }
                        Text(
                            text = "${currentIndex + 1}/${items.size}  ${currentMedia.displayName}",
                            color = Color.White,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        )
                        TextButton(onClick = { renameTarget = currentMedia }) {
                            Text("重命名", color = Color.White, fontSize = 14.sp)
                        }
                        TextButton(onClick = { confirmDeleteMedia = currentMedia }) {
                            Text("删除", color = Color(0xFFFF6B6B), fontSize = 14.sp)
                        }
                        TextButton(onClick = { pickerActions.exportMedia(currentMedia) }) {
                            Text("导出", color = Color.White, fontSize = 14.sp)
                        }
                    }

                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TextButton(
                            onClick = {
                                val p = safePlayer() ?: return@TextButton
                                try {
                                    if (p.isPlaying) p.pause() else p.play()
                                } catch (_: Throwable) {
                                    message = "播放操作失败，请重试"
                                }
                            },
                        ) {
                            Text(
                                text = when {
                                    !playerReady -> "连接中…"
                                    isPlaying -> "⏸ 暂停"
                                    playbackState == Player.STATE_BUFFERING -> "缓冲中…"
                                    else -> "▶ 播放"
                                },
                                color = Color.White,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        message?.let {
                            Text(
                                text = it,
                                color = Color.White,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .background(Color.Black.copy(alpha = 0.6f))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        val displayDuration = maxOf(durationMs, 1L)
                        val sliderValue = (dragPositionMs ?: positionMs).coerceIn(0L, displayDuration).toFloat()
                        Slider(
                            value = sliderValue,
                            onValueChange = { value -> dragPositionMs = value.toLong() },
                            onValueChangeFinished = {
                                val target = dragPositionMs
                                dragPositionMs = null
                                if (target != null) {
                                    runCatching { safePlayer()?.seekTo(target.coerceAtLeast(0L)) }
                                }
                            },
                            valueRange = 0f..displayDuration.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = VaultTeal,
                                activeTrackColor = VaultTeal,
                                inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${formatTime(dragPositionMs ?: positionMs)} / ${formatTime(durationMs)}",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 12.sp,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { switchTo(currentIndex - 1) },
                                    enabled = currentIndex > 0,
                                ) {
                                    Text(
                                        "上一个",
                                        color = if (currentIndex > 0) Color.White else Color.White.copy(alpha = 0.35f),
                                        fontSize = 14.sp,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        val p = safePlayer() ?: return@TextButton
                                        runCatching { if (p.isPlaying) p.pause() else p.play() }
                                    },
                                ) {
                                    Text(
                                        if (isPlaying) "暂停" else "播放",
                                        color = VaultTeal,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                    )
                                }
                                TextButton(
                                    onClick = { switchTo(currentIndex + 1) },
                                    enabled = currentIndex < items.lastIndex,
                                ) {
                                    Text(
                                        "下一个",
                                        color = if (currentIndex < items.lastIndex) Color.White else Color.White.copy(alpha = 0.35f),
                                        fontSize = 14.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 界面销毁（锁屏/切后台）时只保存进度并移除监听，不停止后台播放。
    DisposableEffect(Unit) {
        onDispose {
            runCatching { saveCurrentPosition() }
        }
    }

    // 内容菜单：重命名 / 删除（导出在上方顶栏）
    menuMedia?.let { media ->
        AlertDialog(
            onDismissRequest = { menuMedia = null },
            title = { Text(media.displayName, color = VaultText, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text("选择要执行的操作。", color = VaultMuted) },
            confirmButton = {
                TextButton(onClick = {
                    menuMedia = null
                    renameTarget = media
                    renameDraft = media.displayName
                    renameError = null
                }) {
                    Text("重命名", color = VaultTeal)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    menuMedia = null
                    confirmDeleteMedia = media
                }) {
                    Text("删除", color = VaultError)
                }
            },
        )
    }

    renameTarget?.let { media ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名", color = VaultText) },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = {
                            renameDraft = it.take(120)
                            renameError = null
                        },
                        singleLine = true,
                        label = { Text("新名称", color = VaultMuted) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (renameError != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(renameError.orEmpty(), color = VaultError, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val newName = renameDraft.trim()
                    if (newName.isEmpty()) {
                        renameError = "名称不能为空"
                        return@TextButton
                    }
                    scope.launch {
                        if (viewModel.renameMedia(media.id, newName)) {
                            items = items.map {
                                if (it.id == media.id) it.copy(displayName = newName) else it
                            }
                            renameTarget = null
                        } else {
                            renameError = "重命名失败，请重试"
                        }
                    }
                }) {
                    Text("保存", color = VaultTeal)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("取消", color = VaultMuted)
                }
            },
        )
    }

    confirmDeleteMedia?.let { media ->
        AlertDialog(
            onDismissRequest = { confirmDeleteMedia = null },
            title = { Text("删除这个视频？", color = VaultText) },
            text = {
                Text("「${media.displayName}」将从夜匣中彻底删除（加密文件一并删除，无法恢复）。", color = VaultMuted)
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteMedia = null
                    scope.launch {
                        val remaining = items.filterNot { it.id == media.id }
                        if (PlaybackHolder.playingMediaId() == media.id) {
                            runCatching { safePlayer()?.stop() }
                            PlaybackHolder.setPlayingMediaId(null)
                        }
                        if (viewModel.deleteMedia(media.id)) {
                            items = remaining
                            currentIndex = currentIndex.coerceIn(0, (remaining.size - 1).coerceAtLeast(0))
                            if (remaining.isEmpty()) closePlayer()
                        }
                    }
                }) {
                    Text("删除", color = VaultError)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteMedia = null }) {
                    Text("取消", color = VaultMuted)
                }
            },
        )
    }

    // 保留 window 引用，避免未使用告警（系统亮度由系统音量键/通知栏控制）。
    LaunchedEffect(window) {
        if (window != null) {
            runCatching {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
    DisposableEffect(window) {
        onDispose {
            runCatching {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}

private fun buildVideoMediaItem(media: MediaEntity): MediaItem =
    MediaItem.Builder()
        .setMediaId(media.id)
        .setUri(Uri.parse("vault://media/${media.blobId}"))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(media.displayName)
                .build(),
        )
        .build()

private fun formatTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}