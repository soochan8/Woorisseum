package com.woorisseum.core.domain.transaction.model

import kotlinx.datetime.LocalDate

const val MAX_EXPENSE_BATCH_SIZE = 100
/** null은 변경하지 않음이다. 태그 추가·제거는 다른 태그를 보존한다. */
data class ExpenseBatchPatch(
    val spender: ExpenseSpender? = null, val date: LocalDate? = null,
    val category: ExpenseCategory? = null, val paymentMethod: PaymentMethod? = null,
    val addTags: Set<ExpenseTag> = emptySet(), val removeTags: Set<ExpenseTag> = emptySet(),
) {
    val hasChanges: Boolean get() = spender != null || date != null || category != null || paymentMethod != null || addTags.isNotEmpty() || removeTags.isNotEmpty()
    fun isValid(): Boolean = hasChanges && addTags.intersect(removeTags).isEmpty() && spender?.userId?.isBlank() != true
}
data class ExpenseBatchTarget(val id: String, val revision: Long)

/** 카드를 새로 지정하면 소유자가 기본 지출자다. 명시한 지출자가 있으면 그 값을 우선한다. */
fun Expense.withBatchPatch(patch: ExpenseBatchPatch, resolvedPayment: PaymentMethod? = patch.paymentMethod): Expense {
    val payment = resolvedPayment ?: paymentMethod
    val nextSpender = patch.spender ?: if (patch.paymentMethod is PaymentMethod.Card) (payment as? PaymentMethod.Card)?.owner else spender
    return copy(date=patch.date ?: date, category=patch.category ?: category, paymentMethod=payment,
        spender=nextSpender, tags=(tags+patch.addTags)-patch.removeTags)
}
/** 생활비 집계와 카드 실제 사용액의 집계 기준을 분리한다. */
val Expense.countsTowardsSpending: Boolean get() = ExpenseTag.EXCLUDED !in tags
