package com.privatevault.player.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.privatevault.player.crypto.BlobType
import com.privatevault.player.storage.BlobStore
import com.privatevault.player.storage.MediaFilter
import com.privatevault.player.storage.MediaSort
import com.privatevault.player.storage.MediaSortField
import com.privatevault.player.storage.PerfTrace
import com.privatevault.player.storage.ThumbnailLoader
import com.privatevault.player.storage.VaultRepository
import com.privatevault.player.storage.VaultSessionManager
import com.privatevault.player.storage.db.FolderEntity
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType
import com.privatevault.player.storage.db.PlaybackProgressEntity
import com.privatevault.player.storage.db.TagEntity
import com.privatevault.player.transfer.ExportManager
import com.privatevault.player.transfer.ImportRequest
import com.privatevault.player.transfer.ImportSource
import com.privatevault.player.transfer.TransferManager
import com.privatevault.player.transfer.TransferOutcomeStatus
import com.privatevault.player.transfer.TransferProgress
import com.privatevault.player.transfer.TransferService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class PagedMedia(
    val items: List<MediaEntity> = emptyList(),
    val hasMore: Boolean = false,
    val loaded: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AlbumViewModel @Inject constructor(
    private val repository: VaultRepository,
    private val transferManager: TransferManager,
    @ApplicationContext private val appContext: Context,
    val thumbnails: ThumbnailLoader,
    private val sessionManager: VaultSessionManager,
    val blobStore: BlobStore,
    private val exportManager: ExportManager,
) : ViewModel() {

    private val _selectionMode = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = _selectionMode.asStateFlow()
    private var pendingExport: MediaEntity? = null
    /** 导出并核验通过、已从夜匣移除的媒体 id，供查看器/播放器即时刷新列表。 */
    private val _exportedIds = MutableStateFlow<String?>(null)
    val exportedIds: StateFlow<String?> = _exportedIds.asStateFlow()

    fun consumeExportedId() {
        _exportedIds.value = null
    }

    /** 多选导出时等待用户选定目标文件夹的媒体列表。 */
    private var pendingExportSelection: List<MediaEntity> = emptyList()
    private val firstPageTraceLogged = AtomicBoolean(false)
    private val albumInitStartedAt = System.nanoTime()

    private val _filter = MutableStateFlow(MediaFilter())
    val filter: StateFlow<MediaFilter> = _filter.asStateFlow()

    private val _sort = MutableStateFlow(MediaSort())
    val sort: StateFlow<MediaSort> = _sort.asStateFlow()

    private val _limit = MutableStateFlow(PAGE_SIZE)

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _uiError = MutableStateFlow<String?>(null)
    val uiError: StateFlow<String?> = _uiError.asStateFlow()

    private val reloadToken = MutableStateFlow(0)

    private val _confirmDeleteTarget = MutableStateFlow<PickerTarget?>(null)
    val confirmDeleteTarget: StateFlow<PickerTarget?> = _confirmDeleteTarget.asStateFlow()

    private val _pendingDeleteSource = MutableStateFlow<ImportSource?>(null)
    val pendingDeleteSource: StateFlow<ImportSource?> = _pendingDeleteSource.asStateFlow()

    private var deleteModePending = false
    private var pendingPermissionAction: PendingPickerAction? = null
    private var pickerActionsProvider: ImportPickerActions? = null
    private var pickerStarter: ImportPickerActions? = null

    /** 本次选择器返回的 Uri（用于导入后请求系统授权删除原文件）。 */
    private var lastPickedUris: List<Uri> = emptyList()

    /** 是否已挂上“导入结束后发起系统删除授权”的一次性等待。 */
    private var deletionWatchArmed = false

    /** 导入结束且需要系统授权删除原件时发出（MainActivity 收集后弹系统删除确认）。 */
    private val _deletionRequest = MutableStateFlow<List<Uri>?>(null)
    val deletionRequest: StateFlow<List<Uri>?> = _deletionRequest.asStateFlow()

    fun consumeDeletionRequest() {
        _deletionRequest.value = null
    }

    private fun armDeletionWatch() {
        if (deletionWatchArmed) return
        deletionWatchArmed = true
        viewModelScope.launch {
            try {
                val settled = transferManager.progress.filterNotNull().first { current ->
                    !current.active && current.status != null &&
                        current.status != TransferOutcomeStatus.FAILED &&
                        current.status != TransferOutcomeStatus.CANCELLED
                }
                if (settled.status != TransferOutcomeStatus.FAILED && lastPickedUris.isNotEmpty()) {
                    _deletionRequest.value = lastPickedUris.distinct()
                }
            } finally {
                deletionWatchArmed = false
            }
        }
    }

    fun lastPickedUrisForDeletion(): List<Uri> = lastPickedUris

    val transferProgress: StateFlow<TransferProgress?> = transferManager.progress

    private val sharing = SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0)

    val folders: StateFlow<List<FolderEntity>> = reloadToken
        .flatMapLatest {
            repository.observeFolders().catch { error ->
                reportError(error)
                emit(emptyList())
            }
        }
        .stateIn(viewModelScope, sharing, emptyList())

    val tags: StateFlow<List<TagEntity>> = reloadToken
        .flatMapLatest {
            repository.observeTags().catch { error ->
                reportError(error)
                emit(emptyList())
            }
        }
        .stateIn(viewModelScope, sharing, emptyList())

    private val pageFlow: Flow<PagedMedia> = combine(_filter, _sort, _limit, reloadToken) { filter, sort, limit, _ ->
        Triple(filter, sort, limit)
    }.flatMapLatest { (filter, sort, limit) ->
        repository.observeMediaPage(filter, sort, limit + 1)
            .map { rows ->
                if (firstPageTraceLogged.compareAndSet(false, true)) {
                    PerfTrace.log(
                        appContext,
                        "album_first_page",
                        "since_album_init_ms=${PerfTrace.ms(albumInitStartedAt, System.nanoTime())} items=${rows.size}",
                    )
                }
                val hasMore = rows.size > limit
                PagedMedia(items = rows.take(limit), hasMore = hasMore, loaded = true)
            }
            .catch { error ->
                reportError(error)
                emit(PagedMedia(loaded = true))
            }
    }

    val page: StateFlow<PagedMedia> = pageFlow.stateIn(
        scope = viewModelScope,
        started = sharing,
        initialValue = PagedMedia(),
    )

    init {
        viewModelScope.launch {
            runCatching { repository.getSetting(KEY_SORT) }
                .onSuccess { stored -> stored?.let { _sort.value = MediaSort.decode(it) } }
                .onFailure { reportError(it) }
        }
        viewModelScope.launch {
            sessionManager.state.collect { snapshot ->
                if (!snapshot.uiUnlocked && snapshot.activeLeases == 0) clearSensitiveState()
            }
        }
    }

    private fun reportError(error: Throwable) {
        _uiError.value = AlbumError.message(error)
    }

    fun retryLoad() {
        _uiError.value = null
        _message.value = null
        reloadToken.update { it + 1 }
    }

    private fun clearSensitiveState() {
        _filter.value = MediaFilter()
        _limit.value = PAGE_SIZE
        _selectedIds.value = emptySet()
        _message.value = null
        _uiError.value = null
        _confirmDeleteTarget.value = null
        _pendingDeleteSource.value = null
        deleteModePending = false
        pendingPermissionAction = null
        _selectionMode.value = false
        pendingExport = null
        pendingExportSelection = emptyList()
    }

    // ------------------------------------------------------------ 过滤、搜索与排序

    fun setKind(kind: String?) {
        if (_filter.value.kind == kind) return
        updateFilter(_filter.value.copy(kind = kind))
    }

    fun setSearch(text: String) {
        if (_filter.value.search == text) return
        updateFilter(_filter.value.copy(search = text))
    }

    fun setFolder(folderId: String?) {
        updateFilter(_filter.value.copy(folderId = if (_filter.value.folderId == folderId) null else folderId))
    }

    fun setTag(tagId: String?) {
        updateFilter(_filter.value.copy(tagId = if (_filter.value.tagId == tagId) null else tagId))
    }

    fun toggleFavoritesOnly() {
        updateFilter(_filter.value.copy(favoritesOnly = !_filter.value.favoritesOnly))
    }

    fun clearFilters() {
        updateFilter(_filter.value.copy(folderId = null, tagId = null, favoritesOnly = false))
    }

    private fun updateFilter(newFilter: MediaFilter) {
        _filter.value = newFilter
        _limit.value = PAGE_SIZE
        _selectedIds.value = emptySet()
        _selectionMode.value = false
    }

    fun setSort(field: MediaSortField, descending: Boolean) {
        val next = MediaSort(field, descending)
        _sort.value = next
        _selectedIds.value = emptySet()
        _selectionMode.value = false
        viewModelScope.launch {
            runCatching { repository.putSetting(KEY_SORT, next.encode()) }
        }
    }

    fun loadMore() {
        if (page.value.hasMore) {
            _limit.update { it + PAGE_SIZE }
        }
    }

    // ------------------------------------------------------------ 选择与批量操作

    fun enterSelectionMode() {
        _selectionMode.value = true
    }

    fun toggleSelection(id: String) {
        if (!_selectionMode.value) return
        _selectedIds.update { current -> if (id in current) current - id else current + id }
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
        _selectionMode.value = false
    }

    fun selectAllVisible() {
        val visible = page.value.items.map { it.id }
        if (visible.isEmpty()) return
        _selectedIds.update { it + visible }
    }

    fun setFavoriteForSelection(favorite: Boolean) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.setFavorite(ids, favorite) }
                .onSuccess {
                    _selectedIds.value = emptySet()
                    _selectionMode.value = false
                    _message.value = if (favorite) "已收藏 ${ids.size} 项" else "已取消收藏 ${ids.size} 项"
                }
                .onFailure { _message.value = "设置收藏失败，请重试" }
        }
    }

    /** 多选导出：把当前选中项交给 Activity 选择保存文件夹。 */
    fun startExportSelection() {
        val ids = _selectedIds.value
        if (ids.isEmpty()) {
            _message.value = "请先选择要导出的媒体"
            return
        }
        val items = page.value.items.filter { it.id in ids }
        if (items.isEmpty()) {
            _message.value = "没有可导出的媒体"
            return
        }
        val actions = pickerActionsProvider
        if (actions == null) {
            _message.value = "无法打开系统保存位置选择器"
            return
        }
        actions.exportSelection(items)
    }

    fun prepareExportSelection(items: List<MediaEntity>) {
        pendingExportSelection = items
    }

    fun cancelExportSelection() {
        pendingExportSelection = emptyList()
    }

    /**
     * 目标文件夹返回后逐个导出：写入 + SHA-256 核验通过才从夜匣移除该文件；
     * 失败的保留在夜匣。全部成功才提示“已导出并从夜匣移除”。
     */
    fun completeExportSelection(treeUri: Uri) {
        val items = pendingExportSelection
        pendingExportSelection = emptyList()
        if (items.isEmpty()) return
        viewModelScope.launch {
            var exported = 0
            var failed = 0
            for ((index, media) in items.withIndex()) {
                _message.value = "正在导出 ${index + 1}/${items.size}：${media.displayName}"
                val result = exportManager.exportToTree(media, treeUri)
                if (result.isSuccess) {
                    val removed = runCatching { repository.deleteMediaPermanently(media) }.getOrDefault(false)
                    if (removed) exported += 1 else failed += 1
                } else {
                    failed += 1
                }
            }
            _selectedIds.value = emptySet()
            _selectionMode.value = false
            _message.value = when {
                failed == 0 -> "已导出 $exported 个文件，并从夜匣移除"
                exported > 0 -> "已导出 $exported 个并从夜匣移除；$failed 个失败，仍保留在夜匣"
                else -> "导出失败，夜匣内文件保持不变"
            }
        }
    }

    /** 批量真正删除：移除加密文件 + 数据库记录。 */
    fun deleteSelection() {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val all = viewerItems(MediaType.IMAGE) + viewerItems(MediaType.VIDEO)
            var ok = 0
            for (id in ids) {
                val media = all.firstOrNull { it.id == id } ?: continue
                if (runCatching { repository.deleteMediaPermanently(media) }.getOrDefault(false)) ok += 1
            }
            _selectedIds.value = emptySet()
            _selectionMode.value = false
            _message.value = if (ok == ids.size) "已删除 ${ids.size} 项" else "已删除 $ok 项，部分失败"
        }
    }

    fun moveSelectionToFolder(folderId: String?) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.moveToFolder(ids, folderId) }
                .onSuccess {
                    _selectedIds.value = emptySet()
                    _selectionMode.value = false
                    _message.value = "已移动 ${ids.size} 项"
                }
                .onFailure { _message.value = "移动失败，请重试" }
        }
    }

    suspend fun loadCommonTagIdsForSelection(): List<String> {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return emptyList()
        return runCatching { repository.commonTagIds(ids) }.getOrDefault(emptyList())
    }

    fun applyTagsToSelection(tagIds: List<String>) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.replaceTags(ids, tagIds) }
                .onSuccess {
                    _selectedIds.value = emptySet()
                    _selectionMode.value = false
                    _message.value = "已更新 ${ids.size} 项的标签"
                }
                .onFailure { _message.value = "更新标签失败，请重试" }
        }
    }

    fun createFolder(rawName: String) {
        viewModelScope.launch {
            val created = runCatching { repository.createFolder(rawName) }.getOrNull()
            _message.value = if (created != null) {
                "已创建文件夹「${created.name}」"
            } else {
                "文件夹名称需为 1–30 个字符"
            }
        }
    }

    fun createTag(rawName: String) {
        viewModelScope.launch {
            val created = runCatching { repository.createTag(rawName) }.getOrNull()
            _message.value = if (created != null) {
                "已创建标签 #${created.name}"
            } else {
                "标签名称需为 1–24 个字符"
            }
        }
    }

    // ------------------------------------------------------------ 选择器与删除确认状态

    fun requestDeleteImport(target: PickerTarget) {
        _confirmDeleteTarget.value = target
    }

    fun dismissDeleteConfirm() {
        _confirmDeleteTarget.value = null
    }

    /** 第一次确认对话框点“继续选择”时消费目标；随后 Activity 启动系统选择器。 */
    fun consumeDeleteConfirmTarget(): PickerTarget? {
        val target = _confirmDeleteTarget.value
        _confirmDeleteTarget.value = null
        return target
    }

    fun preparePicker(deleteOriginals: Boolean) {
        deleteModePending = deleteOriginals
        _pendingDeleteSource.value = null
    }

    fun onPickerLaunchFailed() {
        deleteModePending = false
        _pendingDeleteSource.value = null
        _message.value = "无法启动系统文件选择器，请重试"
    }

    /** 记录本次选择器回传的 Uri，用于导入完成后（需系统授权时）发起删除原文件。 */

    fun setPendingPermissionAction(target: PickerTarget, deleteOriginals: Boolean) {
        pendingPermissionAction = PendingPickerAction(target, deleteOriginals)
    }

    fun takePendingPermissionAction(): PendingPickerAction? {
        val action = pendingPermissionAction
        pendingPermissionAction = null
        return action
    }

    fun onDocumentsPicked(uris: List<Uri>) {
        if (uris.isEmpty()) {
            cancelPickedSource()
            return
        }
        lastPickedUris = uris
        handlePickedSource(ImportSource.Documents(uris))
    }

    fun onTreePicked(uri: Uri?) {
        if (uri == null) {
            cancelPickedSource()
            return
        }
        lastPickedUris = emptyList()
        handlePickedSource(ImportSource.Tree(uri))
    }

    private fun cancelPickedSource() {
        deleteModePending = false
        _pendingDeleteSource.value = null
    }

    /** 选择器超时/异常被丢弃时清理，不启动导入。 */
    fun discardPendingPicker() {
        _confirmDeleteTarget.value = null
        _pendingDeleteSource.value = null
        deleteModePending = false
        pendingPermissionAction = null
        pendingExport = null
    }

    private fun handlePickedSource(source: ImportSource) {
        // 移动模式：选完文件直接导入，加密核验后由系统删除确认弹窗完成最后授权；
        // 复制模式：选完直接导入，保留原件。
        val deleteOriginals = deleteModePending
        deleteModePending = false
        startImport(source, deleteOriginals = deleteOriginals)
    }

    /** 由界面/ViewModel 发起系统选择器：交给 Activity 的受控选择器流程。 */
    fun startPicker(kind: PickerKind, deleteOriginals: Boolean) {
        val actions = pickerStarter ?: pickerActionsProvider
        if (actions != null) {
            when (kind) {
                PickerKind.DOCUMENTS -> actions.pickDocuments(deleteOriginals)
                PickerKind.TREE -> actions.pickTree(deleteOriginals)
            }
            return
        }
        when (kind) {
            PickerKind.DOCUMENTS -> setPendingPermissionAction(PickerTarget.DOCUMENTS, deleteOriginals)
            PickerKind.TREE -> setPendingPermissionAction(PickerTarget.TREE, deleteOriginals)
        }
        _message.value = "无法启动系统文件选择器，请重试"
    }

    /** 让 Android 11+ 系统弹窗确认删除导入时未能自动删除的原件。 */
    fun requestOriginalsDeletion() {
        val fromTransfer = transferManager.progress.value?.pendingConsentUris.orEmpty()
        val uris = (fromTransfer.ifEmpty { lastPickedUris }).distinct()
        if (uris.isEmpty()) {
            _message.value = "没有待删除的原文件"
            return
        }
        val handled = pickerActionsProvider?.requestDeleteOriginals(uris) ?: false
        _message.value = if (handled) {
            "请在系统弹窗中确认删除原文件"
        } else {
            "已导入，但原文件仍保留在普通相册（系统未提供删除授权）"
        }
    }

    /** MainActivity 注册：把“打开系统选择器 / 系统删除授权”交给 ActivityResult 流程。 */
    fun attachPickerActions(actions: ImportPickerActions) {
        pickerActionsProvider = actions
    }

    /** 第二次确认（选择器返回后）点“确认删除并导入”。 */
    fun confirmDeleteImport() {
        val source = _pendingDeleteSource.value ?: return
        _pendingDeleteSource.value = null
        deleteModePending = false
        startImport(source, deleteOriginals = true)
    }

    fun dismissDeleteImport() {
        _pendingDeleteSource.value = null
        deleteModePending = false
    }

    // ------------------------------------------------------------ 查看器 / 导出 / 播放进度

    suspend fun viewerItems(type: String): List<MediaEntity> =
        runCatching { repository.listByType(type) }.getOrElse {
            reportError(it)
            emptyList()
        }

    /** 解密并解码图片用于全屏查看；按最大边降采样，明文字节在解码后立即清零。 */
    suspend fun loadImageBitmap(blobId: String, maxEdge: Int = 2560): ImageBitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = blobStore.readAll(BlobType.MEDIA, blobId)
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val width = bounds.outWidth
                    val height = bounds.outHeight
                    if (width <= 0 || height <= 0) return@runCatching null
                    var sample = 1
                    while (maxOf(width / sample, height / sample) > maxEdge) sample *= 2
                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                } finally {
                    bytes.fill(0)
                }
            }.onFailure { PerfTrace.log(appContext, "image.decode_failed", it.javaClass.simpleName) }
                .getOrNull()
        }

    /** 真正删除：移除加密文件与数据库记录（不是软删除），失败返回 false。 */
    suspend fun deleteMedia(mediaId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val media = viewerItems(MediaType.IMAGE).plus(viewerItems(MediaType.VIDEO))
                .firstOrNull { it.id == mediaId } ?: return@runCatching false
            repository.deleteMediaPermanently(media)
        }.getOrDefault(false)
    }

    /** 重命名：只改显示名，不动加密内容与 blobId 关联。 */
    suspend fun renameMedia(mediaId: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { repository.renameMedia(mediaId, newName) }.getOrDefault(false)
    }

    fun prepareExport(media: MediaEntity) {
        pendingExport = media
    }

    fun cancelExport() {
        pendingExport = null
    }

    /** 系统弹窗确认删除 MediaStore 原件的回调：resultOk=false 时保持“原文件仍在普通相册”。 */
    fun onOriginalsDeletionResult(resultOk: Boolean) {
        if (resultOk) {
            viewModelScope.launch {
                runCatching {
                    val progress = transferManager.progress.value
                    if (progress != null) {
                        transferManager.update {
                            it.copy(
                                status = TransferOutcomeStatus.MOVED,
                                originalsDeleted = it.totalFiles.coerceAtLeast(it.originalsDeleted),
                                pendingConsentUris = emptyList(),
                                message = "移动完成：原文件已从普通相册删除",
                            )
                        }
                    }
                }
            }
            _message.value = "原文件已从普通相册删除，移动完成"
        } else {
            _message.value = "已导入，但原文件仍保留在普通相册（未授权删除）"
        }
    }

    /**
     * 导出完成（移动语义）：目标文件写入并校验一致后，才删除夜匣内副本；
     * 校验失败或用户取消时夜匣内文件保持不动。
     */
    fun completeExport(uri: Uri) {
        val media = pendingExport ?: return
        pendingExport = null
        viewModelScope.launch {
            _message.value = "正在导出「${media.displayName}」…"
            val result = exportManager.export(media, uri)
            if (result.isSuccess) {
                val removed = runCatching { repository.deleteMediaPermanently(media) }.getOrDefault(false)
                _message.value = if (removed) {
                    "已导出到所选位置，并从夜匣移除「${media.displayName}」"
                } else {
                    "已导出，但夜匣内副本删除失败，请重试"
                }
                if (removed) _exportedIds.value = media.id
            } else {
                _message.value = "导出失败，夜匣内文件保持不变"
            }
        }
    }

    /** 用户明确拒绝/菜单取消时释放待导出项，不做任何删除。 */
    fun discardExport() {
        pendingExport = null
    }

    suspend fun loadPlaybackPosition(mediaId: String): Long {
        val progress = runCatching { repository.getPlaybackProgress(mediaId) }.getOrNull() ?: return 0L
        val position = progress.positionMs.coerceAtLeast(0L)
        val duration = progress.durationMs
        // A saved position in the last seconds is effectively "finished"; starting there would
        // immediately end/auto-advance instead of replaying from the beginning.
        if (position > 0L && duration > 0L && position >= duration - END_OF_MEDIA_GUARD_MS) {
            return 0L
        }
        return position
    }

    fun savePlaybackPosition(mediaId: String, positionMs: Long, durationMs: Long) {
        if (mediaId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.savePlaybackProgress(
                    PlaybackProgressEntity(
                        mediaId = mediaId,
                        positionMs = positionMs.coerceAtLeast(0L),
                        durationMs = durationMs.coerceAtLeast(0L),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    // ------------------------------------------------------------ 导入

    fun startImport(source: ImportSource, deleteOriginals: Boolean) {
        if (transferManager.progress.value?.active == true) {
            _message.value = "已有导入任务正在进行，请等待完成或取消"
            return
        }
        val request = ImportRequest(source = source, deleteOriginals = deleteOriginals)
        if (!transferManager.submit(request)) {
            _message.value = "已有导入任务正在进行，请等待完成或取消"
            return
        }
        if (deleteOriginals) armDeletionWatch()
        _selectedIds.value = emptySet()
        _selectionMode.value = false
        try {
            val intent = Intent(appContext, TransferService::class.java)
                .setAction(TransferService.ACTION_START)
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: Throwable) {
            transferManager.abortPending("无法启动导入服务，请重试")
        }
    }

    fun cancelImport() {
        transferManager.requestCancel()
    }

    fun dismissTransferResult() {
        transferManager.clearFinished()
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun showMessage(message: String) {
        _message.value = message
    }

    val isTransferActive: Boolean
        get() = transferManager.progress.value?.active == true

    companion object {
        const val PAGE_SIZE = 60
        private const val KEY_SORT = "album_sort_v1"
        private const val END_OF_MEDIA_GUARD_MS = 5_000L

        fun isSuccessfulOutcome(status: TransferOutcomeStatus?): Boolean =
            status == TransferOutcomeStatus.COMPLETED ||
                status == TransferOutcomeStatus.MOVED ||
                status == TransferOutcomeStatus.COMPLETED_WITH_WARNINGS
    }
}
