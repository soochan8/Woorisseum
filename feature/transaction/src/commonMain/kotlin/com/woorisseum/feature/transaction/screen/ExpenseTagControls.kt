package com.woorisseum.feature.transaction.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.core.domain.transaction.model.ExpenseTag
import com.woorisseum.feature.transaction.model.*
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun expenseTagLabel(tag: ExpenseTag): String = stringResource(when(tag) {
    ExpenseTag.REDUCIBLE -> Res.string.expense_tag_reducible
    ExpenseTag.FIXED_COST -> Res.string.expense_tag_fixed
})

@Composable
internal fun ExpenseTagChoices(tags: Set<ExpenseTag>, enabled: Boolean, onToggle: (ExpenseTag)->Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ExpenseTag.entries.forEach { tag ->
            WoorisseumFilterChip(selected = tag in tags, enabled = enabled,
                onClick = { onToggle(tag) },label = { Text(expenseTagLabel(tag)) })
        }
    }
}

@Composable
internal fun ExpenseTagEditorDialog(state: ExpenseTagEditorUiState,onIntent:(ExpenseListUiIntent)->Unit) {
    AlertDialog(onDismissRequest = { if(!state.isSaving) onIntent(ExpenseListUiIntent.CloseTags) },
        title = { Text(stringResource(Res.string.expense_tags_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Res.string.expense_tags_hint))
                ExpenseTagChoices(state.tags,!state.isSaving && !state.pending) { onIntent(ExpenseListUiIntent.ToggleTag(it)) }
                state.error?.let { error ->
                    Text(if(state.pending) stringResource(Res.string.expense_tags_pending) else expenseErrorText(error),color=MaterialTheme.colorScheme.error)
                    if(error==ExpenseOperationError.CONFLICT || error==ExpenseOperationError.NOT_FOUND) {
                        WoorisseumTextButton(onClick={onIntent(ExpenseListUiIntent.ReloadTags)}) { Text(stringResource(Res.string.expense_retry)) }
                    }
                }
            }
        },
        confirmButton = {
            WoorisseumTextButton(enabled=!state.isSaving && state.error!=ExpenseOperationError.CONFLICT && state.error!=ExpenseOperationError.NOT_FOUND,
                onClick={onIntent(ExpenseListUiIntent.SaveTags)}) {
                Text(stringResource(if(state.pending) Res.string.expense_tags_check else Res.string.expense_save))
            }
        },dismissButton = { WoorisseumTextButton(enabled=!state.isSaving,onClick={onIntent(ExpenseListUiIntent.CloseTags)}) { Text(stringResource(Res.string.expense_delete_dismiss)) } })
}

@Composable
internal fun CardIssuerSpendingDialog(rows:List<CardIssuerSpendingUiModel>,onDismiss:()->Unit) {
    AlertDialog(onDismissRequest=onDismiss,title={Text(stringResource(Res.string.expense_issuer_spending))},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text(stringResource(Res.string.expense_issuer_basis),style=MaterialTheme.typography.bodySmall)
            if(rows.isEmpty()) Text(stringResource(Res.string.expense_issuer_empty))
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(row.issuer.ifBlank { stringResource(Res.string.expense_issuer_unknown) },Modifier.weight(1f))
                    Text(if(row.overflow) stringResource(Res.string.expense_total_overflow) else stringResource(Res.string.expense_amount_won,row.amountText))
                }
            }
        }},confirmButton={WoorisseumTextButton(onClick=onDismiss){Text(stringResource(Res.string.expense_delete_dismiss))}})
}
