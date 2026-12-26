package com.privatevault.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.privatevault.player.storage.ThumbnailLoader
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType
import com.privatevault.player.transfer.TransferOutcomeStatus
import com.privatevault.player.transfer.TransferPhase
import com.privatevault.player.transfer.TransferProgress
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 极简主界面：私人媒体文件夹。
 * - 顶栏只有「导入」；
 * - 图片/视频分类：全部 / 图片 / 视频；
 * - 缩略图网格，点击直接打开（不进入选择）；
 * - 导出 / 重命名 / 删除 在查看器、播放器内，只对当前媒体操作。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AlbumScreen(
    viewModel: AlbumViewModel,
    onLock: () -> Unit,
    onOpenMedia: (MediaEntity) -> Unit,
    showBottomNavigation: Boolean = true,
) {
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val page by viewModel.page.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val uiError by viewModel.uiError.collectAsStateWithLifecycle()
    val transfer by viewModel.transferProgress.collectAsStateWithLifecycle()
    val selectionMode by viewModel.selectionMode.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val gridState = rememberLazyGridState()
    val transferring = transfer?.active == true
    var confirmDeleteSelection by remember { mutableStateOf(false) }
    var renameSelection by remember { mutableStateOf(false) }
    var renameDraft by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    BackHandler(enabled = selectionMode) { viewModel.clearSelection() }

    LaunchedEffect(message) {
        val current = message
        if (current != null) {
            snackbarHostState.showSnackbar(current)
            viewModel.consumeMessage()
        }
    }

    val shouldLoadMore = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        ?.let { it >= page.items.size - 12 } ?: false
    LaunchedEffect(shouldLoadMore, page.items.size, page.hasMore) {
        if (shouldLoadMore && page.hasMore) viewModel.loadMore()
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrandMark(size = 38.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "夜匣",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = VaultText,
                            letterSpacing = 2.sp,
                        )
                        Text(
                            text = if (page.loaded) "私密媒体 · ${page.items.size}${if (page.hasMore) "+" else ""} 项" else "私密媒体",
                            style = MaterialTheme.typography.bodySmall,
                            color = VaultMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = { viewModel.startPicker(PickerKind.DOCUMENTS, deleteOriginals = true) },
                        enabled = !transferring,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VaultTeal,
                            contentColor = VaultOnTeal,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("导入", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(6.dp))
                    HeaderAction(
                        text = if (selectionMode) "完成" else "多选",
                        enabled = !transferring,
                        onClick = {
                            if (selectionMode) viewModel.clearSelection()
                            else viewModel.enterSelectionMode()
                        },
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChipItem(
                        text = "全部",
                        selected = filter.kind == null,
                        onClick = { viewModel.setKind(null) },
                    )
                    FilterChipItem(
                        text = "图片",
                        selected = filter.kind == MediaType.IMAGE,
                        onClick = { viewModel.setKind(MediaType.IMAGE) },
                    )
                    FilterChipItem(
                        text = "视频",
                        selected = filter.kind == MediaType.VIDEO,
                        onClick = { viewModel.setKind(MediaType.VIDEO) },
                    )
                }

                if (selectionMode) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (selectedIds.isEmpty()) "点击项目选择" else "已选 ${selectedIds.size} 项",
                            color = VaultTeal,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = viewModel::selectAllVisible,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("全选", color = VaultTeal, style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = viewModel::clearSelection,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("取消", color = VaultMuted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                uiError?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    AlbumErrorCard(message = error, onRetry = viewModel::retryLoad, onLock = onLock)
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when {
                    page.items.isEmpty() && !page.loaded -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = VaultTeal, strokeWidth = 2.dp)
                        }
                    }

                    page.items.isEmpty() -> EmptyAlbum(
                        filterKind = filter.kind,
                        onImport = { viewModel.startPicker(PickerKind.DOCUMENTS, deleteOriginals = true) },
                    )

                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 108.dp),
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(items = page.items, key = { it.id }) { media ->
                                MediaGridCell(
                                    media = media,
                                    selected = selectionMode && media.id in selectedIds,
                                    thumbnailLoader = viewModel.thumbnails,
                                    onClick = {
                                        if (selectionMode) viewModel.toggleSelection(media.id)
                                        else onOpenMedia(media)
                                    },
                                    onLongClick = {
                                        if (!selectionMode) viewModel.enterSelectionMode()
                                        viewModel.toggleSelection(media.id)
                                    },
                                )
                            }
                            if (page.hasMore) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            color = VaultTeal,
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // 多选操作栏：导出 / 重命名 / 删除
            if (selectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xF20A1322))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { viewModel.startExportSelection() },
                        enabled = selectedIds.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VaultTeal,
                            contentColor = VaultOnTeal,
                            disabledContainerColor = VaultSurface,
                            disabledContentColor = VaultMuted,
                        ),
                    ) {
                        Text(
                            if (selectedIds.isEmpty()) "导出" else "导出 ${selectedIds.size} 项",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Button(
                        onClick = { renameSelection = true },
                        enabled = selectedIds.size == 1,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VaultSurfaceHigh,
                            contentColor = VaultText,
                            disabledContainerColor = VaultSurface,
                            disabledContentColor = VaultMuted,
                        ),
                    ) {
                        Text("重命名", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = { confirmDeleteSelection = true },
                        enabled = selectedIds.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF5A1F25),
                            contentColor = VaultError,
                            disabledContainerColor = VaultSurface,
                            disabledContentColor = VaultMuted,
                        ),
                    ) {
                        Text("删除", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        val progress = transfer
        if (progress != null) {
            TransferCard(
                progress = progress,
                onCancel = viewModel::cancelImport,
                onDismiss = viewModel::dismissTransferResult,
                onDeleteOriginals = { viewModel.requestOriginalsDeletion() },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 96.dp, start = 16.dp, end = 16.dp),
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        )
    }

    if (confirmDeleteSelection) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSelection = false },
            title = { Text("删除所选媒体？", color = VaultText) },
            text = {
                Text(
                    "将从夜匣中彻底删除所选 ${selectedIds.size} 项及其加密文件，无法恢复。",
                    color = VaultMuted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteSelection = false
                    viewModel.deleteSelection()
                }) {
                    Text("删除", color = VaultError)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelection = false }) {
                    Text("取消", color = VaultMuted)
                }
            },
        )
    }
}

