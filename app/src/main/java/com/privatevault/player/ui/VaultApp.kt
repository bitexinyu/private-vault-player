package com.privatevault.player.ui

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import javax.crypto.Cipher

@Composable
fun VaultApp(
    viewModel: LockViewModel,
    pickerActions: ImportPickerActions,
    onShowToast: (String) -> Unit = {},
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? FragmentActivity

    // BiometricPrompt 的回调对象只创建一次，但始终调用最新的 ViewModel 引用。
    val onSuccess = rememberUpdatedState<(Cipher?) -> Unit> { cipher ->
        viewModel.onBiometricSucceeded(cipher)
    }
    val onError = rememberUpdatedState<(Int) -> Unit> { code ->
        viewModel.onBiometricError(code)
    }

    val prompt = remember(activity) {
        if (activity == null) {
            null
        } else {
            BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        onSuccess.value(result.cryptoObject?.cipher)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        onError.value(errorCode)
                    }

                    override fun onAuthenticationFailed() {
                        // 单次指纹/面容未匹配：系统提示会自动允许重试，不在这里结束流程。
                    }
                },
            )
        }
    }

    val request = state.biometricRequest
    if (activity != null && prompt != null) {
        LaunchedEffect(request?.id) {
            if (request != null) {
                val isEnable = request.action == BiometricAction.Enable
                val promptInfo = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(if (isEnable) "启用生物识别解锁" else "解锁私密保险库")
                    .setSubtitle(
                        if (isEnable) {
                            "验证成功后，主密钥将交给系统 Keystore 加密保存"
                        } else {
                            "使用已录入的指纹或面容"
                        },
                    )
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButtonText(if (isEnable) "取消" else "改用 PIN")
                    .setConfirmationRequired(false)
                    .build()

                viewModel.onBiometricPromptLaunched(request.id)
                try {
                    prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(request.cipher))
                } catch (_: Throwable) {
                    viewModel.onBiometricPromptLaunchFailed(request.id)
                }
            }
        }

        DisposableEffect(prompt) {
            onDispose {
                // Activity 销毁或旋转时，取消仍在等待的生物识别请求。
                viewModel.onBiometricHostDisposed()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VaultBgTop, VaultBg, VaultBgBottom)))
            .safeDrawingPadding(),
    ) {
        when (state.gate) {
            AppGate.Loading -> LoadingScreen()
            AppGate.Setup -> SetupScreen(state = state, viewModel = viewModel)
            AppGate.Corrupted -> CorruptedScreen(state = state, viewModel = viewModel)
            AppGate.Unlock -> UnlockScreen(state = state, viewModel = viewModel)
            AppGate.Home -> UnlockedHome(
                lockState = state,
                lockViewModel = viewModel,
                pickerActions = pickerActions,
                onShowToast = onShowToast,
            )
        }
    }
}
