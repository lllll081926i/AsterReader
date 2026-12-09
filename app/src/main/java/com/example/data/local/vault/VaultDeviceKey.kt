package com.example.data.local.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface VaultDeviceKey {
    fun encrypt(bytes: ByteArray, create: Boolean): ByteArray
    fun decrypt(bytes: ByteArray): ByteArray
    fun sourceTag(uri: String, create: Boolean = false): String
}

/** 密钥缺失时只允许首次初始化生成，禁止覆盖已有保险库。 */
internal class AndroidVaultDeviceKey(private val prefix: String = "aster.vault") : VaultDeviceKey {
    @Volatile private var cachedStore: KeyStore? = null
    private val cachedKeys = java.util.concurrent.ConcurrentHashMap<String, SecretKey>()

    private fun keyStore(): KeyStore = cachedStore ?: synchronized(this) {
        cachedStore ?: KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.also { cachedStore = it }
    }

    private fun key(alias: String, create: Boolean, hmac: Boolean = false): SecretKey {
        cachedKeys[alias]?.let { return it }
        return synchronized(this) {
            cachedKeys[alias]?.let { return it }
            val store = keyStore()
            (store.getKey(alias, null) as? SecretKey)?.let {
                cachedKeys[alias] = it
                return it
            }
            check(create) { "设备密钥不可用，请从加密导出文件恢复" }
            val algorithm = if (hmac) KeyProperties.KEY_ALGORITHM_HMAC_SHA256 else KeyProperties.KEY_ALGORITHM_AES
            val purpose = if (hmac) KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY else
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            val spec = KeyGenParameterSpec.Builder(alias, purpose).setKeySize(256).setUserAuthenticationRequired(false)
            if (hmac) spec.setDigests(KeyProperties.DIGEST_SHA256)
            else spec.setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            KeyGenerator.getInstance(algorithm, "AndroidKeyStore").apply { init(spec.build()) }.generateKey().also {
                cachedKeys[alias] = it
            }
        }
    }
    private inline fun <T> withKeystoreRetry(alias: String, block: () -> T): T = try {
        block()
    } catch (failure: Exception) {
        if (failure is javax.crypto.AEADBadTagException || failure is IllegalStateException || failure is IllegalArgumentException) {
            throw failure
        }
        cachedKeys.remove(alias)
        cachedStore = null
        block()
    }

    override fun encrypt(bytes: ByteArray, create: Boolean): ByteArray {
        val alias = "$prefix.device.v2"
        return withKeystoreRetry(alias) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(alias, create))
            cipher.updateAAD("aster-device-slot-v2".toByteArray())
            cipher.iv + cipher.doFinal(bytes)
        }
    }
    override fun decrypt(bytes: ByteArray): ByteArray {
        require(bytes.size == 124) { "设备密钥槽损坏" }
        val alias = "$prefix.device.v2"
        return withKeystoreRetry(alias) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(alias, false), GCMParameterSpec(128, bytes.copyOf(12)))
            cipher.updateAAD("aster-device-slot-v2".toByteArray())
            cipher.doFinal(bytes, 12, bytes.size - 12)
        }
    }
    override fun sourceTag(uri: String, create: Boolean): String {
        val alias = "$prefix.source.v2"
        return withKeystoreRetry(alias) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(key(alias, create, true))
            mac.doFinal(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
