package com.woorisseum.feature.shopping.receipt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.designsystem.media.PhotoReadException
import com.woorisseum.core.designsystem.media.prepareOcrImage
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.shopping.*
import com.woorisseum.core.domain.shopping.receipt.*
import com.woorisseum.feature.shopping.model.ShoppingStorageError
import com.woorisseum.feature.shopping.viewmodel.toUi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** 사진은 순서대로 읽고 폐기한다. 선택·수정한 확인본만 저장하며 기존 목록의 구매 체크는 건드리지 않는다. */
internal class ShoppingReceiptViewModel(private val targetTripId: String?, private val repository: ShoppingRepository,
    private val recognizer: ShoppingReceiptRecognizer) : ViewModel() {
    private val mutableState = MutableStateFlow(ShoppingReceiptUiState())
    val uiState = mutableState.asStateFlow()
    private val tripId = targetTripId ?: Uuid.random().toString()
    private var scope: ShoppingScope? = null
    private var revision = 0L
    private var job: Job? = null
    private var pendingInput: SaveShoppingReceipt? = null
    private var initialized = false
    private var scopeChanged = false
    private var dirty = false
    private var dateEdited = false
    private var sourceError: ShoppingStorageError? = null

    fun updateContext(value: ShoppingScope, ready: Boolean, error: ShoppingStorageError?) {
        if (scopeChanged) return
        if (scope != null && scope != value) {
            job?.cancel(); scopeChanged = true
            mutableState.update { it.copy(ready = false, analyzing = false, saving = false, loading = false, storageError = ShoppingStorageError.SCOPE_CHANGED) }
            return
        }
        if (!ready) { sourceError = error; mutableState.update { it.copy(ready = false, storageError = error ?: it.storageError) }; return }
        scope = value
        val previousSourceError = sourceError
        sourceError = null
        mutableState.update { it.copy(ready = true, storageError = if (!initialized || it.storageError == previousSourceError) null else it.storageError) }
        if (!initialized) { initialized = true; loadExisting() }
    }

    fun onIntent(intent: ShoppingReceiptIntent) {
        val state = mutableState.value
        when (intent) {
            ShoppingReceiptIntent.Back -> { mutableState.update { it.copy(exitConfirmation = dirty || it.analyzing || it.pending, exit = !dirty && !it.analyzing && !it.pending) }; return }
            ShoppingReceiptIntent.ConfirmExit -> { job?.cancel(); mutableState.update { it.copy(exit = true) }; return }
            ShoppingReceiptIntent.CancelExit -> { mutableState.update { it.copy(exitConfirmation = false) }; return }
            ShoppingReceiptIntent.PhotoFailed -> { mutableState.update { it.copy(inputError = ReceiptInputError.PHOTO) }; return }
            is ShoppingReceiptIntent.Picked -> { analyze(intent.photos); return }
            ShoppingReceiptIntent.Retry -> { if (state.pending) save() else if (!state.loading) loadExisting(); return }
            ShoppingReceiptIntent.Reload -> { if (state.canEdit) loadExisting(); return }
            else -> Unit
        }
        if (!state.canEdit) return
        when (intent) {
            is ShoppingReceiptIntent.MerchantChanged -> { dirty = true; mutableState.update { it.copy(merchant = intent.value) } }
            is ShoppingReceiptIntent.DateChanged -> { dirty = true; dateEdited = true; mutableState.update { it.copy(date = intent.value) } }
            is ShoppingReceiptIntent.TotalChanged -> { dirty = true; mutableState.update { it.copy(total = intent.value) } }
            is ShoppingReceiptIntent.Select -> { dirty = true; mutableState.update { it.copy(rows = it.rows.map { row -> if (row.item.id == intent.id) row.copy(selected = intent.selected) else row }) } }
            is ShoppingReceiptIntent.SelectAll -> { dirty = true; mutableState.update { it.copy(rows = it.rows.map { row -> row.copy(selected = intent.selected) }) } }
            is ShoppingReceiptIntent.Edit -> mutableState.update { current ->
                val item = current.rows.firstOrNull { it.item.id == intent.id }?.item
                current.copy(editor = ReceiptItemEditor(item?.id, item?.name.orEmpty(), item?.amount?.let(::receiptAmountText).orEmpty()))
            }
            is ShoppingReceiptIntent.NameChanged -> mutableState.update { it.copy(editor = it.editor?.copy(name = intent.value)) }
            is ShoppingReceiptIntent.AmountChanged -> mutableState.update { it.copy(editor = it.editor?.copy(amount = intent.value)) }
            ShoppingReceiptIntent.CloseItem -> mutableState.update { it.copy(editor = null) }
            ShoppingReceiptIntent.ApplyItem -> applyItem()
            ShoppingReceiptIntent.Save -> save()
            else -> Unit
        }
    }

    private fun loadExisting() {
        val current = scope ?: return
        if (targetTripId == null) return
        job?.cancel()
        mutableState.update { it.copy(loading = true, storageError = null) }
        job = viewModelScope.launch {
            when (val result = repository.loadTrip(current, tripId)) {
                is AppResult.Failure -> mutableState.update { it.copy(loading = false, ready = false, storageError = result.error.toUi()) }
                is AppResult.Success -> {
                    val trip = result.data
                    revision = trip.receiptRevision
                    val receipt = trip.receipt
                    val rows = receipt?.items ?: trip.items.map { item -> ShoppingReceiptItem(item.id, item.name, quantity = item.quantity,
                        memo = item.memo, categoryId = item.category?.id, categoryName = item.category?.let { trip.categoryNames[it] }) }
                    mutableState.update { it.copy(loading = false, ready = true, rows = rows.map(::ReceiptRow), merchant = receipt?.merchant.orEmpty(),
                        date = receipt?.purchasedOn ?: trip.completedAt.toLocalDateTime(TimeZone.currentSystemDefault()).date, total = receipt?.total?.let(::receiptAmountText).orEmpty(), storageError = null, inputError = null) }
                    dirty = false
                }
            }
        }
    }

    private fun analyze(photos: List<com.woorisseum.core.designsystem.media.PhotoSource>) {
        if (photos.isEmpty()) return
        val state = mutableState.value
        // 선택기 복귀 시 목록의 재조회가 잠시 진행돼도 이미 선택한 사진은 기기에서 계속 읽는다.
        if (!initialized || scopeChanged || state.loading || state.analyzing || state.saving || state.pending) {
            photos.forEach { it.discard() }; return
        }
        if (photos.size > ShoppingReceiptLimits.PHOTOS) { photos.forEach { it.discard() }; mutableState.update { it.copy(inputError = ReceiptInputError.LIMIT) }; return }
        mutableState.update { it.copy(analyzing = true, inputError = null) }
        job = viewModelScope.launch {
            var failed = false
            var limited = false
            var found = false
            val totals = mutableListOf<Long>()
            val dates = mutableListOf<kotlinx.datetime.LocalDate>()
            try {
                for (photo in photos) {
                    val result = try {
                        val input = photo.read()
                        val prepared = withContext(Dispatchers.Default) { prepareOcrImage(input.bytes) }
                        ensureActive()
                        if (prepared == null) AppResult.Failure(AppError.InvalidInput) else recognizer.analyze(prepared)
                    } catch (_: PhotoReadException) { AppResult.Failure(AppError.Storage) }
                    finally { photo.discard() }
                    when (result) {
                        is AppResult.Failure -> failed = true
                        is AppResult.Success -> {
                            val analysis = result.data
                            limited = limited || analysis.truncated
                            found = found || analysis.items.isNotEmpty()
                            analysis.total?.let { totals += it }
                            analysis.purchasedOn?.let { dates += it }
                            val state = mutableState.value
                            val rows = state.rows.toMutableList()
                            for (item in analysis.items) {
                                val matching = rows.indices.filter { rows[it].item.name == item.name && rows[it].item.amount == null }
                                if (matching.size == 1) {
                                    val index = matching.single()
                                    rows[index] = rows[index].copy(item = rows[index].item.copy(amount = item.amount))
                                } else if (rows.size < ShoppingReceiptLimits.ITEMS) {
                                    rows += ReceiptRow(ShoppingReceiptItem(Uuid.random().toString(), item.name, item.amount))
                                } else limited = true
                            }
                            mutableState.update { it.copy(rows = rows, merchant = it.merchant.ifBlank { analysis.merchant.orEmpty() }) }
                        }
                    }
                }
                val recognizedDate = dates.distinct().singleOrNull()
                mutableState.update { it.copy(analyzing = false,
                    date = if (!dateEdited) recognizedDate ?: it.date else it.date,
                    total = if (it.total.isBlank()) totals.singleOrNull()?.let(::receiptAmountText).orEmpty() else it.total,
                    inputError = when { failed -> ReceiptInputError.READ; limited -> ReceiptInputError.LIMIT; !found -> ReceiptInputError.NO_ITEMS; else -> null }) }
                dirty = true
            } finally { photos.forEach { it.discard() }; mutableState.update { it.copy(analyzing = false) } }
        }
    }

    private fun applyItem() {
        val state = mutableState.value
        val editor = state.editor ?: return
        val name = ShoppingText.normalize(editor.name)
        if (!ShoppingText.valid(name, true) || !validReceiptAmount(editor.amount)) return
        val old = state.rows.firstOrNull { it.item.id == editor.id }
        if (old == null && state.rows.size >= ShoppingReceiptLimits.ITEMS) { mutableState.update { it.copy(inputError = ReceiptInputError.LIMIT) }; return }
        val item = old?.item?.copy(name = name, amount = parseReceiptAmount(editor.amount))
            ?: ShoppingReceiptItem(Uuid.random().toString(), name, parseReceiptAmount(editor.amount))
        dirty = true
        mutableState.update { it.copy(rows = if (old == null) it.rows + ReceiptRow(item) else it.rows.map { row ->
            if (row.item.id == item.id) row.copy(item = item) else row }, editor = null) }
    }

    private fun save() {
        val state = mutableState.value
        val current = scope ?: return
        if (!state.ready || state.saving || state.analyzing || state.loading) return
        val input = pendingInput ?: run {
            if (!state.canSave) return
            val receipt = ShoppingReceipt(ShoppingText.optional(state.merchant), state.date, parseReceiptAmount(state.total), state.selected.map { it.item })
            if (!receipt.isValid()) return
            SaveShoppingReceipt(tripId, targetTripId == null, revision, receipt, Uuid.random().toString())
        }
        mutableState.update { it.copy(saving = true, storageError = null) }
        job = viewModelScope.launch {
            when (val result = repository.saveReceipt(current, input)) {
                is AppResult.Success -> { pendingInput = null; mutableState.update { it.copy(saving = false, pending = false, finishedTripId = tripId) } }
                is AppResult.Failure -> {
                    val pending = result.error == AppError.Shopping(ShoppingFailure.PendingWrite)
                    pendingInput = input.takeIf { pending }
                    mutableState.update { it.copy(saving = false, pending = pending, storageError = result.error.toUi()) }
                }
            }
        }
    }
}
