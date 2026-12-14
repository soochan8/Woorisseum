package com.woorisseum.feature.transaction.card

import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.card.CardKind
import com.woorisseum.core.domain.transaction.model.ExpenseSpender

data class CardListUiState(
    val cards: List<RegisteredCard> = emptyList(),
    val deletingCardId: String? = null,
    val deleteFailed: Boolean = false,
    val isLoading: Boolean = false,
    val loadFailed: Boolean = false,
    val deleteError: com.woorisseum.feature.transaction.model.ExpenseOperationError? = null,
)

sealed interface CardListUiIntent {
    data object Retry : CardListUiIntent
    data object AddCard : CardListUiIntent
    data class EditCard(val cardId: String) : CardListUiIntent
    data class DeleteCard(val cardId: String) : CardListUiIntent
}

sealed interface CardListUiEffect {
    data class OpenEditor(val cardId: String?) : CardListUiEffect
}

data class CardEditorUiState(
    val cardId: String? = null,
    val alias: String = "",
    val issuer: String = "",
    val lastFour: String = "",
    val lastFourInvalid: Boolean = false,
    val aliasRequired: Boolean = false,
    val issuerRequired: Boolean = false,
    val isLoading: Boolean = false,
    val notFound: Boolean = false,
    val isSaving: Boolean = false,
    val saveFailed: Boolean = false,
    val saved: Boolean = false,
    val loadFailed: Boolean = false,
    val owner: ExpenseSpender? = null,
    val kind: CardKind? = null,
    val availableOwners: List<ExpenseSpender> = emptyList(),
    val ownersLoading: Boolean = false,
    val ownersFailed: Boolean = false,
    val ownerRequired: Boolean = false,
    val kindRequired: Boolean = false,
    val scope: com.woorisseum.core.domain.transaction.finance.FinanceScope? = null,
    val revision: Long = 0,
    val savePending: Boolean = false,
    val saveError: com.woorisseum.feature.transaction.model.ExpenseOperationError? = null,
)

sealed interface CardEditorUiIntent {
    data class OwnerSelected(val userId: String) : CardEditorUiIntent
    data class KindSelected(val kind: CardKind) : CardEditorUiIntent
    data object RetryOwners : CardEditorUiIntent
    data class AliasChanged(val value: String) : CardEditorUiIntent
    data class LastFourChanged(val value: String) : CardEditorUiIntent
    data class IssuerChanged(val value: String) : CardEditorUiIntent
    data object Retry : CardEditorUiIntent
    data object Save : CardEditorUiIntent
}
