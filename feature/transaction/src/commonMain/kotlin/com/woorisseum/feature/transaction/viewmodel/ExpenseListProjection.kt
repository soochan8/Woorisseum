package com.woorisseum.feature.transaction.viewmodel

import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.core.domain.transaction.search.ExpenseSearch
import com.woorisseum.feature.transaction.model.*

/** 원본에서 조건별 목록과 날짜 그룹을 다시 구성한다. 검색 결과를 원본으로 재검색하지 않는다. */
internal fun ExpenseListUiState.withExpenseResults(expenses: List<Expense>): ExpenseListUiState {
    val monthItems = expenses.filter { it.date.year == month.year && it.date.month == month.month }
    val payment = when (val selected = filters.paymentMethod) {
        null -> null
        ExpensePaymentFilter.Cash -> PaymentMethod.Cash
        ExpensePaymentFilter.BankTransfer -> PaymentMethod.BankTransfer
        is ExpensePaymentFilter.Card -> PaymentMethod.Card(selected.cardId, "")
    }
    val range = if (isSearchOpen) searchPeriod.range else filters.dateRange
    val criteria = ExpenseSearch(if (isSearchOpen) null else month, if (isSearchOpen) searchQuery else "",
        filters.category, range?.start, range?.endInclusive, payment, filters.tag)
    val visible = expenses.filter(criteria::matches).sortedWith(compareByDescending<Expense> { it.date }.thenByDescending { it.id })
    val monthTotal = monthItems.filter { it.countsTowardsSpending }.totalOrNull()
    val resultTotal = visible.filter { it.countsTowardsSpending || filters.tag == ExpenseTag.EXCLUDED }.totalOrNull()
    return copy(
        selectedExpenseIds=if(batchEditor!=null) selectedExpenseIds else selectedExpenseIds.intersect(visible.map { it.id }.toSet()),
        issuerSpending = visible.filter { it.paymentMethod is PaymentMethod.Card }.groupBy {
            (it.paymentMethod as PaymentMethod.Card).issuer.trim()
        }.entries.sortedBy { it.key }.map { (issuer, rows) ->
            val total = rows.totalOrNull()
            CardIssuerSpendingUiModel(issuer,total?.amountText().orEmpty(),rows.size,total==null)
        },
        isExpenseSourceReady = true,
        totalAmountText = monthTotal?.amountText().orEmpty(), totalAmountOverflow = monthTotal == null, expenseCount = monthItems.size,
        resultAmountText = resultTotal?.amountText().orEmpty(), resultAmountOverflow = resultTotal == null, resultCount = visible.size,
        hasExpensesInMonth = monthItems.isNotEmpty(),
        dayGroups = visible.groupBy { it.date }.map { (date, items) ->
            val dayTotal = items.filter { it.countsTowardsSpending || filters.tag == ExpenseTag.EXCLUDED }.totalOrNull()
            ExpenseDayUiModel(date, "", dayTotal?.amountText().orEmpty(), items.map { item ->
                ExpenseItemUiModel(item.id, item.merchant.orEmpty(), item.amount.amountText(), item.category,
                    paymentMethodName = "", tags = item.tags, scope = item.scope, revision = item.revision, spender = item.spender, memo = item.memo, paymentMethod = item.paymentMethod)
            }, totalAmountOverflow = dayTotal == null)
        },
    )
}

private fun Long.amountText(): String = toString().reversed().chunked(3).joinToString(",").reversed()

/** 합계만 표현 범위를 초과해도 개별 검색 결과와 금액은 유지한다. */
private fun List<Expense>.totalOrNull(): Long? {
    var total = 0L
    for (expense in this) {
        val amount = expense.amount
        if (amount > 0L && total > Long.MAX_VALUE - amount || amount < 0L && total < Long.MIN_VALUE - amount) return null
        total += amount
    }
    return total
}

/** 필터·검색 결과가 아닌 선택한 월 전체 원본으로 두 사용자 ID를 비교한다. */
internal fun ExpenseListUiState.withComparison(expenses: List<Expense>, people: List<ExpenseSpender>): ExpenseListUiState {
    if (isSearchOpen || people.size != 2) return copy(comparison = null, comparisonOverflow = false)
    val monthItems = expenses.filter { it.date.year == month.year && it.date.month == month.month }
    val summary = monthItems.spendingSummary(people.map { it.userId }.toSet())
    val firstTotal = summary.totals[people[0].userId] ?: return copy(comparison = null, comparisonOverflow = true)
    val secondTotal = summary.totals[people[1].userId] ?: return copy(comparison = null, comparisonOverflow = true)
    val maximum = maxOf(firstTotal, secondTotal, 1_000L)
    fun person(index: Int, total: Long) = ExpenseComparisonPersonUiModel(
        people[index].name.orEmpty(), people[index].emoji.expenseGlyph(), total.amountText(),
        (total.toDouble() / maximum.toDouble()).toFloat().coerceIn(0f, 1f))
    return copy(comparisonOverflow = false, comparison = ExpenseComparisonUiModel(
        person(0, firstTotal), person(1, secondTotal), maximum.amountText(), (maximum / 2).amountText(),
        summary.excludedCount, summary.excludedTotal?.amountText()))
}