// -------------------------------------------------------------------- 小组件

@Composable
private fun FilterChipItem(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) VaultTeal else VaultSurface)
            .border(1.dp, if (selected) VaultTeal else VaultOutline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) VaultOnTeal else VaultText,
            maxLines = 1,
        )
    }
}

@Composable
private fun AlbumErrorCard(
    message: String,
    onRetry: () -> Unit,
    onLock: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = VaultSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text("保险库数据未能加载", style = MaterialTheme.typography.titleMedium, color = VaultError)
            Spacer(Modifier.height(4.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, color = VaultMuted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("重试", color = VaultTeal, style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = onLock, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("锁定", color = VaultMuted, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun TransferCard(
    progress: TransferProgress,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onDeleteOriginals: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val (title, tint) = when {
        progress.active -> "正在导入" to VaultTeal
        progress.status == TransferOutcomeStatus.MOVED -> "移动完成" to VaultTeal
        progress.status == TransferOutcomeStatus.COMPLETED -> "已导入（原文件保留）" to VaultTeal
        progress.status == TransferOutcomeStatus.COMPLETED_WITH_WARNINGS -> "导入完成（有提示）" to Color(0xFFF6C177)
        progress.status == TransferOutcomeStatus.CANCELLED -> "导入已取消" to VaultMuted
        else -> "导入失败" to VaultError
    }
    Surface(shape = RoundedCornerShape(18.dp), color = VaultSurface, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = tint, modifier = Modifier.weight(1f))
                if (progress.active) {
                    TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("取消", color = VaultError, style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("关闭", color = VaultTeal, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (progress.active) {
                val fraction = when {
                    progress.totalFiles > 0 -> {
                        val currentPart = if (progress.currentBytesTotal > 0L) {
                            (progress.currentBytesDone.toDouble() / progress.currentBytesTotal.toDouble()).coerceIn(0.0, 1.0)
                        } else 0.0
                        ((progress.doneFiles + currentPart) / progress.totalFiles).coerceIn(0.0, 1.0)
                    }
                    progress.currentBytesTotal > 0L ->
                        (progress.currentBytesDone.toDouble() / progress.currentBytesTotal).coerceIn(0.0, 1.0)
                    else -> 0.0
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { fraction.toFloat() },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                    color = VaultTeal,
                    trackColor = VaultSurfaceHigh,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (progress.phase == TransferPhase.SCANNING) "正在读取所选文件…"
                    else {
                        val percent = (fraction * 100.0).roundToInt().coerceIn(0, 100)
                        "已处理 ${progress.doneFiles}/${progress.totalFiles} · $percent%" +
                            if (progress.failedFiles > 0) " · 失败 ${progress.failedFiles}" else ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultMuted,
                )
                if (progress.phase == TransferPhase.IMPORTING && progress.currentName.isNotBlank()) {
                    Text(
                        progress.currentName,
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultText.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(progress.message, style = MaterialTheme.typography.bodySmall, color = VaultMuted, lineHeight = 18.sp)
                if (progress.pendingConsentUris.isNotEmpty() && onDeleteOriginals != null) {
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "原文件仍在普通相册",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFF6C177),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDeleteOriginals, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("删除原文件", color = VaultError, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderAction(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) VaultSurface else VaultSurfaceHigh.copy(alpha = 0.55f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) VaultText else VaultMuted.copy(alpha = 0.6f),
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaGridCell(
    media: MediaEntity,
    selected: Boolean,
    thumbnailLoader: ThumbnailLoader,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(VaultSurface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        MediaThumbnail(thumbBlobId = media.thumbBlobId, type = media.type, loader = thumbnailLoader)
        if (selected) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(VaultTeal.copy(alpha = 0.18f))
                    .border(2.dp, VaultTeal, shape),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(VaultTeal),
                contentAlignment = Alignment.Center,
            ) {
                Text("✓", color = VaultOnTeal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xB30B1426))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = if (media.type == MediaType.VIDEO) "▶ 视频" else "图片",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (media.type == MediaType.VIDEO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xB30B1426))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(formatDuration(media.durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun MediaThumbnail(
    thumbBlobId: String?,
    type: String,
    loader: ThumbnailLoader,
) {
    val image by produceState<ImageBitmap?>(initialValue = thumbBlobId?.let { loader.peek(it) }, key1 = thumbBlobId) {
        value = thumbBlobId?.let { loader.load(it) }
    }
    val bitmap = image
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        if (type == MediaType.VIDEO) listOf(Color(0xFF1A3350), Color(0xFF0B1426))
                        else listOf(Color(0xFF23405C), Color(0xFF101C31)),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (type == MediaType.VIDEO) "▶" else "▧",
                style = MaterialTheme.typography.titleLarge,
                color = VaultMuted.copy(alpha = 0.75f),
            )
        }
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}

@Composable
private fun EmptyAlbum(
    filterKind: String?,
    onImport: () -> Unit,
) {
    val title = when (filterKind) {
        MediaType.IMAGE -> "还没有图片"
        MediaType.VIDEO -> "还没有视频"
        else -> "夜匣里还没有媒体"
    }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BrandMark(size = 64.dp)
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = VaultText)
        Spacer(Modifier.height(8.dp))
        Text(
            "从手机相册选择图片或视频导入夜匣；导入成功后会请你确认删除普通相册里的原文件。",
            style = MaterialTheme.typography.bodyMedium,
            color = VaultMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = onImport,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = VaultTeal, contentColor = VaultOnTeal),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Text("导入", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}
