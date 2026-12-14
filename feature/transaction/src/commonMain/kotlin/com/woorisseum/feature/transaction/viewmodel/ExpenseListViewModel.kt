package com.woorisseum.feature.transaction.viewmodel

import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.household.HouseholdRepository
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.feature.transaction.model.ExpenseBatchEditorUiState
import com.woorisseum.feature.transaction.model.ExpenseOperationError
import com.woorisseum.core.domain.transaction.model.Expense
import com.woorisseum.core.domain.transaction.repository.ExpenseRepository
import com.woorisseum.core.domain.transaction.search.ExpenseSearch
import com.woorisseum.feature.transaction.model.toExpenseOperationError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import com.woorisseum.feature.transaction.model.ExpenseSearchPeriod
import com.woorisseum.feature.transaction.model.ExpenseSearchPreset
import com.woorisseum.feature.transaction.model.toPeriod
import com.woorisseum.feature.transaction.model.ExpenseDateRange
import com.woorisseum.feature.transaction.model.ExpenseListFilters
import com.woorisseum.feature.transaction.model.ExpenseListUiEffect
import com.woorisseum.feature.transaction.model.ExpenseListUiIntent
import com.woorisseum.feature.transaction.model.ExpenseListUiState
import com.woorisseum.feature.transaction.model.toExpensePaymentFilter
import com.woorisseum.feature.transaction.model.toPaymentMethods
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import com.woorisseum.core.domain.common.AppResult
import kotlinx.datetime.YearMonth
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import kotlinx.datetime.minusMonth
import kotlinx.datetime.number
import kotlinx.datetime.plusMonth

