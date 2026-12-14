package com.woorisseum.feature.transaction.capture

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.capture.*
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.transaction.finance.*
import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.core.domain.transaction.repository.ExpenseRepository
import com.woorisseum.core.domain.transaction.search.ExpenseSearch
import com.woorisseum.feature.transaction.card.material.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.datetime.LocalDate
import kotlin.uuid.Uuid

/** 사진·초안·확인·저장 결과를 소유한다. 분석 완료만으로 저장하지 않는다. */
internal class ExpenseCaptureViewModel(
    private val analyzer: ExpenseCaptureRepository, private val cards: CardRepository,
    private val expenses: ExpenseRepository, private val workspace: FinanceWorkspaceRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(ExpenseCaptureState())
    val uiState = _state.asStateFlow()
    private var existing: List<Expense> = emptyList()
    private var contextReady = false
    private var cardObservation: Job? = null

    fun onIntent(intent: ExpenseCaptureIntent) {
        val state = _state.value
        if (intent == ExpenseCaptureIntent.ToggleOriginal) { _state.update { it.copy(showOriginal = !it.showOriginal) }; return }
        if (state.busy || state.saving || state.finished) return
        when (intent) {
            is ExpenseCaptureIntent.Picked -> if (state.rows.none { it.saved || it.pendingInput != null }) loadImages(intent.sources)
            ExpenseCaptureIntent.PickerFailed -> _state.update { it.copy(feedback = CaptureFeedback.Photo) }
            ExpenseCaptureIntent.RefreshCards -> refreshCards()
            is ExpenseCaptureIntent.SelectAll -> _state.update { current ->
                current.copy(rows = current.rows.map { row ->
                    if (row.saved || row.pendingInput != null) row
                    else row.copy(selected = intent.selected && !row.duplicate && validRow(row, current))
                })
            }
            is ExpenseCaptureIntent.Original -> if (intent.index in state.originals.indices)
                _state.update { it.copy(originalIndex = intent.index, showOriginal = true) }
            is ExpenseCaptureIntent.Select -> change(intent.id) { row -> row.copy(selected = intent.selected, error = null) }
            is ExpenseCaptureIntent.Merchant -> change(intent.id) { it.copy(merchant = intent.value, error = null) }
            is ExpenseCaptureIntent.Amount -> change(intent.id) { it.copy(amount = intent.value.filter { c -> c in '0'..'9' }.take(19), error = null) }
            is ExpenseCaptureIntent.Date -> change(intent.id) { it.copy(date = intent.value.take(10), error = null) }
            is ExpenseCaptureIntent.Card -> change(intent.id) { it.copy(cardId = intent.cardId, cardManuallyChosen = true, error = null) }
            is ExpenseCaptureIntent.Category -> change(intent.id) { it.copy(category = intent.category, error = null) }
            is ExpenseCaptureIntent.ApplyCard -> _state.update { current ->
                val card = current.cards.firstOrNull { it.id == intent.cardId && it.scope == current.scope } ?: return@update current
                if (card.owner == null || card.kind == null) return@update current
                val updatedRows = current.rows.map { row ->
                    if (row.cardGroup == intent.group && !row.saved && row.pendingInput == null)
                        row.copy(cardId = intent.cardId, cardManuallyChosen = true) else row
                }
                current.copy(rows = updatedRows.mapIndexed { index, row ->
                    if (row.saved || row.pendingInput != null) row else {
                        val duplicate = isDuplicate(row, updatedRows.take(index))
                        row.copy(duplicate = duplicate, selected = if (row.cardGroup == intent.group)
                            !duplicate && validRow(row, current) else row.selected)
                    }
                })
            }

            ExpenseCaptureIntent.Save -> save()
            ExpenseCaptureIntent.Back -> if (state.rows.any { !it.saved } || state.rows.any { it.pendingInput != null })
                _state.update { it.copy(confirmingExit = true) } else _state.update { it.copy(finished = true) }
            ExpenseCaptureIntent.ConfirmExit -> if (state.rows.none { it.pendingInput != null }) _state.update { it.copy(finished = true) }
            ExpenseCaptureIntent.CancelExit -> _state.update { it.copy(confirmingExit = false) }
            ExpenseCaptureIntent.ToggleOriginal -> Unit
        }
    }

    private fun change(id: String, transform: (CaptureRow) -> CaptureRow) {
        _state.update { state ->
            if (state.rows.none { it.id == id && !it.saved && it.pendingInput == null }) return@update state
            val rows = state.rows.map { row ->
                if (row.id != id || row.saved || row.pendingInput != null) row else transform(row)
            }
            state.copy(rows = rows.mapIndexed { index, row ->
                if (row.saved || row.pendingInput != null) row else row.copy(duplicate = isDuplicate(row, rows.take(index)))
            })
        }
    }

    /** 여러 원본은 순서대로 읽고 JPEG를 즉시 해제한다. 결과와 작은 미리보기만 보관한다. */
    private fun loadImages(sources: List<CardPhotoSource>) {
        if (sources.isEmpty()) return
        _state.update { it.copy(busy = true, feedback = null, rows = emptyList(), originals = emptyList(),
            originalIndex = 0, recognizedText = "", analyzed = false, showOriginal = false,
            photoCount = sources.size.coerceAtMost(MAX_CAPTURE_PHOTOS), processedPhotos = 0, failedPhotos = 0) }
        viewModelScope.launch {
            val captured = mutableListOf<Pair<Int, CapturedTransaction>>()
            val originals = mutableListOf<androidx.compose.ui.graphics.ImageBitmap>()
            val recognized = mutableListOf<String>()
            var failures = 0
            var truncated = false
            try {
                refreshContext()
                for ((index, source) in sources.take(MAX_CAPTURE_PHOTOS).withIndex()) {
                    try {
                        val input = source.read()
                        val jpeg = withContext(Dispatchers.Default) { prepareCaptureImage(input.bytes) }
                        if (jpeg == null || jpeg.size > 5 * 1024 * 1024) { failures++; continue }
                        val preview = withContext(Dispatchers.Default) { decodeMaterialImage(jpeg, 1000) }
                        if (preview == null) { failures++; continue }
                        when (val result = analyzer.analyze(jpeg)) {
                            is AppResult.Failure -> failures++
                            is AppResult.Success -> {
                                val imageIndex = originals.size
                                originals += preview
                                captured += result.data.items.map { imageIndex to it }
                                recognized += result.data.recognizedText
                                truncated = truncated || result.data.truncated
                            }
                        }
                    } catch (_: PhotoReadException) { failures++ }
                    finally { _state.update { it.copy(processedPhotos = index + 1, failedPhotos = failures) } }
                }
                val dates = captured.mapNotNull { parseDate(it.second.dateText.orEmpty()) }
                val refreshed = workspace.refresh()
                val previous = if (dates.isEmpty()) null else expenses.observeExpenses(ExpenseSearch(start = dates.minOrNull(), endInclusive = dates.maxOrNull())).first()
                existing = (previous as? AppResult.Success)?.data.orEmpty()
                val current = _state.value
                val rows = mutableListOf<CaptureRow>()
                for ((imageIndex, item) in captured) {
                    val card = item.matchCard(current.cards.filter { it.scope == current.scope })
                    val row = CaptureRow(Uuid.random().toString(), item, item.merchant.orEmpty(), item.amountText.orEmpty(), item.dateText.orEmpty(),
                        imageIndex = imageIndex, cardId = card?.id)
                    val duplicate = isDuplicate(row, rows)
                    rows += row.copy(duplicate = duplicate, selected = !duplicate && validRow(row, current))
                }
                _state.update { it.copy(originals = originals.toList(), recognizedText = recognized.joinToString("\n\n"), rows = rows.toList(), analyzed = true,
                    duplicateCheckFailed = refreshed is AppResult.Failure || dates.size != captured.size || dates.isNotEmpty() && previous !is AppResult.Success,
                    feedback = when {
                        failures > 0 -> CaptureFeedback.PhotosPartial
                        rows.isEmpty() -> CaptureFeedback.Nothing
                        truncated -> CaptureFeedback.Truncated
                        !contextReady -> CaptureFeedback.Context
                        else -> null
                    }) }
            } finally { _state.update { it.copy(busy = false) } }
        }
    }
    private fun refreshCards() {
        _state.update { it.copy(busy = true, feedback = null) }
        viewModelScope.launch {
            try { refreshContext() } finally { _state.update { it.copy(busy = false) } }
        }
    }
    private suspend fun refreshContext() {
        val context = workspace.load()
        val nextScope = (context as? AppResult.Success)?.data?.scope
        val changedScope = _state.value.rows.isNotEmpty() && _state.value.scope != nextScope
        if (changedScope) { contextReady = false; _state.update { it.copy(feedback = CaptureFeedback.Context) }; return }
        _state.update { it.copy(scope = nextScope) }
        cardObservation?.cancelAndJoin()
        val first = CompletableDeferred<Unit>()
        cardObservation = viewModelScope.launch {
            try {
                cards.observeCards().collect { result ->
                    contextReady = context is AppResult.Success && !context.data.cached && result is AppResult.Success
                    _state.update { current -> when (result) {
                        is AppResult.Failure -> current.copy(feedback = CaptureFeedback.Context)
                        is AppResult.Success -> withLatestCards(current,result.data)
                    } }
                    if (!first.isCompleted) first.complete(Unit)
                }
            } finally { if (!first.isCompleted) first.cancel() }
        }
        first.await()
    }
    /** 목록 갱신 뒤에도 수동 선택을 보존하고 자동 매칭·중복 여부는 최신 카드로 재평가한다. */
    private fun withLatestCards(current: ExpenseCaptureState, cards: List<com.woorisseum.core.domain.transaction.card.RegisteredCard>): ExpenseCaptureState {
        val eligible=cards.filter { it.scope==current.scope && it.owner!=null && it.kind!=null }
        val mapped=current.rows.map { row ->
            if(row.saved || row.pendingInput!=null) row else {
                val id=if(row.cardManuallyChosen) row.cardId?.takeIf { selected -> eligible.any { it.id==selected } }
                    else row.source.matchCard(eligible)?.id
                row.copy(cardId=id,selected=row.selected && id!=null)
            }
        }
        val next=current.copy(cards=cards)
        return next.copy(rows=mapped.mapIndexed { index,row ->
            if(row.saved || row.pendingInput!=null) row else {
                val duplicate=isDuplicate(row,mapped.take(index))
                row.copy(duplicate=duplicate,selected=row.selected && !duplicate && validRow(row,next))
            }
        },feedback=current.feedback.takeUnless { it==CaptureFeedback.Context && contextReady })
    }
    private fun isDuplicate(row: CaptureRow, preceding: List<CaptureRow>): Boolean = existing.any { expense ->
        expense.date == parseDate(row.date) && expense.amount == row.amount.toLongOrNull() &&
            expense.merchant?.trim().orEmpty() == row.merchant.trim() &&
            (row.cardId == null || (expense.paymentMethod as? PaymentMethod.Card)?.cardId == row.cardId)
    }
        || preceding.any { other ->
            other.id != row.id && other.date == row.date && parseDate(row.date) != null && other.amount.toLongOrNull() == row.amount.toLongOrNull() &&
                other.merchant.trim() == row.merchant.trim() &&
                (other.cardId != null && row.cardId != null && other.cardId == row.cardId || other.cardGroup == row.cardGroup)
        }
    private fun validRow(row: CaptureRow, state: ExpenseCaptureState): Boolean = row.canSave(state)

    private fun save() {
        val state = _state.value
        val selected = state.rows.filter { it.selected && !it.saved }
        if (!contextReady || state.scope == null || selected.isEmpty() ||
            selected.any { it.pendingInput == null && !validRow(it, state) }) {
            _state.update { it.copy(feedback = CaptureFeedback.Invalid) }; return
        }
        _state.update { it.copy(saving = true, feedback = null) }
        viewModelScope.launch {
            try {
                val context = workspace.load()
                if (context !is AppResult.Success || context.data.cached || context.data.scope != state.scope) {
                    _state.update { it.copy(feedback = CaptureFeedback.Context) }; return@launch
                }
                for (row in selected) {
                    val card = state.cards.firstOrNull { it.id == row.cardId }
                    val input = row.pendingInput ?: NewExpense(requireNotNull(row.amount.toLongOrNull()), requireNotNull(parseDate(row.date)), row.merchant.trim(), row.category,
                        PaymentMethod.Card(requireNotNull(card).id, card.alias, card.issuer, card.owner), spender = card.owner, scope = state.scope, requestId = row.id)
                    // 재시도는 같은 입력·ID만 사용한다. 결과 미확정 상태에서는 입력을 잠근다.
                    _state.update { it.copy(rows = it.rows.map { r -> if (r.id == row.id) r.copy(pendingInput = input, error = null) else r }) }
                    val result = expenses.addExpense(input)
                    val uncertain = result is AppResult.Failure && (result.error is AppError.Remote || result.error == AppError.Storage || result.error == AppError.Finance(FinanceFailure.PendingWrite))
                    _state.update { it.copy(rows = it.rows.map { r -> if (r.id != row.id) r else when (result) {
                        is AppResult.Success -> r.copy(saved = true, pendingInput = null, error = null, selected = false)
                        is AppResult.Failure -> r.copy(pendingInput = input.takeIf { uncertain }, error = result.error)
                    } }) }
                    // 미확정 요청 뒤에 다른 저장을 연쇄 실행하지 않는다.
                    if (result is AppResult.Failure) { _state.update { it.copy(feedback = CaptureFeedback.Partial) }; break }
                }
                if (_state.value.rows.filter { it.id in selected.map { row -> row.id } }.all { it.saved })
                    _state.update { it.copy(finished = true) }
            } finally { _state.update { it.copy(saving = false) } }
        }
    }
}

internal fun parseDate(value: String): LocalDate? = try {
    if (!Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value)) null else LocalDate.parse(value)
} catch (_: IllegalArgumentException) { null }
