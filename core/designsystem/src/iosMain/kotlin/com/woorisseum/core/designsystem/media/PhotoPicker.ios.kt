package com.woorisseum.core.designsystem.media

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.*
import kotlinx.coroutines.suspendCancellableCoroutine
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import platform.Foundation.*
import platform.PhotosUI.*
import platform.UIKit.*
import platform.CoreGraphics.*
import platform.posix.memcpy
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Composable
actual fun rememberPhotoPicker(onPicked: (List<PhotoSource>) -> Unit, onFailure: () -> Unit, maxImages: Int): (Int) -> Unit {
    val controller = LocalUIViewController.current
    val picked by rememberUpdatedState(onPicked)
    val failure by rememberUpdatedState(onFailure)
    val delegate = remember { object : NSObject(), PHPickerViewControllerDelegateProtocol {
        override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
            val sources = didFinishPicking.filterIsInstance<PHPickerResult>().map { result ->
                val provider = result.itemProvider
                object : PhotoSource {
                    override suspend fun read(): PickedPhoto = suspendCancellableCoroutine { continuation ->
                        val type = provider.registeredTypeIdentifiers.filterIsInstance<String>().firstOrNull {
                            it in listOf("public.jpeg", "public.png", "public.heic", "public.heif")
                        } ?: "public.image"
                        provider.loadFileRepresentationForTypeIdentifier(type) { url, _ ->
                            if (!continuation.isActive) return@loadFileRepresentationForTypeIdentifier
                            try {
                                val path = url?.path ?: throw PhotoReadException(PhotoReadFailure.Unavailable)
                                val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, null)
                                val size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0
                                if (size > PhotoPickerLimits.PHOTO_BYTES) throw PhotoReadException(PhotoReadFailure.TooLarge)
                                val data = NSData.create(contentsOfFile = path) ?: throw PhotoReadException(PhotoReadFailure.Unavailable)
                                if (data.length > PhotoPickerLimits.PHOTO_BYTES.toULong()) throw PhotoReadException(PhotoReadFailure.TooLarge)
                                val bytes = data.toPhotoBytes()
                                val input = PickedPhoto(bytes, provider.suggestedName.orEmpty(),
                                    photoMimeType(bytes) ?: throw PhotoReadException(PhotoReadFailure.Unsupported))
                                if (continuation.isActive) continuation.resume(input)
                            } catch (error: PhotoReadException) {
                                if (continuation.isActive) continuation.resumeWithException(error)
                            }
                        }
                    }
                }
            }
            picker.dismissViewControllerAnimated(true) { picked(sources) }
        }
    } }
    return remember(controller, delegate) { { remaining ->
        if (remaining <= 0 || controller.presentedViewController != null) failure()
        else {
            val configuration = PHPickerConfiguration().apply {
                selectionLimit = remaining.toLong()
                filter = PHPickerFilter.imagesFilter
                selection = PHPickerConfigurationSelectionOrdered
            }
            val picker = PHPickerViewController(configuration)
            picker.delegate = delegate
            controller.presentViewController(picker, true, null)
        }
    } }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun decodePhotoImage(bytes: ByteArray, maxDimension: Int): ImageBitmap? = autoreleasepool {
    if (bytes.isEmpty()) return@autoreleasepool null
    val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    val image = UIImage.imageWithData(data) ?: return@autoreleasepool null
    val size = image.size.useContents { width to height }
    if (size.first <= 0 || size.second <= 0) return@autoreleasepool null
    val scale = minOf(1.0, maxDimension / maxOf(size.first, size.second))
    val target = CGSizeMake(size.first * scale, size.second * scale)
    UIGraphicsBeginImageContextWithOptions(target, false, 1.0)
    try {
        image.drawInRect(CGRectMake(0.0, 0.0, size.first * scale, size.second * scale))
        val small = UIGraphicsGetImageFromCurrentImageContext() ?: return@autoreleasepool null
        val jpeg = UIImageJPEGRepresentation(small, 0.9) ?: return@autoreleasepool null
        Image.makeFromEncoded(jpeg.toPhotoBytes()).toComposeImageBitmap()
    } finally { UIGraphicsEndImageContext() }
}
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun NSData.toPhotoBytes() = ByteArray(length.toInt()).also { output ->
    if (output.isNotEmpty()) output.usePinned { memcpy(it.addressOf(0), bytes, length) }
}

actual fun prepareOcrImage(bytes: ByteArray): ByteArray? {
    val bitmap = decodePhotoImage(bytes, 2400) ?: return null
    val image = Image.makeFromBitmap(bitmap.asSkiaBitmap())
    return try {
        val data = image.encodeToData(EncodedImageFormat.JPEG, 92) ?: return null
        try { data.bytes } finally { data.close() }
    } finally { image.close() }
}
