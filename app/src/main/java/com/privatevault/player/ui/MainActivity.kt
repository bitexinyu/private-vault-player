package com.privatevault.player.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.filterNotNull
import com.privatevault.player.storage.db.MediaEntity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val viewModel: LockViewModel by viewModels()
    private val albumViewModel: AlbumViewModel by viewModels()

    private val documentsPicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> handleDocumentsPicked(uris) }

    private val treePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> handleTreePicked(uri) }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { handleNotificationPermissionResult() }

    private val exportDocument = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result -> handleExportResult(result.data?.data) }

    private val deleteOriginalsLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result -> handleDeleteOriginalsResult(result.resultCode) }

    private val exportTreePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> handleExportTreePicked(uri) }

    private val pickerActions = object : ImportPickerActions {
        override fun pickDocuments(deleteOriginals: Boolean) {
            requestPicker(PickerTarget.DOCUMENTS, deleteOriginals)
        }

        override fun pickTree(deleteOriginals: Boolean) {
            requestPicker(PickerTarget.TREE, deleteOriginals)
        }

        override fun exportMedia(media: MediaEntity) {
            startExport(media)
        }

        override fun exportSelection(media: List<MediaEntity>) {
            albumViewModel.prepareExportSelection(media)
            viewModel.beginTrustedPicker()
            try {
                exportTreePicker.launch(null)
            } catch (_: Throwable) {
                viewModel.abortTrustedPicker()
                albumViewModel.cancelExportSelection()
            }
        }

        override fun requestDeleteOriginals(uris: List<Uri>): Boolean = startDeleteOriginals(uris)
    }

    /** 导入结束且删除模式已确认时，弹系统删除授权（MediaStore.createDeleteRequest）。 */
    private fun collectDeletionRequests() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        albumViewModel.deletionRequest.value?.let { uris ->
            if (uris.isNotEmpty()) {
                startDeleteOriginals(uris)
            }
            albumViewModel.consumeDeletionRequest()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 防截屏、防录屏：在加载任何界面内容之前生效。
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        // Android 13+ 额外关闭最近任务截图，双保险。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }

        // 全屏沉浸式布局，系统栏透明并使用浅色图标。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            VaultTheme {
                LaunchedEffect(albumViewModel) {
                    // 直接收集 StateFlow（snapshotFlow 不追踪 StateFlow，值变化不会触发）。
                    albumViewModel.deletionRequest.filterNotNull().collect { uris ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uris.isNotEmpty()) {
                            val started = startDeleteOriginals(uris)
                            albumViewModel.showMessage(
                                if (started) "请在系统弹窗中确认删除原文件，确认后才算移动完成"
                                else "已导入，但原文件仍保留在普通相册（未能在系统中发起删除）",
                            )
                        } else {
                            albumViewModel.showMessage("已导入，但原文件仍保留在普通相册")
                        }
                        albumViewModel.consumeDeletionRequest()
                    }
                }
                VaultApp(
                    viewModel = viewModel,
                    pickerActions = pickerActions,
                    onShowToast = { text ->
                        // 全局轻提示：查看器/播放器全屏时的导入/导出结果也能看到
                        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 若受控系统选择器没有回调结果就回到前台（最近任务返回/超时），立即锁定。
        viewModel.onHostResume()
    }

    override fun onStop() {
        super.onStop()
        // 旋转等配置变更不锁定；仅“受控 SAF 选择器流程的第一次 onStop”可跳过一次，
        // 其余切后台/锁屏/Home 一律立即锁定。
        if (!isChangingConfigurations) {
            if (!viewModel.onHostStop()) {
                viewModel.lockNow()
            }
        }
    }

    // ------------------------------------------------------------ 选择器流程

    private fun requestPicker(target: PickerTarget, deleteOriginals: Boolean) {
        if (needsNotificationPermission()) {
            albumViewModel.setPendingPermissionAction(target, deleteOriginals)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            albumViewModel.takePendingPermissionAction()
            launchTrustedPicker(target, deleteOriginals)
        }
    }

    private fun handleNotificationPermissionResult() {
        val action = albumViewModel.takePendingPermissionAction() ?: return
        launchTrustedPicker(action.target, action.deleteOriginals)
    }

    private fun launchTrustedPicker(target: PickerTarget, deleteOriginals: Boolean) {
        albumViewModel.preparePicker(deleteOriginals)
        viewModel.beginTrustedPicker()
        try {
            when (target) {
                PickerTarget.DOCUMENTS -> documentsPicker.launch(PICKER_MIME_TYPES)
                PickerTarget.TREE -> treePicker.launch(null)
            }
        } catch (_: Throwable) {
            viewModel.abortTrustedPicker()
            albumViewModel.onPickerLaunchFailed()
        }
    }

    private fun acceptedPickerResult(): Boolean {
        return when (viewModel.finishTrustedPicker()) {
            TrustedPickerResult.ACCEPTED -> true
            TrustedPickerResult.EXPIRED -> {
                albumViewModel.discardPendingPicker()
                viewModel.lockNow()
                false
            }
            TrustedPickerResult.NOT_ACTIVE -> {
                // 进程重建/异常情况：不接收结果，回到锁定态。
                viewModel.lockNow()
                false
            }
        }
    }

    // ------------------------------------------------------------ 导出（SAF CreateDocument）

    private fun startExport(media: MediaEntity) {
        albumViewModel.prepareExport(media)
        viewModel.beginTrustedPicker()
        try {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(
                    Intent.EXTRA_TITLE,
                    media.displayName
                        .filterNot { it.isISOControl() }
                        .take(120)
                        .ifBlank { "夜匣导出" },
                )
            }
            exportDocument.launch(intent)
        } catch (_: Throwable) {
            viewModel.abortTrustedPicker()
            albumViewModel.cancelExport()
        }
    }

    // ------------------------------------------------------------ 导入后删除原件（系统授权）

    /** Android 11+ 使用 MediaStore.createDeleteRequest，由系统弹窗让用户确认；其他情况返回 false。 */
    private fun startDeleteOriginals(uris: List<Uri>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (uris.isEmpty()) return false
        return runCatching {
            // 文件选择器返回的相册媒体是 document URI，先转换为 MediaStore 媒体 URI，
            // 才能交给 createDeleteRequest 走系统删除授权。
            val mediaUris = uris.mapNotNull { uri ->
                when {
                    uri.authority == android.provider.MediaStore.AUTHORITY -> uri
                    uri.authority == "com.android.providers.media.documents" ->
                        runCatching { android.provider.MediaStore.getMediaUri(this, uri) }.getOrNull()
                    else -> null
                }
            }.distinct()
            if (mediaUris.isEmpty()) return false
            viewModel.beginTrustedPicker()
            val request = android.provider.MediaStore.createDeleteRequest(contentResolver, mediaUris)
            deleteOriginalsLauncher.launch(
                androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build(),
            )
            true
        }.getOrElse {
            viewModel.abortTrustedPicker()
            false
        }
    }

    private fun handleDeleteOriginalsResult(resultCode: Int) {
        when (viewModel.finishTrustedPicker()) {
            TrustedPickerResult.ACCEPTED -> albumViewModel.onOriginalsDeletionResult(resultCode == RESULT_OK)
            TrustedPickerResult.EXPIRED, TrustedPickerResult.NOT_ACTIVE -> viewModel.lockNow()
        }
    }

    /**
     * 删除模式下，导入完成后自动弹出系统删除授权（MediaStore createDeleteRequest），
     * 用户确认后原件才真正从普通相册移除；拒绝则保留原件。
     */
    private fun requestDeleteAfterImport(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (uris.isEmpty()) return
        startDeleteOriginals(uris)
    }

    private fun handleExportResult(uri: Uri?) {
        when (viewModel.finishTrustedPicker()) {
            TrustedPickerResult.ACCEPTED -> {
                if (uri != null) albumViewModel.completeExport(uri) else albumViewModel.cancelExport()
            }

            TrustedPickerResult.EXPIRED -> {
                albumViewModel.discardPendingPicker()
                viewModel.lockNow()
            }

            TrustedPickerResult.NOT_ACTIVE -> viewModel.lockNow()
        }
    }

    private fun handleDocumentsPicked(uris: List<Uri>) {
        if (!acceptedPickerResult()) return
        albumViewModel.onDocumentsPicked(uris)
    }

    private fun handleTreePicked(uri: Uri?) {
        if (!acceptedPickerResult()) return
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: Throwable) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
        }
        albumViewModel.onTreePicked(uri)
    }

    /** 多选导出的目标文件夹选择结果：持久化读写权限后逐个导出并核验。 */
    private fun handleExportTreePicked(uri: Uri?) {
        when (viewModel.finishTrustedPicker()) {
            TrustedPickerResult.ACCEPTED -> {
                if (uri != null) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }
                    albumViewModel.completeExportSelection(uri)
                } else {
                    albumViewModel.cancelExportSelection()
                }
            }

            TrustedPickerResult.EXPIRED -> {
                albumViewModel.cancelExportSelection()
                albumViewModel.discardPendingPicker()
                viewModel.lockNow()
            }

            TrustedPickerResult.NOT_ACTIVE -> {
                albumViewModel.cancelExportSelection()
                viewModel.lockNow()
            }
        }
    }

    private fun needsNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
    }

    private companion object {
        val PICKER_MIME_TYPES = arrayOf(
            "image/*",
            "video/*",
            "application/x-subrip",
            "text/plain",
        )
    }
}
