package com.woorisseum.feature.transaction.model

import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import com.woorisseum.core.domain.transaction.model.isValidExpenseAmount
import kotlinx.datetime.LocalDate
import com.woorisseum.core.domain.transaction.model.spenderFor

/** 등록·수정이 공유하는 입력값과 필드 검증 상태다. 저장 결과는 포함하지 않는다. */
data class ExpenseFormUiState(
    val date: LocalDate,
    val scope: com.woorisseum.core.domain.transaction.finance.FinanceScope? = com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal,
    val amountInput: String = "",
    val merchantInput: String = "",
    val memoInput: String = "",
    val tags: Set<com.woorisseum.core.domain.transaction.model.ExpenseTag> = emptySet(),
    val category: ExpenseCategory = ExpenseCategory.VARIABLE,
    val paymentMethod: PaymentMethod? = null,
    val availablePaymentMethods: List<PaymentMethod> = listOf(PaymentMethod.Cash, PaymentMethod.BankTransfer),
    val amountError: ExpenseAmountInputError? = null,
    val paymentMethodRequired: Boolean = false,
    val cardLoadFailed: Boolean = false,
    val spender: ExpenseSpender? = null,
    /** 현금·이체 선택으로 돌아갈 때 사용자의 수동 선택을 복원한다. */
    val manualSpender: ExpenseSpender? = null,
    val historicalCardId: String? = null,
    val canEditCardSpender: Boolean = false,
    val availableSpenders: List<ExpenseSpender> = emptyList(),
    val spenderLoading: Boolean = false,
    val spenderLoadFailed: Boolean = false,
) {
    val cardOwnerMissing: Boolean get() = (paymentMethod as? PaymentMethod.Card)?.let {
        it.owner == null && it.cardId != historicalCardId
    } == true
    val hasErrors: Boolean get() = scope == null || amountError != null || paymentMethodRequired || spenderLoading || cardOwnerMissing
}

sealed interface ExpenseFormUiIntent {
    data class TagToggled(val tag: com.woorisseum.core.domain.transaction.model.ExpenseTag) : ExpenseFormUiIntent
    data object RetrySpenders : ExpenseFormUiIntent
    data class SpenderSelected(val userId: String) : ExpenseFormUiIntent
    data object RetryCards : ExpenseFormUiIntent
    data class AmountChanged(val value: String) : ExpenseFormUiIntent
    data class MerchantChanged(val value: String) : ExpenseFormUiIntent
    data class MemoChanged(val value: String) : ExpenseFormUiIntent
    data class DateChanged(val date: LocalDate) : ExpenseFormUiIntent
    data class CategorySelected(val category: ExpenseCategory) : ExpenseFormUiIntent
    data class PaymentMethodSelected(val paymentMethod: PaymentMethod) : ExpenseFormUiIntent
}

/** 부수효과 없이 입력값만 전이한다. 제출·저장 정책은 각 ViewModel이 결정한다. */
internal fun ExpenseFormUiState.changed(intent: ExpenseFormUiIntent): ExpenseFormUiState = when (intent) {
    is ExpenseFormUiIntent.TagToggled -> copy(tags = if (intent.tag in tags) tags - intent.tag else tags + intent.tag)
    ExpenseFormUiIntent.RetrySpenders -> this
    is ExpenseFormUiIntent.SpenderSelected -> availableSpenders.firstOrNull { it.userId == intent.userId }
        ?.let { if (paymentMethod is PaymentMethod.Card && !canEditCardSpender) this else copy(spender = it, manualSpender = it) } ?: this
    ExpenseFormUiIntent.RetryCards -> this
    is ExpenseFormUiIntent.AmountChanged -> copy(
        amountInput = intent.value,
        amountError = if (amountError == null) null else validateExpenseAmount(intent.value),
    )
    is ExpenseFormUiIntent.MerchantChanged -> copy(merchantInput = intent.value)
    is ExpenseFormUiIntent.MemoChanged -> copy(memoInput = intent.value)
    is ExpenseFormUiIntent.DateChanged -> copy(date = intent.date)
    is ExpenseFormUiIntent.CategorySelected -> copy(category = intent.category)
    is ExpenseFormUiIntent.PaymentMethodSelected -> if (intent.paymentMethod in availablePaymentMethods) {
        val manual = if (paymentMethod is PaymentMethod.Card) manualSpender else spender
        copy(paymentMethod = intent.paymentMethod, paymentMethodRequired = false,
            manualSpender = manual, spender = intent.paymentMethod.spenderFor(manual))
    } else this
}

internal fun ExpenseFormUiState.validated() = copy(
    amountError = validateExpenseAmount(amountInput),
    paymentMethodRequired = paymentMethod == null,
)

internal fun validateExpenseAmount(input: String): ExpenseAmountInputError? {
    if (input.isBlank()) return ExpenseAmountInputError.REQUIRED
    // 부호·소수·문자를 제거해 사용자가 입력한 금액을 바꾸지 않는다.
    if (input.any { it !in '0'..'9' }) return ExpenseAmountInputError.INVALID_INTEGER
    val amount = input.toLongOrNull() ?: return ExpenseAmountInputError.OUT_OF_RANGE
    return if (isValidExpenseAmount(amount)) null else ExpenseAmountInputError.NOT_POSITIVE
}

enum class ExpenseAmountInputError { REQUIRED, INVALID_INTEGER, OUT_OF_RANGE, NOT_POSITIVE }

/** 검증을 통과한 입력을 업무 입력 모델로 변환한다. 저장·상태 전이는 하지 않는다. */
internal fun ExpenseFormUiState.toNewExpense() = com.woorisseum.core.domain.transaction.model.NewExpense(
    tags = tags.toSet(), scope = requireNotNull(scope), amount = requireNotNull(amountInput.toLongOrNull()), date = date,
    merchant = merchantInput.trim().takeIf { it.isNotEmpty() }, category = category,
    allowCardSpenderOverride = canEditCardSpender && paymentMethod is PaymentMethod.Card,
    spender = if (canEditCardSpender) spender else paymentMethod?.spenderFor(spender), paymentMethod = requireNotNull(paymentMethod), memo = memoInput.trim().takeIf { it.isNotEmpty() },
)
