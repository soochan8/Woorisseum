package com.woorisseum.feature.transaction.screen

import com.woorisseum.core.domain.transaction.model.ExpenseCategory

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.woorisseum.feature.transaction.model.ExpenseListUiEffect
import com.woorisseum.feature.transaction.model.ExpenseListUiIntent
import com.woorisseum.feature.transaction.viewmodel.ExpenseListViewModel
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlinx.datetime.YearMonth

/** DI·상태 수집·이동 요청을 연결한다. Screen은 ViewModel을 알지 못한다. */
@Composable
fun ExpenseListRoute(
    onAddExpense: () -> Unit,
    onOpenExpense: (String) -> Unit,
    onImportCapture: () -> Unit = {},
    initialMonth: YearMonth? = null,
    requestedMonth: YearMonth? = null,
    requestedCategory: ExpenseCategory? = null,
    onMonthHandled: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: ExpenseListViewModel = koinViewModel(parameters = { parametersOf(initialMonth) }),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    com.woorisseum.core.designsystem.lifecycle.NetworkRecoveryEffect(viewModel) { viewModel.onIntent(com.woorisseum.feature.transaction.model.ExpenseListUiIntent.RetryExpenses); viewModel.onIntent(com.woorisseum.feature.transaction.model.ExpenseListUiIntent.RetryCards) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnOpenExpense by rememberUpdatedState(onOpenExpense)
    val currentOnImportCapture by rememberUpdatedState(onImportCapture)
    val currentOnAddExpense by rememberUpdatedState(onAddExpense)

    LaunchedEffect(viewModel, requestedMonth, requestedCategory) {
        requestedMonth?.let {
            viewModel.onIntent(ExpenseListUiIntent.ShowMonth(it,requestedCategory))
            onMonthHandled()
        }
    }
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.onForeground()
            viewModel.effects.collect { effect ->
                when (effect) {
                    is ExpenseListUiEffect.NavigateToDetail -> currentOnOpenExpense(effect.expenseId)
                    ExpenseListUiEffect.NavigateToCapture -> currentOnImportCapture()
                    ExpenseListUiEffect.NavigateToAddExpense -> currentOnAddExpense()
                }
            }
        }
    }

    androidx.navigationevent.compose.NavigationBackHandler(
        state=androidx.navigationevent.compose.rememberNavigationEventState(androidx.navigationevent.NavigationEventInfo.None),
        isBackEnabled=state.selectionMode && state.batchEditor==null,
        onBackCompleted={viewModel.onIntent(ExpenseListUiIntent.ToggleSelectionMode)})

    ExpenseListScreen(
        state = state,
        onIntent = viewModel::onIntent,
        modifier = modifier,
    )
}
