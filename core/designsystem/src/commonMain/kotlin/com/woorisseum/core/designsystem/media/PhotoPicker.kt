package com.woorisseum.core.designsystem.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

/** 사진은 지연 읽기하며 UI 경계 밖에 플랫폼 URI를 노출하지 않는다. */
interface PhotoSource { suspend fun read(): PickedPhoto; fun discard() {} }
data class PickedPhoto(val bytes: ByteArray, val name: String, val mimeType: String)
enum class PhotoReadFailure { TooLarge, Unavailable, Unsupported }
class PhotoReadException(val reason: PhotoReadFailure) : Exception()
object PhotoPickerLimits { const val PHOTO_COUNT = 10; const val PHOTO_BYTES = 20L * 1024 * 1024 }

@Composable
expect fun rememberPhotoPicker(onPicked: (List<PhotoSource>) -> Unit, onFailure: () -> Unit, maxImages: Int = 10): (Int) -> Unit
@Composable
expect fun rememberPhotoCamera(onPicked: (PhotoSource?) -> Unit, onFailure: () -> Unit): () -> Unit
expect fun decodePhotoImage(bytes: ByteArray, maxDimension: Int): ImageBitmap?
expect fun prepareOcrImage(bytes: ByteArray): ByteArray?

internal fun photoMimeType(bytes: ByteArray): String? = when {
    bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "image/jpeg"
    bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) -> "image/png"
    bytes.size >= 12 && bytes.copyOfRange(4, 8).decodeToString() == "ftyp" &&
        bytes.copyOfRange(8, minOf(bytes.size, 64)).decodeToString().let { text ->
            listOf("heic", "heix", "hevc", "hevx", "mif1", "msf1").any { it in text }
        } -> "image/heic"
    else -> null
}
