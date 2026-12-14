package com.woorisseum.core.data.security

import kotlin.io.encoding.Base64

/** 레코드·필드 식별자를 인증 데이터로 묶어 암호문 바꿔치기를 거부한다. */
internal class LocalFieldCipher(private val box: LocalSecretBox) {
    fun seal(value: String?, purpose: String): String? = value?.let {
        "enc:v1:" + Base64.encode(box.seal(it.encodeToByteArray(), purpose))
    }
    fun open(value: String?, purpose: String): String? = value?.let {
        if (!it.startsWith("enc:v1:")) throw LocalCryptoException()
        try { box.open(Base64.decode(it.removePrefix("enc:v1:")), purpose).decodeToString(throwOnInvalidSequence = true) }
        catch (_: IllegalArgumentException) { throw LocalCryptoException() }
    }
}
