package com.woorisseum.feature.transaction.screen

import com.woorisseum.core.designsystem.component.WoorisseumTopAppBar
import com.woorisseum.core.designsystem.theme.WoorisseumSpacing
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.WoorisseumBottomActionBar
import com.woorisseum.core.designsystem.component.WoorisseumPrimaryButton
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.feature.transaction.model.*
import com.woorisseum.feature.transaction.resources.*
import kotlinx.datetime.number
import org.jetbrains.compose.resources.stringResource

/** 표시값과 콜백만 사용한다. 조회·수정 동작은 ViewModel과 Route에 맡긴다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpenseDetailScreen(
    state: ExpenseDetailUiState,
    onIntent: (ExpenseDetailUiIntent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            WoorisseumTopAppBar(
                title = { Text(stringResource(Res.string.expense_detail_title), style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = {
                    WoorisseumTextButton(onClick = onBack) { Text(stringResource(Res.string.expense_back)) }
                },
            )
        },
        bottomBar = {
            WoorisseumBottomActionBar {
                WoorisseumPrimaryButton(
                    onClick = { onIntent(ExpenseDetailUiIntent.Edit) },
                    enabled = state.detail != null && !state.isLoading && state.loadError == null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(Res.string.expense_edit_action)) }
            }
        },
    ) { padding ->
        val detail = state.detail
        if (detail == null || state.isLoading) {
            ExpenseOperationStatus(state.isLoading, state.loadError,
                { onIntent(ExpenseDetailUiIntent.Refresh) }, Modifier.fillMaxSize().padding(padding))
        } else {
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                    .padding(horizontal = WoorisseumSpacing.screenHorizontal, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                state.loadError?.let { error ->
                    Text(expenseErrorText(error), color = MaterialTheme.colorScheme.error)
                    WoorisseumTextButton(onClick = { onIntent(ExpenseDetailUiIntent.Refresh) }) {
                        Text(stringResource(Res.string.expense_retry))
                    }
                }
                Text(stringResource(Res.string.expense_amount_won, detail.amountText),
                    style = MaterialTheme.typography.displaySmall)
                Text(detail.merchant ?: stringResource(Res.string.expense_unknown_merchant),
                    style = MaterialTheme.typography.titleMedium)
                DetailRow(stringResource(Res.string.expense_spender_label), spenderLabel(detail.spender))
                if(detail.tags.isNotEmpty()) DetailRow(stringResource(Res.string.expense_tags_title),
                    detail.tags.sortedBy { it.name }.map { expenseTagLabel(it) }.joinToString(" · "))
                DetailRow(stringResource(Res.string.expense_date_label),
                    stringResource(Res.string.expense_date_value, detail.date.year, detail.date.month.number, detail.date.day))
                DetailRow(stringResource(Res.string.expense_category_label), stringResource(when (detail.category) {
                    ExpenseCategory.FIXED -> Res.string.expense_category_fixed
                    ExpenseCategory.VARIABLE -> Res.string.expense_category_variable
                    ExpenseCategory.IMPULSE -> Res.string.expense_category_impulse
                }))
                DetailRow(stringResource(Res.string.expense_payment_label), paymentLabel(detail.paymentMethod))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.expense_memo_title),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                    Text(detail.memo ?: stringResource(Res.string.expense_memo_empty),
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, Modifier.weight(2f), textAlign = TextAlign.End)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** 미연결 상태를 빈 거래나 조회 실패로 바꾸지 않는다. */
@Composable
internal fun ExpenseLookupUnavailable(modifier: Modifier = Modifier) {
    Column(modifier.padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(Res.string.expense_lookup_unavailable_title),
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(stringResource(Res.string.expense_lookup_unavailable_description),
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
