package com.storm.shijuan.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 凭据加密底层接口：
 * - 生产环境默认严格使用 [AndroidKeyStoreBackend]（无硬编码密钥回退、失败绝不降级明文）
 * - JVM 单元测试通过 [SecureStore.setBackendForTest] 显式注入独立 Fake 后端
 */
interface SecureStoreBackend {
    fun getSecretKey(): SecretKey
}

/** 生产环境唯一默认实现：仅使用系统 AndroidKeyStore 硬件/系统级 AES-256 GCM 密钥 */
object AndroidKeyStoreBackend : SecureStoreBackend {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "slim_secure_cookie_key_v1"

    override fun getSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        if (!ks.containsAlias(KEY_ALIAS)) {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            kg.init(spec)
            kg.generateKey()
        }
        return (ks.getKey(KEY_ALIAS, null) as? SecretKey)
            ?: throw SecurityException("AndroidKeyStore 未返回有效密钥")
    }
}

/** 凭据加密失败异常（禁止静默回退明文） */
class SecureStoreException(message: String, cause: Throwable? = null) : SecurityException(message, cause)

/**
 * Android Keystore 保护的安全凭据存储（严格 Fail-Closed）：
 * - 生产环境绝不使用硬编码密钥，加密失败直接抛出 [SecureStoreException]，不落盘明文
 * - 解密保留对旧版无前缀明文数据的透明读取兼容，避免升级后已有 Cookie 失效
 */
object SecureStore {
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH = 128
    const val PREFIX = "enc_v1:"

    @Volatile
    private var backend: SecureStoreBackend = AndroidKeyStoreBackend

    /** 仅供单元测试注入测试专用加密后端 */
    internal fun setBackendForTest(customBackend: SecureStoreBackend) {
        backend = customBackend
    }

    /** 恢复生产环境 AndroidKeyStore 默认后端 */
    internal fun resetBackend() {
        backend = AndroidKeyStoreBackend
    }

    private fun encodeBase64(bytes: ByteArray): String =
        try {
            java.util.Base64.getEncoder().encodeToString(bytes)
        } catch (_: Throwable) {
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        }

    private fun decodeBase64(str: String): ByteArray =
        try {
            java.util.Base64.getDecoder().decode(str)
        } catch (_: Throwable) {
            android.util.Base64.decode(str, android.util.Base64.NO_WRAP)
        }

    /**
     * 加密敏感文本（如 Cookie、云同步码、WebDAV 密码）。
     * 失败时抛出 [SecureStoreException]，绝不返回明文。
     */
    @Throws(SecureStoreException::class)
    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val key = backend.getSecretKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + cipherBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
            PREFIX + encodeBase64(combined)
        } catch (t: Throwable) {
            throw SecureStoreException("系统密钥库不可用，凭据加密失败", t)
        }
    }

    /** 以 Result 形式加密敏感文本，便于调用方按需处理失败并拒绝落盘明文 */
    fun encryptResult(plainText: String): Result<String> = runCatching { encrypt(plainText) }

    /** 解密敏感文本；若为旧版无前缀明文则直接返回原文以平滑兼容迁移 */
    fun decrypt(cipherText: String): String {
        if (!cipherText.startsWith(PREFIX)) return cipherText
        val base64Data = cipherText.removePrefix(PREFIX)
        return runCatching {
            val combined = decodeBase64(base64Data)
            if (combined.size <= GCM_IV_LENGTH) return ""
            val iv = ByteArray(GCM_IV_LENGTH)
            val encryptedBytes = ByteArray(combined.size - GCM_IV_LENGTH)
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH)
            System.arraycopy(combined, GCM_IV_LENGTH, encryptedBytes, 0, encryptedBytes.size)

            val key = backend.getSecretKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)
            String(cipher.doFinal(encryptedBytes), StandardCharsets.UTF_8)
        }.getOrDefault("")
    }
}
