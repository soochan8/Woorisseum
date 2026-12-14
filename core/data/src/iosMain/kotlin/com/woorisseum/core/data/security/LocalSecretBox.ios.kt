package com.woorisseum.core.data.security

import com.russhwolf.settings.*
import kotlinx.cinterop.*
import platform.CoreCrypto.*
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSLock
import platform.Security.*
import kotlin.io.encoding.Base64

/** CommonCrypto AES-256-CBC + 독립 HMAC-SHA256 키의 Encrypt-then-MAC. 평문 반환 전 MAC을 검증한다. */
@OptIn(ExperimentalForeignApi::class, ExperimentalSettingsApi::class, ExperimentalSettingsImplementation::class)
internal actual class LocalSecretBox actual constructor() {
    // 앱 수명의 singleton이므로 서비스 식별자의 CF 참조도 같은 수명으로 유지한다.
    private val service = CFBridgingRetain("com.woorisseum.local-data.v1")
    private val settings = KeychainSettings(kSecAttrService to service,
        kSecAttrAccessible to kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
    private val lock = NSLock()
    private fun key(create: Boolean): ByteArray {
        lock.lock()
        try {
            val stored = settings.getStringOrNull("key")
            if (stored != null) return Base64.decode(stored).also { if (it.size != 64) throw LocalCryptoException() }
            if (!create) throw LocalCryptoException()
            return random(64).also { settings.putString("key",Base64.encode(it)) }
        } catch (_: IllegalArgumentException) { throw LocalCryptoException() }
        catch (_: IllegalStateException) { throw LocalCryptoException() }
        finally { lock.unlock() }
    }
    private fun random(size: Int) = ByteArray(size).also { bytes -> bytes.usePinned {
        if (SecRandomCopyBytes(kSecRandomDefault,size.toULong(),it.addressOf(0)) != errSecSuccess) throw LocalCryptoException()
    } }
    actual fun seal(value: ByteArray, purpose: String): ByteArray {
        val key = key(true)
        try {
            val iv = random(16)
            val body = secretHeader + byteArrayOf(2) + iv + crypt(value,key,iv,true)
            return body + mac(key, purpose.encodeToByteArray() + body)
        } finally { key.fill(0) }
    }
    actual fun open(value: ByteArray, purpose: String): ByteArray {
        if (!isLocalCiphertext(value) || value[4] != 2.toByte() || value.size < 69) throw LocalCryptoException()
        val key = key(false)
        try {
            val body = value.copyOfRange(0,value.size-32)
            val expected = mac(key,purpose.encodeToByteArray()+body)
            var mismatch = 0
            for (i in expected.indices) mismatch = mismatch or (expected[i].toInt() xor value[body.size+i].toInt())
            if (mismatch != 0) throw LocalCryptoException()
            return crypt(body.copyOfRange(21,body.size),key,body.copyOfRange(5,21),false)
        } finally { key.fill(0) }
    }
    private fun mac(key: ByteArray, data: ByteArray): ByteArray = ByteArray(32).also { out ->
        key.usePinned { k -> data.usePinned { d -> out.usePinned { o ->
            CCHmac(kCCHmacAlgSHA256,k.addressOf(32),32uL,d.addressOf(0),data.size.toULong(),o.addressOf(0))
        } } }
    }
    private fun crypt(value: ByteArray,key: ByteArray,iv: ByteArray,encrypt: Boolean): ByteArray = memScoped {
        val out = ByteArray(value.size+16); val count = alloc<ULongVar>()
        val status = key.usePinned { k -> iv.usePinned { i -> value.usePinned { v -> out.usePinned { o ->
            CCCrypt(if (encrypt) kCCEncrypt else kCCDecrypt,kCCAlgorithmAES128,kCCOptionPKCS7Padding,
                k.addressOf(0),32uL,i.addressOf(0),if (value.isEmpty()) null else v.addressOf(0),value.size.toULong(),
                o.addressOf(0),out.size.toULong(),count.ptr)
        } } } }
        if (status != kCCSuccess) throw LocalCryptoException()
        out.copyOf(count.value.toInt())
    }
}
