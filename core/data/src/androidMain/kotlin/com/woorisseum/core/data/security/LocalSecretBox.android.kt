package com.woorisseum.core.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal actual class LocalSecretBox actual constructor() {
    private val alias = "com.woorisseum.local-data.v1"
    @Synchronized private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw LocalCryptoException()
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        // Android 12~14의 잠금 변경 시 키 삭제 버그를 피한다. 15부터 안전하게 적용한다.
        if (Build.VERSION.SDK_INT >= 35) spec.setUnlockedDeviceRequired(true)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec.build()) }.generateKey()
    }
    actual fun seal(value: ByteArray, purpose: String): ByteArray = protect {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true)); cipher.updateAAD(purpose.toByteArray())
        secretHeader + byteArrayOf(1) + cipher.iv + cipher.doFinal(value)
    }
    actual fun open(value: ByteArray, purpose: String): ByteArray = protect {
        if (!isLocalCiphertext(value) || value[4] != 1.toByte() || value.size < 33) throw LocalCryptoException()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, value.copyOfRange(5,17)))
        cipher.updateAAD(purpose.toByteArray()); cipher.doFinal(value.copyOfRange(17,value.size))
    }
    private inline fun <T> protect(block: () -> T): T = try { block() }
        catch (_: GeneralSecurityException) { throw LocalCryptoException() }
        catch (_: java.io.IOException) { throw LocalCryptoException() }
        catch (_: IllegalArgumentException) { throw LocalCryptoException() }
}
