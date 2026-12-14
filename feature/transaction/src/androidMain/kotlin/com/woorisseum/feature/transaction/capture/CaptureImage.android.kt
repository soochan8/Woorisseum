package com.woorisseum.feature.transaction.capture

import androidx.compose.ui.graphics.asAndroidBitmap
import com.woorisseum.feature.transaction.card.material.decodeMaterialImage
import java.io.ByteArrayOutputStream

internal actual fun prepareCaptureImage(bytes: ByteArray): ByteArray? {
    val image = decodeMaterialImage(bytes, 2400)?.asAndroidBitmap() ?: return null
    return try { ByteArrayOutputStream().use { output ->
        if (image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, output)) output.toByteArray() else null
    } } finally { image.recycle() }
}
