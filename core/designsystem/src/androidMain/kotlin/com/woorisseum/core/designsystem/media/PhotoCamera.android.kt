package com.woorisseum.core.designsystem.media

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 외부 카메라에는 일회성 URI 권한만 제공하며 읽은 임시 사진은 바로 제거한다. */
@Composable
actual fun rememberPhotoCamera(onPicked: (PhotoSource?) -> Unit, onFailure: () -> Unit): () -> Unit {
    val context = LocalContext.current.applicationContext
    val picked by rememberUpdatedState(onPicked)
    val failure by rememberUpdatedState(onFailure)
    var pending by remember { mutableStateOf<File?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = pending
        pending = null
        if (!success || file == null) { file?.delete(); picked(null) }
        else picked(object : PhotoSource {
            override fun discard() { file.delete() }
            override suspend fun read(): PickedPhoto = withContext(Dispatchers.IO) {
                try {
                    if (file.length() > PhotoPickerLimits.PHOTO_BYTES) throw PhotoReadException(PhotoReadFailure.TooLarge)
                    val bytes = file.inputStream().use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (output.size() <= PhotoPickerLimits.PHOTO_BYTES) {
                            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), PhotoPickerLimits.PHOTO_BYTES + 1 - output.size()).toInt())
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    if (bytes.size > PhotoPickerLimits.PHOTO_BYTES) throw PhotoReadException(PhotoReadFailure.TooLarge)
                    if (bytes.isEmpty()) throw PhotoReadException(PhotoReadFailure.Unavailable)
                    PickedPhoto(bytes, "receipt.jpg", "image/jpeg")
                } catch (_: IOException) { throw PhotoReadException(PhotoReadFailure.Unavailable) }
                finally { discard() }
            }
        })
    }
    DisposableEffect(Unit) { onDispose { pending?.delete() } }
    return remember(launcher, context) { {
        try {
            val directory = File(context.cacheDir, "receipt-camera").apply { mkdirs() }
            directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
            val file = File.createTempFile("receipt-", ".jpg", directory)
            pending?.delete()
            pending = file
            launcher.launch(FileProvider.getUriForFile(context, context.packageName + ".receipt.camera", file))
        } catch (_: IOException) { pending?.delete(); pending = null; failure() }
        catch (_: android.content.ActivityNotFoundException) { pending?.delete(); pending = null; failure() }
        catch (_: SecurityException) { pending?.delete(); pending = null; failure() }
    } }
}
