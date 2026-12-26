package com.privatevault.player.crypto

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 密钥环的业务入口：创建保险库、PIN 解包、维护生物识别信封。
 * 这里不持有主密钥；解密得到的主密钥由调用方交给 VaultSessionManager 后立即清零。
 */
@Singleton
class VaultManager @Inject constructor(
    private val pinKdf: PinKdf,
    private val store: VaultCredentialStore,
) {
    fun loadState(): KeyringLoadResult = store.load()

    /**
     * 首次创建保险库：生成随机主密钥 M 和随机 vaultId，仅保存 PIN 信封。
     * 返回的 M 由调用方接管并清零；若已有保险库或密钥文件损坏则抛出异常，不覆盖原文件。
     */
    @Synchronized
    fun createVault(pin: CharArray): ByteArray {
        require(VaultEnvelopes.isValidPin(pin)) { "PIN 必须为 6–12 位数字" }
        require(store.load() is KeyringLoadResult.Missing) { "保险库已存在，或密钥文件损坏" }

        val vaultId = VaultEnvelopes.newVaultId()
        val masterKey = VaultEnvelopes.newMasterKey()
        try {
            val pinEnvelope = VaultEnvelopes.sealPin(
                pin = pin,
                masterKey = masterKey,
                vaultId = vaultId,
                kdf = pinKdf,
                iterations = Pbkdf2PinKdf.DEFAULT_ITERATIONS,
            )
            store.save(VaultKeyring(vaultId = vaultId, pin = pinEnvelope, biometric = null))
            return masterKey
        } catch (t: Throwable) {
            SecretBytes.zero(masterKey)
            throw t
        }
    }

    /** PIN 错误或信封损坏时返回 null。 */
    fun unlockWithPin(pin: CharArray, keyring: VaultKeyring): ByteArray? =
        VaultEnvelopes.openPin(pin, keyring.pin, keyring.vaultId, pinKdf)

    /** 保存或替换生物识别信封；只在当前保险库存在且信封长度合法时成功。 */
    @Synchronized
    fun saveBiometricEnvelope(envelope: BiometricEnvelope): VaultKeyring? {
        require(VaultEnvelopes.validateBiometricEnvelope(envelope)) { "生物识别信封长度异常" }
        val current = store.load() as? KeyringLoadResult.Ready ?: return null
        val updated = current.keyring.copy(biometric = envelope)
        store.save(updated)
        return updated
    }

    @Synchronized
    fun removeBiometricEnvelope(): VaultKeyring? {
        val current = store.load() as? KeyringLoadResult.Ready ?: return null
        if (current.keyring.biometric == null) return current.keyring
        val updated = current.keyring.copy(biometric = null)
        store.save(updated)
        return updated
    }
}
