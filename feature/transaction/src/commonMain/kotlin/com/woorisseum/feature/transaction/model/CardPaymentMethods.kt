package com.woorisseum.feature.transaction.model

import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.model.PaymentMethod

internal fun List<RegisteredCard>.toPaymentMethods(): List<PaymentMethod> =
    listOf(PaymentMethod.Cash, PaymentMethod.BankTransfer) + map { PaymentMethod.Card(it.id, it.alias, it.issuer, it.owner) }

/** 삭제된 등록 카드는 제거하되, 수정 중인 지출의 원래 카드만 선택지에 보존한다. */
internal fun ExpenseFormUiState.withCards(
    cards: List<RegisteredCard>,
    originalCard: PaymentMethod.Card? = null,
): ExpenseFormUiState {
    val eligible = cards.filter { it.scope == scope }
    val methods = eligible.toPaymentMethods().map { method ->
        // 수정 중인 원래 카드는 결제 당시 소유자·카드 정보를 유지한다.
        if (method is PaymentMethod.Card && method.cardId == originalCard?.cardId) originalCard else method
    }
    val available = if (originalCard != null && eligible.none { it.id == originalCard.cardId }) {
        methods + originalCard
    } else methods
    val selectedCard = paymentMethod as? PaymentMethod.Card
    val selected = if (selectedCard == null) paymentMethod else
        available.filterIsInstance<PaymentMethod.Card>().firstOrNull { it.cardId == selectedCard.cardId }
    return copy(availablePaymentMethods = available, paymentMethod = selected, cardLoadFailed = false,
        spender = if (selectedCard != null) {
            if (selected is PaymentMethod.Card) { if (canEditCardSpender) spender else selected.owner } else manualSpender
        } else spender)
}

/** 선택지나 카드 표시명 변경만으로 지출 수정 여부가 바뀌지 않게 한다. */
internal fun ExpenseFormUiState.inputValues(): ExpenseFormUiState = copy(
    manualSpender = null, historicalCardId = null, availableSpenders = emptyList(), spenderLoading = false, spenderLoadFailed = false,
    availablePaymentMethods = emptyList(), amountError = null, paymentMethodRequired = false, cardLoadFailed = false,
    spender = spender?.copy(name = null, emoji = null),
    paymentMethod = (paymentMethod as? PaymentMethod.Card)?.copy(name = "", issuer = "", owner = null) ?: paymentMethod,
)
