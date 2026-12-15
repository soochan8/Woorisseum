package com.woorisseum.feature.shopping.screen

import com.woorisseum.core.designsystem.component.WoorisseumTopAppBar
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.woorisseum.core.designsystem.component.SwipeToRevealDeleteRow
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.woorisseum.core.domain.shopping.ShoppingTrip
import com.woorisseum.feature.shopping.model.*
import com.woorisseum.feature.shopping.resources.*
import com.woorisseum.feature.shopping.viewmodel.ShoppingListViewModel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** 목록 진입의 ViewModel을 공유한다. 화면 이동 인자로 전체 목록이나 ViewModel을 전달하지 않는다. */
@Composable
fun ShoppingHistoryRoute(onBack: () -> Unit, viewModelStoreOwner: ViewModelStoreOwner, onOpenTrip: (String) -> Unit, onOpenReceipt: () -> Unit) {
    val viewModel: ShoppingListViewModel = koinViewModel(viewModelStoreOwner = viewModelStoreOwner)
    InitializeShoppingCategories(viewModel::onIntent)
    ObserveShoppingLifecycle(viewModel, history = true)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ShoppingHistoryScreen(state.trips, onBack, onOpenTrip = onOpenTrip, onOpenReceipt = onOpenReceipt, isLoading = state.historyLoading || state.isLoading,
        isSaving = state.isSaving, onDelete = { viewModel.onIntent(ShoppingListUiIntent.RequestDeleteHistory(it)) },
        error = state.historyError ?: state.loadError ?: state.operationError?.takeIf { state.historyToDelete == null }, canLoadMore = state.historyNext != null, available = state.canFinish,
        onLoadMore = { viewModel.onIntent(ShoppingListUiIntent.LoadMoreHistory) },
        onRetry = { viewModel.onIntent(if (state.operationError == ShoppingStorageError.PENDING_WRITE) ShoppingListUiIntent.Retry else ShoppingListUiIntent.RetryHistory) },
        onRefresh = { viewModel.onIntent(ShoppingListUiIntent.RefreshHistory) })
    state.historyToDelete?.let { target ->
        AlertDialog(onDismissRequest = { viewModel.onIntent(ShoppingListUiIntent.CancelDeleteHistory) },
            title = { Text(stringResource(Res.string.shopping_history_delete_title)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(shoppingTripTitle(target), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(Res.string.shopping_history_delete_message))
                state.operationError?.let { ShoppingOperationError(it) }
            } },
            confirmButton = {
                if (state.operationError == ShoppingStorageError.PENDING_WRITE) WoorisseumTextButton(onClick = { viewModel.onIntent(ShoppingListUiIntent.Retry) }, enabled = !state.isLoading && !state.isSaving) {
                    Text(stringResource(Res.string.shopping_resolve_write))
                } else if (state.operationError == ShoppingStorageError.CONFLICT) WoorisseumTextButton(onClick = {
                    viewModel.onIntent(ShoppingListUiIntent.CancelDeleteHistory); viewModel.onIntent(ShoppingListUiIntent.RefreshHistory)
                }) { Text(stringResource(Res.string.shopping_refresh_history)) }
                else WoorisseumTextButton(onClick = { viewModel.onIntent(ShoppingListUiIntent.ConfirmDeleteHistory) }, enabled = state.canWrite) {
                    Text(stringResource(if (state.isSaving) Res.string.shopping_saving else Res.string.shopping_delete), color = MaterialTheme.colorScheme.error)
                }
            }, dismissButton = { WoorisseumTextButton(onClick = { viewModel.onIntent(ShoppingListUiIntent.CancelDeleteHistory) }, enabled = !state.isSaving) { Text(stringResource(Res.string.shopping_cancel)) } })
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppingHistoryScreen(trips: List<ShoppingTrip>, onBack: () -> Unit, modifier: Modifier = Modifier,
    isLoading: Boolean = false, error: ShoppingStorageError? = null, canLoadMore: Boolean = false, available: Boolean = true,
    isSaving: Boolean = false, onDelete: (String) -> Unit = {}, onOpenReceipt: () -> Unit = {}, onOpenTrip: (String) -> Unit = {}, onLoadMore: () -> Unit = {}, onRetry: () -> Unit = {}, onRefresh: () -> Unit = {}) {
    var revealed by remember { mutableStateOf<String?>(null) }
    Scaffold(modifier = modifier, containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { WoorisseumTopAppBar(title = { Text(stringResource(Res.string.shopping_history_title), style = MaterialTheme.typography.headlineSmall) },
            navigationIcon = { WoorisseumTextButton(onClick = onBack) { Text(stringResource(Res.string.shopping_back)) } },
            actions = { WoorisseumTextButton(onClick = onOpenReceipt) { Text(stringResource(Res.string.receipt_action)) }; WoorisseumTextButton(onClick = onRefresh, enabled = !isLoading && available) { Text(stringResource(Res.string.shopping_refresh_history)) } }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!available && !isLoading && error == null) item(key = "unavailable") { Text(stringResource(Res.string.shopping_finish_unavailable)) }
            if (trips.isEmpty() && !isLoading && error == null && available) item(key = "empty") { Text(stringResource(Res.string.shopping_history_empty)) }
            trips.forEach { trip ->
                item(key = "trip:${trip.id}") {
                    SwipeToRevealDeleteRow(trip.id, revealed == trip.id, { revealed = it },
                        stringResource(Res.string.shopping_history_delete_accessibility, shoppingTripTitle(trip)),
                        stringResource(Res.string.shopping_delete), onDelete = { revealed = null; onDelete(trip.id) }, enabled = available && !isLoading && !isSaving) {
                    Column(Modifier.fillMaxWidth().clickable { onOpenTrip(trip.id) }.padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(shoppingTripTitle(trip), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(shoppingTripDate(trip),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                                trip.receipt?.let { receipt -> (receipt.total ?: receipt.itemTotal)?.let { amount ->
                                    Text(stringResource(Res.string.receipt_money, com.woorisseum.feature.shopping.receipt.receiptAmountText(amount)), style = MaterialTheme.typography.titleSmall)
                                } }
                                Text(stringResource(Res.string.shopping_history_item_count, trip.recordedItems.size), style = MaterialTheme.typography.labelSmall)
                            }
                            Icon(org.jetbrains.compose.resources.painterResource(Res.drawable.shopping_chevron_down), null,
                                Modifier.padding(start = 12.dp).size(20.dp).then(Modifier.graphicsLayer { rotationZ = -90f }))
                        }
                        Text(stringResource(Res.string.shopping_history_preview, trip.recordedItems.take(3).joinToString(" · ") { it.name },
                            if (trip.recordedItems.size > 3) stringResource(Res.string.shopping_history_more_items, trip.recordedItems.size - 3) else ""),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider(Modifier.padding(top = 8.dp))
                    }
                    }
                }
            }
            if (isLoading) item(key = "loading") { CircularProgressIndicator() }
            error?.let { failure -> item(key = "error") {
                Column {
                    ShoppingOperationError(failure)
                    WoorisseumTextButton(onClick = onRetry, enabled = !isLoading) { Text(stringResource(Res.string.shopping_retry)) }
                }
            } }
            if (canLoadMore && error == null) item(key = "more") {
                WoorisseumTextButton(onClick = onLoadMore, enabled = !isLoading) { Text(stringResource(Res.string.shopping_more_history)) }
            }
        }
    }
}

/** 제목 미지정 기록은 날짜를 기본 제목으로 사용한다. */
@Composable
internal fun shoppingTripTitle(trip: ShoppingTrip): String {
    val date = trip.completedAt.toLocalDateTime(TimeZone.currentSystemDefault())
    return trip.title ?: trip.receipt?.merchant ?: stringResource(Res.string.shopping_history_default_title,
        trip.receipt?.purchasedOn?.month?.ordinal?.plus(1) ?: (date.month.ordinal + 1), trip.receipt?.purchasedOn?.day ?: date.day)
}

@Composable
internal fun shoppingTripDate(trip: ShoppingTrip): String {
    val date = trip.receipt?.purchasedOn
    if (date != null) return stringResource(Res.string.receipt_purchase_date, date.year, date.month.ordinal + 1, date.day)
    val time = trip.completedAt.toLocalDateTime(TimeZone.currentSystemDefault())
    return stringResource(Res.string.shopping_history_date, time.year, time.month.ordinal + 1, time.day,
        time.hour.toString().padStart(2, '0'), time.minute.toString().padStart(2, '0'))
}
