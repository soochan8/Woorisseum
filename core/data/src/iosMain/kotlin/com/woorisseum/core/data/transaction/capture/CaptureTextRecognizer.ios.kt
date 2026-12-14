package com.woorisseum.core.data.transaction.capture

import kotlinx.cinterop.*
import platform.Foundation.*
import platform.Vision.*

/** Vision은 기기 안에서 실행한다. OCR 좌표의 좌하단 원점을 좌상단 기준으로 바꾼다. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual suspend fun recognizeCaptureText(jpeg: ByteArray): List<CaptureTextLine> = autoreleasepool {
    if (jpeg.isEmpty()) throw CaptureOcrException()
    val data = jpeg.usePinned { NSData.create(bytes = it.addressOf(0), length = jpeg.size.toULong()) }
    val request = VNRecognizeTextRequest().apply {
        recognitionLevel = VNRequestTextRecognitionLevelAccurate
        usesLanguageCorrection = false // 카드명·숫자·가맹점명을 일반 단어로 자동 교정하지 않는다.
    }
    val supported = request.supportedRecognitionLanguagesAndReturnError(null).orEmpty().filterIsInstance<String>()
    val languages = listOf("ko-KR", "en-US").filter { it in supported }
    if ("ko-KR" !in languages) throw CaptureOcrException()
    request.recognitionLanguages = languages
    val handler = VNImageRequestHandler(data = data, options = emptyMap<Any?, Any>())
    if (!handler.performRequests(listOf(request), null)) throw CaptureOcrException()
    request.results.orEmpty().filterIsInstance<VNRecognizedTextObservation>().mapNotNull { observation ->
        val candidate = observation.topCandidates(1u).firstOrNull() as? VNRecognizedText ?: return@mapNotNull null
        observation.boundingBox.useContents {
            CaptureTextLine(candidate.string, origin.x.toFloat(), (1.0 - origin.y - size.height).toFloat(),
                size.width.toFloat(), size.height.toFloat())
        }
    }
}
