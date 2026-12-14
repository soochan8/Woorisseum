package com.woorisseum.feature.transaction.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.feature.transaction.model.*
import com.woorisseum.feature.transaction.resources.*
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource

/** 선택한 필드만 변경한다. 실제 대상 버전·요청 식별자는 ViewModel이 보존한다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpenseBatchEditorSheet(editor: ExpenseBatchEditorUiState, people: List<ExpenseSpender>,
    cards: List<RegisteredCard>, onIntent: (ExpenseListUiIntent)->Unit) {
    var showDate by remember { mutableStateOf(false) }
    var showCards by remember { mutableStateOf(false) }
    val saving=rememberUpdatedState(editor.isSaving)
    val confirm=remember { { value: SheetValue -> value!=SheetValue.Hidden || !saving.value } }
    val patch=editor.patch
    val enabled=!editor.isSaving && !editor.pending
    fun change(next: ExpenseBatchPatch) { onIntent(ExpenseListUiIntent.ChangeBatchPatch(next)) }
    if(showDate) ExpenseDateDialog(patch.date ?: editor.initialDate, {showDate=false}) {
        change(patch.copy(date=it));showDate=false
    }
    if(showCards) ExpenseCardPickerSheet(cards.map {
        ExpenseCardChoice(it.id,it.alias,listOfNotNull(it.issuer,it.lastFour,it.owner?.name).joinToString(" · "),enabled=it.owner!=null && it.kind!=null)
    }, (patch.paymentMethod as? PaymentMethod.Card)?.cardId, onSelect={ id ->
        cards.firstOrNull { it.id==id }?.let { card -> change(patch.copy(paymentMethod=PaymentMethod.Card(card.id,card.alias,card.issuer,card.owner))) }
        showCards=false
    },onDismiss={showCards=false})
    ModalBottomSheet(onDismissRequest={onIntent(ExpenseListUiIntent.CloseBatchEditor)},
        sheetState=rememberBottomSheetState(initialValue=SheetValue.Hidden,
            enabledValues=setOf(SheetValue.Hidden,SheetValue.Expanded),confirmValueChange=confirm),
        sheetGesturesEnabled=!editor.isSaving,containerColor=MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=24.dp),
            verticalArrangement=Arrangement.spacedBy(20.dp)) {
            Text(stringResource(Res.string.expense_batch_title,editor.count),style=MaterialTheme.typography.titleLarge)
            BatchSection(stringResource(Res.string.expense_batch_spender)) {
                BatchChip(patch.spender==null,enabled,stringResource(Res.string.expense_batch_keep)) {change(patch.copy(spender=null))}
                people.forEach { person -> BatchChip(patch.spender?.userId==person.userId,enabled,spenderLabel(person)) {change(patch.copy(spender=person))} }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(stringResource(Res.string.expense_batch_date),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                WoorisseumTextButton(enabled=enabled,onClick={showDate=true}) {
                    Text(patch.date?.let { stringResource(Res.string.expense_date_value,it.year,it.month.ordinal+1,it.day) }
                        ?:stringResource(Res.string.expense_batch_keep))
                }
                if(patch.date!=null) WoorisseumTextButton(enabled=enabled,onClick={change(patch.copy(date=null))}) {Text(stringResource(Res.string.expense_batch_keep))}
            }
            BatchSection(stringResource(Res.string.expense_batch_category)) {
                BatchChip(patch.category==null,enabled,stringResource(Res.string.expense_batch_keep)) {change(patch.copy(category=null))}
                ExpenseCategory.entries.forEach { category ->
                    val label=stringResource(when(category) { ExpenseCategory.FIXED->Res.string.expense_category_fixed;ExpenseCategory.VARIABLE->Res.string.expense_category_variable;ExpenseCategory.IMPULSE->Res.string.expense_category_impulse })
                    BatchChip(patch.category==category,enabled,label) {change(patch.copy(category=category))}
                }
            }
            BatchSection(stringResource(Res.string.expense_batch_payment)) {
                BatchChip(patch.paymentMethod==null,enabled,stringResource(Res.string.expense_batch_keep)) {change(patch.copy(paymentMethod=null))}
                listOf(PaymentMethod.Cash,PaymentMethod.BankTransfer).forEach { payment ->
                    BatchChip(patch.paymentMethod==payment,enabled,paymentLabel(payment)) {change(patch.copy(paymentMethod=payment))}
                }
                BatchChip(patch.paymentMethod is PaymentMethod.Card,enabled && cards.isNotEmpty(),
                    (patch.paymentMethod as? PaymentMethod.Card)?.name ?: stringResource(Res.string.expense_choose_card)) {showCards=true}
            }
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.expense_tags_compact),style=MaterialTheme.typography.titleSmall)
                ExpenseTag.entries.forEach { tag ->
                    Column {
                        Text(expenseTagLabel(tag),style=MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            fun tags(mode: Int) = patch.copy(addTags=if(mode==1) patch.addTags+tag else patch.addTags-tag,
                                removeTags=if(mode==2) patch.removeTags+tag else patch.removeTags-tag)
                            BatchChip(tag !in patch.addTags && tag !in patch.removeTags,enabled,stringResource(Res.string.expense_batch_keep_tag)) {change(tags(0))}
                            BatchChip(tag in patch.addTags,enabled,stringResource(Res.string.expense_batch_add_tag)) {change(tags(1))}
                            BatchChip(tag in patch.removeTags,enabled,stringResource(Res.string.expense_batch_remove_tag)) {change(tags(2))}
                        }
                    }
                }
            }
            editor.error?.let { error ->
                Text(if(editor.pending) stringResource(Res.string.expense_tags_pending) else expenseErrorText(error),
                    color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
                if(error==ExpenseOperationError.CONFLICT || error==ExpenseOperationError.NOT_FOUND) {
                    WoorisseumTextButton(onClick={onIntent(ExpenseListUiIntent.ResetBatchSelection)}) {Text(stringResource(Res.string.expense_batch_retry_selection))}
                }
            }
            WoorisseumPrimaryButton(enabled=!editor.isSaving && patch.isValid() && editor.error !in setOf(ExpenseOperationError.CONFLICT,ExpenseOperationError.NOT_FOUND),
                modifier=Modifier.fillMaxWidth(),onClick={onIntent(ExpenseListUiIntent.SaveBatch)}) {
                Text(stringResource(if(editor.isSaving) Res.string.expense_saving else if(editor.pending) Res.string.expense_tags_check else Res.string.expense_save))
            }
        }
    }
}
@Composable
private fun BatchSection(title: String, content: @Composable FlowRowScope.()->Unit) {
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,style=MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),content=content)
    }
}
@Composable
private fun BatchChip(selected: Boolean, enabled: Boolean, label: String, onClick:()->Unit) {
    WoorisseumFilterChip(selected=selected,enabled=enabled,onClick=onClick,label={Text(label)})
}
