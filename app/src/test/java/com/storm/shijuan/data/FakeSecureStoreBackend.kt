package com.storm.shijuan.data

import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** 仅用于 JVM 单元测试的临时内存密钥后端（不进入正式 Release APK） */
class FakeSecureStoreBackend : SecureStoreBackend {
    private val ephemeralKey: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    override fun getSecretKey(): SecretKey = ephemeralKey
}

/** 模拟系统 Keystore 不可用/异常的测试后端 */
class FailingSecureStoreBackend : SecureStoreBackend {
    override fun getSecretKey(): SecretKey {
        throw IllegalStateException("Simulated AndroidKeyStore failure")
    }
}
