package com.woorisseum.feature.shopping.receipt

import com.woorisseum.core.domain.shopping.receipt.*
import com.woorisseum.core.domain.shopping.ShoppingText
import com.woorisseum.core.designsystem.media.PhotoSource
import com.woorisseum.feature.shopping.model.ShoppingStorageError
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

internal data class ReceiptRow(val item: ShoppingReceiptItem, val selected: Boolean = true)
internal data class ReceiptItemEditor(val id: String?, val name: String = "", val amount: String = "")
internal enum class ReceiptInputError { PHOTO, READ, LIMIT, NO_ITEMS }
internal data class ShoppingReceiptUiState(
    val ready: Boolean = false,
    val loading: Boolean = false,
    val analyzing: Boolean = false,
    val saving: Boolean = false,
    val pending: Boolean = false,
    val merchant: String = "",
    val date: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
    val total: String = "",
    val rows: List<ReceiptRow> = emptyList(),
    val editor: ReceiptItemEditor? = null,
    val storageError: ShoppingStorageError? = null,
    val inputError: ReceiptInputError? = null,
    val exitConfirmation: Boolean = false,
    val finishedTripId: String? = null,
    val exit: Boolean = false,
) {
    val selected: List<ReceiptRow> get() = rows.filter { it.selected }
    val itemTotal: Long? get() = selected.takeIf { it.isNotEmpty() && it.all { row -> row.item.amount != null } }?.sumOf { it.item.amount ?: 0 }
    val canEdit: Boolean get() = ready && !loading && !analyzing && !saving && !pending && finishedTripId == null
    val canSave: Boolean get() = canEdit && ready && selected.isNotEmpty() && selected.size <= ShoppingReceiptLimits.ITEMS &&
        ShoppingText.valid(merchant) && validReceiptAmount(total) && storageError !in setOf(ShoppingStorageError.CONFLICT, ShoppingStorageError.NOT_FOUND, ShoppingStorageError.SCOPE_CHANGED)
}
internal sealed interface ShoppingReceiptIntent {
    data class Picked(val photos: List<PhotoSource>) : ShoppingReceiptIntent
    data object PhotoFailed : ShoppingReceiptIntent
    data class MerchantChanged(val value: String) : ShoppingReceiptIntent
    data class DateChanged(val value: LocalDate) : ShoppingReceiptIntent
    data class TotalChanged(val value: String) : ShoppingReceiptIntent
    data class Select(val id: String, val selected: Boolean) : ShoppingReceiptIntent
    data class SelectAll(val selected: Boolean) : ShoppingReceiptIntent
    data class Edit(val id: String?) : ShoppingReceiptIntent
    data class NameChanged(val value: String) : ShoppingReceiptIntent
    data class AmountChanged(val value: String) : ShoppingReceiptIntent
    data object ApplyItem : ShoppingReceiptIntent
    data object CloseItem : ShoppingReceiptIntent
    data object Save : ShoppingReceiptIntent
    data object Retry : ShoppingReceiptIntent
    data object Reload : ShoppingReceiptIntent
    data object Back : ShoppingReceiptIntent
    data object ConfirmExit : ShoppingReceiptIntent
    data object CancelExit : ShoppingReceiptIntent
}
internal fun parseReceiptAmount(value: String): Long? = value.replace(",", "").trim().takeIf { Regex("[0-9]{1,12}").matches(it) }
    ?.toLongOrNull()?.takeIf { it in 0..ShoppingReceiptLimits.MONEY }
internal fun validReceiptAmount(value: String): Boolean = value.isBlank() || parseReceiptAmount(value) != null
internal fun receiptAmountText(value: Long): String = value.toString().reversed().chunked(3).joinToString(",").reversed()
