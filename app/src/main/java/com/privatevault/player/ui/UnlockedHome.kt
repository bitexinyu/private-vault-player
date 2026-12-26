package com.privatevault.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType

private enum class HomeTab(val label: String) {
    ALBUM("相册"),
    SECURITY("安全"),
}

/**
 * 解锁后的主界面：默认进入相册，底部提供“相册 / 安全”两个入口。
 * 图片查看器/视频播放器以全屏覆盖层显示在相册之上，关闭后相册滚动位置保持不变。
 */
@Composable
internal fun UnlockedHome(
    lockState: LockUiState,
    lockViewModel: LockViewModel,
    pickerActions: ImportPickerActions,
    onShowToast: (String) -> Unit = {},
) {
    var tabName by rememberSaveable { mutableStateOf(HomeTab.ALBUM.name) }
    val tab = HomeTab.entries.firstOrNull { it.name == tabName } ?: HomeTab.ALBUM
    val albumViewModel: AlbumViewModel = hiltViewModel()
    var imageViewerId by rememberSaveable { mutableStateOf<String?>(null) }
    var videoViewerId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(pickerActions) {
        albumViewModel.attachPickerActions(pickerActions)
    }
    LaunchedEffect(albumViewModel) {
        albumViewModel.message.collect { text -> if (text != null) onShowToast(text) }
    }

    fun openMedia(media: MediaEntity) {
        when (media.type) {
            MediaType.VIDEO -> videoViewerId = media.id
            else -> imageViewerId = media.id
        }
    }

    val viewingOverlay = imageViewerId != null || videoViewerId != null

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (tab) {
                    HomeTab.ALBUM -> AlbumScreen(
                        viewModel = albumViewModel,
                        onLock = lockViewModel::lockNow,
                        onOpenMedia = ::openMedia,
                        // 查看/播放时不显示页内底部导航，把屏幕高度留给媒体
                        showBottomNavigation = false,
                    )

                    HomeTab.SECURITY -> HomeScreen(
                        state = lockState,
                        viewModel = lockViewModel,
                    )
                }
            }

            // 底部导航
            if (!viewingOverlay) Column(Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(VaultOutline),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .background(Color(0xF20A1322)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomeTab.entries.forEach { item ->
                        val selected = item == tab
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { tabName = item.name },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(28.dp)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) VaultTeal else Color.Transparent),
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) VaultTeal else VaultMuted,
                                letterSpacing = 1.sp,
                            )
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        imageViewerId?.let { id ->
            ImageViewerScreen(
                startMediaId = id,
                viewModel = albumViewModel,
                pickerActions = pickerActions,
                onClose = { imageViewerId = null },
            )
        }

        videoViewerId?.let { id ->
            VideoPlayerScreen(
                startMediaId = id,
                viewModel = albumViewModel,
                pickerActions = pickerActions,
                onClose = { videoViewerId = null },
            )
        }
    }
}
