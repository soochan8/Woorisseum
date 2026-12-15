package com.woorisseum.core.designsystem.media

import androidx.compose.runtime.*
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.*
import platform.UIKit.*
import platform.Foundation.NSData
import platform.darwin.NSObject
import platform.posix.memcpy

/** 카메라 원본을 사진 보관함에 추가하지 않고 OCR용 메모리 입력으로 전달한다. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Composable
actual fun rememberPhotoCamera(onPicked: (PhotoSource?) -> Unit, onFailure: () -> Unit): () -> Unit {
    val controller = LocalUIViewController.current
    val picked by rememberUpdatedState(onPicked)
    val failure by rememberUpdatedState(onFailure)
    val delegate = remember { object : NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {
        override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
            picker.dismissViewControllerAnimated(true) { picked(null) }
        }
        override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
            val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
            val data = image?.let { UIImageJPEGRepresentation(it, 0.92) }
            if (data == null || data.length == 0uL || data.length > PhotoPickerLimits.PHOTO_BYTES.toULong()) {
                picker.dismissViewControllerAnimated(true) { failure() }
                return
            }
            val bytes = data.cameraBytes()
            picker.dismissViewControllerAnimated(true) { picked(object : PhotoSource {
                override suspend fun read() = PickedPhoto(bytes, "receipt.jpg", "image/jpeg")
            }) }
        }
    } }
    return remember(controller, delegate) { {
        if (!UIImagePickerController.isSourceTypeAvailable(UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera) || controller.presentedViewController != null) failure()
        else {
            val picker = UIImagePickerController().apply { sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera }
            picker.delegate = delegate
            controller.presentViewController(picker, true, null)
        }
    } }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.cameraBytes() = ByteArray(length.toInt()).also { result ->
    result.usePinned { memcpy(it.addressOf(0), bytes, length) }
}
