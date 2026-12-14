package com.woorisseum.core.domain.transaction.model

import com.woorisseum.core.domain.transaction.finance.FinanceScope
import kotlinx.datetime.LocalDate

/** 새 지출 등록에 필요한 값이다. 입력창 문자열 대신 변환된 값을 받고, 저장 전이므로 식별자는 없다. */
data class NewExpense(
    val amount: Long,
    val date: LocalDate,
    val merchant: String?,
    val category: ExpenseCategory,
    val paymentMethod: PaymentMethod,
    /** 선택 입력 메모. 미입력은 null로 전달한다. */
    val memo: String? = null,
    /** null은 기존 기록 또는 사용자 확인 실패로 아직 지정되지 않은 지출이다. */
    val spender: ExpenseSpender? = null,
    val scope: FinanceScope = FinanceScope.Personal,
    val tags: Set<ExpenseTag> = emptySet(),
    /** 한 번의 저장을 식별하며 응답 유실 시 동일 요청으로 재시도한다. */
    val requestId: String? = null,
    /** 기존 지출 수정에서만 허용한다. 신규 카드 지출은 카드 소유자로 기록한다. */
    val allowCardSpenderOverride: Boolean = false,
)
