package com.woorisseum.feature.transaction.capture

import androidx.compose.ui.graphics.ImageBitmap
import com.woorisseum.core.domain.common.AppError
import com.woorisseum.core.domain.transaction.capture.*
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.finance.FinanceScope
import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.feature.transaction.card.material.CardPhotoSource

internal const val MAX_CAPTURE_PHOTOS = 10

internal data class CaptureCardGroup(val issuer: String?, val ending: String?)
internal val CaptureRow.cardGroup: CaptureCardGroup
    get() = CaptureCardGroup(canonicalCardIssuer(source.issuer), source.lastFour)

internal fun formatCaptureAmount(value: String): String = value.toLongOrNull()?.toString()?.reversed()?.chunked(3)?.joinToString(",")?.reversed() ?: value

internal data class CaptureRow(
    val id: String, val source: CapturedTransaction,
    val merchant: String, val amount: String, val date: String,
    val imageIndex: Int = 0,
    val cardId: String? = null, val cardManuallyChosen: Boolean = false, val category: ExpenseCategory = ExpenseCategory.VARIABLE,
    val selected: Boolean = false,
    val duplicate: Boolean = false, val saved: Boolean = false,
    val pendingInput: NewExpense? = null, val error: AppError? = null,
)
internal enum class CaptureFeedback { Photo, Size, Failed, Context, Nothing, Invalid, Partial, Truncated, PhotosPartial }
internal data class ExpenseCaptureState(
    val recognizedText: String = "",
    val originals: List<ImageBitmap> = emptyList(), val originalIndex: Int = 0,
    val photoCount: Int = 0, val processedPhotos: Int = 0, val failedPhotos: Int = 0,
    val busy: Boolean = false, val saving: Boolean = false,
    val analyzed: Boolean = false, val rows: List<CaptureRow> = emptyList(),
    val cards: List<RegisteredCard> = emptyList(), val scope: FinanceScope? = null,
    val feedback: CaptureFeedback? = null, val duplicateCheckFailed: Boolean = false,
    val confirmingExit: Boolean = false, val finished: Boolean = false,
    val showOriginal: Boolean = false,
) {
    val preview: ImageBitmap? get() = originals.getOrNull(originalIndex)
}
internal sealed interface ExpenseCaptureIntent {
    data class Picked(val sources: List<CardPhotoSource>) : ExpenseCaptureIntent
    data object PickerFailed : ExpenseCaptureIntent
    data object RefreshCards : ExpenseCaptureIntent
    data class Select(val id: String, val selected: Boolean) : ExpenseCaptureIntent
    data class Merchant(val id: String, val value: String) : ExpenseCaptureIntent
    data class Amount(val id: String, val value: String) : ExpenseCaptureIntent
    data class Date(val id: String, val value: String) : ExpenseCaptureIntent
    data class Card(val id: String, val cardId: String) : ExpenseCaptureIntent
    data class Category(val id: String, val category: ExpenseCategory) : ExpenseCaptureIntent
    data class ApplyCard(val group: CaptureCardGroup, val cardId: String) : ExpenseCaptureIntent
    data class SelectAll(val selected: Boolean) : ExpenseCaptureIntent
    data class Original(val index: Int) : ExpenseCaptureIntent
    data object Save : ExpenseCaptureIntent
    data object Back : ExpenseCaptureIntent
    data object ConfirmExit : ExpenseCaptureIntent
    data object CancelExit : ExpenseCaptureIntent
    data object ToggleOriginal : ExpenseCaptureIntent
}

/** 전체 선택과 저장 검증은 동일한 필수값·제외 기준을 사용한다. */
internal fun CaptureRow.canSave(state: ExpenseCaptureState): Boolean =
    amount.toLongOrNull()?.let { it > 0 } == true && parseDate(date) != null && merchant.isNotBlank() &&
        source.status !in setOf(CapturedTransactionStatus.CANCELLED, CapturedTransactionStatus.REFUND, CapturedTransactionStatus.PENDING) &&
        source.currency != CapturedCurrency.OTHER &&
        state.cards.any { it.id == cardId && it.scope == state.scope && it.owner != null && it.kind != null }
