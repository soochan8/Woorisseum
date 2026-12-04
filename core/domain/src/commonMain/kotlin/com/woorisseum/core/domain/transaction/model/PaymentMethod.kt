package com.woorisseum.core.domain.transaction.model

/** 지출에 사용한 결제수단이다. 신용·체크카드는 카드명을 선택하는 동일한 방식으로 다룬다. */
sealed interface PaymentMethod {
    data object Cash : PaymentMethod

    data object BankTransfer : PaymentMethod

    /** 동명이거나 이름이 바뀐 카드를 구분할 수 있도록 식별자와 이름을 함께 전달한다. */
    data class Card(
        val cardId: String,
        val name: String,
        val issuer: String = "",
        /** 결제 당시 소유자. 카드 관리 정보 변경과 독립적인 지출 귀속 스냅샷이다. */
        val owner: ExpenseSpender? = null,
    ) : PaymentMethod
}

/** 카드 결제는 실제 입력자 대신 카드 소유자의 지출로 귀속한다. */
fun PaymentMethod.spenderFor(manualSpender: ExpenseSpender?): ExpenseSpender? = when (this) {
    is PaymentMethod.Card -> owner
    PaymentMethod.Cash, PaymentMethod.BankTransfer -> manualSpender
}
