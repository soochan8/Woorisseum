package com.woorisseum.feature.transaction.model

import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth

/** 목록 화면이 그릴 값이다. 합계·필터·날짜별 그룹은 화면 바깥에서 준비한다. */
data class ExpenseListUiState(
    val month: YearMonth,
    val selectionMode: Boolean = false,
    val selectedExpenseIds: Set<String> = emptySet(),
    val batchEditor: ExpenseBatchEditorUiState? = null,
    val batchSavedCount: Int? = null,
    val availableBatchCards: List<com.woorisseum.core.domain.transaction.card.RegisteredCard> = emptyList(),
    val availableSpenders: List<ExpenseSpender> = emptyList(),
    // 두 구성원과 월별 원본이 확인됐을 때 집계한다. 미지정 지출을 임의로 배분하지 않는다.
    val comparison: ExpenseComparisonUiModel? = null,
    val comparisonOverflow: Boolean = false,
    val isSearchOpen: Boolean = false,
    val searchQuery: String = "",
    val searchPeriod: ExpenseSearchPeriod = ExpenseSearchPeriod(),
    // 로딩·실패를 빈 조회 성공과 구분한다.
    val isExpenseSourceReady: Boolean = false,
    val isLoading: Boolean = false,
    val loadError: ExpenseOperationError? = null,
    val totalAmountText: String = "0",
    val totalAmountOverflow: Boolean = false,
    val expenseCount: Int = 0,
    // 현재 검색·태그·기간·결제수단을 적용한 목록의 합계다. 월 전체 합계와 구분한다.
    val resultAmountText: String = "0",
    val resultAmountOverflow: Boolean = false,
    val resultCount: Int = 0,
    val periodText: String = "",
    val filters: ExpenseListFilters = ExpenseListFilters(),
    // 조회 연결 시 필터 적용 전 월별 원본 목록으로 결정한다.
    val hasExpensesInMonth: Boolean = false,
    val availablePaymentMethods: List<PaymentMethod> = listOf(PaymentMethod.Cash, PaymentMethod.BankTransfer),
    val cardLoadFailed: Boolean = false,
    val dayGroups: List<ExpenseDayUiModel> = emptyList(),
    val tagEditor: ExpenseTagEditorUiState? = null,
    val issuerSpending: List<CardIssuerSpendingUiModel> = emptyList(),
    val deletingExpenseId: String? = null,
    val pendingDeleteId: String? = null,
    val deleteError: ExpenseOperationError? = null,
)

/** 날짜별 헤더와 해당 날짜의 지출 행을 묶은 표시용 모델이다. */
data class ExpenseDayUiModel(
    val date: LocalDate,
    val dateLabel: String,
    val totalAmountText: String,
    val expenses: List<ExpenseItemUiModel>,
    val totalAmountOverflow: Boolean = false,
)

/** 금액·결제수단 이름 등 화면에 맞게 변환한 지출 한 줄이다. */
data class ExpenseItemUiModel(
    val id: String,
    val merchant: String,
    val amountText: String,
    val category: ExpenseCategory,
    val paymentMethodName: String,
    val memo: String? = null,
    val paymentMethod: PaymentMethod? = null,
    val spender: ExpenseSpender? = null,
    val scope: com.woorisseum.core.domain.transaction.finance.FinanceScope = com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal,
    val revision: Long = 0,
    val tags: Set<com.woorisseum.core.domain.transaction.model.ExpenseTag> = emptySet(),
)

data class ExpenseTagEditorUiState(
    val expenseId: String,
    val tags: Set<com.woorisseum.core.domain.transaction.model.ExpenseTag>,
    val isSaving: Boolean = false,
    val pending: Boolean = false,
    val error: ExpenseOperationError? = null,
)
data class CardIssuerSpendingUiModel(val issuer: String, val amountText: String, val count: Int, val overflow: Boolean)

data class ExpenseBatchEditorUiState(
    val count: Int, val patch: com.woorisseum.core.domain.transaction.model.ExpenseBatchPatch = com.woorisseum.core.domain.transaction.model.ExpenseBatchPatch(),
    val scope: com.woorisseum.core.domain.transaction.finance.FinanceScope,
    val initialDate: LocalDate,
    val visible: Boolean = true, val isSaving: Boolean = false, val pending: Boolean = false,
    val error: ExpenseOperationError? = null,
)