/** DB 원본을 관찰하고 월·기간·필터에 맞는 표시 상태를 만든다. */
class ExpenseListViewModel(
    initialMonth: YearMonth,
    private val cardRepository: CardRepository,
    private val repository: ExpenseRepository,
    private val sessionRepository: SessionRepository, private val householdRepository: HouseholdRepository,
    private val workspaceRepository: com.woorisseum.core.domain.transaction.finance.FinanceWorkspaceRepository,
    private val today: () -> LocalDate = { Clock.System.todayIn(TimeZone.currentSystemDefault()) },
) : ViewModel() {
    private var people: ExpensePeople? = null
    private var peopleLoading = false
    private var sourceError: com.woorisseum.core.domain.common.AppError? = null
    private var cached: Pair<ExpenseSearch, AppResult<List<Expense>>>? = null
    private fun query(state: ExpenseListUiState): ExpenseSearch = if (state.isSearchOpen) {
        ExpenseSearch(start = state.searchPeriod.range?.start, endInclusive = state.searchPeriod.range?.endInclusive)
    } else ExpenseSearch(month = state.month)

    private fun present(state: ExpenseListUiState): ExpenseListUiState {
        val result = cached?.takeIf { it.first == query(state) }?.second
        return when (result) {
            null -> state.copy(comparison = null, comparisonOverflow = false, isLoading = true, loadError = null, isExpenseSourceReady = false,
                dayGroups = emptyList(), totalAmountText = "", expenseCount = 0, totalAmountOverflow = false, resultAmountText = "", resultAmountOverflow = false, resultCount = 0, issuerSpending = emptyList())
            is AppResult.Success -> state.withExpenseResults(result.data).withComparison(result.data, people?.members.orEmpty()).copy(isLoading = false, loadError = sourceError?.toExpenseOperationError())
            is AppResult.Failure -> state.copy(comparison = null, comparisonOverflow = false, isLoading = false, loadError = result.error.toExpenseOperationError(),
                isExpenseSourceReady = false, dayGroups = emptyList(), totalAmountText = "", expenseCount = 0, totalAmountOverflow = false, resultAmountText = "", resultAmountOverflow = false, resultCount = 0, issuerSpending = emptyList())
        }
    }
    private val _uiState = MutableStateFlow(present(emptyMonthState(initialMonth)))
    val uiState = _uiState.asStateFlow()

    // 화면이 비활성 상태일 때 발생한 이동 요청은 재생하지 않는다.
    private val _effects = MutableSharedFlow<ExpenseListUiEffect>()
    val effects = _effects.asSharedFlow()

    private var cardObservation: Job? = null

    private var expenseObservation: Job? = null

    init { observeCards(); observeExpenses(); refreshPeople() }

    fun refreshPeople() {
        if (peopleLoading) return
        peopleLoading = true
        viewModelScope.launch {
            people = loadExpensePeople(sessionRepository, householdRepository)
            peopleLoading = false
            _uiState.update { present(it.copy(availableSpenders=people?.members.orEmpty())) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeExpenses() {
        expenseObservation?.cancel()
        cached = null
        sourceError = null
        _uiState.update(::present)
        expenseObservation = viewModelScope.launch {
            _uiState.map(::query).distinctUntilChanged().flatMapLatest { criteria ->
                repository.observeExpenses(criteria).map { criteria to it }
            }.collect { (criteria, result) ->
                if (criteria != query(_uiState.value)) return@collect
                sourceError = (result as? AppResult.Failure)?.error
                if (result is AppResult.Failure && cached?.first == criteria && cached?.second is AppResult.Success) {
                    _uiState.update { it.copy(isLoading = false, loadError = result.error.toExpenseOperationError()) }
                } else {
                    cached = criteria to result
                    _uiState.update(::present)
                }
            }
        }
    }

    private fun observeCards() {
        cardObservation?.cancel()
        cardObservation = viewModelScope.launch {
            cardRepository.observeCards().collect { result ->
                if (result is AppResult.Failure) {
                    _uiState.update { it.copy(cardLoadFailed = true) }
                    return@collect
                }
                val cards = (result as AppResult.Success).data
                _uiState.update { state ->
                    val methods = cards.toPaymentMethods()
                    val selected = state.filters.paymentMethod?.takeIf { filter ->
                        methods.any { it.toExpensePaymentFilter() == filter }
                    }
                    present(state.copy(availableBatchCards=cards,cardLoadFailed = false, availablePaymentMethods = methods, filters = state.filters.copy(paymentMethod = selected)))
                }
            }
        }
    }

    fun onForeground() {
        refreshPeople()
        viewModelScope.launch { workspaceRepository.refresh() }
    }

    private var tagOriginal: Expense? = null
    private var tagRequestId = kotlin.uuid.Uuid.random().toString()
    private fun openTags(id: String) {
        if (_uiState.value.tagEditor?.isSaving == true || _uiState.value.deletingExpenseId != null) return
        val original = (cached?.second as? AppResult.Success)?.data?.firstOrNull { it.id == id } ?: return
        tagOriginal = original
        tagRequestId = kotlin.uuid.Uuid.random().toString()
        _uiState.update { it.copy(tagEditor = com.woorisseum.feature.transaction.model.ExpenseTagEditorUiState(id,original.tags)) }
    }
    private fun saveTags() {
        val editor = _uiState.value.tagEditor ?: return
        val original = tagOriginal ?: return
        if (editor.isSaving) return
        if (!editor.pending && editor.tags == original.tags) { _uiState.update { it.copy(tagEditor = null) }; return }
        val requestId = tagRequestId
        _uiState.update { it.copy(tagEditor = editor.copy(isSaving = true,error = null)) }
        viewModelScope.launch {
            when(val result = repository.setExpenseTags(original.id,original.scope,editor.tags,original.revision,requestId)) {
                is AppResult.Success -> _uiState.update { it.copy(tagEditor = null) }
                is AppResult.Failure -> {
                    val error = result.error.toExpenseOperationError()
                    val pending = error == com.woorisseum.feature.transaction.model.ExpenseOperationError.PENDING ||
                        editor.pending && result.error is com.woorisseum.core.domain.common.AppError.Remote
                    _uiState.update { current -> current.copy(tagEditor = current.tagEditor?.copy(isSaving = false,pending = pending,
                        error = if(pending) com.woorisseum.feature.transaction.model.ExpenseOperationError.PENDING else error)) }
                    if (!pending) tagRequestId = kotlin.uuid.Uuid.random().toString()
                }
            }
        }
    }

    private var deletionTarget: Expense? = null
    private var deletionRequestId: String? = null

    /** 결과 미확정인 삭제는 화면 조건이 바뀌어도 원래 버전과 요청 ID로 재확인한다. */
    private fun deleteExpense(id: String? = null, revision: Long? = null) {
        val state = _uiState.value
        if (state.deletingExpenseId != null) return
        if (id != null) {
            if (state.pendingDeleteId != null) return
            val current = (cached?.second as? AppResult.Success)?.data?.firstOrNull { it.id == id } ?: return
            if (current.revision != revision) {
                _uiState.update { it.copy(deleteError = com.woorisseum.feature.transaction.model.ExpenseOperationError.CONFLICT) }
                return
            }
            deletionTarget = current
            deletionRequestId = kotlin.uuid.Uuid.random().toString()
        }
        val target = deletionTarget ?: return
        val requestId = deletionRequestId ?: return
        _uiState.update { it.copy(deletingExpenseId = target.id, deleteError = null) }
        viewModelScope.launch {
            when (val result = repository.deleteExpense(target.id,target.scope,target.revision,requestId)) {
                is AppResult.Success -> {
                    deletionTarget = null; deletionRequestId = null
                    _uiState.update { it.copy(deletingExpenseId = null, pendingDeleteId = null, deleteError = null) }
                }
                is AppResult.Failure -> {
                    val error = result.error.toExpenseOperationError()
                    val pending = error == com.woorisseum.feature.transaction.model.ExpenseOperationError.PENDING ||
                        state.pendingDeleteId != null && result.error is com.woorisseum.core.domain.common.AppError.Remote
                    if (!pending) { deletionTarget = null; deletionRequestId = null }
                    _uiState.update { it.copy(deletingExpenseId = null, pendingDeleteId = target.id.takeIf { pending },
                        deleteError = if (pending) com.woorisseum.feature.transaction.model.ExpenseOperationError.PENDING else error) }
                }
            }
        }
    }

    private var batchTargets: List<ExpenseBatchTarget> = emptyList()
    private var batchRequestId: String? = null
    private fun selectableRows() = _uiState.value.dayGroups.flatMap { it.expenses }
    private fun selectExpense(id: String) {
        val state=_uiState.value
        if(!state.selectionMode || state.batchEditor!=null) return
        val row=selectableRows().firstOrNull { it.id==id } ?: return
        val selected=selectableRows().firstOrNull { it.id in state.selectedExpenseIds }
        if(row.id !in state.selectedExpenseIds && (state.selectedExpenseIds.size>=MAX_EXPENSE_BATCH_SIZE || selected!=null && selected.scope!=row.scope)) return
        _uiState.update { it.copy(selectedExpenseIds=if(id in it.selectedExpenseIds) it.selectedExpenseIds-id else it.selectedExpenseIds+id) }
    }
    private fun openBatchEditor() {
        val state=_uiState.value
        if(state.batchEditor!=null) { _uiState.update { it.copy(batchEditor=it.batchEditor?.copy(visible=true)) };return }
        val rows=selectableRows().filter { it.id in state.selectedExpenseIds }
        if(rows.isEmpty() || rows.size>MAX_EXPENSE_BATCH_SIZE || rows.map { it.scope }.distinct().size!=1) return
        batchTargets=rows.map { ExpenseBatchTarget(it.id,it.revision) };batchRequestId=kotlin.uuid.Uuid.random().toString()
        _uiState.update { it.copy(batchEditor=ExpenseBatchEditorUiState(rows.size,scope=rows.first().scope,initialDate=(cached?.second as? AppResult.Success)?.data?.firstOrNull { it.id==rows.first().id }?.date ?: today())) }
    }
    private fun saveBatch() {
        val editor=_uiState.value.batchEditor ?: return
        val request=batchRequestId ?: return
        if(editor.isSaving || !editor.patch.isValid() || editor.error==ExpenseOperationError.CONFLICT || editor.error==ExpenseOperationError.NOT_FOUND) return
        val targets=batchTargets.toList()
        _uiState.update { it.copy(batchEditor=editor.copy(isSaving=true,error=null)) }
        viewModelScope.launch {
            when(val result=repository.updateExpenses(targets,editor.scope,editor.patch,request)) {
                is AppResult.Success -> {
                    batchTargets=emptyList();batchRequestId=null
                    _uiState.update { it.copy(selectionMode=false,selectedExpenseIds=emptySet(),batchEditor=null,batchSavedCount=targets.size) }
                }
                is AppResult.Failure -> {
                    val error=result.error.toExpenseOperationError()
                    val pending=error==ExpenseOperationError.PENDING || editor.pending && result.error is com.woorisseum.core.domain.common.AppError.Remote
                    _uiState.update { state -> state.copy(batchEditor=state.batchEditor?.copy(isSaving=false,pending=pending,
                        error=if(pending) ExpenseOperationError.PENDING else error)) }
                    if(!pending) batchRequestId=kotlin.uuid.Uuid.random().toString()
                }
            }
        }
    }

    fun onIntent(intent: ExpenseListUiIntent) {
        when (intent) {
            ExpenseListUiIntent.ToggleSelectionMode -> if (_uiState.value.batchEditor?.let { it.pending || it.isSaving } != true && _uiState.value.deletingExpenseId==null && _uiState.value.pendingDeleteId==null) {
                _uiState.update { it.copy(selectionMode=!it.selectionMode,selectedExpenseIds=emptySet(),batchEditor=null,tagEditor=null,batchSavedCount=null) }
            }
            is ExpenseListUiIntent.ToggleExpenseSelection -> selectExpense(intent.expenseId)
            ExpenseListUiIntent.SelectAllExpenses -> if(_uiState.value.batchEditor==null) {
                val rows=selectableRows();val selected=rows.firstOrNull { it.id in _uiState.value.selectedExpenseIds }
                val scope=selected?.scope ?: rows.firstOrNull()?.scope
                val ids=rows.filter { it.scope==scope }.take(MAX_EXPENSE_BATCH_SIZE).map { it.id }.toSet()
                _uiState.update { it.copy(selectedExpenseIds=if(it.selectedExpenseIds==ids) emptySet() else ids) }
            }
            ExpenseListUiIntent.OpenBatchEditor -> openBatchEditor()
            ExpenseListUiIntent.CloseBatchEditor -> if(_uiState.value.batchEditor?.isSaving!=true) _uiState.update {
                it.copy(batchEditor=if(it.batchEditor?.pending==true) it.batchEditor.copy(visible=false) else null)
            }
            ExpenseListUiIntent.ResetBatchSelection -> if(_uiState.value.batchEditor?.let { it.pending || it.isSaving }!=true) {
                batchTargets=emptyList();batchRequestId=null
                _uiState.update { it.copy(batchEditor=null,selectedExpenseIds=emptySet()) };observeExpenses()
            }
            is ExpenseListUiIntent.ChangeBatchPatch -> _uiState.update { state ->
                val editor=state.batchEditor ?: return@update state
                if(editor.isSaving || editor.pending) state else state.copy(batchEditor=editor.copy(patch=intent.patch,error=editor.error.takeIf { it==ExpenseOperationError.CONFLICT || it==ExpenseOperationError.NOT_FOUND }))
            }
            ExpenseListUiIntent.SaveBatch -> saveBatch()
            is ExpenseListUiIntent.SelectTag -> _uiState.update {
                present(it.copy(isSearchOpen = intent.tag != null || it.isSearchOpen,
                    searchPeriod = if (intent.tag != null && !it.isSearchOpen) ExpenseSearchPeriod() else it.searchPeriod,
                    filters = if(intent.tag != null && !it.isSearchOpen) ExpenseListFilters(tag = intent.tag) else it.filters.copy(tag = intent.tag)))
            }
            is ExpenseListUiIntent.OpenTags -> openTags(intent.expenseId)
            is ExpenseListUiIntent.ToggleTag -> _uiState.update { current ->
                val editor = current.tagEditor ?: return@update current
                if (editor.isSaving || editor.pending) current else current.copy(tagEditor = editor.copy(
                    tags = if (intent.tag in editor.tags) editor.tags-intent.tag else editor.tags+intent.tag, error = null))
            }
            ExpenseListUiIntent.CloseTags -> if (_uiState.value.tagEditor?.isSaving != true) _uiState.update { it.copy(tagEditor = null) }
            ExpenseListUiIntent.ReloadTags -> _uiState.value.tagEditor?.takeUnless { it.isSaving || it.pending }?.let { openTags(it.expenseId) }
            ExpenseListUiIntent.SaveTags -> saveTags()
            is ExpenseListUiIntent.DeleteExpense -> deleteExpense(intent.expenseId,intent.expectedRevision)
            ExpenseListUiIntent.RetryDelete -> deleteExpense()
            ExpenseListUiIntent.DismissDeleteError -> if (_uiState.value.pendingDeleteId == null) _uiState.update { it.copy(deleteError = null) }
            ExpenseListUiIntent.RetryExpenses -> {
                if (_uiState.value.pendingDeleteId == null) _uiState.update { it.copy(deleteError = null) }
                observeExpenses()
            }
            ExpenseListUiIntent.RetryCards -> observeCards()
            ExpenseListUiIntent.OpenSearch -> _uiState.update { if (it.isSearchOpen) it else present(it.copy(isSearchOpen = true, searchPeriod = ExpenseSearchPeriod())) }
            ExpenseListUiIntent.CloseSearch -> _uiState.update { present(it.copy(isSearchOpen = false, searchQuery = "", searchPeriod = ExpenseSearchPeriod())) }
            ExpenseListUiIntent.ClearSearch -> _uiState.update { present(it.copy(searchQuery = "")) }
            is ExpenseListUiIntent.SearchQueryChanged -> _uiState.update { present(it.copy(searchQuery = intent.query)) }
            is ExpenseListUiIntent.SelectSearchPreset -> {
                if (intent.preset != ExpenseSearchPreset.CUSTOM) {
                    val period = intent.preset.toPeriod(today())
                    _uiState.update { if (it.isSearchOpen) present(it.copy(searchPeriod = period)) else it }
                }
            }
            is ExpenseListUiIntent.SelectSearchRange -> _uiState.update {
                if (!it.isSearchOpen || intent.start > intent.endInclusive) it else present(it.copy(
                    searchPeriod = ExpenseSearchPeriod(ExpenseSearchPreset.CUSTOM, ExpenseDateRange(intent.start, intent.endInclusive))))
            }
            ExpenseListUiIntent.PreviousMonth -> _uiState.update {
                present(emptyMonthState(it.month.minusMonth(), it))
            }
            ExpenseListUiIntent.NextMonth -> _uiState.update {
                present(emptyMonthState(it.month.plusMonth(), it))
            }
            is ExpenseListUiIntent.SelectCategory -> _uiState.update {
                present(it.copy(filters = it.filters.copy(category = intent.category)))
            }
            is ExpenseListUiIntent.SelectDateRange -> _uiState.update { state ->
                if (intent.start > intent.endInclusive || intent.start < state.month.firstDay ||
                    intent.endInclusive > state.month.lastDay
                ) state else {
                    // 월 전체를 선택하면 별도 날짜 필터가 없는 상태로 정규화한다.
                    val range = if (intent.start == state.month.firstDay && intent.endInclusive == state.month.lastDay) {
                        null
                    } else ExpenseDateRange(intent.start, intent.endInclusive)
                    present(state.copy(filters = state.filters.copy(dateRange = range)))
                }
            }
            is ExpenseListUiIntent.SelectPaymentMethod -> _uiState.update { state ->
                if (intent.paymentMethod == null || state.availablePaymentMethods.any {
                    it.toExpensePaymentFilter() == intent.paymentMethod
                }) present(state.copy(filters = state.filters.copy(paymentMethod = intent.paymentMethod)))
                else state
            }
            ExpenseListUiIntent.ResetFilters -> _uiState.update {
                present(if (it.isSearchOpen) it.copy(
                    filters = it.filters.copy(category = null, paymentMethod = null, tag = null), searchPeriod = ExpenseSearchPeriod())
                    else it.copy(filters = ExpenseListFilters()))
            }
            is ExpenseListUiIntent.OpenExpense -> viewModelScope.launch {
                _effects.emit(ExpenseListUiEffect.NavigateToDetail(intent.expenseId))
            }
            ExpenseListUiIntent.ImportCapture -> viewModelScope.launch { _effects.emit(ExpenseListUiEffect.NavigateToCapture) }
            ExpenseListUiIntent.AddExpense -> viewModelScope.launch {
                _effects.emit(ExpenseListUiEffect.NavigateToAddExpense)
            }
            is ExpenseListUiIntent.ShowMonth -> _uiState.update {
                present(emptyMonthState(intent.month, it).copy(filters = ExpenseListFilters(category = intent.category), isSearchOpen = false, searchQuery = "", searchPeriod = ExpenseSearchPeriod()))
            }
        }
    }

    private fun emptyMonthState(
        month: YearMonth,
        previousState: ExpenseListUiState? = null,
    ): ExpenseListUiState {
        val state = ExpenseListUiState(
            month = month,
            periodText = "${month.month.number}.1 – ${month.month.number}.${month.numberOfDays}",
            filters = previousState?.filters?.copy(dateRange = null) ?: ExpenseListFilters(),
        )
        return if (previousState == null) state else state.copy(
            availablePaymentMethods = previousState.availablePaymentMethods,
            cardLoadFailed = previousState.cardLoadFailed,
            deletingExpenseId = previousState.deletingExpenseId,
            pendingDeleteId = previousState.pendingDeleteId,
            deleteError = previousState.deleteError,
            tagEditor = previousState.tagEditor,
            selectionMode=previousState.selectionMode,
            selectedExpenseIds=previousState.selectedExpenseIds,
            batchEditor=previousState.batchEditor,
            availableSpenders=previousState.availableSpenders,
            availableBatchCards=previousState.availableBatchCards,
            isSearchOpen = previousState.isSearchOpen,
            searchQuery = previousState.searchQuery,
            searchPeriod = previousState.searchPeriod,
        )
    }
}
