package com.woorisseum.feature.transaction.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpenseTagEditorDialog(state: ExpenseTagEditorUiState,onIntent:(ExpenseListUiIntent)->Unit) {
    val saving=rememberUpdatedState(state.isSaving)
    val confirmChange=remember { { value:SheetValue -> value!=SheetValue.Hidden || !saving.value } }
    ModalBottomSheet(onDismissRequest={if(!state.isSaving) onIntent(ExpenseListUiIntent.CloseTags)},
        sheetState=rememberBottomSheetState(initialValue=SheetValue.Hidden,
            enabledValues=setOf(SheetValue.Hidden,SheetValue.Expanded),confirmValueChange=confirmChange),
        sheetGesturesEnabled=!state.isSaving,containerColor=MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=24.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.expense_tags_editor_title),style=MaterialTheme.typography.titleLarge)
            Text(stringResource(Res.string.expense_tags_hint),style=MaterialTheme.typography.bodySmall,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            ExpenseTag.entries.forEach { tag ->
                val enabled=!state.isSaving && !state.pending
                Row(Modifier.fillMaxWidth().toggleable(value=tag in state.tags,enabled=enabled,role=androidx.compose.ui.semantics.Role.Checkbox) {
                    onIntent(ExpenseListUiIntent.ToggleTag(tag))
                }.heightIn(min=64.dp).padding(vertical=8.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(expenseTagLabel(tag),style=MaterialTheme.typography.bodyLarge)
                        Text(stringResource(if(tag==ExpenseTag.REDUCIBLE) Res.string.expense_tags_reducible_hint else Res.string.expense_tags_fixed_hint),
                            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Checkbox(checked=tag in state.tags,onCheckedChange=null,enabled=enabled)
                }
            }
            state.error?.let { error ->
                Text(if(state.pending) stringResource(Res.string.expense_tags_pending) else expenseErrorText(error),
                    color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                if(error==ExpenseOperationError.CONFLICT || error==ExpenseOperationError.NOT_FOUND) {
                    WoorisseumTextButton(onClick={onIntent(ExpenseListUiIntent.ReloadTags)}) { Text(stringResource(Res.string.expense_retry)) }
                }
            }
            WoorisseumPrimaryButton(modifier=Modifier.fillMaxWidth(),
                enabled=!state.isSaving && state.error!=ExpenseOperationError.CONFLICT && state.error!=ExpenseOperationError.NOT_FOUND,
                onClick={onIntent(ExpenseListUiIntent.SaveTags)}) {
                Text(stringResource(if(state.pending) Res.string.expense_tags_check else Res.string.expense_save))
            }
        }
    }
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

/** 목록 행에서는 짧은 칩만 표시하고 편집은 태그 하단 시트로 연결한다. */
@Composable
internal fun ExpenseRowTags(tags: Set<ExpenseTag>, enabled: Boolean, onEdit: () -> Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp),
        modifier=Modifier.padding(top=8.dp)) {
        if(tags.isEmpty()) {
            Surface(onClick=onEdit,enabled=enabled,
                shape=androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                color=MaterialTheme.colorScheme.surface,
                border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text("+",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(Res.string.expense_tags_compact),style=MaterialTheme.typography.labelSmall,
                        color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else tags.sortedBy { it.name }.forEach { tag ->
            Surface(onClick=onEdit,enabled=enabled,shape=androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                color=MaterialTheme.colorScheme.secondaryContainer) {
                Text(expenseTagLabel(tag),Modifier.padding(horizontal=10.dp,vertical=6.dp),
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}
