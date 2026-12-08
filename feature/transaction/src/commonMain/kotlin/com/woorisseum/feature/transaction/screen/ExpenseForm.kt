package com.woorisseum.feature.transaction.screen

import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import com.woorisseum.core.designsystem.component.WoorisseumTextField
import com.woorisseum.core.designsystem.component.WoorisseumFilterChip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import com.woorisseum.feature.transaction.model.ExpenseAmountInputError
import com.woorisseum.feature.transaction.model.ExpenseFormUiIntent
import com.woorisseum.feature.transaction.model.ExpenseFormUiState
import com.woorisseum.feature.transaction.resources.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.jetbrains.compose.resources.stringResource

/** 등록·수정 공통 입력 UI다. 저장과 화면 이동은 부모 화면이 담당한다. */
@Composable
internal fun ExpenseForm(
    state: ExpenseFormUiState,
    onIntent: (ExpenseFormUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    onOpenCards: () -> Unit = {},
    enabled: Boolean = true,
) {
    var showCards by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    if(showCards) {
        val cards = state.availablePaymentMethods.filterIsInstance<com.woorisseum.core.domain.transaction.model.PaymentMethod.Card>()
        androidx.compose.material3.AlertDialog(onDismissRequest={showCards=false},
            title={Text(stringResource(Res.string.expense_choose_card))},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(cards.isEmpty()) Text(stringResource(Res.string.expense_no_eligible_card))
                cards.forEach { card ->
                    WoorisseumTextButton(enabled=enabled,onClick={
                        onIntent(ExpenseFormUiIntent.PaymentMethodSelected(card));showCards=false
                    }) { Text(paymentLabel(card)) }
                }
            }},
            confirmButton={WoorisseumTextButton(enabled=enabled,onClick={showCards=false;onOpenCards()}){Text(stringResource(Res.string.card_management_title))}},
            dismissButton={WoorisseumTextButton(onClick={showCards=false}){Text(stringResource(Res.string.expense_delete_dismiss))}})
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        FinanceScopeLabel(state.scope)
        ExpenseAmountInput(state.amountInput, state.amountError, { onIntent(ExpenseFormUiIntent.AmountChanged(it)) }, enabled = enabled)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.expense_spender_label), style = MaterialTheme.typography.labelLarge)
            if (state.paymentMethod is PaymentMethod.Card) {
                Text(spenderLabel(state.spender), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(Res.string.expense_card_owner_policy), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.cardOwnerMissing) Text(stringResource(Res.string.expense_card_owner_required),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } else if (state.spenderLoading) {
                Text(stringResource(Res.string.expense_spender_loading), style = MaterialTheme.typography.bodySmall)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.availableSpenders.forEach { person ->
                        WoorisseumFilterChip(enabled = enabled,
                            selected = state.spender?.userId == person.userId,
                            onClick = { onIntent(ExpenseFormUiIntent.SpenderSelected(person.userId)) },
                            label = { Text(spenderLabel(person)) })
                    }
                }
                if (state.spender == null) Text(stringResource(Res.string.expense_spender_unassigned),
                    style = MaterialTheme.typography.bodySmall)
                if (state.spenderLoadFailed) {
                    Text(stringResource(Res.string.expense_spender_load_failed), style = MaterialTheme.typography.bodySmall)
                    WoorisseumTextButton(enabled = enabled, onClick = { onIntent(ExpenseFormUiIntent.RetrySpenders) }) {
                        Text(stringResource(Res.string.card_retry))
                    }
                }
            }
        }
        Column {
            Text(stringResource(Res.string.expense_date_label), style = MaterialTheme.typography.labelLarge)
            WoorisseumTextButton(onClick = { showDatePicker = true }, enabled = enabled) {
                Text(stringResource(
                    Res.string.expense_date_value, state.date.year, state.date.month.number, state.date.day,
                ))
            }
        }
        WoorisseumTextField(
            value = state.merchantInput,
            enabled = enabled,
            onValueChange = { onIntent(ExpenseFormUiIntent.MerchantChanged(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(Res.string.expense_merchant_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.expense_category_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExpenseCategory.entries.forEach { category ->
                    WoorisseumFilterChip(
                        enabled = enabled,
                        selected = state.category == category,
                        onClick = { onIntent(ExpenseFormUiIntent.CategorySelected(category)) },
                        label = { Text(stringResource(when (category) {
                            ExpenseCategory.FIXED -> Res.string.expense_category_fixed
                            ExpenseCategory.VARIABLE -> Res.string.expense_category_variable
                            ExpenseCategory.IMPULSE -> Res.string.expense_category_impulse
                        })) },
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.expense_payment_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.availablePaymentMethods.filter { it !is com.woorisseum.core.domain.transaction.model.PaymentMethod.Card }.forEach { method ->
                    WoorisseumFilterChip(enabled = enabled, selected = state.paymentMethod == method,
                        onClick = { onIntent(ExpenseFormUiIntent.PaymentMethodSelected(method)) },
                        label = { Text(paymentLabel(method)) })
                }
                WoorisseumFilterChip(selected = state.paymentMethod is com.woorisseum.core.domain.transaction.model.PaymentMethod.Card,
                    enabled = enabled, onClick = { showCards = true }, label = {
                        Text((state.paymentMethod as? com.woorisseum.core.domain.transaction.model.PaymentMethod.Card)?.let { paymentLabel(it) }
                            ?: stringResource(Res.string.expense_choose_card))
                    })
            }
            if (state.cardLoadFailed) {
                Text(stringResource(Res.string.card_load_failed), color = MaterialTheme.colorScheme.error)
                WoorisseumTextButton(onClick = { onIntent(ExpenseFormUiIntent.RetryCards) }, enabled = enabled) {
                    Text(stringResource(Res.string.card_retry))
                }
            }
            if (state.paymentMethodRequired) {
                Text(
                    stringResource(Res.string.expense_payment_required),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.expense_tags_title),style=MaterialTheme.typography.labelLarge)
            ExpenseTagChoices(state.tags,enabled) { onIntent(ExpenseFormUiIntent.TagToggled(it)) }
        }
        ExpenseMemoInput(state.memoInput, { onIntent(ExpenseFormUiIntent.MemoChanged(it)) }, enabled = enabled)
    }
    if (showDatePicker) {
        ExpenseDateDialog(
            date = state.date,
            onDismiss = { showDatePicker = false },
            onConfirm = { date ->
                onIntent(ExpenseFormUiIntent.DateChanged(date))
                showDatePicker = false
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpenseDateDialog(date: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate) -> Unit) {
    // Material 날짜 선택기의 millis는 UTC 날짜다. 기기 시간대로 변환하면 날짜가 바뀔 수 있다.
    val pickerState = rememberDatePickerState(initialSelectedDateMillis = date.toEpochDays() * 86_400_000L)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            WoorisseumTextButton(
                enabled = pickerState.selectedDateMillis != null,
                onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        onConfirm(LocalDate.fromEpochDays(millis / 86_400_000L))
                    }
                },
            ) { Text(stringResource(Res.string.expense_confirm)) }
        },
        dismissButton = {
            WoorisseumTextButton(onClick = onDismiss) { Text(stringResource(Res.string.expense_cancel)) }
        },
    ) { DatePicker(state = pickerState) }
}
