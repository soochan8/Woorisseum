package com.woorisseum.feature.transaction.card

import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.household.HouseholdRepository
import com.woorisseum.feature.transaction.viewmodel.loadExpensePeople
import com.woorisseum.core.domain.transaction.finance.*
import kotlin.uuid.Uuid
import com.woorisseum.feature.transaction.model.toExpenseOperationError
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.card.CardRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class CardEditorViewModel(
    private val repository: CardRepository, private val cardId: String?,
    private val sessionRepository: SessionRepository, private val householdRepository: HouseholdRepository,
    private val workspaceRepository: FinanceWorkspaceRepository,
) : ViewModel() {
    private var requestId = Uuid.random().toString()
    private val _uiState = MutableStateFlow(CardEditorUiState(cardId = cardId, isLoading = cardId != null, ownersLoading = true))
    val uiState = _uiState.asStateFlow()

    private var loadingOwners = false
    private var pendingState: CardEditorUiState? = null
    init { loadCard(); loadOwners() }

    private fun loadOwners() {
        if (loadingOwners) return
        loadingOwners = true
        _uiState.update { it.copy(ownersLoading = true) }
        viewModelScope.launch {
            val context = workspaceRepository.load()
            val people = loadExpensePeople(sessionRepository, householdRepository)
            _uiState.update { state ->
                val owner = state.owner ?: if (cardId == null) people.members.firstOrNull {
                    it.userId == people.currentUserId
                } else null
                state.copy(scope = if (cardId == null) (context as? AppResult.Success)?.data?.scope else state.scope, owner = owner, availableOwners = (people.members + listOfNotNull(owner)).distinctBy { it.userId },
                    ownersLoading = false, ownersFailed = people.failed || context is AppResult.Failure)
            }
            loadingOwners = false
        }
    }

    private fun loadCard() {
        if (cardId == null) return
        _uiState.update { it.copy(isLoading = true, loadFailed = false, notFound = false) }
        viewModelScope.launch {
            when (val result = repository.observeCards().first()) {
                is AppResult.Success -> {
                    val card = result.data.firstOrNull { it.id == cardId }
                    _uiState.update { it.copy(alias = card?.alias.orEmpty(), issuer = card?.issuer.orEmpty(),
                        isLoading = false, notFound = card == null, lastFour = card?.lastFour.orEmpty(), owner = card?.owner, kind = card?.kind, scope = card?.scope, revision = card?.revision ?: 0,
                        availableOwners = (it.availableOwners + listOfNotNull(card?.owner)).distinctBy { owner -> owner.userId }) }
                }
                is AppResult.Failure -> _uiState.update { it.copy(isLoading = false, loadFailed = true) }
            }
        }
    }

    fun onIntent(intent: CardEditorUiIntent) {
        val state = _uiState.value
        if (state.isSaving || state.saved) return
        if (state.savePending && intent != CardEditorUiIntent.Save) return
        if (intent != CardEditorUiIntent.Save) requestId = Uuid.random().toString()
        if (intent == CardEditorUiIntent.RetryOwners) { loadOwners(); return }
        if (state.isLoading || state.notFound) return
        if (intent == CardEditorUiIntent.Retry) { loadCard(); return }
        if (state.loadFailed) return
        when (intent) {
            CardEditorUiIntent.Retry, CardEditorUiIntent.RetryOwners -> Unit
            is CardEditorUiIntent.OwnerSelected -> _uiState.update { current ->
                val owner = current.availableOwners.firstOrNull { it.userId == intent.userId } ?: return@update current
                current.copy(owner = owner, ownerRequired = false, saveFailed = false)
            }
            is CardEditorUiIntent.KindSelected -> _uiState.update { it.copy(kind = intent.kind, kindRequired = false, saveFailed = false) }
            is CardEditorUiIntent.AliasChanged -> _uiState.update {
                it.copy(alias = intent.value, aliasRequired = it.aliasRequired && intent.value.isBlank(), saveFailed = false)
            }
            is CardEditorUiIntent.LastFourChanged -> _uiState.update { it.copy(lastFour = intent.value.filter { c -> c in '0'..'9' }.take(4), lastFourInvalid = false) }
            is CardEditorUiIntent.IssuerChanged -> _uiState.update {
                it.copy(issuer = intent.value, issuerRequired = it.issuerRequired && intent.value.isBlank(), saveFailed = false)
            }
            CardEditorUiIntent.Save -> save(state)
        }
    }

    private fun save(current: CardEditorUiState) {
        val state = pendingState ?: current
        val alias = state.alias.trim()
        val issuer = state.issuer.trim()
        val lastFour = state.lastFour.takeIf { it.isNotBlank() }
        val lastFourInvalid = lastFour != null && !Regex("[0-9]{4}").matches(lastFour)
        val invalid = lastFourInvalid || alias.isEmpty() || issuer.isEmpty() || state.owner == null || state.kind == null || state.ownersLoading || state.scope == null
        _uiState.value = state.copy(aliasRequired = alias.isEmpty(), issuerRequired = issuer.isEmpty(),
            isSaving = !invalid, lastFourInvalid = lastFourInvalid, saveFailed = false, ownerRequired = state.owner == null, kindRequired = state.kind == null)
        if (invalid) return
        pendingState = state
        viewModelScope.launch {
            val result = if (cardId == null) repository.addCard(alias, issuer, state.owner, state.kind, requireNotNull(state.scope), requestId, lastFour)
                else repository.updateCard(cardId, alias, issuer, state.owner, state.kind, requireNotNull(state.scope), requestId, state.revision, lastFour)
            val pending = result is AppResult.Failure && (result.error == com.woorisseum.core.domain.common.AppError.Finance(com.woorisseum.core.domain.common.FinanceFailure.PendingWrite) || current.savePending && result.error is com.woorisseum.core.domain.common.AppError.Remote)
            if (!pending) pendingState = null
            // 저장 성공은 State에 남겨 수집이 잠시 중단되어도 복귀 시 처리한다.
            _uiState.update { it.copy(isSaving = false, saved = result is AppResult.Success,
                saveFailed = result is AppResult.Failure, savePending = pending,
                saveError = (result as? AppResult.Failure)?.error?.toExpenseOperationError()) }
        }
    }
}
