package com.privatevault.player.transfer

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ImportSource {
    data class Documents(val uris: List<Uri>) : ImportSource
    data class Tree(val uri: Uri) : ImportSource
}

data class ImportRequest(
    val id: String = UUID.randomUUID().toString(),
    val source: ImportSource,
    val deleteOriginals: Boolean,
)

enum class TransferPhase {
    SCANNING,
    IMPORTING,
    FINISHED,
}

enum class TransferOutcomeStatus {
    /** 只复制：原作保留，导入完成。 */
    COMPLETED,
    /** 移动完成：全部选中原件已被删除。 */
    MOVED,
    COMPLETED_WITH_WARNINGS,
    CANCELLED,
    FAILED,
}

data class TransferProgress(
    val id: String,
    val active: Boolean,
    val phase: TransferPhase,
    val status: TransferOutcomeStatus? = null,
    val totalFiles: Int = 0,
    val doneFiles: Int = 0,
    val failedFiles: Int = 0,
    val importedSubtitles: Int = 0,
    val skippedSubtitles: Int = 0,
    val deleteFailed: Int = 0,
    /** 选中且入库成功后成功从普通相册删除的数量；只有它等于 totalFiles 才算“移动完成”。 */
    val originalsDeleted: Int = 0,
    val currentName: String = "",
    val currentBytesDone: Long = 0L,
    val currentBytesTotal: Long = 0L,
    val message: String = "",
    /** 需要在系统弹窗中确认删除的原文件（Android 11+ MediaStore 媒体）。 */
    val pendingConsentUris: List<Uri> = emptyList(),
)

/** 选中文件数量与已确认删除数量的一致判定：只有全部删除才算“移动完成”。 */
object MoveOutcome {
    fun isMoveComplete(totalFiles: Int, originalsDeleted: Int): Boolean =
        totalFiles > 0 && originalsDeleted >= totalFiles
}

/**
 * 前台导入服务与界面之间的进程内协调器。只保存当前/最近一次导入的进度与一个待处理请求；
 * 不保存密钥、不保存文件内容。应用进程被杀时请求随进程消失（阶段 2 不做断点续跑）。
 */
@Singleton
class TransferManager @Inject constructor() {
    private val _progress = MutableStateFlow<TransferProgress?>(null)
    val progress: StateFlow<TransferProgress?> = _progress.asStateFlow()

    private var pendingRequest: ImportRequest? = null
    private val cancelRequested = AtomicBoolean(false)

    @Synchronized
    fun submit(request: ImportRequest): Boolean {
        if (_progress.value?.active == true) return false
        pendingRequest = request
        cancelRequested.set(false)
        _progress.value = TransferProgress(
            id = request.id,
            active = true,
            phase = TransferPhase.SCANNING,
            message = "正在读取所选文件…",
        )
        return true
    }

    @Synchronized
    fun takePending(): ImportRequest? {
        val request = pendingRequest
        pendingRequest = null
        return request
    }

    fun isCancelRequested(): Boolean = cancelRequested.get()

    fun requestCancel() {
        if (_progress.value?.active != true) return
        cancelRequested.set(true)
        update { it.copy(message = "正在取消…") }
    }

    /** 服务启动失败时调用：清掉尚未被拿走的请求并标记失败。 */
    @Synchronized
    fun abortPending(message: String) {
        pendingRequest = null
        cancelRequested.set(false)
        update {
            it.copy(
                active = false,
                phase = TransferPhase.FINISHED,
                status = TransferOutcomeStatus.FAILED,
                message = message,
                currentName = "",
                currentBytesDone = 0L,
                currentBytesTotal = 0L,
            )
        }
    }

    fun clearFinished() {
        if (_progress.value?.active == true) return
        _progress.value = null
    }

    fun update(transform: (TransferProgress) -> TransferProgress) {
        _progress.update { current -> if (current == null) null else transform(current) }
    }

    fun finish(transform: (TransferProgress) -> TransferProgress) {
        _progress.update { current ->
            if (current == null) null else transform(current).copy(
                active = false,
                phase = TransferPhase.FINISHED,
                currentName = "",
                currentBytesDone = 0L,
                currentBytesTotal = 0L,
            )
        }
    }
}
