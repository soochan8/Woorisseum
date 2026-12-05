package com.woorisseum.feature.transaction.card

import com.woorisseum.feature.transaction.model.toExpenseOperationError
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.common.AppResult
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

class CardListViewModel(private val repository: CardRepository,
    private val workspaceRepository: com.woorisseum.core.domain.transaction.finance.FinanceWorkspaceRepository) : ViewModel() {
    private val _uiState = MutableStateFlow(CardListUiState(isLoading = true))
    val uiState = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<CardListUiEffect>()
    val effects = _effects.asSharedFlow()

    private var observation: Job? = null
    private val deletionRequests = mutableMapOf<String, String>()

    init { observeCards() }

    private fun observeCards() {
        observation?.cancel()
        _uiState.update { it.copy(isLoading = true, loadFailed = false, deleteFailed = false, deleteError = null) }
        observation = viewModelScope.launch {
            repository.observeCards().collect { result ->
                _uiState.update { state -> when (result) {
                    is AppResult.Success -> state.copy(cards = result.data, isLoading = false, loadFailed = false)
                    is AppResult.Failure -> state.copy(isLoading = false, loadFailed = true)
                } }
            }
        }
    }

    fun onForeground() {
        viewModelScope.launch { workspaceRepository.refresh() }
    }

    fun onIntent(intent: CardListUiIntent) {
        if (_uiState.value.deletingCardId != null) return
        when (intent) {
            CardListUiIntent.Retry -> observeCards()
            CardListUiIntent.AddCard -> openEditor(null)
            is CardListUiIntent.EditCard -> openEditor(intent.cardId)
            is CardListUiIntent.DeleteCard -> {
                val card = _uiState.value.cards.firstOrNull { it.id == intent.cardId } ?: return
                _uiState.update { it.copy(deletingCardId = intent.cardId, deleteFailed = false) }
                viewModelScope.launch {
                    val requestId = deletionRequests.getOrPut(card.id) { kotlin.uuid.Uuid.random().toString() }
                    val result = repository.deleteCard(card.id, card.scope, requestId, card.revision)
                    if (result is AppResult.Success) deletionRequests.remove(card.id)
                    _uiState.update { it.copy(deletingCardId = null, deleteFailed = result is AppResult.Failure, deleteError = (result as? AppResult.Failure)?.error?.toExpenseOperationError()) }
                }
            }
        }
    }

    private fun openEditor(cardId: String?) {
        viewModelScope.launch { _effects.emit(CardListUiEffect.OpenEditor(cardId)) }
    }
}
