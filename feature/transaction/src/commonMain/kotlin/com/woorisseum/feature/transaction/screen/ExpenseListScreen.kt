package com.woorisseum.feature.transaction.screen

import com.woorisseum.core.designsystem.theme.amountUnit
import com.woorisseum.core.designsystem.theme.listAmount
import com.woorisseum.core.designsystem.theme.WoorisseumSpacing
import com.woorisseum.core.designsystem.component.WoorisseumBottomActionBar
import com.woorisseum.core.designsystem.component.WoorisseumPrimaryButton
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import com.woorisseum.core.designsystem.component.SwipeToRevealDeleteRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.feature.transaction.model.ExpenseItemUiModel
import com.woorisseum.feature.transaction.model.ExpenseListUiIntent
import com.woorisseum.feature.transaction.model.ExpenseListUiState
import com.woorisseum.feature.transaction.resources.*
import kotlinx.datetime.number
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** 상태를 표시하고 Intent만 전달한다. ViewModel·DI·데이터 조회는 Route에서 연결한다. */
@Composable
fun ExpenseListScreen(
    state: ExpenseListUiState,
    onIntent: (ExpenseListUiIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var showIssuerSpending by remember { mutableStateOf(false) }
    var requestSearchFocus by remember { mutableStateOf(false) }
    var revealedExpenseId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) revealedExpenseId = null }
    LaunchedEffect(state.month,state.searchQuery,state.filters,state.isSearchOpen) { revealedExpenseId = null }
    state.batchEditor?.takeIf { it.visible }?.let { editor ->
        ExpenseBatchEditorSheet(editor,state.availableSpenders,state.availableBatchCards.filter { it.scope==editor.scope },onIntent)
    }
    state.tagEditor?.let { ExpenseTagEditorDialog(it,onIntent) }
    if(showIssuerSpending) CardIssuerSpendingDialog(state.issuerSpending) { showIssuerSpending=false }
    Scaffold(
        modifier = modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { if(state.selectionMode) {
            WoorisseumBottomActionBar {
                WoorisseumPrimaryButton(enabled=state.selectedExpenseIds.isNotEmpty() && state.batchEditor?.isSaving!=true,
                    modifier=Modifier.fillMaxWidth(),onClick={onIntent(ExpenseListUiIntent.OpenBatchEditor)}) {
                    Text(stringResource(if(state.batchEditor?.pending==true) Res.string.expense_tags_check else Res.string.expense_batch_edit))
                }
            }
        } else if (!state.isSearchOpen) ExpenseAddBar(onClick = { onIntent(ExpenseListUiIntent.AddExpense) }) },
    ) { contentPadding ->
        // 검색창·필터도 함께 스크롤하여 좁은 화면과 키보드 표시 중에 콘텐츠가 가려지지 않게 한다.
        LazyColumn(Modifier.fillMaxSize().padding(contentPadding), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "header", contentType = "header") {
                ExpenseHeader(state, onIntent, onToggleSearch = {
                    if (state.isSearchOpen) {
                        focusManager.clearFocus(); keyboard?.hide()
                        onIntent(ExpenseListUiIntent.CloseSearch)
                    } else {
                        requestSearchFocus = true
                        onIntent(ExpenseListUiIntent.OpenSearch)
                    }
                })
            }
            item(key="selection") {
                Row(Modifier.fillMaxWidth().padding(horizontal=24.dp),verticalAlignment=Alignment.CenterVertically) {
                    if(state.selectionMode) {
                        Text(stringResource(Res.string.expense_batch_selected,state.selectedExpenseIds.size),Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
                        WoorisseumTextButton(enabled=state.batchEditor==null,onClick={onIntent(ExpenseListUiIntent.SelectAllExpenses)}) {Text(stringResource(Res.string.expense_batch_select_all))}
                    } else Spacer(Modifier.weight(1f))
                    WoorisseumTextButton(enabled=state.isExpenseSourceReady && state.batchEditor?.let { it.isSaving || it.pending }!=true && state.deletingExpenseId==null && state.pendingDeleteId==null,
                        onClick={focusManager.clearFocus();keyboard?.hide();revealedExpenseId=null;onIntent(ExpenseListUiIntent.ToggleSelectionMode)}) {
                        Text(stringResource(if(state.selectionMode) Res.string.expense_cancel else Res.string.expense_select))
                    }
                }
                if(state.selectionMode) Text(stringResource(Res.string.expense_batch_limit,com.woorisseum.core.domain.transaction.model.MAX_EXPENSE_BATCH_SIZE),Modifier.padding(horizontal=24.dp),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(state.selectionMode && state.dayGroups.flatMap { it.expenses }.map { it.scope }.distinct().size>1)
                    Text(stringResource(Res.string.expense_batch_scope),Modifier.padding(horizontal=24.dp),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                state.batchSavedCount?.let { Text(stringResource(Res.string.expense_batch_saved,it),Modifier.padding(horizontal=24.dp),style=MaterialTheme.typography.labelMedium) }
            }
            if (state.isSearchOpen) item(key = "search", contentType = "search") {
                ExpenseSearchField(state.searchQuery,
                    onQueryChange = { onIntent(ExpenseListUiIntent.SearchQueryChanged(it)) },
                    onClear = { onIntent(ExpenseListUiIntent.ClearSearch) },
                    requestFocus = requestSearchFocus, onFocusRequested = { requestSearchFocus = false })
            }
            if (!state.isSearchOpen && !state.selectionMode) item(key = "capture") {
                WoorisseumTextButton(onClick = { onIntent(ExpenseListUiIntent.ImportCapture) },
                    modifier = Modifier.padding(horizontal = WoorisseumSpacing.screenHorizontal)) {
                    Text(stringResource(Res.string.capture_entry))
                }
            }
            if (!state.isSearchOpen) item(key = "comparison", contentType = "comparison") {
                ExpenseComparisonSection(state.comparison, overflow = state.comparisonOverflow)
            }
            item(key = "categories", contentType = "filters") {
                ExpenseCategoryTabs(state.filters.category) { onIntent(ExpenseListUiIntent.SelectCategory(it)) }
            }
            item(key = "filters", contentType = "filters") { ExpenseListFilterBar(state, onIntent) }
            item(key = "tag-filters") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=24.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    com.woorisseum.core.designsystem.component.WoorisseumFilterChip(selected=state.filters.tag==null,
                        onClick={onIntent(ExpenseListUiIntent.SelectTag(null))},label={Text(stringResource(Res.string.expense_tag_all), maxLines = 1)})
                    com.woorisseum.core.domain.transaction.model.ExpenseTag.entries.forEach { tag ->
                        com.woorisseum.core.designsystem.component.WoorisseumFilterChip(selected=state.filters.tag==tag,
                            onClick={onIntent(ExpenseListUiIntent.SelectTag(tag))},label={Text(expenseTagLabel(tag), maxLines = 1)})
                    }
                    WoorisseumTextButton(enabled=state.isExpenseSourceReady,onClick={showIssuerSpending=true}) { Text(stringResource(Res.string.expense_issuer_spending)) }
                }
            }
            if (state.deletingExpenseId != null || state.deleteError != null) item(key = "delete-status") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                    if (state.deletingExpenseId != null) Text(stringResource(Res.string.expense_deleting))
                    else state.deleteError?.let { error ->
                        Text(if (state.pendingDeleteId != null) stringResource(Res.string.expense_delete_pending)
                            else expenseErrorText(error), color = MaterialTheme.colorScheme.error)
                        Row {
                            if (state.pendingDeleteId != null) {
                                WoorisseumTextButton(onClick = { onIntent(ExpenseListUiIntent.RetryDelete) }) {
                                    Text(stringResource(Res.string.expense_delete_check))
                                }
                            } else {
                                if (error == com.woorisseum.feature.transaction.model.ExpenseOperationError.CONFLICT) {
                                    WoorisseumTextButton(onClick = { onIntent(ExpenseListUiIntent.RetryExpenses) }) {
                                        Text(stringResource(Res.string.expense_retry))
                                    }
                                }
                                WoorisseumTextButton(onClick = { onIntent(ExpenseListUiIntent.DismissDeleteError) }) {
                                    Text(stringResource(Res.string.expense_delete_dismiss))
                                }
                            }
                        }
                    }
                }
            }
            if ((state.isSearchOpen || state.filters.isActive) && state.isExpenseSourceReady && !state.isLoading && state.loadError == null)
                item(key = "result-summary", contentType = "summary") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = WoorisseumSpacing.screenHorizontal, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(state.filters.tag?.let { expenseTagLabel(it) } ?: stringResource(Res.string.expense_result_total),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(if (state.resultAmountOverflow) stringResource(Res.string.expense_total_overflow)
                                else stringResource(Res.string.expense_amount_won, state.resultAmountText),
                                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(Res.string.expense_count, state.resultCount),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            if (state.isLoading || state.loadError != null) {
                item(key = "query-status") {
                    ExpenseOperationStatus(state.isLoading, state.loadError,
                        { onIntent(ExpenseListUiIntent.RetryExpenses) }, Modifier.fillParentMaxHeight(0.45f))
                }
            }
            if (!state.isLoading && state.loadError == null && state.isExpenseSourceReady && state.dayGroups.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    when {
                        state.isSearchOpen && !state.isExpenseSourceReady -> SearchEmptyContent(
                            unavailable = true, onClear = { onIntent(ExpenseListUiIntent.ClearSearch) },
                            modifier = Modifier.fillParentMaxHeight(0.45f))
                        state.isSearchOpen -> SearchEmptyContent(
                            unavailable = false, onClear = { onIntent(ExpenseListUiIntent.ClearSearch) },
                            modifier = Modifier.fillParentMaxHeight(0.45f))
                        else -> ExpenseEmptyContent(state.hasExpensesInMonth && state.filters.isActive,
                            modifier = Modifier.fillParentMaxHeight(0.45f))
                    }
                }
            } else if (!state.isLoading && state.isExpenseSourceReady) state.dayGroups.forEach { group ->
                item(key = "day:${group.date}", contentType = "day-header") {
                    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(if (state.isSearchOpen) stringResource(Res.string.expense_search_day_full, group.date.year, group.date.month.number, group.date.day)
                            else group.dateLabel.ifBlank { stringResource(Res.string.expense_search_day, group.date.month.number, group.date.day) },
                            Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        Text(if (group.totalAmountOverflow) stringResource(Res.string.expense_total_overflow)
                            else stringResource(Res.string.expense_amount_won, group.totalAmountText),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    }
                }
                items(group.expenses, key = { "expense:${it.id}" }, contentType = { "expense-row" }) { expense ->
                    Column(Modifier.padding(horizontal = WoorisseumSpacing.screenHorizontal)) {
                        if(state.selectionMode) {
                            val selectedScope=state.dayGroups.flatMap { it.expenses }.firstOrNull { it.id in state.selectedExpenseIds }?.scope
                            val checked=expense.id in state.selectedExpenseIds
                            val selectable=state.batchEditor==null && (checked || state.selectedExpenseIds.size<com.woorisseum.core.domain.transaction.model.MAX_EXPENSE_BATCH_SIZE && (selectedScope==null || selectedScope==expense.scope))
                            Row(Modifier.fillMaxWidth().toggleable(value=checked,enabled=selectable,role=Role.Checkbox) {onIntent(ExpenseListUiIntent.ToggleExpenseSelection(expense.id))},verticalAlignment=Alignment.CenterVertically) {
                                androidx.compose.material3.Checkbox(checked=checked,onCheckedChange=null,enabled=selectable)
                                Box(Modifier.weight(1f)) {ExpenseRow(expense,enabled=false,onTags={}) {}}
                            }
                        } else SwipeToRevealDeleteRow(itemId = expense.id, revealed = revealedExpenseId == expense.id,
                            onReveal = { id ->
                                if (id != null) { focusManager.clearFocus(); keyboard?.hide() }
                                revealedExpenseId = id
                            },
                            deleteLabel = stringResource(Res.string.expense_delete_item,
                                expense.merchant.ifBlank { stringResource(Res.string.expense_unknown_merchant) },expense.amountText),
                            deleteText = stringResource(Res.string.expense_delete),
                            enabled = state.deletingExpenseId == null && state.pendingDeleteId == null,
                            onDelete = {
                                revealedExpenseId = null
                                onIntent(ExpenseListUiIntent.DeleteExpense(expense.id,expense.revision))
                            }) {
                            ExpenseRow(expense, enabled = state.deletingExpenseId == null, onTags = { focusManager.clearFocus(); keyboard?.hide(); onIntent(ExpenseListUiIntent.OpenTags(expense.id)) }) {
                                if (revealedExpenseId == expense.id) revealedExpenseId = null
                                else onIntent(ExpenseListUiIntent.OpenExpense(expense.id))
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchEmptyContent(unavailable: Boolean, onClear: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(stringResource(if (unavailable) Res.string.expense_search_unavailable_title else Res.string.expense_search_empty_title),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(stringResource(if (unavailable) Res.string.expense_search_unavailable_description else Res.string.expense_search_empty_description),
            Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        WoorisseumTextButton(onClick = onClear) { Text(stringResource(Res.string.expense_search_clear)) }
    }
}

@Composable
private fun ExpenseHeader(
    state: ExpenseListUiState,
    onIntent: (ExpenseListUiIntent) -> Unit,
    onToggleSearch: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = WoorisseumSpacing.screenHorizontal)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (state.isSearchOpen) Res.string.expense_search_open else Res.string.expense_list_title), Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(Res.string.expense_app_name), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = onToggleSearch) {
                Icon(painterResource(if (state.isSearchOpen) Res.drawable.ic_close else Res.drawable.ic_search),
                    stringResource(if (state.isSearchOpen) Res.string.expense_search_close else Res.string.expense_search_open))
            }
        }
        if (!state.isSearchOpen) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onIntent(ExpenseListUiIntent.PreviousMonth) }) {
                    Icon(painterResource(Res.drawable.ic_chevron_left), stringResource(Res.string.expense_previous_month),
                        Modifier.size(20.dp))
                }
                Text(stringResource(Res.string.expense_month, state.month.year, state.month.month.number),
                    Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { onIntent(ExpenseListUiIntent.NextMonth) }) {
                    Icon(painterResource(Res.drawable.ic_chevron_right), stringResource(Res.string.expense_next_month),
                        Modifier.size(20.dp))
                }
            }
        }

        if (!state.isSearchOpen) {
            Text(
                text = stringResource(Res.string.expense_month_total, state.month.month.number),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
            val currency = stringResource(Res.string.expense_currency_won)
            if (state.isLoading || state.loadError != null) Text(stringResource(Res.string.expense_amount_pending),
                style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(top = 4.dp))
            else if (state.totalAmountOverflow) Text(stringResource(Res.string.expense_total_overflow),
                style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 4.dp))
            else Text(
                text = buildAnnotatedString {
                    append(state.totalAmountText)
                    withStyle(MaterialTheme.typography.amountUnit.toSpanStyle()) {
                        append(currency)
                    }
                },
                style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (state.isLoading || state.loadError != null) stringResource(Res.string.expense_amount_pending)
                        else stringResource(Res.string.expense_count, state.expenseCount),
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
                if (state.periodText.isNotEmpty()) {
                    Text(
                        text = state.periodText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpenseCategoryTabs(
    selectedCategory: ExpenseCategory?,
    onSelect: (ExpenseCategory?) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup().padding(horizontal = WoorisseumSpacing.screenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            (listOf(null) + ExpenseCategory.entries).forEach { category ->
                val selected = category == selectedCategory
                Column(
                    modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
                        .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(category) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Text(
                        text = categoryLabel(category),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    Box(
                        modifier = Modifier.width(48.dp).height(2.dp)
                            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun ExpenseRow(expense: ExpenseItemUiModel, enabled: Boolean = true, onTags: ()->Unit = {}, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = expense.merchant.ifBlank { stringResource(Res.string.expense_unknown_merchant) },
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = categoryLabel(expense.category),
                modifier = Modifier.padding(top = 3.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(spenderLabel(expense.spender), Modifier.padding(top = 3.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ExpenseRowTags(expense.tags,enabled,onTags)
            expense.memo?.takeIf { it.isNotBlank() }?.let { memo ->
                Text(memo, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(
            text = stringResource(Res.string.expense_amount_won, expense.amountText),
            style = MaterialTheme.typography.listAmount,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(max = 160.dp),
        )
    }
}

@Composable
private fun ExpenseEmptyContent(isFiltered: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(
                if (isFiltered) Res.string.expense_filter_empty_title else Res.string.expense_empty_title,
            ),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        if (isFiltered) Text(
            text = stringResource(Res.string.expense_filter_empty_description),
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ExpenseAddBar(onClick: () -> Unit) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        WoorisseumBottomActionBar(contentPadding = PaddingValues(horizontal = WoorisseumSpacing.screenHorizontal, vertical = 16.dp)) {
            WoorisseumPrimaryButton(
                onClick = onClick,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Icon(painter = painterResource(Res.drawable.ic_plus), contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(text = stringResource(Res.string.expense_add))
            }
        }
    }
}

@Composable
private fun categoryLabel(category: ExpenseCategory?): String = stringResource(
    when (category) {
        null -> Res.string.expense_category_all
        ExpenseCategory.FIXED -> Res.string.expense_category_fixed
        ExpenseCategory.VARIABLE -> Res.string.expense_category_variable
        ExpenseCategory.IMPULSE -> Res.string.expense_category_impulse
    },
)
