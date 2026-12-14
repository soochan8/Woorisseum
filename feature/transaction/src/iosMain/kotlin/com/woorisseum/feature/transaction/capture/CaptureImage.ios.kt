package com.woorisseum.feature.transaction.capture

import androidx.compose.ui.graphics.asSkiaBitmap
import com.woorisseum.feature.transaction.card.material.decodeMaterialImage
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

internal actual fun prepareCaptureImage(bytes: ByteArray): ByteArray? {
    val bitmap = decodeMaterialImage(bytes, 2400) ?: return null
    val image = Image.makeFromBitmap(bitmap.asSkiaBitmap())
    return try {
        val data = image.encodeToData(EncodedImageFormat.JPEG, 92) ?: return null
        try { data.bytes } finally { data.close() }
    } finally { image.close() }
}
