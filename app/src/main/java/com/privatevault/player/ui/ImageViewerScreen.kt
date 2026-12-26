package com.privatevault.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * 全屏图片浏览器：
 * - 左右滑动切上一张/下一张（未放大时由 Pager 处理）；
 * - 双指缩放、放大后单指拖动、双击切换缩放；
 * - 旋转、导出、删除、返回；
 * - 初始页由媒体 id 决定，返回相册时相册组合仍保留在下方，滚动位置不丢。
 */
@Composable
internal fun ImageViewerScreen(
    startMediaId: String,
    viewModel: AlbumViewModel,
    pickerActions: ImportPickerActions,
    onClose: () -> Unit,
) {
    var items by remember { mutableStateOf<List<MediaEntity>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var rotationQuarter by remember { mutableIntStateOf(0) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<MediaEntity?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onClose)

    LaunchedEffect(startMediaId) {
        loading = true
        val loaded = runCatching { viewModel.viewerItems(MediaType.IMAGE) }.getOrDefault(emptyList())
        items = loaded
        loading = false
        error = if (loaded.isEmpty()) "图片不存在或已删除" else null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = VaultTeal)
            }
        } else if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(error ?: "图片不存在或已删除", color = Color.White)
            }
        } else {
            val initialIndex = remember(items) {
                items.indexOfFirst { it.id == startMediaId }.coerceAtLeast(0)
            }
            val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { items.size })
            val zoomStates = remember(items) { mutableStateMapOf<Int, Boolean>() }
            val currentPage = pagerState.currentPage.coerceIn(0, items.lastIndex)
            val currentMedia = items.getOrNull(currentPage)

            LaunchedEffect(currentPage) { rotationQuarter = 0 }
            LaunchedEffect(items.size) {
                if (items.isEmpty()) {
                    onClose()
                } else if (pagerState.currentPage >= items.size) {
                    pagerState.scrollToPage(items.size - 1)
                }
            }

            HorizontalPager(
                state = pagerState,
                userScrollEnabled = zoomStates[currentPage] != true,
                modifier = Modifier.fillMaxSize(),
                key = { items[it].id },
            ) { page ->
                ZoomableImagePage(
                    media = items[page],
                    viewModel = viewModel,
                    rotationDegrees = if (page == currentPage) rotationQuarter * 90f else 0f,
                    onZoomChanged = { zoomed -> zoomStates[page] = zoomed },
                )
            }

            // 顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .statusBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerAction("返回", onClick = onClose)
                Text(
                    text = "${currentPage + 1}/${items.size}  ${currentMedia?.displayName.orEmpty()}",
                    color = Color.White,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ViewerAction("导出") {
                    currentMedia?.let { pickerActions.exportMedia(it) }
                }
                ViewerAction("重命名") {
                    currentMedia?.let {
                        renameTarget = it
                        renameDraft = it.displayName
                        renameError = null
                    }
                }
                ViewerAction("删除", color = Color(0xFFFF6B6B)) {
                    confirmDeleteId = currentMedia?.id
                }
            }

            // 底部提示
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .navigationBarsPadding()
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "左右滑动切换 · 双指缩放 · 双击放大",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                )
            }
        }

        confirmDeleteId?.let { id ->
            val media = items.firstOrNull { it.id == id }
            AlertDialog(
                onDismissRequest = { confirmDeleteId = null },
                title = { Text("删除这张图片？", color = VaultText) },
                text = {
                    Text(
                        if (media != null) "「${media.displayName}」将从夜匣中彻底删除（加密文件一并删除，无法恢复）。"
                        else "该图片已不存在。",
                        color = VaultMuted,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDeleteId = null
                        if (id.isEmpty()) return@TextButton
                        scope.launch {
                            if (viewModel.deleteMedia(id)) {
                                items = items.filterNot { it.id == id }
                            }
                        }
                    }) {
                        Text("删除", color = VaultError)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDeleteId = null }) {
                        Text("取消", color = VaultMuted)
                    }
                },
            )
        }

        // 重命名对话框：只改显示名，不动加密内容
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
    }
}

@Composable
private fun ViewerAction(
    text: String,
    color: Color = Color.White,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick) {
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ZoomableImagePage(
    media: MediaEntity,
    viewModel: AlbumViewModel,
    rotationDegrees: Float,
    onZoomChanged: (Boolean) -> Unit,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, media.id) {
        value = viewModel.loadImageBitmap(media.blobId)
    }
    var scale by remember(media.id) { mutableFloatStateOf(1f) }
    var offset by remember(media.id) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(scale, media.id) { onZoomChanged(scale > 1.01f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it },
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image == null) {
            CircularProgressIndicator(color = VaultTeal)
        } else {
            Image(
                bitmap = image,
                contentDescription = media.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                        rotationZ = rotationDegrees
                    }
                    .pointerInput(media.id) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed >= 2 || scale > 1.01f) {
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    if (zoom != 1f || pan != Offset.Zero) {
                                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                        scale = nextScale
                                        if (nextScale > 1.01f) {
                                            val maxX = ((nextScale - 1f) * containerSize.width) / 2f
                                            val maxY = ((nextScale - 1f) * containerSize.height) / 2f
                                            offset = Offset(
                                                (offset.x + pan.x).coerceIn(-maxX, maxX),
                                                (offset.y + pan.y).coerceIn(-maxY, maxY),
                                            )
                                        } else {
                                            offset = Offset.Zero
                                        }
                                        event.changes.forEach { change ->
                                            if (change.positionChanged()) change.consume()
                                        }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .pointerInput(media.id) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.01f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    },
            )
        }
    }
}
