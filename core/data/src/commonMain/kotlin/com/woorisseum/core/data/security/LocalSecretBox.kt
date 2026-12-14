package com.woorisseum.core.data.security

/** OS 키 저장소로 보호한 인증 암호문. 키 유실·변조를 평문이나 새 키로 우회하지 않는다. */
internal expect class LocalSecretBox() {
    fun seal(value: ByteArray, purpose: String): ByteArray
    fun open(value: ByteArray, purpose: String): ByteArray
}
internal class LocalCryptoException : Exception()
internal val secretHeader = byteArrayOf(0x57, 0x53, 0x45, 0x31)
internal fun isLocalCiphertext(value: ByteArray) = value.size >= 5 && value.take(4).toByteArray().contentEquals(secretHeader)
