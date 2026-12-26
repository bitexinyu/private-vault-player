package com.privatevault.player.ui

import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricPrompt
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.privatevault.player.crypto.BiometricAvailability
import com.privatevault.player.crypto.BiometricEnvelope
import com.privatevault.player.crypto.BiometricKeyStore
import com.privatevault.player.crypto.KeyringLoadResult
import com.privatevault.player.crypto.MASTER_KEY_BYTES
import com.privatevault.player.crypto.PIN_MAX_LENGTH
import com.privatevault.player.crypto.PIN_MIN_LENGTH
import com.privatevault.player.crypto.SecretBytes
import com.privatevault.player.crypto.VaultEnvelopes
import com.privatevault.player.crypto.VaultManager
import com.privatevault.player.storage.LockoutPolicy
import com.privatevault.player.storage.LockoutState
import com.privatevault.player.storage.LockoutStore
import com.privatevault.player.storage.PerfTrace
import com.privatevault.player.storage.VaultSessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.crypto.Cipher
import javax.inject.Inject

enum class AppGate {
    Loading,
    Setup,
    Corrupted,
    Unlock,
    Home,
}

enum class SetupStep {
    Create,
    Confirm,
}

enum class BiometricAction {
    Enable,
    Unlock,
}

/** 交给 Compose 去启动 BiometricPrompt 的一次性请求；Cipher 只存在于内存中。 */
data class BiometricRequest(
    val id: Long,
    val action: BiometricAction,
    val cipher: Cipher,
)

data class LockUiState(
    val gate: AppGate = AppGate.Loading,
    val pinLength: Int = 0,
    val setupStep: SetupStep = SetupStep.Create,
    val busy: Boolean = false,
    val errorMessage: String? = null,
    val noticeMessage: String? = null,
    val lockoutRemainingSec: Long = 0L,
    val bioAvailability: BiometricAvailability = BiometricAvailability.UNAVAILABLE,
    val bioEnvelopePresent: Boolean = false,
    val biometricRequest: BiometricRequest? = null,
)

fun LockUiState.isUnlocked(): Boolean = gate == AppGate.Home 

fun biometricAvailabilityHint(availability: BiometricAvailability): String = when (availability) {
    BiometricAvailability.READY -> ""
    BiometricAvailability.NOT_ENROLLED -> "请先在系统设置中录入指纹或面容，再回来启用。"
    BiometricAvailability.UNSUPPORTED -> "此设备未提供可用的强生物识别硬件。"
    BiometricAvailability.UNAVAILABLE -> "生物识别暂时不可用，请稍后重试或使用 PIN。"
}

