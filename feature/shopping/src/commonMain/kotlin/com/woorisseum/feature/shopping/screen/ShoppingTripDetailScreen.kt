package com.woorisseum.feature.shopping.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import com.woorisseum.core.designsystem.component.WoorisseumTopAppBar
import com.woorisseum.core.domain.shopping.ShoppingText
import com.woorisseum.feature.shopping.model.*
import com.woorisseum.feature.shopping.resources.*
import com.woorisseum.feature.shopping.viewmodel.ShoppingListViewModel
import com.woorisseum.feature.shopping.viewmodel.ShoppingTripDetailViewModel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun ShoppingTripDetailRoute(tripId: String, onBack: () -> Unit, viewModelStoreOwner: ViewModelStoreOwner, onOpenReceipt: (String) -> Unit) {
    val list: ShoppingListViewModel = koinViewModel(viewModelStoreOwner = viewModelStoreOwner)
    val viewModel: ShoppingTripDetailViewModel = koinViewModel(parameters = { parametersOf(tripId) })
    InitializeShoppingCategories(list::onIntent)
    ObserveShoppingLifecycle(list, showPresence = false)
    val source by list.uiState.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(source.scope, source.categoriesInitialized, source.isLoading, source.loadError, source.historyRevision) {
        viewModel.updateContext(source.scope, source.categoriesInitialized && !source.isLoading && source.loadError == null,
            source.historyRevision, source.loadError)
    }
    ShoppingTripDetailScreen(state, onBack, onOpenReceipt = onOpenReceipt) { intent ->
        if (intent == ShoppingTripDetailUiIntent.Retry && source.loadError != null) list.onIntent(ShoppingListUiIntent.Retry)
        else viewModel.onIntent(intent)
    }
}

@Composable
fun ShoppingTripDetailScreen(state: ShoppingTripDetailUiState, onBack: () -> Unit,
    modifier: Modifier = Modifier, onOpenReceipt: (String) -> Unit = {}, onIntent: (ShoppingTripDetailUiIntent) -> Unit) {
    val trip = state.trip
    Scaffold(modifier = modifier, containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { WoorisseumTopAppBar(title = { Text(stringResource(Res.string.shopping_history_title)) },
            navigationIcon = { WoorisseumTextButton(onClick = onBack) { Text(stringResource(Res.string.shopping_back)) } },
            actions = { WoorisseumTextButton(onClick = { onIntent(ShoppingTripDetailUiIntent.OpenTitle) },
                enabled = trip != null && state.ready && !state.loading && state.error == null) {
                Text(stringResource(Res.string.shopping_history_rename))
            } }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            trip?.let {
                item(key = "heading") {
                    val date = trip.completedAt.toLocalDateTime(TimeZone.currentSystemDefault())
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(shoppingTripTitle(trip), style = MaterialTheme.typography.headlineSmall)
                        Text(shoppingTripDate(trip),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(Res.string.shopping_history_item_count, trip.recordedItems.size), style = MaterialTheme.typography.labelLarge)
                        trip.receipt?.let { receipt ->
                            (receipt.total ?: receipt.itemTotal)?.let { amount ->
                                Text(stringResource(if (receipt.total != null) Res.string.receipt_payment_total else Res.string.receipt_item_total),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(Res.string.receipt_money, com.woorisseum.feature.shopping.receipt.receiptAmountText(amount)),
                                    style = MaterialTheme.typography.headlineSmall)
                            }
                            val sum = receipt.itemTotal
                            if (sum != null && receipt.total != null && sum != receipt.total) {
                                Text(stringResource(Res.string.receipt_item_total_amount, com.woorisseum.feature.shopping.receipt.receiptAmountText(sum)),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        WoorisseumTextButton(onClick = { onOpenReceipt(trip.id) }, enabled = state.ready && !state.loading && state.error == null) {
                            Text(stringResource(if (trip.receipt == null) Res.string.receipt_attach else Res.string.receipt_edit))
                        }
                    }
                }
                trip.recordedItems.groupBy { it.category }.entries.sortedBy { if (it.key == null) 1 else 0 }.forEach { (category, entries) ->
                    item(key = "category:${category?.id}") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            HorizontalDivider()
                            Text(category?.let { trip.recordedCategoryNames[it] } ?: shoppingCategoryLabel(null),
                                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    items(entries, key = { "item:${it.id}" }) { item ->
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text(item.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                trip.receipt?.items?.firstOrNull { it.id == item.id }?.let { receiptItem ->
                                    Text(receiptItem.amount?.let { stringResource(Res.string.receipt_money,
                                        com.woorisseum.feature.shopping.receipt.receiptAmountText(it)) } ?: "—", style = MaterialTheme.typography.bodyLarge)
                                }
                                item.quantity?.let { Text(it, Modifier.widthIn(max = 120.dp), style = MaterialTheme.typography.bodyMedium) }
                            }
                            item.memo?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            if (state.loading) item(key = "loading") { CircularProgressIndicator() }
            state.error?.let { error -> item(key = "error") {
                Column {
                    ShoppingOperationError(error)
                    WoorisseumTextButton(onClick = { onIntent(ShoppingTripDetailUiIntent.Retry) }, enabled = !state.loading) {
                        Text(stringResource(Res.string.shopping_retry))
                    }
                }
            } }
        }
    }
    state.editor?.takeIf { it.visible }?.let { draft ->
        val pending = draft.error == ShoppingStorageError.PENDING_WRITE
        val valid = ShoppingText.valid(draft.text)
        AlertDialog(onDismissRequest = { onIntent(ShoppingTripDetailUiIntent.CloseTitle) },
            title = { Text(stringResource(Res.string.shopping_history_rename)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = draft.text, onValueChange = { onIntent(ShoppingTripDetailUiIntent.ChangeTitle(it)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !draft.saving && !pending,
                    label = { Text(stringResource(Res.string.shopping_history_title_hint)) },
                    placeholder = { trip?.let { Text(shoppingTripTitle(it.copy(title = null))) } }, isError = !valid,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (valid) onIntent(ShoppingTripDetailUiIntent.SaveTitle) }))
                if (!valid) Text(stringResource(Res.string.shopping_history_title_long), color = MaterialTheme.colorScheme.error)
                draft.error?.let { ShoppingOperationError(it) }
                if (draft.error == ShoppingStorageError.CONFLICT) WoorisseumTextButton(onClick = { onIntent(ShoppingTripDetailUiIntent.ReloadTitle) }) {
                    Text(stringResource(Res.string.shopping_history_reload))
                }
            } },
            confirmButton = { WoorisseumTextButton(onClick = { onIntent(ShoppingTripDetailUiIntent.SaveTitle) },
                enabled = valid && !draft.saving && state.ready && !state.loading && draft.error != ShoppingStorageError.CONFLICT) {
                Text(stringResource(if (pending) Res.string.shopping_retry else Res.string.shopping_history_save))
            } },
            dismissButton = { WoorisseumTextButton(onClick = { onIntent(ShoppingTripDetailUiIntent.CloseTitle) }, enabled = !draft.saving) {
                Text(stringResource(Res.string.shopping_history_cancel))
            } })
    }
}
