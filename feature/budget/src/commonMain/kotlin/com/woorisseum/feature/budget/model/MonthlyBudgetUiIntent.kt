package com.woorisseum.feature.budget.model

import com.woorisseum.core.domain.transaction.model.ExpenseCategory

sealed interface MonthlyBudgetUiIntent {
    data object Retry : MonthlyBudgetUiIntent
    data object PreviousMonth : MonthlyBudgetUiIntent
    data object NextMonth : MonthlyBudgetUiIntent
    data object EditBudget : MonthlyBudgetUiIntent
    data class AmountChanged(val value: String) : MonthlyBudgetUiIntent
    data object CancelEditing : MonthlyBudgetUiIntent
    data object ApplyBudget : MonthlyBudgetUiIntent
    data class ViewCategory(val category: ExpenseCategory) : MonthlyBudgetUiIntent
    data object ViewExpenses : MonthlyBudgetUiIntent
}
