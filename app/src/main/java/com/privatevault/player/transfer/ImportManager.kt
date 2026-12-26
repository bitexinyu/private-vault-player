package com.privatevault.player.transfer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.privatevault.player.crypto.BlobHeader
import com.privatevault.player.crypto.BlobType
import com.privatevault.player.storage.BlobCancelledException
import com.privatevault.player.storage.BlobStore
import com.privatevault.player.storage.ThumbnailGenerator
import com.privatevault.player.storage.VaultDatabaseHolder
import com.privatevault.player.storage.VaultLockedException
import com.privatevault.player.storage.VaultRepository
import com.privatevault.player.storage.db.MediaEntity
import com.privatevault.player.storage.db.MediaType
import com.privatevault.player.storage.db.SubtitleEntity
import com.privatevault.player.storage.db.TransferEntity
import com.privatevault.player.storage.db.TransferStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

class ImportCancelledException : IOException("导入已取消")

private class ImportUserException(message: String) : Exception(message)

private enum class ItemKind { IMAGE, VIDEO, SUBTITLE, UNSUPPORTED }

private data class SourceFile(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeHint: Long?,
    val kind: ItemKind,
    /** 同目录配对键：Tree 为相对根目录的路径；Documents 为解析出的目录；null 表示未知。 */
    val dirKey: String?,
)

private data class MediaWork(
    val source: SourceFile,
    val subtitles: MutableList<SourceFile> = mutableListOf(),
)

private data class ResolvedBatch(
    val mediaWorks: List<MediaWork>,
    val skippedSubtitles: Int,
    val folderName: String?,
)

private data class ImportedMediaResult(
    val importedSubtitles: Int,
    val failedSubtitles: Int,
    val importedSubtitleSources: List<SourceFile>,
)

/**
 * SAF 导入执行器（阶段 2 精简版：不做断点续跑）：
 * 1. 解析多选 Uri 或文件夹树，按扩展名/MIME 分类图片、视频与 SRT 字幕；
 * 2. SRT 按“同目录同主文件名”配对到视频/图片，未配对字幕计入跳过数；
 * 3. 每个媒体：读取来源大小 → 流式加密为 MEDIA Blob → 生成加密缩略图与元数据 → 写 Room；
 * 4. 每个字幕：转 UTF-8 → 加密为 SUBTITLE Blob → 写 subtitles 表；
 * 5. 若用户二次确认了“导入后删除原文件”，仅在该媒体成功入库后尝试删除来源，并统计失败数。
 */
