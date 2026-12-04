package com.woorisseum.feature.transaction.screen

import androidx.compose.runtime.Composable
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.feature.transaction.model.expenseGlyph
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun spenderLabel(spender: ExpenseSpender?): String = if (spender == null) {
    stringResource(Res.string.expense_spender_unassigned)
} else stringResource(Res.string.expense_spender_person, spender.emoji.expenseGlyph(),
    spender.name ?: stringResource(Res.string.expense_spender_profile_missing))
