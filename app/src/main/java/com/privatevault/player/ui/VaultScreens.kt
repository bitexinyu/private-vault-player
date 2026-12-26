package com.privatevault.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.privatevault.player.R
import com.privatevault.player.crypto.BiometricAvailability
import com.privatevault.player.crypto.PIN_MAX_LENGTH
import com.privatevault.player.crypto.PIN_MIN_LENGTH
import java.util.Locale

private val KEYPAD_ROWS = listOf(
    listOf("1", "2", "3"),
    listOf("4", "5", "6"),
    listOf("7", "8", "9"),
    listOf("", "0", "⌫"),
)

@Composable
internal fun LoadingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark(size = 58.dp)
            Spacer(Modifier.height(18.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                color = VaultTeal,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "正在读取本机密钥…",
                style = MaterialTheme.typography.bodyMedium,
                color = VaultMuted,
            )
        }
    }
}

@Composable
internal fun CorruptedScreen(state: LockUiState, viewModel: LockViewModel) {
    ScreenColumn {
        Spacer(Modifier.height(24.dp))
        BrandMark(size = 58.dp)
        Spacer(Modifier.height(10.dp))
        BrandWordmark()
        Spacer(Modifier.height(4.dp))
        Text(
            text = "密钥文件需要检查",
            style = MaterialTheme.typography.headlineMedium,
            color = VaultText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "应用检测到本机密钥环不完整或已损坏。为避免覆盖原有数据，没有自动重建保险库。",
            style = MaterialTheme.typography.bodyMedium,
            color = VaultMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = VaultSurface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("可以这样处理", style = MaterialTheme.typography.titleMedium, color = VaultText)
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "1. 先点击下方“重试读取”，排除偶发的读取失败。\n" +
                        "2. 仍失败时，不要继续反复新建；保留当前应用数据。\n" +
                        "3. 后续阶段会提供 .vault 备份恢复。当前阶段若确认没有可恢复的数据，可在系统“应用信息”中清除本应用数据后重新创建保险库（原有数据会丢失）。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultMuted,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        PrimaryActionButton(
            label = "重试读取",
            enabled = true,
            loading = state.gate == AppGate.Loading,
            onClick = viewModel::retryLoad,
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
internal fun SetupScreen(state: LockUiState, viewModel: LockViewModel) {
    val confirming = state.setupStep == SetupStep.Confirm
    BackHandler(enabled = confirming && !state.busy) {
        viewModel.onSetupBack()
    }

    ScreenColumn {
        Spacer(Modifier.height(10.dp))
        BrandMark(size = 54.dp)
        Spacer(Modifier.height(8.dp))
        BrandWordmark()
        Spacer(Modifier.height(2.dp))
        Text(
            text = "创建私密保险库",
            style = MaterialTheme.typography.headlineMedium,
            color = VaultText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (confirming) {
                "再输入一次，确认没有按错。"
            } else {
                "设置一个只属于你的 PIN，用来派生加密主密钥的密钥。"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = VaultMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        StepIndicator(confirming = confirming)
        Spacer(Modifier.height(14.dp))
        PinDots(count = state.pinLength)
        Spacer(Modifier.height(6.dp))
        PinHelperText(count = state.pinLength)
        Spacer(Modifier.height(8.dp))
        MessageArea(state)
        Spacer(Modifier.height(8.dp))
        PinKeypad(
            enabled = !state.busy,
            onDigit = viewModel::onDigit,
            onBackspace = viewModel::onBackspace,
        )
        Spacer(Modifier.height(12.dp))
        PrimaryActionButton(
            label = if (confirming) "创建保险库" else "下一步",
            enabled = state.pinLength >= PIN_MIN_LENGTH && !state.busy,
            loading = state.busy,
            onClick = viewModel::onSubmit,
        )
        if (confirming && !state.busy) {
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = viewModel::onSetupBack) {
                Text("返回重设 PIN", color = VaultMuted)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "PIN 为 6–12 位数字，只保存在这台设备上，应用没有找回通道。忘记 PIN 且生物识别失效时，只能依赖你主动导出的加密备份（阶段 5 提供）。",
            style = MaterialTheme.typography.bodySmall,
            color = VaultMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
internal fun UnlockScreen(state: LockUiState, viewModel: LockViewModel) {
    val locked = state.lockoutRemainingSec > 0L
    val inputEnabled = !state.busy && !locked
    val bioReady = state.bioEnvelopePresent && state.bioAvailability == BiometricAvailability.READY

    ScreenColumn {
        Spacer(Modifier.height(10.dp))
        BrandMark(size = 54.dp)
        Spacer(Modifier.height(8.dp))
        BrandWordmark()
        Spacer(Modifier.height(2.dp))
        Text(
            text = "保险库已锁定",
            style = MaterialTheme.typography.headlineMedium,
            color = VaultText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "输入 PIN 解锁。所有密钥与数据只留在本机，应用没有网络权限。",
            style = MaterialTheme.typography.bodyMedium,
            color = VaultMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        PinDots(count = state.pinLength)
        Spacer(Modifier.height(6.dp))
        PinHelperText(count = state.pinLength)
        if (locked) {
            Spacer(Modifier.height(8.dp))
            LockoutBanner(seconds = state.lockoutRemainingSec)
        }
        Spacer(Modifier.height(6.dp))
        MessageArea(state)
        Spacer(Modifier.height(8.dp))
        PinKeypad(
            enabled = inputEnabled,
            onDigit = viewModel::onDigit,
            onBackspace = viewModel::onBackspace,
        )
        Spacer(Modifier.height(12.dp))
        PrimaryActionButton(
            label = "解锁",
            enabled = state.pinLength >= PIN_MIN_LENGTH && inputEnabled,
            loading = state.busy,
            onClick = viewModel::onSubmit,
        )
        Spacer(Modifier.height(10.dp))

        if (bioReady) {
            SecondaryActionButton(
                label = if (state.busy) "正在验证…" else "使用指纹或面容解锁",
                enabled = !state.busy && !locked,
                onClick = viewModel::startBiometricUnlock,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "生物识别只用于解封主密钥；PIN 始终可以作为备用方式。",
                style = MaterialTheme.typography.bodySmall,
                color = VaultMuted,
                textAlign = TextAlign.Center,
            )
        } else if (state.bioEnvelopePresent) {
            Text(
                text = "生物识别解锁：${biometricAvailabilityHint(state.bioAvailability)}使用 PIN 解锁后，可在主页关闭并重新启用。",
                style = MaterialTheme.typography.bodySmall,
                color = VaultMuted,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = "尚未启用生物识别解锁。解锁后可在主页开启。",
                style = MaterialTheme.typography.bodySmall,
                color = VaultMuted,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "切到后台再回来，会自动重新锁定。",
            style = MaterialTheme.typography.bodySmall,
            color = VaultMuted.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
internal fun HomeScreen(state: LockUiState, viewModel: LockViewModel) {
    val bioHint = biometricAvailabilityHint(state.bioAvailability)

    ScreenColumn {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandMark(size = 46.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "夜匣",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = VaultText,
                    letterSpacing = 2.sp,
                )
                Text(
                    text = "保险库已解锁 · 阶段 2",
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultMuted,
                )
            }
            Surface(
                shape = RoundedCornerShape(percent = 50),
                color = Color(0xFF12332F),
            ) {
                Text(
                    text = "已解锁",
                    style = MaterialTheme.typography.labelSmall,
                    color = VaultTeal,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(23.dp),
            color = VaultSurface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    text = "本机隐私基线已生效",
                    style = MaterialTheme.typography.titleMedium,
                    color = VaultText,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "主密钥由 PIN 派生密钥与系统生物识别共同保护。应用没有网络权限，已关闭系统自动备份，并屏蔽截屏、录屏和最近任务预览。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultMuted,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        SecurityStatusCard(
            title = "安全状态",
            items = listOf(
                StatusItem("PIN 解锁", "已启用", true),
                StatusItem("生物识别解锁", if (state.bioEnvelopePresent) "已启用" else "未启用", state.bioEnvelopePresent),
                StatusItem("后台返回自动锁定", "已启用", true),
                StatusItem("截屏 / 录屏 / 最近任务预览", "已屏蔽", true),
                StatusItem("网络权限", "未申请", true),
                StatusItem("系统自动备份", "已关闭", true),
            ),
        )

        Spacer(Modifier.height(10.dp))
        MessageArea(state)
        Spacer(Modifier.height(10.dp))

        PrimaryActionButton(
            label = "立即锁定",
            enabled = !state.busy,
            loading = false,
            onClick = viewModel::lockNow,
        )
        Spacer(Modifier.height(10.dp))

        if (state.bioEnvelopePresent) {
            SecondaryActionButton(
                label = "关闭生物识别解锁",
                enabled = !state.busy,
                onClick = viewModel::onDisableBiometric,
            )
            if (state.bioAvailability != BiometricAvailability.READY) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "当前系统状态：$bioHint 可先关闭生物识别解锁，录入或恢复后再回来重新启用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultMuted,
                    textAlign = TextAlign.Center,
                )
            } else {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "如需重新录入指纹或面容，请先关闭，再重新启用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultMuted,
                    textAlign = TextAlign.Center,
                )
            }
        } else if (state.bioAvailability == BiometricAvailability.READY) {
            SecondaryActionButton(
                label = "启用生物识别解锁",
                enabled = !state.busy,
                onClick = viewModel::startEnableBiometric,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "启用后，解锁页会出现“使用指纹或面容解锁”按钮。",
                style = MaterialTheme.typography.bodySmall,
                color = VaultMuted,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = "生物识别解锁：$bioHint",
                style = MaterialTheme.typography.bodySmall,
                color = VaultMuted,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "阶段 2 已完成：分块 AES-GCM 加密、SQLCipher + Room、加密缩略图与字幕、SAF 导入、私密相册网格。阶段 3 起接入边解密边播放的播放器与后台播放。",
            style = MaterialTheme.typography.bodySmall,
            color = VaultMuted.copy(alpha = 0.85f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
    }
}

// -------------------------------------------------------------------- 通用组件

@Composable
private fun ScreenColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
internal fun BrandWordmark() {
    Text(
        text = "夜匣",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = VaultTeal,
        letterSpacing = 4.sp,
    )
}

@Composable
internal fun BrandMark(size: Dp) {
    Image(
        painter = painterResource(R.drawable.ic_brand_mark),
        contentDescription = null,
        modifier = Modifier.size(size),
    )
}

@Composable
private fun StepIndicator(confirming: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StepChip(text = "1  设置 PIN", active = !confirming, done = false)
        StepChip(text = "2  确认 PIN", active = confirming, done = false)
    }
}

@Composable
private fun StepChip(text: String, active: Boolean, done: Boolean) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = if (active) Color(0xFF123B3A) else VaultSurface,
        border = BorderStroke(1.dp, if (active) VaultTeal.copy(alpha = 0.55f) else VaultOutline),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) VaultTeal else VaultMuted,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun PinDots(count: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(PIN_MAX_LENGTH) { index ->
            val filled = index < count
            Box(
                modifier = Modifier
                    .size(if (filled) 12.dp else 10.dp)
                    .clip(CircleShape)
                    .background(if (filled) VaultTeal else VaultSurfaceHigh)
                    .border(1.dp, if (filled) VaultTeal else VaultOutline, CircleShape),
            )
        }
    }
}

@Composable
private fun PinHelperText(count: Int) {
    Text(
        text = if (count == 0) {
            "请输入 $PIN_MIN_LENGTH–$PIN_MAX_LENGTH 位数字 PIN"
        } else {
            "已输入 $count 位"
        },
        style = MaterialTheme.typography.bodySmall,
        color = VaultMuted,
    )
}

@Composable
private fun MessageArea(state: LockUiState) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        val error = state.errorMessage
        val notice = state.noticeMessage
        when {
            error != null -> Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = VaultError,
                textAlign = TextAlign.Center,
            )

            notice != null -> Text(
                text = notice,
                style = MaterialTheme.typography.bodyMedium,
                color = VaultTeal,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LockoutBanner(seconds: Long) {
    val minutes = seconds / 60L
    val rest = seconds % 60L
    val formatted = String.format(Locale.ROOT, "%02d:%02d", minutes, rest)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF35151A),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = "PIN 已锁定，还需等待 $formatted",
            style = MaterialTheme.typography.labelMedium,
            color = VaultError,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PinKeypad(
    enabled: Boolean,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KEYPAD_ROWS.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(Modifier.weight(1f).height(54.dp))
                        "⌫" -> KeypadButton(
                            text = key,
                            enabled = enabled,
                            onClick = onBackspace,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { contentDescription = "删除一位" },
                        )

                        else -> KeypadButton(
                            text = key,
                            enabled = enabled,
                            onClick = { onDigit(key[0]) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KeypadButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(54.dp),
        shape = RoundedCornerShape(17.dp),
        color = VaultSurface,
        contentColor = if (enabled) VaultText else VaultMuted.copy(alpha = 0.45f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun PrimaryActionButton(
    label: String,
    enabled: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(17.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = VaultTeal,
            contentColor = VaultOnTeal,
            disabledContainerColor = VaultSurfaceHigh,
            disabledContentColor = VaultMuted,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = VaultTeal,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "正在验证…",
                style = MaterialTheme.typography.labelLarge,
            )
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun SecondaryActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp),
        shape = RoundedCornerShape(17.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) VaultTeal.copy(alpha = 0.65f) else VaultOutline,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = VaultTeal,
            disabledContentColor = VaultMuted.copy(alpha = 0.6f),
        ),
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
        )
    }
}

private data class StatusItem(
    val label: String,
    val value: String,
    val highlight: Boolean,
)

@Composable
private fun SecurityStatusCard(title: String, items: List<StatusItem>) {
    Surface(
        shape = RoundedCornerShape(23.dp),
        color = VaultSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = VaultText,
            )
            Spacer(Modifier.height(13.dp))
            items.forEachIndexed { index, item ->
                if (index > 0) Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (item.highlight) VaultTeal else VaultMuted.copy(alpha = 0.55f)),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = VaultText,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = item.value,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (item.highlight) VaultTeal else VaultMuted,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}
