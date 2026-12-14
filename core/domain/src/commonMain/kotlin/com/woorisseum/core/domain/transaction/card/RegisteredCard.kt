package com.woorisseum.core.domain.transaction.card

import com.woorisseum.core.domain.transaction.finance.FinanceScope
import com.woorisseum.core.domain.transaction.model.ExpenseSpender

enum class CardKind { CREDIT, DEBIT }

/** 소유자는 사용자 ID로 구분한다. 기존 카드의 미설정 정보는 임의로 추정하지 않는다. */
data class RegisteredCard(
    val id: String, val alias: String, val issuer: String,
    val owner: ExpenseSpender? = null, val kind: CardKind? = null,
    val scope: FinanceScope = FinanceScope.Personal, val revision: Long = 0,
    val lastFour: String? = null,
)
