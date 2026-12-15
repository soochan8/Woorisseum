package com.woorisseum.feature.shopping.receipt

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.core.domain.shopping.ShoppingText
import com.woorisseum.core.domain.shopping.receipt.ShoppingReceiptLimits
import com.woorisseum.feature.shopping.resources.*
import com.woorisseum.feature.shopping.screen.ShoppingOperationError
import com.woorisseum.feature.shopping.model.ShoppingStorageError
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShoppingReceiptScreen(state: ShoppingReceiptUiState, onIntent: (ShoppingReceiptIntent) -> Unit,
    onCamera: () -> Unit, onPhotos: () -> Unit, modifier: Modifier = Modifier) {
    var showDate by remember { mutableStateOf(false) }
    Scaffold(modifier = modifier.imePadding(), containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { WoorisseumTopAppBar(title = { Text(stringResource(Res.string.receipt_title)) },
            navigationIcon = { WoorisseumTextButton(onClick = { onIntent(ShoppingReceiptIntent.Back) }) { Text(stringResource(Res.string.shopping_back)) } }) },
        bottomBar = { WoorisseumBottomActionBar {
            WoorisseumPrimaryButton(onClick = { onIntent(if (state.pending) ShoppingReceiptIntent.Retry else ShoppingReceiptIntent.Save) },
                enabled = if (state.pending) state.ready && !state.saving else state.canSave,
                modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (state.pending) Res.string.shopping_resolve_write else if (state.saving) Res.string.shopping_saving else Res.string.receipt_save))
            }
        } },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "photos") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WoorisseumSecondaryButton(onClick = onCamera, enabled = state.canEdit, modifier = Modifier.weight(1f)) { Text(stringResource(Res.string.receipt_camera)) }
                    WoorisseumSecondaryButton(onClick = onPhotos, enabled = state.canEdit, modifier = Modifier.weight(1f)) { Text(stringResource(Res.string.receipt_photos)) }
                }
            }
            if (state.loading || state.analyzing) item(key = "progress") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(if (state.analyzing) Res.string.receipt_reading else Res.string.shopping_loading))
                }
            }
            state.inputError?.let { failure -> item(key = "input-error") {
                Text(stringResource(when (failure) {
                    ReceiptInputError.PHOTO -> Res.string.receipt_photo_error
                    ReceiptInputError.READ -> Res.string.receipt_read_error
                    ReceiptInputError.LIMIT -> Res.string.receipt_limit
                    ReceiptInputError.NO_ITEMS -> Res.string.receipt_no_items
                }), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } }
            state.storageError?.let { failure -> item(key = "storage-error") {
                Column {
                    ShoppingOperationError(failure)
                    if (!state.pending) WoorisseumTextButton(onClick = { onIntent(if (failure == ShoppingStorageError.CONFLICT) ShoppingReceiptIntent.Reload else ShoppingReceiptIntent.Retry) },
                        enabled = !state.loading && !state.saving && !state.analyzing) {
                        Text(stringResource(if (failure == ShoppingStorageError.CONFLICT) Res.string.receipt_reload else Res.string.shopping_retry))
                    }
                }
            } }
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    WoorisseumTextField(value = state.merchant, onValueChange = { onIntent(ShoppingReceiptIntent.MerchantChanged(it)) },
                        enabled = state.canEdit, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(Res.string.receipt_merchant)) }, isError = !ShoppingText.valid(state.merchant))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(Res.string.receipt_date), style = MaterialTheme.typography.bodyMedium)
                        WoorisseumTextButton(onClick = { showDate = true }, enabled = state.canEdit) { Text(state.date.toString()) }
                    }
                    WoorisseumTextField(value = state.total, onValueChange = { onIntent(ShoppingReceiptIntent.TotalChanged(it)) },
                        enabled = state.canEdit, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(Res.string.receipt_total)) }, suffix = { Text(stringResource(Res.string.receipt_won)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = !validReceiptAmount(state.total))
                    state.itemTotal?.let { sum ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(Res.string.receipt_item_total), style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(Res.string.receipt_money, receiptAmountText(sum)), style = MaterialTheme.typography.bodySmall)
                        }
                        if (parseReceiptAmount(state.total)?.let { it != sum } == true) Text(stringResource(Res.string.receipt_total_difference),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item(key = "selection") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = state.rows.isNotEmpty() && state.rows.all { it.selected },
                            onCheckedChange = { onIntent(ShoppingReceiptIntent.SelectAll(it)) }, enabled = state.canEdit && state.rows.isNotEmpty())
                        Text(stringResource(Res.string.receipt_selection, state.selected.size), style = MaterialTheme.typography.titleSmall)
                    }
                    WoorisseumTextButton(onClick = { onIntent(ShoppingReceiptIntent.Edit(null)) }, enabled = state.canEdit && state.rows.size < ShoppingReceiptLimits.ITEMS) {
                        Text(stringResource(Res.string.receipt_add_item))
                    }
                }
            }
            if (state.rows.isEmpty() && !state.analyzing) item(key = "empty") {
                Text(stringResource(Res.string.receipt_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(state.rows, key = { it.item.id }) { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = row.selected, onCheckedChange = { onIntent(ShoppingReceiptIntent.Select(row.item.id, it)) }, enabled = state.canEdit)
                    Row(Modifier.weight(1f).clickable(enabled = state.canEdit) { onIntent(ShoppingReceiptIntent.Edit(row.item.id)) }.padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(row.item.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(row.item.amount?.let { stringResource(Res.string.receipt_money, receiptAmountText(it)) }
                            ?: stringResource(Res.string.receipt_amount_missing), style = MaterialTheme.typography.titleSmall,
                            color = if (row.item.amount == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    }
                }
                HorizontalDivider()
            }
        }
    }
    state.editor?.let { editor ->
        val valid = ShoppingText.valid(editor.name, true) && validReceiptAmount(editor.amount)
        AlertDialog(onDismissRequest = { onIntent(ShoppingReceiptIntent.CloseItem) }, title = { Text(stringResource(Res.string.receipt_item_title)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                WoorisseumTextField(value = editor.name, onValueChange = { onIntent(ShoppingReceiptIntent.NameChanged(it)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.shopping_quick_name)) },
                    isError = editor.name.isNotBlank() && !ShoppingText.valid(editor.name, true))
                WoorisseumTextField(value = editor.amount, onValueChange = { onIntent(ShoppingReceiptIntent.AmountChanged(it)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.receipt_amount)) }, suffix = { Text(stringResource(Res.string.receipt_won)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = !validReceiptAmount(editor.amount))
            } },
            confirmButton = { WoorisseumTextButton(onClick = { onIntent(ShoppingReceiptIntent.ApplyItem) }, enabled = valid) { Text(stringResource(Res.string.shopping_apply)) } },
            dismissButton = { WoorisseumTextButton(onClick = { onIntent(ShoppingReceiptIntent.CloseItem) }) { Text(stringResource(Res.string.shopping_cancel)) } })
    }
    if (showDate) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = state.date.toEpochDays() * 86_400_000L, yearRange = 1900..9999)
        DatePickerDialog(onDismissRequest = { showDate = false }, confirmButton = {
            WoorisseumTextButton(onClick = {
                picker.selectedDateMillis?.let { onIntent(ShoppingReceiptIntent.DateChanged(LocalDate.fromEpochDays(it / 86_400_000L))) }; showDate = false
            }, enabled = picker.selectedDateMillis != null) { Text(stringResource(Res.string.shopping_apply)) }
        }, dismissButton = { WoorisseumTextButton(onClick = { showDate = false }) { Text(stringResource(Res.string.shopping_cancel)) } }) {
            DatePicker(picker, showModeToggle = false)
        }
    }
    if (state.exitConfirmation) AlertDialog(onDismissRequest = { onIntent(ShoppingReceiptIntent.CancelExit) },
        title = { Text(stringResource(Res.string.receipt_exit_title)) },
        text = { Text(stringResource(if (state.pending || state.saving) Res.string.receipt_exit_pending else Res.string.receipt_exit_message)) },
        confirmButton = { WoorisseumTextButton(onClick = { onIntent(ShoppingReceiptIntent.ConfirmExit) }) { Text(stringResource(Res.string.receipt_exit)) } },
        dismissButton = { WoorisseumTextButton(onClick = { onIntent(ShoppingReceiptIntent.CancelExit) }) { Text(stringResource(Res.string.shopping_cancel)) } })
}
