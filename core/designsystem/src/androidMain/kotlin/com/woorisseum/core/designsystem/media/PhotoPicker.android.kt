package com.woorisseum.core.designsystem.media

import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.ByteArrayOutputStream
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Bitmap
import android.media.ExifInterface
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
actual fun rememberPhotoPicker(onPicked: (List<PhotoSource>) -> Unit, onFailure: () -> Unit, maxImages: Int): (Int) -> Unit {
    val context = LocalContext.current.applicationContext
    val picked by rememberUpdatedState(onPicked)
    val failure by rememberUpdatedState(onFailure)
    val onUris: (List<android.net.Uri>) -> Unit = { uris ->
        picked(uris.distinct().map { uri -> object : PhotoSource {
            override suspend fun read(): PickedPhoto = withContext(Dispatchers.IO) {
                try {
                    val resolver = context.contentResolver
                    var name = ""
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            name = cursor.getString(0).orEmpty()
                            if (!cursor.isNull(1) && cursor.getLong(1) > PhotoPickerLimits.PHOTO_BYTES) throw PhotoReadException(PhotoReadFailure.TooLarge)
                        }
                    }
                    val bytes = resolver.openInputStream(uri)?.use { input ->
                        // 상한보다 1바이트까지만 읽어 큰 파일을 통째로 할당하지 않는다.
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), PhotoPickerLimits.PHOTO_BYTES + 1 - out.size()).toInt())
                            if (count < 0) break
                            out.write(buffer, 0, count)
                            if (out.size().toLong() > PhotoPickerLimits.PHOTO_BYTES) throw PhotoReadException(PhotoReadFailure.TooLarge)
                        }
                        out.toByteArray()
                    } ?: throw PhotoReadException(PhotoReadFailure.Unavailable)
                    PickedPhoto(bytes, name, photoMimeType(bytes) ?: throw PhotoReadException(PhotoReadFailure.Unsupported))
                } catch (_: IOException) { throw PhotoReadException(PhotoReadFailure.Unavailable) }
                catch (_: SecurityException) { throw PhotoReadException(PhotoReadFailure.Unavailable) }
            }
        } })
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxImages)) { onUris(it) }
    val singleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { onUris(listOfNotNull(it)) }
    return remember(launcher, singleLauncher) { { remaining ->
        if (remaining <= 0) failure()
        else try {
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (remaining == 1) singleLauncher.launch(request) else launcher.launch(request)
        }
        catch (_: android.content.ActivityNotFoundException) { failure() }
    } }
}

actual fun decodePhotoImage(bytes: ByteArray, maxDimension: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimension) sample *= 2
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val orientation = try { ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        catch (_: IOException) { ExifInterface.ORIENTATION_NORMAL }
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    val oriented = if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (oriented !== bitmap) bitmap.recycle()
    return oriented.asImageBitmap()
}

actual fun prepareOcrImage(bytes: ByteArray): ByteArray? {
    val image = decodePhotoImage(bytes, 2400)?.asAndroidBitmap() ?: return null
    return try { ByteArrayOutputStream().use { output ->
        if (image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, output)) output.toByteArray() else null
    } } finally { image.recycle() }
}