@Singleton
class ImportManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val blobStore: BlobStore,
    private val databaseHolder: VaultDatabaseHolder,
    private val repository: VaultRepository,
    private val thumbnailGenerator: ThumbnailGenerator,
    private val transferManager: TransferManager,
) {
    private val resolver: ContentResolver get() = context.contentResolver

    suspend fun run(request: ImportRequest) {
        var task: TransferEntity? = null
        var done = 0
        var failed = 0
        var importedSubtitles = 0
        var skippedSubtitles = 0
        var deleteFailed = 0
        var originalsDeleted = 0
        var total = 0
        val pendingConsent = ArrayList<Uri>()

        try {
            databaseHolder.database()
            runCatching { repository.markStaleTransfersInterrupted() }
            task = TransferEntity(
                id = UUID.randomUUID().toString(),
                kind = "IMPORT",
                status = TransferStatus.RUNNING,
                totalFiles = 0,
                doneFiles = 0,
                failedFiles = 0,
                importedSubtitles = 0,
                skippedSubtitles = 0,
                deleteFailed = 0,
                errorMessage = null,
                createdAt = System.currentTimeMillis(),
                finishedAt = null,
            )
            repository.createTransferTask(task)

            val resolved = resolveSources(request)
            skippedSubtitles = resolved.skippedSubtitles
            total = resolved.mediaWorks.size
            if (total == 0) {
                throw ImportUserException(
                    if (skippedSubtitles > 0) "没有找到可导入的图片或视频（有 $skippedSubtitles 个字幕未找到同名媒体）"
                    else "没有找到可导入的图片、视频或 SRT 字幕",
                )
            }
            val folderId = resolved.folderName?.let { name -> repository.createFolder(name)?.id }

            task = task!!.copy(
                totalFiles = total,
                skippedSubtitles = skippedSubtitles,
            )
            repository.updateTransferTask(task!!)
            updateProgress {
                it.copy(
                    phase = TransferPhase.IMPORTING,
                    totalFiles = total,
                    skippedSubtitles = skippedSubtitles,
                    message = "正在加密并导入…",
                )
            }

            for (work in resolved.mediaWorks) {
                if (transferManager.isCancelRequested()) throw ImportCancelledException()
                updateProgress {
                    it.copy(
                        currentName = work.source.displayName,
                        currentBytesDone = 0L,
                        currentBytesTotal = work.source.sizeHint ?: 0L,
                    )
                }

                val imported: ImportedMediaResult = try {
                    importOne(work, folderId)
                } catch (e: ImportCancelledException) {
                    throw e
                } catch (e: VaultLockedException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    com.privatevault.player.storage.Diag.warn("import.file_failed", t)
                    failed += 1
                    skippedSubtitles += work.subtitles.size
                    updateProgress {
                        it.copy(
                            failedFiles = failed,
                            skippedSubtitles = skippedSubtitles,
                        )
                    }
                    task = task!!.copy(
                        doneFiles = done,
                        failedFiles = failed,
                        importedSubtitles = importedSubtitles,
                        skippedSubtitles = skippedSubtitles,
                        deleteFailed = deleteFailed,
                    )
                    repository.updateTransferTask(task!!)
                    continue
                }

                done += 1
                importedSubtitles += imported.importedSubtitles
                skippedSubtitles += imported.failedSubtitles

                // 取消优先：取消后绝不继续执行来源删除。
                if (transferManager.isCancelRequested()) throw ImportCancelledException()
                if (OriginalDeletionPolicy.canDeleteSource(request.deleteOriginals, transferManager.isCancelRequested())) {
                    when (val result = deleteSource(work.source)) {
                        OriginalDeleteResult.DELETED -> originalsDeleted += 1
                        OriginalDeleteResult.NEEDS_USER_CONSENT -> pendingConsent.add(work.source.uri)
                        OriginalDeleteResult.FAILED -> deleteFailed += 1
                    }
                    for (subtitleSource in imported.importedSubtitleSources) {
                        if (!OriginalDeletionPolicy.canDeleteSource(true, transferManager.isCancelRequested())) {
                            throw ImportCancelledException()
                        }
                        when (deleteSource(subtitleSource)) {
                            OriginalDeleteResult.DELETED -> Unit
                            OriginalDeleteResult.NEEDS_USER_CONSENT -> pendingConsent.add(subtitleSource.uri)
                            OriginalDeleteResult.FAILED -> deleteFailed += 1
                        }
                    }
                }
                com.privatevault.player.storage.Diag.log(
                    "import.delete_originals",
                    "deleted=$originalsDeleted consent=${pendingConsent.size} failed=$deleteFailed",
                )

                task = task!!.copy(
                    doneFiles = done,
                    failedFiles = failed,
                    importedSubtitles = importedSubtitles,
                    skippedSubtitles = skippedSubtitles,
                    deleteFailed = deleteFailed,
                )
                repository.updateTransferTask(task!!)
                updateProgress {
                    it.copy(
                        doneFiles = done,
                        failedFiles = failed,
                        importedSubtitles = importedSubtitles,
                        skippedSubtitles = skippedSubtitles,
                        deleteFailed = deleteFailed,
                        originalsDeleted = originalsDeleted,
                    )
                }
            }

            val finishedAt = System.currentTimeMillis()
            val allGood = done > 0 && failed == 0 && skippedSubtitles == 0 && deleteFailed == 0
            val moveComplete = request.deleteOriginals &&
                MoveOutcome.isMoveComplete(total, originalsDeleted) &&
                deleteFailed == 0
            val outcome = when {
                done == 0 -> TransferOutcomeStatus.FAILED
                moveComplete -> TransferOutcomeStatus.MOVED
                allGood -> TransferOutcomeStatus.COMPLETED
                else -> TransferOutcomeStatus.COMPLETED_WITH_WARNINGS
            }
            val finalStatus = if (done == 0) TransferStatus.FAILED else TransferStatus.COMPLETED
            val finalMessage = buildSummary(
                done = done,
                failed = failed,
                total = total,
                importedSubtitles = importedSubtitles,
                skippedSubtitles = skippedSubtitles,
                deleteFailed = deleteFailed,
                originalsDeleted = originalsDeleted,
                deleteRequested = request.deleteOriginals,
                pendingConsent = pendingConsent.size,
            )
            task = task!!.copy(
                status = finalStatus,
                doneFiles = done,
                failedFiles = failed,
                importedSubtitles = importedSubtitles,
                skippedSubtitles = skippedSubtitles,
                deleteFailed = deleteFailed,
                finishedAt = finishedAt,
                errorMessage = if (outcome == TransferOutcomeStatus.FAILED) finalMessage else null,
            )
            repository.updateTransferTask(task!!)
            transferManager.finish {
                it.copy(
                    status = outcome,
                    totalFiles = total,
                    doneFiles = done,
                    failedFiles = failed,
                    importedSubtitles = importedSubtitles,
                    skippedSubtitles = skippedSubtitles,
                    deleteFailed = deleteFailed,
                    originalsDeleted = originalsDeleted,
                    pendingConsentUris = pendingConsent.toList(),
                    message = finalMessage,
                )
            }
        } catch (_: ImportCancelledException) {
            val finishedAt = System.currentTimeMillis()
            task?.let { current ->
                runCatching {
                    repository.updateTransferTask(
                        current.copy(
                            status = TransferStatus.CANCELLED,
                            doneFiles = done,
                            failedFiles = failed,
                            importedSubtitles = importedSubtitles,
                            skippedSubtitles = skippedSubtitles,
                            deleteFailed = deleteFailed,
                            finishedAt = finishedAt,
                            errorMessage = "cancelled",
                        ),
                    )
                }
            }
            transferManager.finish {
                it.copy(
                    status = TransferOutcomeStatus.CANCELLED,
                    totalFiles = total,
                    doneFiles = done,
                    failedFiles = failed,
                    importedSubtitles = importedSubtitles,
                    skippedSubtitles = skippedSubtitles,
                    deleteFailed = deleteFailed,
                    message = "已取消导入，已完成的文件保留在相册中",
                )
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val finishedAt = System.currentTimeMillis()
                task?.let { current ->
                    runCatching {
                        repository.updateTransferTask(
                            current.copy(
                                status = TransferStatus.INTERRUPTED,
                                doneFiles = done,
                                failedFiles = failed,
                                importedSubtitles = importedSubtitles,
                                skippedSubtitles = skippedSubtitles,
                                deleteFailed = deleteFailed,
                                finishedAt = finishedAt,
                                errorMessage = "interrupted",
                            ),
                        )
                    }
                }
                transferManager.finish {
                    it.copy(
                        status = TransferOutcomeStatus.CANCELLED,
                        totalFiles = total,
                        doneFiles = done,
                        failedFiles = failed,
                        importedSubtitles = importedSubtitles,
                        skippedSubtitles = skippedSubtitles,
                        deleteFailed = deleteFailed,
                        message = "导入被系统中止，已完成的文件保留在相册中",
                    )
                }
            }
            throw e
        } catch (e: Throwable) {
            com.privatevault.player.storage.Diag.warn("import.failed", e)
            val finishedAt = System.currentTimeMillis()
            val message = when (e) {
                is ImportUserException -> e.message ?: "没有可导入的文件"
                is VaultLockedException -> "保险库已锁定，导入已中止"
                is java.io.IOException -> "导入失败：读写或空间不足，原文件未被删除"
                else -> "导入失败，请重试"
            }
            task?.let { current ->
                runCatching {
                    repository.updateTransferTask(
                        current.copy(
                            status = if (e is ImportUserException) TransferStatus.FAILED else TransferStatus.FAILED,
                            doneFiles = done,
                            failedFiles = failed,
                            importedSubtitles = importedSubtitles,
                            skippedSubtitles = skippedSubtitles,
                            deleteFailed = deleteFailed,
                            finishedAt = finishedAt,
                            errorMessage = if (e is ImportUserException) "no_supported_media" else e::class.java.simpleName,
                        ),
                    )
                }
            }
            transferManager.finish {
                it.copy(
                    status = TransferOutcomeStatus.FAILED,
                    totalFiles = total,
                    doneFiles = done,
                    failedFiles = failed,
                    importedSubtitles = importedSubtitles,
                    skippedSubtitles = skippedSubtitles,
                    deleteFailed = deleteFailed,
                    message = message,
                )
            }
        }
    }

    private suspend fun importOne(work: MediaWork, folderId: String?): ImportedMediaResult {
        val source = work.source
        val mediaBlobId = UUID.randomUUID().toString()
        var thumbBlobId: String? = null
        var mediaCommitted = false
        try {
            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            val size = source.sizeHint?.takeIf { it > 0L } ?: countStreamBytes(source.uri)
            if (size <= 0L) throw IOException("来源文件为空")

            val input = resolver.openInputStream(source.uri) ?: throw IOException("无法打开来源文件")
            input.use { stream ->
                try {
                    blobStore.writeFromStream(
                        kind = BlobType.MEDIA,
                        blobId = mediaBlobId,
                        expectedSize = size,
                        input = stream,
                        chunkSize = BlobHeader.DEFAULT_CHUNK_SIZE,
                        onBytesRead = { bytes ->
                            updateProgress {
                                it.copy(
                                    currentBytesDone = bytes,
                                    currentBytesTotal = size,
                                )
                            }
                        },
                        isCancelled = { transferManager.isCancelRequested() },
                    )
                } catch (e: BlobCancelledException) {
                    throw ImportCancelledException()
                }
            }

            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            updateProgress {
                it.copy(
                    currentBytesDone = size,
                    currentBytesTotal = size,
                    message = "正在核验加密文件…",
                )
            }
            // 核验：重新打开刚写入的加密 Blob，确认头/长度/密钥可用，并试读首尾各一块。
            verifyImportedBlob(mediaBlobId, size)
            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            updateProgress {
                it.copy(
                    currentBytesDone = size,
                    currentBytesTotal = size,
                    message = "正在生成缩略图…",
                )
            }
            val mediaType = if (source.kind == ItemKind.VIDEO) MediaType.VIDEO else MediaType.IMAGE
            val metadata = thumbnailGenerator.generate(
                mediaBlobId,
                mediaType,
                source.mimeType,
                isCancelled = { transferManager.isCancelRequested() },
            )
            thumbBlobId = metadata.thumbBlobId

            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            val now = System.currentTimeMillis()
            val media = MediaEntity(
                id = UUID.randomUUID().toString(),
                type = mediaType,
                displayName = source.displayName,
                mimeType = source.mimeType,
                blobId = mediaBlobId,
                thumbBlobId = metadata.thumbBlobId,
                sizeBytes = size,
                durationMs = metadata.durationMs,
                width = metadata.width,
                height = metadata.height,
                folderId = folderId,
                isFavorite = false,
                createdAt = now,
                deletedAt = null,
            )
            val db = databaseHolder.database()
            db.mediaDao().insert(media)
            mediaCommitted = true

            var importedSubs = 0
            var failedSubs = 0
            val importedSources = ArrayList<SourceFile>()
            for (subtitle in work.subtitles) {
                if (transferManager.isCancelRequested()) throw ImportCancelledException()
                var subBlobId: String? = null
                try {
                    val raw = readLimited(subtitle.uri, SubtitleCodec.MAX_INPUT_BYTES)
                    val utf8 = SubtitleCodec.toUtf8Srt(raw)
                    raw.fill(0)
                    val nextSubBlobId = UUID.randomUUID().toString()
                    subBlobId = nextSubBlobId
                    try {
                        blobStore.writeBytes(BlobType.SUBTITLE, nextSubBlobId, utf8)
                        db.subtitleDao().insert(
                            SubtitleEntity(
                                id = UUID.randomUUID().toString(),
                                mediaId = media.id,
                                displayName = subtitle.displayName,
                                blobId = nextSubBlobId,
                                format = "SRT",
                                isDefault = importedSubs == 0,
                                createdAt = System.currentTimeMillis(),
                            ),
                        )
                        importedSubs += 1
                        importedSources.add(subtitle)
                        subBlobId = null
                    } finally {
                        utf8.fill(0)
                        subBlobId?.let { blobStore.delete(BlobType.SUBTITLE, it) }
                    }
                } catch (e: ImportCancelledException) {
                    throw e
                } catch (e: VaultLockedException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    failedSubs += 1
                }
            }
            return ImportedMediaResult(
                importedSubtitles = importedSubs,
                failedSubtitles = failedSubs,
                importedSubtitleSources = importedSources,
            )
        } catch (e: Throwable) {
            if (!mediaCommitted) {
                runCatching { blobStore.delete(BlobType.MEDIA, mediaBlobId) }
                thumbBlobId?.let { runCatching { blobStore.delete(BlobType.THUMBNAIL, it) } }
            }
            throw e
        }
    }

    /** 导入后核验：重新打开加密 Blob，校验明文长度并试读首块与末块；任何失败都抛异常，绝不进入删除原件步骤。 */
    private fun verifyImportedBlob(blobId: String, expectedSize: Long) {
        blobStore.openReader(BlobType.MEDIA, blobId).use { reader ->
            if (reader.plaintextSize != expectedSize) {
                throw IOException("加密文件长度核验失败")
            }
            val probe = ByteArray(minOf(expectedSize, VERIFY_PROBE_BYTES.toLong()).toInt())
            val first = reader.readAt(0L, probe, 0, probe.size)
            if (first <= 0) throw IOException("加密文件首块读取失败")
            if (expectedSize > probe.size) {
                val tailOffset = expectedSize - probe.size
                val tail = reader.readAt(tailOffset, probe, 0, probe.size)
                if (tail <= 0) throw IOException("加密文件末块读取失败")
            }
            probe.fill(0)
        }
    }

    private fun resolveSources(request: ImportRequest): ResolvedBatch {
        val files = when (val source = request.source) {
            is ImportSource.Documents -> source.uris.map {
                buildSourceFile(it, document = null, dirKey = documentDirKey(it))
            }
            is ImportSource.Tree -> {
                val root = DocumentFile.fromTreeUri(context, source.uri)
                    ?: throw ImportUserException("无法读取所选文件夹")
                val collected = ArrayList<SourceFile>()
                walkTree(root, dirKey = "", depth = 0, output = collected)
                collected
            }
        }

        val mediaFiles = ArrayList<SourceFile>()
        val subtitleFiles = ArrayList<SourceFile>()
        for (file in files) {
            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            when (file.kind) {
                ItemKind.IMAGE, ItemKind.VIDEO -> mediaFiles.add(file)
                ItemKind.SUBTITLE -> subtitleFiles.add(file)
                ItemKind.UNSUPPORTED -> Unit
            }
        }

        val pairing = SubtitlePairing.pair(
            media = mediaFiles.map {
                SubtitlePairingInput(it.dirKey, baseName(it.displayName))
            },
            subtitles = subtitleFiles.map {
                SubtitlePairingInput(it.dirKey, baseName(it.displayName))
            },
        )
        val mediaWorks = mediaFiles.mapIndexed { index, file ->
            val matched = pairing.mediaSubtitles[index].orEmpty().map { subtitleFiles[it] }
            MediaWork(source = file, subtitles = matched.toMutableList())
        }

        val folderName = if (request.source is ImportSource.Tree) {
            val rootUri = (request.source as ImportSource.Tree).uri
            val rawName = DocumentFile.fromTreeUri(context, rootUri)?.name
            val cleaned = rawName?.replace(Regex("[\\p{Cntrl}]"), " ")?.trim().orEmpty()
            when {
                cleaned.isEmpty() -> "导入的文件夹"
                VaultRepository.normalizeFolderName(cleaned) != null -> cleaned
                else -> cleaned.take(30).ifBlank { "导入的文件夹" }
            }
        } else {
            null
        }
        return ResolvedBatch(mediaWorks, pairing.skippedSubtitleCount, folderName)
    }

    private fun walkTree(
        directory: DocumentFile,
        dirKey: String,
        depth: Int,
        output: MutableList<SourceFile>,
    ) {
        if (depth > MAX_TREE_DEPTH) return
        if (transferManager.isCancelRequested()) throw ImportCancelledException()
        val children = try {
            directory.listFiles()
        } catch (_: Throwable) {
            emptyArray()
        }
        for (child in children) {
            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            if (output.size >= MAX_TREE_FILES) {
                throw ImportUserException("所选文件夹中的文件过多，请分批导入")
            }
            if (child.isDirectory) {
                val rawDirName = child.name
                    ?.replace('/', '_')
                    ?.replace(Regex("[\\p{Cntrl}]"), " ")
                    ?.trim()
                    .orEmpty()
                    .ifEmpty { "_" }
                    .take(120)
                val childDirKey = if (dirKey.isEmpty()) rawDirName else "$dirKey/$rawDirName"
                walkTree(child, childDirKey, depth + 1, output)
            } else if (child.isFile) {
                val name = cleanDisplayName(child.name)
                val mime = normalizedMime(child.type, name)
                val kind = classify(name, mime)
                if (kind == ItemKind.UNSUPPORTED) continue
                val length = runCatching { child.length() }.getOrNull()?.takeIf { it > 0L }
                output.add(SourceFile(child.uri, name, mime, length, kind, dirKey))
            }
        }
    }

    /** Documents 选择器返回的文档：尽量从 documentId 推出父目录，推不出则返回 null（按未知目录保守处理）。 */
    private fun documentDirKey(uri: Uri): String? {
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val slash = docId.lastIndexOf('/')
        if (slash <= 0) return null
        val authority = uri.authority ?: return null
        return "$authority:${docId.substring(0, slash)}"
    }

    private fun buildSourceFile(uri: Uri, document: DocumentFile?, dirKey: String?): SourceFile {
        var name: String? = document?.name
        var size: Long? = document?.length()?.takeIf { it > 0L }
        var mime: String? = document?.type
        if (document == null) {
            try {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            val value = cursor.getLong(sizeIndex)
                            if (value > 0L) size = value
                        }
                    }
                }
                mime = runCatching { resolver.getType(uri) }.getOrNull()
            } catch (_: Throwable) {
                // 查询失败时回退到“未命名”，后续打开失败会计入失败数，不影响其它文件。
            }
        }
        val cleanName = cleanDisplayName(name)
        val normalized = normalizedMime(mime, cleanName)
        return SourceFile(
            uri = uri,
            displayName = cleanName,
            mimeType = normalized,
            sizeHint = size,
            kind = classify(cleanName, normalized),
            dirKey = dirKey,
        )
    }

    private fun classify(name: String, normalizedMime: String): ItemKind {
        val ext = extensionOf(name)
        return when {
            ext == "srt" || normalizedMime == "application/x-subrip" || normalizedMime == "application/x-srt" ->
                ItemKind.SUBTITLE

            // 有些 SAF 提供商会把视频错误标成 image/* 或 application/octet-stream；
            // 已知扩展名优先于 MIME 判断真实媒体类型。
            ext in VIDEO_EXTENSIONS -> ItemKind.VIDEO
            ext in IMAGE_EXTENSIONS -> ItemKind.IMAGE
            normalizedMime.startsWith("video/") -> ItemKind.VIDEO
            normalizedMime.startsWith("image/") -> ItemKind.IMAGE
            else -> ItemKind.UNSUPPORTED
        }
    }

    private fun normalizedMime(rawMime: String?, displayName: String): String {
        val mime = rawMime?.lowercase(Locale.ROOT).orEmpty()
        if (mime.startsWith("image/") || mime.startsWith("video/")) return mime
        if (mime == "application/x-subrip" || mime == "application/x-srt") return mime
        val ext = extensionOf(displayName)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun baseName(name: String): String = name.substringBeforeLast('.', name)

    private fun cleanDisplayName(raw: String?): String {
        val cleaned = raw
            ?.substringAfterLast('/')
            ?.replace(Regex("[\\p{Cntrl}]"), " ")
            ?.trim()
            .orEmpty()
        return if (cleaned.isEmpty()) "未命名" else cleaned.take(180)
    }

    private fun countStreamBytes(uri: Uri): Long {
        val input = resolver.openInputStream(uri) ?: throw IOException("无法打开来源文件")
        input.use { return countStream(it) }
    }

    private fun countStream(input: InputStream): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            if (transferManager.isCancelRequested()) throw ImportCancelledException()
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
        }
    }

    private fun readLimited(uri: Uri, maxBytes: Int): ByteArray {
        val input = resolver.openInputStream(uri) ?: throw IOException("无法打开字幕文件")
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                if (transferManager.isCancelRequested()) throw ImportCancelledException()
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) throw IOException("字幕文件超过大小上限")
                output.write(buffer, 0, count)
            }
            if (total == 0) throw IOException("字幕文件为空")
            return output.toByteArray()
        }
    }

    private fun deleteSource(source: SourceFile): OriginalDeleteResult =
        OriginalDeleter.delete(context, source.uri)

    private fun updateProgress(transform: (TransferProgress) -> TransferProgress) {
        transferManager.update(transform)
    }

    private fun buildSummary(
        done: Int,
        failed: Int,
        total: Int,
        importedSubtitles: Int,
        skippedSubtitles: Int,
        deleteFailed: Int,
        originalsDeleted: Int,
        deleteRequested: Boolean,
        pendingConsent: Int,
    ): String {
        if (done == 0) return "导入失败：没有成功导入任何文件"
        val builder = StringBuilder()
        if (deleteRequested) {
            builder.append(
                if (MoveOutcome.isMoveComplete(total, originalsDeleted) && deleteFailed == 0) "移动完成：$done 个"
                else "已导入 $done 个",
            )
            if (!MoveOutcome.isMoveComplete(total, originalsDeleted)) {
                builder.append("，原文件仍保留在普通相册")
                if (pendingConsent > 0) builder.append("（$pendingConsent 个需在系统弹窗中确认删除）")
                if (deleteFailed > 0) builder.append("（删除失败 $deleteFailed 个）")
            }
        } else {
            builder.append("导入完成：成功 $done 个")
        }
        if (failed > 0) builder.append("，失败 $failed 个")
        if (importedSubtitles > 0) builder.append("，字幕 $importedSubtitles 条")
        if (skippedSubtitles > 0) builder.append("，字幕未导入 $skippedSubtitles 条")
        return builder.toString()
    }

    private companion object {
        const val MAX_TREE_DEPTH = 8
        const val MAX_TREE_FILES = 5000
        const val VERIFY_PROBE_BYTES = 64 * 1024
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
        val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "mts", "m2ts", "flv", "wmv", "mpg", "mpeg")
    }
}
