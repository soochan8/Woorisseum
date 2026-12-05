package com.woorisseum.feature.transaction.viewmodel

import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.household.HouseholdRepository
import com.woorisseum.core.domain.transaction.finance.*
import kotlin.uuid.Uuid
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.model.Expense
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import com.woorisseum.core.domain.transaction.repository.ExpenseRepository
import com.woorisseum.feature.transaction.mapper.toFormUiState
import com.woorisseum.feature.transaction.model.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** 조회 원본의 버전으로 수정한다. 충돌·실패 시 초안을 자동으로 덮어쓰지 않는다. */
class ExpenseEditViewModel(
    private val expenseId: String, private val cardRepository: CardRepository,
    private val repository: ExpenseRepository,
    private val sessionRepository: SessionRepository, private val householdRepository: HouseholdRepository,
    private val workspaceRepository: FinanceWorkspaceRepository,
) : ViewModel() {
    private var requestId = Uuid.random().toString()
    private var original: Expense? = null
    private var pendingInput: com.woorisseum.core.domain.transaction.model.NewExpense? = null
    private var cards: List<RegisteredCard> = emptyList()
    private var cardsFailed = false
    private val _uiState = MutableStateFlow(ExpenseEditUiState(expenseId, isLoading = true))
    val uiState = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<ExpenseEditUiEffect>()
    val effects = _effects.asSharedFlow()
    private var cardObservation: Job? = null
    private var loading: Job? = null

    private var people: ExpensePeople? = null
    private var peopleLoading = false
    init { observeCards(); loadExpense(); loadPeople() }

    private fun loadPeople() {
        if (peopleLoading) return
        peopleLoading = true
        viewModelScope.launch {
            people = loadExpensePeople(sessionRepository, householdRepository)
            peopleLoading = false
            _uiState.update { state -> state.copy(form = state.form?.let(::presentForm)) }
        }
    }

    private fun originalForm() = original?.toFormUiState()
    private fun presentForm(form: ExpenseFormUiState) = form.withCards(cards, original?.paymentMethod as? PaymentMethod.Card)
        .copy(cardLoadFailed = cardsFailed)
        .let { form -> people?.let { form.withPeople(it, defaultToSelf = false) } ?: form.copy(spenderLoading = true) }

    private fun observeCards() {
        cardObservation?.cancel()
        cardObservation = viewModelScope.launch {
            cardRepository.observeCards().collect { result ->
                cardsFailed = result is AppResult.Failure
                if (result is AppResult.Success) cards = result.data
                _uiState.update { state ->
                    val form = state.form?.let(::presentForm)
                    state.copy(form = form, hasChanges = form != null && form.inputValues() != originalForm()?.inputValues())
                }
            }
        }
    }

    private fun loadExpense() {
        loading?.cancel()
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        loading = viewModelScope.launch {
            when (val result = repository.getExpense(expenseId)) {
                is AppResult.Success -> {
                    original = result.data
                    _uiState.value = ExpenseEditUiState(expenseId, presentForm(result.data.toFormUiState()))
                }
                is AppResult.Failure -> _uiState.update { it.copy(isLoading = false,
                    loadError = result.error.toExpenseOperationError()) }
            }
        }
    }

    fun onIntent(intent: ExpenseEditUiIntent) {
        val state = _uiState.value
        if (state.isSaving || state.saved) return
        if (state.saveError == ExpenseOperationError.PENDING && intent != ExpenseEditUiIntent.Submit && intent != ExpenseEditUiIntent.Cancel) return
        when (intent) {
            ExpenseEditUiIntent.Reload -> if (!state.isLoading) loadExpense()
            ExpenseEditUiIntent.Cancel -> viewModelScope.launch { _effects.emit(ExpenseEditUiEffect.NavigateBack) }
            is ExpenseEditUiIntent.FormChanged -> {
                requestId = Uuid.random().toString()
                if (state.isLoading) return
                if (intent.intent == ExpenseFormUiIntent.RetrySpenders) { loadPeople(); return }
                if (intent.intent == ExpenseFormUiIntent.RetryCards) { observeCards(); return }
                _uiState.update {
                    val form = it.form?.changed(intent.intent) ?: return@update it
                    it.copy(form = form, hasChanges = form.inputValues() != originalForm()?.inputValues(),
                        saveError = it.saveError?.takeIf { error -> error == ExpenseOperationError.CONFLICT || error == ExpenseOperationError.NOT_FOUND })
                }
            }
            ExpenseEditUiIntent.Submit -> {
                if (state.isLoading || (!state.hasChanges && state.saveError != ExpenseOperationError.PENDING) || state.saveError == ExpenseOperationError.CONFLICT ||
                    state.saveError == ExpenseOperationError.NOT_FOUND) return
                val retrying = state.saveError == ExpenseOperationError.PENDING && pendingInput != null
                val form = (if (retrying) state.form else state.form?.validated()) ?: return
                val version = original?.revision ?: return
                _uiState.value = state.copy(form = form, isSaving = retrying || !form.hasErrors, saveError = null)
                if (!retrying && form.hasErrors) return
                val input = pendingInput ?: form.toNewExpense().copy(requestId = requestId)
                pendingInput = input
                viewModelScope.launch {
                    when (val result = repository.updateExpense(expenseId, input, version)) {
                        is AppResult.Success -> _uiState.update { it.copy(isSaving = false, saved = true) }
                        is AppResult.Failure -> {
                            val error = if (state.saveError == ExpenseOperationError.PENDING && result.error is com.woorisseum.core.domain.common.AppError.Remote) ExpenseOperationError.PENDING else result.error.toExpenseOperationError()
                            if (error != ExpenseOperationError.PENDING) pendingInput = null
                            _uiState.update { it.copy(isSaving = false, saveError = error) }
                        }
                    }
                }
            }
        }
    }
}
