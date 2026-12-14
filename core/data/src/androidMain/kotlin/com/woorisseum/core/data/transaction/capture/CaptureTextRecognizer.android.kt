package com.woorisseum.core.data.transaction.capture

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 번들 한국어 모델이라 첫 사용에도 별도 모델 다운로드가 필요 없다. */
internal actual suspend fun recognizeCaptureText(jpeg: ByteArray): List<CaptureTextLine> {
    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw CaptureOcrException()
    val recognizer = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    return suspendCancellableCoroutine { continuation ->
        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                try {
                    if (continuation.isActive) {
                        if (!task.isSuccessful) continuation.resumeWithException(CaptureOcrException())
                        else continuation.resume(task.result.textBlocks.flatMap { block -> block.lines.mapNotNull { line ->
                            val rect = line.boundingBox ?: return@mapNotNull null
                            CaptureTextLine(line.text, rect.left.toFloat() / bitmap.width, rect.top.toFloat() / bitmap.height,
                                rect.width().toFloat() / bitmap.width, rect.height().toFloat() / bitmap.height)
                        } })
                    }
                } finally { recognizer.close(); bitmap.recycle() }
            }
        } catch (_: IllegalArgumentException) {
            recognizer.close(); bitmap.recycle()
            if (continuation.isActive) continuation.resumeWithException(CaptureOcrException())
        }
        // 취소 시 SDK 작업의 완료까지 비트맵은 유지하고, 완료 콜백에서 자원을 해제한다.
    }
}
