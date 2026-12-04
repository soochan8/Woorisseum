package com.woorisseum.feature.transaction.card.material

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import com.woorisseum.core.domain.transaction.card.material.CardPhotoInput

/** 플랫폼 선택 결과는 지연 읽기 경계로 넘겨 원본 여러 장을 한꺼번에 메모리에 올리지 않는다. */
internal interface CardPhotoSource { suspend fun read(): CardPhotoInput }
internal enum class PhotoReadFailure { TooLarge, Unavailable, Unsupported }
internal class PhotoReadException(val reason: PhotoReadFailure) : Exception()

@Composable
internal expect fun rememberCardPhotoPicker(onPicked: (List<CardPhotoSource>) -> Unit, onFailure: () -> Unit): (Int) -> Unit
internal expect fun decodeMaterialImage(bytes: ByteArray, maxDimension: Int): ImageBitmap?

internal fun materialMimeType(bytes: ByteArray): String? = when {
    bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "image/jpeg"
    bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) -> "image/png"
    bytes.size >= 12 && bytes.copyOfRange(4, 8).decodeToString() == "ftyp" &&
        bytes.copyOfRange(8, minOf(bytes.size, 64)).decodeToString().let { text ->
            listOf("heic", "heix", "hevc", "hevx", "mif1", "msf1").any { it in text }
        } -> "image/heic"
    else -> null
}
