package com.woorisseum.core.data.transaction.capture

import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.capture.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** 플랫폼 OCR 결과를 공통 Parser로 변환한다. 서버·유료 API에 접근하지 않는다. */
internal class LocalExpenseCaptureRepository : ExpenseCaptureRepository {
    override suspend fun analyze(jpeg: ByteArray): AppResult<ExpenseCaptureAnalysis> = withContext(Dispatchers.Default) {
        if (jpeg.isEmpty() || jpeg.size > 5 * 1024 * 1024) return@withContext AppResult.Failure(AppError.InvalidInput)
        try {
            val lines = recognizeCaptureText(jpeg)
            coroutineContext.ensureActive()
            AppResult.Success(parseCaptureText(lines).copy(recognizedText = lines.sortedBy { it.top }.joinToString("\n") { it.text }.take(20000)))
        } catch (_: CaptureOcrException) { AppResult.Failure(AppError.Storage) }
    }
}

/** 좌표는 플랫폼에 관계없이 좌상단 원점의 0~1 범위로 정규화한다. */
internal data class CaptureTextLine(val text: String, val left: Float, val top: Float, val width: Float, val height: Float)
internal class CaptureOcrException : Exception()
internal expect suspend fun recognizeCaptureText(jpeg: ByteArray): List<CaptureTextLine>
