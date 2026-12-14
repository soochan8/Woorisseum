package com.woorisseum.core.domain.transaction.model

/** null 합계는 Long 범위 초과다. 미지정·현재 구성원 외 내역은 따로 유지한다. */
data class ExpenseSpendingSummary(val totals: Map<String, Long?>, val excludedCount: Int, val excludedTotal: Long?)

fun List<Expense>.spendingSummary(memberIds: Set<String>): ExpenseSpendingSummary {
    val included = filter { it.countsTowardsSpending }
    val grouped = included.groupBy { it.spender?.userId }
    val excluded = included.filter { it.spender?.userId !in memberIds }
    return ExpenseSpendingSummary(memberIds.associateWith { grouped[it].orEmpty().expenseTotalOrNull() },
        excluded.size, excluded.expenseTotalOrNull())
}

private fun List<Expense>.expenseTotalOrNull(): Long? {
    var total = 0L
    for (expense in this) {
        val amount = expense.amount
        if (amount > 0 && total > Long.MAX_VALUE - amount || amount < 0 && total < Long.MIN_VALUE - amount) return null
        total += amount
    }
    return total
}