@HiltViewModel
class LockViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val vaultManager: VaultManager,
    private val session: VaultSessionManager,
    private val biometricKeyStore: BiometricKeyStore,
    private val lockoutStore: LockoutStore,
) : ViewModel() {

    private val _ui = MutableStateFlow(LockUiState())
    val ui: StateFlow<LockUiState> = _ui.asStateFlow()

    private val pinBuffer = CharArray(PIN_MAX_LENGTH)
    private var pinLength = 0
    private var firstSetupPin: CharArray? = null

    /** 每次开始认证或锁定都会递增；异步结果只有携带当前 token 才能改变已解锁状态。 */
    private var attemptToken = 0L
    private var biometricCounter = 0L
    private var activeBiometric: ActiveBiometric? = null
    private val trustedPickerGuard = TrustedSystemFlowGuard(
        clock = { SystemClock.elapsedRealtime() },
    )

    @Volatile
    private var lockoutState: LockoutState = LockoutState()

    private data class ActiveBiometric(
        val id: Long,
        val action: BiometricAction,
        val cipher: Cipher,
        val token: Long,
    )

    init {
        reloadGate()
        startLockoutTicker()
    }

    // ---------------------------------------------------------------- 初始化与门禁

    fun retryLoad() {
        if (_ui.value.gate == AppGate.Corrupted) reloadGate()
    }

    private fun reloadGate() {
        clearPinBuffer(updateUi = false)
        zeroFirstSetupPin()
        activeBiometric = null
        _ui.update {
            it.copy(
                gate = AppGate.Loading,
                pinLength = 0,
                setupStep = SetupStep.Create,
                busy = false,
                errorMessage = null,
                noticeMessage = null,
                biometricRequest = null,
            )
        }
        viewModelScope.launch {
            val loadedLockout = withContext(Dispatchers.IO) {
                runCatching { lockoutStore.load() }.getOrDefault(LockoutState())
            }
            val result = withContext(Dispatchers.IO) { vaultManager.loadState() }
            val bioAvailability = withContext(Dispatchers.IO) { biometricKeyStore.availability() }
            val ready = result as? KeyringLoadResult.Ready
            lockoutState = loadedLockout
            _ui.update { state ->
                state.copy(
                    gate = initialGate(result),
                    pinLength = 0,
                    setupStep = SetupStep.Create,
                    busy = false,
                    errorMessage = null,
                    noticeMessage = null,
                    lockoutRemainingSec = LockoutPolicy.remainingSeconds(loadedLockout, System.currentTimeMillis()),
                    bioAvailability = bioAvailability,
                    bioEnvelopePresent = ready?.keyring?.biometric != null,
                    biometricRequest = null,
                )
            }
        }
    }

    private fun initialGate(result: KeyringLoadResult): AppGate = when (result) {
        KeyringLoadResult.Missing -> AppGate.Setup
        KeyringLoadResult.Corrupted -> AppGate.Corrupted
        is KeyringLoadResult.Ready -> if (session.state.value.uiUnlocked) AppGate.Home else AppGate.Unlock
    }

    private fun startLockoutTicker() {
        viewModelScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val remaining = LockoutPolicy.remainingSeconds(lockoutState, now)
                if (remaining != _ui.value.lockoutRemainingSec) {
                    _ui.update { it.copy(lockoutRemainingSec = remaining) }
                }
                delay(250L)
            }
        }
    }

    // ---------------------------------------------------------------- 受控系统选择器流程

    /** 仅由 Activity 在真正 launch 系统选择器之前调用。 */
    fun beginTrustedPicker() {
        trustedPickerGuard.begin()
    }

    /**
     * Activity.onStop 调用：只有受控选择器流程的第一次、未过期的 onStop 返回 true（跳过本次锁定），
     * 其余任何情况返回 false，由调用方执行 lockNow()。
     */
    fun onHostStop(): Boolean = trustedPickerGuard.shouldSuppressLockOnStop()

    /**
     * Activity.onResume 调用：若选择器没有返回结果就回到前台（最近任务返回/超时），立即锁定。
     */
    fun onHostResume() {
        if (trustedPickerGuard.shouldLockOnResume()) {
            trustedPickerGuard.clear()
            lockNow()
        }
    }

    /** ActivityResult 回调最先调用：返回 ACCEPTED 才允许处理选择结果，EXPIRED/NOT_ACTIVE 必须丢弃并锁定。 */
    fun finishTrustedPicker(): TrustedPickerResult = trustedPickerGuard.complete()

    fun abortTrustedPicker() {
        trustedPickerGuard.clear()
    }

    /** Activity.onStop 调用：立即锁定界面，并作废任何尚未完成的认证任务。 */
    fun lockNow() {
        trustedPickerGuard.clear()
        attemptToken += 1
        activeBiometric = null
        zeroFirstSetupPin()
        clearPinBuffer(updateUi = false)
        session.lockUi()

        val now = System.currentTimeMillis()
        val remaining = LockoutPolicy.remainingSeconds(lockoutState, now)
        val current = _ui.value
        val nextGate = when (current.gate) {
            AppGate.Home -> AppGate.Unlock
            AppGate.Setup -> AppGate.Setup
            AppGate.Corrupted -> AppGate.Corrupted
            AppGate.Unlock -> AppGate.Unlock
            AppGate.Loading -> AppGate.Loading
        }
        _ui.update { state ->
            state.copy(
                gate = nextGate,
                pinLength = 0,
                setupStep = if (nextGate == AppGate.Setup) SetupStep.Create else state.setupStep,
                busy = false,
                errorMessage = null,
                noticeMessage = null,
                lockoutRemainingSec = remaining,
                bioAvailability = biometricKeyStore.availability(),
                biometricRequest = null,
            )
        }
    }

    // ---------------------------------------------------------------- PIN 键盘

    fun onDigit(digit: Char) {
        if (digit !in '0'..'9') return
        val state = _ui.value
        if (state.busy) return
        if (state.gate != AppGate.Setup && state.gate != AppGate.Unlock) return
        if (state.gate == AppGate.Unlock && state.lockoutRemainingSec > 0L) return
        if (pinLength >= PIN_MAX_LENGTH) return
        pinBuffer[pinLength] = digit
        pinLength += 1
        _ui.update { it.copy(pinLength = pinLength, errorMessage = null) }
    }

    fun onBackspace() {
        val state = _ui.value
        if (state.busy) return
        if (state.gate != AppGate.Setup && state.gate != AppGate.Unlock) return
        if (state.gate == AppGate.Unlock && state.lockoutRemainingSec > 0L) return
        if (pinLength == 0) return
        pinLength -= 1
        pinBuffer[pinLength] = '\u0000'
        _ui.update { it.copy(pinLength = pinLength, errorMessage = null) }
    }

    fun onSubmit() {
        when (_ui.value.gate) {
            AppGate.Setup -> submitSetup()
            AppGate.Unlock -> submitUnlock()
            else -> Unit
        }
    }

    fun onSetupBack() {
        val state = _ui.value
        if (state.gate != AppGate.Setup || state.busy) return
        if (state.setupStep == SetupStep.Confirm) {
            zeroFirstSetupPin()
            clearPinBuffer(updateUi = false)
            _ui.update {
                it.copy(
                    pinLength = 0,
                    setupStep = SetupStep.Create,
                    errorMessage = null,
                    noticeMessage = null,
                )
            }
        }
    }

    private fun clearPinBuffer(updateUi: Boolean) {
        pinBuffer.fill('\u0000')
        pinLength = 0
        if (updateUi) _ui.update { it.copy(pinLength = 0) }
    }

    private fun takePinCopy(): CharArray? {
        if (pinLength == 0) return null
        val copy = pinBuffer.copyOf(pinLength)
        clearPinBuffer(updateUi = false)
        return copy
    }

    private fun zeroFirstSetupPin() {
        firstSetupPin?.fill('\u0000')
        firstSetupPin = null
    }

    // ---------------------------------------------------------------- 创建保险库

    private fun submitSetup() {
        val state = _ui.value
        if (state.busy) return
        if (pinLength < PIN_MIN_LENGTH) {
            _ui.update { it.copy(errorMessage = "PIN 至少需要 6 位数字") }
            return
        }

        if (state.setupStep == SetupStep.Create) {
            val copy = pinBuffer.copyOf(pinLength)
            clearPinBuffer(updateUi = false)
            zeroFirstSetupPin()
            firstSetupPin = copy
            _ui.update {
                it.copy(
                    pinLength = 0,
                    setupStep = SetupStep.Confirm,
                    errorMessage = null,
                    noticeMessage = null,
                )
            }
            return
        }

        val first = firstSetupPin
        if (first == null) {
            clearPinBuffer(updateUi = false)
            _ui.update {
                it.copy(
                    pinLength = 0,
                    setupStep = SetupStep.Create,
                    errorMessage = "请先输入新 PIN",
                )
            }
            return
        }

        var matches = pinLength == first.size
        if (matches) {
            for (i in 0 until pinLength) {
                if (pinBuffer[i] != first[i]) {
                    matches = false
                    break
                }
            }
        }
        if (!matches) {
            zeroFirstSetupPin()
            clearPinBuffer(updateUi = false)
            _ui.update {
                it.copy(
                    pinLength = 0,
                    setupStep = SetupStep.Create,
                    errorMessage = "两次输入的 PIN 不一致，请重新设置",
                    noticeMessage = null,
                )
            }
            return
        }

        val pin = pinBuffer.copyOf(pinLength)
        clearPinBuffer(updateUi = false)
        zeroFirstSetupPin()
        val token = ++attemptToken
        _ui.update {
            it.copy(
                pinLength = 0,
                busy = true,
                errorMessage = null,
                noticeMessage = null,
            )
        }

        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { vaultManager.createVault(pin) }
            }
            pin.fill('\u0000')

            if (token != attemptToken) {
                result.getOrNull()?.let { SecretBytes.zero(it) }
                // 创建期间被切到后台：若保险库已成功落盘，把界面恢复为“需要解锁”。
                val (vaultState, savedLockout) = withContext(Dispatchers.IO) {
                    val stateNow = vaultManager.loadState()
                    val lockoutNow = runCatching { lockoutStore.load() }.getOrDefault(lockoutState)
                    stateNow to lockoutNow
                }
                if (vaultState is KeyringLoadResult.Ready) {
                    lockoutState = savedLockout
                    _ui.update { current ->
                        if (current.gate == AppGate.Setup || current.gate == AppGate.Unlock) {
                            current.copy(
                                gate = AppGate.Unlock,
                                busy = false,
                                setupStep = SetupStep.Create,
                                pinLength = 0,
                                errorMessage = null,
                                lockoutRemainingSec = LockoutPolicy.remainingSeconds(
                                    savedLockout,
                                    System.currentTimeMillis(),
                                ),
                                bioAvailability = biometricKeyStore.availability(),
                                bioEnvelopePresent = vaultState.keyring.biometric != null,
                                biometricRequest = null,
                            )
                        } else {
                            current
                        }
                    }
                }
                return@launch
            }

            result.onSuccess { master ->
                try {
                    if (token != attemptToken) return@onSuccess
                    session.unlockForUi(master)
                    _ui.update {
                        it.copy(
                            gate = AppGate.Home,
                            busy = false,
                            setupStep = SetupStep.Create,
                            pinLength = 0,
                            errorMessage = null,
                            noticeMessage = "保险库已创建",
                            bioAvailability = biometricKeyStore.availability(),
                            bioEnvelopePresent = false,
                        )
                    }
                } finally {
                    SecretBytes.zero(master)
                }
            }.onFailure { error ->
                _ui.update {
                    it.copy(
                        busy = false,
                        errorMessage = "创建保险库失败：${friendlyError(error)}",
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- PIN 解锁

    private fun submitUnlock() {
        val state = _ui.value
        if (state.busy) return
        if (state.lockoutRemainingSec > 0L) {
            _ui.update { it.copy(errorMessage = "PIN 已锁定，请等待倒计时结束") }
            return
        }
        if (pinLength < PIN_MIN_LENGTH) {
            _ui.update { it.copy(errorMessage = "请输入完整的 PIN") }
            return
        }

        val pin = takePinCopy() ?: return
        val token = ++attemptToken
        _ui.update {
            it.copy(
                pinLength = 0,
                busy = true,
                errorMessage = null,
                noticeMessage = null,
            )
        }

        viewModelScope.launch {
            val pinStartedAt = System.nanoTime()
            val keyringResult = withContext(Dispatchers.IO) { vaultManager.loadState() }
            val keyringLoadedAt = System.nanoTime()
            if (keyringResult !is KeyringLoadResult.Ready) {
                pin.fill('\u0000')
                if (token == attemptToken) {
                    _ui.update {
                        it.copy(
                            busy = false,
                            gate = when (keyringResult) {
                                KeyringLoadResult.Corrupted -> AppGate.Corrupted
                                else -> AppGate.Setup
                            },
                            errorMessage = if (keyringResult is KeyringLoadResult.Missing) {
                                "保险库不存在，请重新创建"
                            } else {
                                null
                            },
                        )
                    }
                }
                return@launch
            }

            val result: Result<ByteArray?> = withContext(Dispatchers.Default) {
                runCatching { vaultManager.unlockWithPin(pin, keyringResult.keyring) }
            }
            val kdfFinishedAt = System.nanoTime()
            pin.fill('\u0000')

            if (token != attemptToken) {
                result.getOrNull()?.let { SecretBytes.zero(it) }
                return@launch
            }

            val master = result.getOrNull()
            if (master == null) {
                PerfTrace.log(
                    appContext,
                    "pin_unlock",
                    "result=wrong keyring_ms=${PerfTrace.ms(pinStartedAt, keyringLoadedAt)} " +
                        "kdf_ms=${PerfTrace.ms(keyringLoadedAt, kdfFinishedAt)}",
                )
                val previous = withContext(Dispatchers.IO) {
                    runCatching { lockoutStore.load() }.getOrDefault(lockoutState)
                }
                val next = LockoutPolicy.onFailure(previous, System.currentTimeMillis())
                lockoutState = next
                withContext(Dispatchers.IO) {
                    runCatching { lockoutStore.save(next) }
                }
                if (token != attemptToken) return@launch
                val remaining = LockoutPolicy.remainingSeconds(next, System.currentTimeMillis())
                _ui.update {
                    it.copy(
                        busy = false,
                        lockoutRemainingSec = remaining,
                        errorMessage = if (remaining > 0L) {
                            "PIN 不正确，已进入延时锁定"
                        } else {
                            "PIN 不正确，请重试"
                        },
                    )
                }
                return@launch
            }

            // 在宣布解锁成功前重置连续失败计数，避免进程此时被杀后仍延续旧的延时。
            // 正常无失败记录时状态已是 onSuccess()，无需每次都做一次 Keystore 写入。
            val successLockout = LockoutPolicy.onSuccess()
            val lockoutNeedsSave = lockoutState != successLockout
            val lockoutSaveStartedAt = System.nanoTime()
            if (lockoutNeedsSave) {
                withContext(Dispatchers.IO) {
                    runCatching { lockoutStore.save(successLockout) }
                }
            }
            val lockoutSavedAt = System.nanoTime()
            if (token != attemptToken) {
                SecretBytes.zero(master)
                return@launch
            }
            PerfTrace.log(
                appContext,
                "pin_unlock",
                "result=ok keyring_ms=${PerfTrace.ms(pinStartedAt, keyringLoadedAt)} " +
                    "kdf_ms=${PerfTrace.ms(keyringLoadedAt, kdfFinishedAt)} " +
                    "lockout_ms=${PerfTrace.ms(lockoutSaveStartedAt, lockoutSavedAt)} " +
                    "lockout_skipped=${!lockoutNeedsSave} " +
                    "total_before_ui_ms=${PerfTrace.ms(pinStartedAt, lockoutSavedAt)}",
            )

            try {
                session.unlockForUi(master)
            } finally {
                SecretBytes.zero(master)
            }
            lockoutState = LockoutState()
            _ui.update {
                it.copy(
                    gate = AppGate.Home,
                    busy = false,
                    pinLength = 0,
                    errorMessage = null,
                    noticeMessage = null,
                    lockoutRemainingSec = 0L,
                    biometricRequest = null,
                )
            }
            PerfTrace.log(
                appContext,
                "pin_unlock_ui",
                "total_to_home_state_ms=${PerfTrace.ms(pinStartedAt, System.nanoTime())}",
            )
            // 生物识别可用性只在后续刷新按钮状态时使用，移出解锁关键路径并放到 IO 线程。
            viewModelScope.launch {
                val availability = withContext(Dispatchers.IO) {
                    runCatching { biometricKeyStore.availability() }.getOrDefault(BiometricAvailability.UNAVAILABLE)
                }
                _ui.update { it.copy(bioAvailability = availability) }
            }
        }
    }

    // ---------------------------------------------------------------- 生物识别

    fun startEnableBiometric() {
        val state = _ui.value
        if (state.gate != AppGate.Home || state.busy || activeBiometric != null) return
        if (state.bioEnvelopePresent) {
            _ui.update { it.copy(noticeMessage = "请先关闭生物识别解锁，再重新启用") }
            return
        }

        val availability = biometricKeyStore.availability()
        if (availability != BiometricAvailability.READY) {
            _ui.update {
                it.copy(
                    bioAvailability = availability,
                    noticeMessage = biometricAvailabilityHint(availability),
                    errorMessage = null,
                )
            }
            return
        }

        val cipher = try {
            biometricKeyStore.prepareFreshEncrypt()
        } catch (_: Throwable) {
            _ui.update {
                it.copy(
                    bioAvailability = biometricKeyStore.availability(),
                    errorMessage = "无法初始化生物识别密钥，请重试或重启应用",
                )
            }
            return
        }

        val token = ++attemptToken
        val request = BiometricRequest(
            id = ++biometricCounter,
            action = BiometricAction.Enable,
            cipher = cipher,
        )
        activeBiometric = ActiveBiometric(request.id, request.action, cipher, token)
        _ui.update {
            it.copy(
                busy = true,
                errorMessage = null,
                noticeMessage = null,
                biometricRequest = request,
            )
        }
    }

    fun startBiometricUnlock() {
        val state = _ui.value
        if (state.gate != AppGate.Unlock || state.busy || activeBiometric != null) return
        if (state.lockoutRemainingSec > 0L) {
            _ui.update { it.copy(errorMessage = "PIN 已锁定，请等待倒计时结束") }
            return
        }

        val keyring = (vaultManager.loadState() as? KeyringLoadResult.Ready)?.keyring
        val envelope = keyring?.biometric
        if (keyring == null || envelope == null) {
            _ui.update {
                it.copy(
                    bioEnvelopePresent = envelope != null,
                    bioAvailability = biometricKeyStore.availability(),
                    errorMessage = "尚未启用生物识别解锁，请先使用 PIN",
                )
            }
            return
        }

        val availability = biometricKeyStore.availability()
        if (availability != BiometricAvailability.READY) {
            _ui.update {
                it.copy(
                    bioAvailability = availability,
                    errorMessage = "生物识别当前不可用，请使用 PIN",
                )
            }
            return
        }

        val cipher = try {
            biometricKeyStore.prepareDecrypt(envelope.nonce)
        } catch (_: KeyPermanentlyInvalidatedException) {
            _ui.update {
                it.copy(
                    bioAvailability = biometricKeyStore.availability(),
                    errorMessage = "生物识别密钥已失效（系统生物信息可能已变更），请用 PIN 解锁后在主页关闭并重新启用",
                )
            }
            return
        } catch (_: Throwable) {
            _ui.update {
                it.copy(
                    bioAvailability = biometricKeyStore.availability(),
                    errorMessage = "生物识别密钥不可用，请用 PIN 解锁后在主页关闭并重新启用",
                )
            }
            return
        }

        val token = ++attemptToken
        val request = BiometricRequest(
            id = ++biometricCounter,
            action = BiometricAction.Unlock,
            cipher = cipher,
        )
        activeBiometric = ActiveBiometric(request.id, request.action, cipher, token)
        _ui.update {
            it.copy(
                busy = true,
                errorMessage = null,
                noticeMessage = null,
                biometricRequest = request,
            )
        }
    }

    fun onBiometricPromptLaunched(requestId: Long) {
        if (_ui.value.biometricRequest?.id == requestId) {
            _ui.update { it.copy(biometricRequest = null) }
        }
    }

    fun onBiometricPromptLaunchFailed(requestId: Long) {
        val active = activeBiometric
        if (active == null || active.id != requestId) return
        activeBiometric = null
        if (active.token != attemptToken) return
        _ui.update {
            it.copy(
                biometricRequest = null,
                busy = false,
                errorMessage = "无法打开生物识别验证，请改用 PIN",
            )
        }
    }

    fun onBiometricSucceeded(cipherFromResult: Cipher?) {
        val active = activeBiometric ?: return
        activeBiometric = null
        if (active.token != attemptToken) return

        val cipher = cipherFromResult ?: active.cipher
        _ui.update { it.copy(biometricRequest = null, busy = true, errorMessage = null) }
        when (active.action) {
            BiometricAction.Enable -> finishEnableBiometric(active, cipher)
            BiometricAction.Unlock -> finishBiometricUnlock(active, cipher)
        }
    }

    fun onBiometricError(errorCode: Int) {
        val active = activeBiometric ?: return
        activeBiometric = null
        if (active.token != attemptToken) return

        val availability = biometricKeyStore.availability()
        val cancelledByUser = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
            errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
            errorCode == BiometricPrompt.ERROR_CANCELED

        if (cancelledByUser) {
            _ui.update {
                it.copy(
                    biometricRequest = null,
                    busy = false,
                    bioAvailability = availability,
                    noticeMessage = if (active.action == BiometricAction.Enable) "未开启生物识别" else null,
                    errorMessage = null,
                )
            }
            return
        }

        val message = when (errorCode) {
            BiometricPrompt.ERROR_LOCKOUT,
            BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
            -> "生物识别尝试次数过多，请稍后重试或使用 PIN"

            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
            BiometricPrompt.ERROR_HW_UNAVAILABLE,
            -> "生物识别当前不可用，请使用 PIN"

            else -> if (active.action == BiometricAction.Enable) {
                "未启用生物识别，请重试"
            } else {
                "生物识别未通过，请重试或改用 PIN"
            }
        }
        _ui.update {
            it.copy(
                biometricRequest = null,
                busy = false,
                bioAvailability = availability,
                errorMessage = message,
                noticeMessage = null,
            )
        }
    }

    /** Compose 宿主销毁（如旋转屏幕）时取消尚未完成的生物识别请求，防止 busy 卡住。 */
    fun onBiometricHostDisposed() {
        val active = activeBiometric ?: return
        activeBiometric = null
        if (active.token == attemptToken) {
            attemptToken += 1
            _ui.update { it.copy(biometricRequest = null, busy = false) }
        }
    }

    private fun finishEnableBiometric(active: ActiveBiometric, cipher: Cipher) {
        val token = active.token
        viewModelScope.launch {
            val result: Result<BiometricEnvelope> = withContext(Dispatchers.Default) {
                val master = session.copyMasterKeyForUnlockedUi()
                    ?: return@withContext Result.failure(IllegalStateException("保险库已锁定"))
                try {
                    val stateNow = withContext(Dispatchers.IO) { vaultManager.loadState() }
                    val keyring = (stateNow as? KeyringLoadResult.Ready)?.keyring
                        ?: error("保险库不存在")
                    val envelope = biometricKeyStore.completeEncrypt(
                        cipher = cipher,
                        masterKey = master,
                        aad = VaultEnvelopes.bioAad(keyring.vaultId),
                    )
                    Result.success(envelope)
                } catch (t: Throwable) {
                    Result.failure(t)
                } finally {
                    SecretBytes.zero(master)
                }
            }

            if (token != attemptToken) return@launch
            val envelope = result.getOrNull()
            if (envelope == null) {
                _ui.update {
                    it.copy(
                        busy = false,
                        bioAvailability = biometricKeyStore.availability(),
                        errorMessage = "启用生物识别失败，请重试",
                    )
                }
                return@launch
            }

            val saved = withContext(Dispatchers.IO) {
                runCatching { vaultManager.saveBiometricEnvelope(envelope) }
            }
            if (token != attemptToken) {
                // 保存期间被切到后台：若已成功写入，只同步“生物识别已存在”这一事实，不改变锁定门禁。
                if (saved.isSuccess && saved.getOrNull() != null) {
                    _ui.update {
                        it.copy(
                            bioEnvelopePresent = true,
                            bioAvailability = biometricKeyStore.availability(),
                        )
                    }
                }
                return@launch
            }

            saved.onSuccess { updated ->
                if (updated != null) {
                    _ui.update {
                        it.copy(
                            gate = AppGate.Home,
                            busy = false,
                            bioEnvelopePresent = true,
                            bioAvailability = biometricKeyStore.availability(),
                            errorMessage = null,
                            noticeMessage = "已启用生物识别解锁",
                            biometricRequest = null,
                        )
                    }
                } else {
                    _ui.update {
                        it.copy(
                            busy = false,
                            bioAvailability = biometricKeyStore.availability(),
                            errorMessage = "保存生物识别设置失败，请重试",
                        )
                    }
                }
            }.onFailure {
                _ui.update {
                    it.copy(
                        busy = false,
                        bioAvailability = biometricKeyStore.availability(),
                        errorMessage = "保存生物识别设置失败，请重试",
                    )
                }
            }
        }
    }

    private fun finishBiometricUnlock(active: ActiveBiometric, cipher: Cipher) {
        val token = active.token
        viewModelScope.launch {
            val result: Result<ByteArray> = withContext(Dispatchers.Default) {
                val stateNow = withContext(Dispatchers.IO) { vaultManager.loadState() }
                val keyring = (stateNow as? KeyringLoadResult.Ready)?.keyring
                val envelope = keyring?.biometric
                if (keyring == null || envelope == null) {
                    return@withContext Result.failure(IllegalStateException("生物识别信封不存在"))
                }
                try {
                    val plain = biometricKeyStore.completeDecrypt(
                        cipher = cipher,
                        ciphertext = envelope.ciphertext,
                        aad = VaultEnvelopes.bioAad(keyring.vaultId),
                    )
                    if (plain.size != MASTER_KEY_BYTES) {
                        SecretBytes.zero(plain)
                        Result.failure(IllegalStateException("主密钥长度异常"))
                    } else {
                        Result.success(plain)
                    }
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }

            if (token != attemptToken) {
                result.getOrNull()?.let { SecretBytes.zero(it) }
                return@launch
            }
            val master = result.getOrNull()
            if (master == null) {
                _ui.update {
                    it.copy(
                        busy = false,
                        bioAvailability = biometricKeyStore.availability(),
                        errorMessage = "生物识别解锁未完成，请重试或改用 PIN",
                    )
                }
                return@launch
            }

            withContext(Dispatchers.IO) {
                runCatching { lockoutStore.save(LockoutPolicy.onSuccess()) }
            }
            if (token != attemptToken) {
                SecretBytes.zero(master)
                return@launch
            }

            try {
                session.unlockForUi(master)
            } finally {
                SecretBytes.zero(master)
            }
            lockoutState = LockoutState()
            _ui.update {
                it.copy(
                    gate = AppGate.Home,
                    busy = false,
                    pinLength = 0,
                    errorMessage = null,
                    noticeMessage = null,
                    lockoutRemainingSec = 0L,
                    bioAvailability = biometricKeyStore.availability(),
                    biometricRequest = null,
                )
            }
        }
    }

    fun onDisableBiometric() {
        val state = _ui.value
        if (state.gate != AppGate.Home || state.busy) return
        _ui.update { it.copy(busy = true, errorMessage = null, noticeMessage = null) }

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val loaded = vaultManager.loadState()
                    if (loaded is KeyringLoadResult.Ready && loaded.keyring.biometric != null) {
                        vaultManager.removeBiometricEnvelope()
                    }
                    runCatching { biometricKeyStore.deleteKey() }
                    vaultManager.loadState()
                }
            }
            result.onSuccess { stateNow ->
                val present = (stateNow as? KeyringLoadResult.Ready)?.keyring?.biometric != null
                _ui.update {
                    it.copy(
                        busy = false,
                        bioEnvelopePresent = present,
                        bioAvailability = biometricKeyStore.availability(),
                        noticeMessage = if (present) "关闭失败，请重试" else "已关闭生物识别解锁",
                        errorMessage = null,
                    )
                }
            }.onFailure {
                _ui.update {
                    it.copy(
                        busy = false,
                        bioAvailability = biometricKeyStore.availability(),
                        errorMessage = "关闭生物识别解锁失败，请重试",
                    )
                }
            }
        }
    }

    private fun friendlyError(error: Throwable): String = when (error) {
        is IOException -> "写入本机存储失败，请检查可用空间后重试"
        else -> "操作未完成，请重试"
    }

    override fun onCleared() {
        pinBuffer.fill('\u0000')
        firstSetupPin?.fill('\u0000')
        firstSetupPin = null
        activeBiometric = null
        super.onCleared()
    }
}
