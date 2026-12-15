package com.woorisseum.core.data.shopping.receipt

import com.woorisseum.core.domain.shopping.receipt.*
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.data.transaction.capture.recognizeCaptureText
import com.woorisseum.core.data.transaction.capture.CaptureOcrException
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

internal class LocalShoppingReceiptRecognizer : ShoppingReceiptRecognizer {
    override suspend fun analyze(jpeg: ByteArray): AppResult<ShoppingReceiptAnalysis> = withContext(Dispatchers.Default) {
        if (jpeg.isEmpty() || jpeg.size > 5 * 1024 * 1024) return@withContext AppResult.Failure(AppError.InvalidInput)
        try {
            val lines = recognizeCaptureText(jpeg)
            ensureActive()
            AppResult.Success(parseReceiptText(lines, Clock.System.todayIn(TimeZone.currentSystemDefault()).year))
        } catch (_: CaptureOcrException) { AppResult.Failure(AppError.Storage) }
    }
}
