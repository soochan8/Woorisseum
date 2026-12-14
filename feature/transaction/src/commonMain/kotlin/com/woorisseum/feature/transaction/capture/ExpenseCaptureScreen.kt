package com.woorisseum.feature.transaction.capture

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.core.domain.transaction.capture.*
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.feature.transaction.resources.*
import com.woorisseum.feature.transaction.model.toExpenseOperationError
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpenseCaptureScreen(
    state: ExpenseCaptureState, onIntent: (ExpenseCaptureIntent) -> Unit,
    onPick: () -> Unit, onCards: () -> Unit, modifier: Modifier = Modifier,
) {
    var cardChangeRequested by remember { mutableStateOf(false) }
    var groupIndex by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    val groups = state.rows.map { it.cardGroup }.distinct()
    val activeGroup = groups.getOrNull(groupIndex.coerceAtMost((groups.size - 1).coerceAtLeast(0)))
    LaunchedEffect(activeGroup) { cardChangeRequested=false }
    val groupRows = state.rows.filter { it.cardGroup == activeGroup }
    val groupCardIds = groupRows.map { it.cardId }.distinct()
    val groupCardId = groupCardIds.singleOrNull()
    val hideRowCard = activeGroup?.let { it.issuer != null || it.ending != null } == true && groupCardIds.size <= 1
    val locked = state.busy || state.saving
    val selectableRows = state.rows.filter { !it.saved && it.pendingInput == null && !it.duplicate && it.canSave(state) }
    val allSelected = selectableRows.isNotEmpty() && selectableRows.all { it.selected }
    val savedCount = state.rows.count { it.saved }
    val selectedCount = state.rows.count { it.selected && !it.saved }
    Scaffold(
        modifier = modifier.imePadding(), contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { WoorisseumTopAppBar(title = { Text(stringResource(Res.string.capture_title)) }, navigationIcon = {
            WoorisseumTextButton(enabled = !locked, onClick = { onIntent(ExpenseCaptureIntent.Back) }) { Text(stringResource(Res.string.expense_back)) }
        }, actions = {
            Box {
                IconButton(onClick = { menuOpen = true }, enabled = !locked) {
                    Icon(painterResource(Res.drawable.capture_more), stringResource(Res.string.capture_more))
                }
                DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (!state.analyzed || state.rows.isEmpty()) DropdownMenuItem(text = { Text(stringResource(Res.string.capture_pick)) },
                        onClick = { menuOpen = false; onPick() })
                    if (state.preview != null) DropdownMenuItem(text = { Text(stringResource(Res.string.capture_view_original)) },
                        onClick = { menuOpen = false; onIntent(ExpenseCaptureIntent.ToggleOriginal) })
                    DropdownMenuItem(text = { Text(stringResource(Res.string.capture_cards)) }, onClick = { menuOpen = false; onCards() })
                    DropdownMenuItem(text = { Text(stringResource(Res.string.capture_refresh)) },
                        onClick = { menuOpen = false; onIntent(ExpenseCaptureIntent.RefreshCards) })
                    if (state.recognizedText.isNotBlank()) DropdownMenuItem(text = { Text(stringResource(Res.string.capture_read_text)) },
                        onClick = { menuOpen = false; showText = true })
                }
            }
        }) },
        bottomBar = {
            if (state.analyzed && state.rows.isNotEmpty()) WoorisseumBottomActionBar {
                if (savedCount > 0) Text(stringResource(Res.string.capture_saved_count, savedCount, state.rows.size),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                WoorisseumPrimaryButton(enabled = !locked && selectedCount > 0,
                    modifier = Modifier.fillMaxWidth(), onClick = { onIntent(ExpenseCaptureIntent.Save) }) {
                    Text(stringResource(if (state.saving) Res.string.expense_saving else Res.string.capture_save, selectedCount))
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state.preview == null && !state.busy) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    WoorisseumPrimaryButton(enabled = !locked, modifier = Modifier.fillMaxWidth(), onClick = onPick) {
                        Text(stringResource(Res.string.capture_pick))
                    }
                    Text(stringResource(Res.string.capture_privacy), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (state.analyzed && state.originals.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.capture_result_count, state.rows.size), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    WoorisseumTextButton(onClick = { onIntent(ExpenseCaptureIntent.ToggleOriginal) }) { Text(stringResource(Res.string.capture_view_original)) }
                }
            }
            if (locked) item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.busy && state.photoCount > 0) Text(stringResource(Res.string.capture_progress, state.processedPhotos, state.photoCount),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (state.rows.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth().toggleable(value = allSelected, enabled = !locked && selectableRows.isNotEmpty(),
                    role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { onIntent(ExpenseCaptureIntent.SelectAll(it)) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allSelected, onCheckedChange = null, enabled = !locked && selectableRows.isNotEmpty())
                    Text(stringResource(Res.string.capture_select_all), style = MaterialTheme.typography.bodyMedium)
                }
            }
            state.feedback?.let { feedback -> item {
                Text(captureFeedback(feedback), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error)
            } }
            if (state.duplicateCheckFailed) item { Text(stringResource(Res.string.capture_duplicate_unchecked), style = MaterialTheme.typography.bodySmall) }
            if (groups.size > 1) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups.forEachIndexed { index, group ->
                        WoorisseumFilterChip(selected = group == activeGroup, onClick = { groupIndex = index },
                            label = { Text(captureGroupLabel(group)) })
                    }
                }
            }
            activeGroup?.let { group -> item {
                Text(captureGroupLabel(group), style = MaterialTheme.typography.titleMedium)
                if (groupCardId != null && state.cards.any { it.id == groupCardId && it.scope == state.scope }) {
                    val matched = state.cards.first { it.id == groupCardId }
                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                        Text(matched.alias, Modifier.weight(1f), style=MaterialTheme.typography.bodyLarge)
                        WoorisseumTextButton(onClick={ cardChangeRequested = true },enabled=!locked && groupRows.any { !it.saved && it.pendingInput==null }) { Text(stringResource(Res.string.capture_change_card)) }
                    }
                }
                if (groupCardId == null || cardChangeRequested) CardChoice(groupCardId, state.cards, state.scope, !locked && groupRows.any { !it.saved && it.pendingInput == null },
                    stringResource(Res.string.capture_group_card),
                    onRefresh = { onIntent(ExpenseCaptureIntent.RefreshCards) }, onManage = onCards,
                    openImmediately=groupCardId!=null, onClosed={cardChangeRequested=false}) { onIntent(ExpenseCaptureIntent.ApplyCard(group, it)) }

            } }
            items(groupRows, key = { it.id }) { row ->
                val card = state.cards.firstOrNull { it.id == row.cardId }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(row.selected, onCheckedChange = { onIntent(ExpenseCaptureIntent.Select(row.id, it)) },
                                enabled = !locked && !row.saved && row.pendingInput == null && row.source.status !in setOf(CapturedTransactionStatus.CANCELLED, CapturedTransactionStatus.REFUND, CapturedTransactionStatus.PENDING) && row.source.currency != CapturedCurrency.OTHER)
                            Column(Modifier.weight(1f)) {
                                Text(row.merchant.ifBlank { stringResource(Res.string.capture_merchant_missing) }, style = MaterialTheme.typography.titleSmall)
                                Text(row.date.ifBlank { stringResource(Res.string.capture_date_missing) }, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(if (row.amount.isBlank()) stringResource(Res.string.capture_amount_missing) else stringResource(Res.string.expense_amount_won, formatCaptureAmount(row.amount)), modifier = Modifier.widthIn(max = 110.dp), style = MaterialTheme.typography.titleSmall)
                        }
                        if (!hideRowCard) Text(card?.let { cardLabel(it) } ?: stringResource(Res.string.capture_card_missing), style = MaterialTheme.typography.bodySmall)
                        if (!hideRowCard && card == null && (row.source.issuer != null || row.source.lastFour != null)) Text(
                            stringResource(Res.string.capture_detected_card, listOfNotNull(row.source.issuer, row.source.lastFour).joinToString(" · ")),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (row.source.status != CapturedTransactionStatus.PURCHASE && row.source.status != CapturedTransactionStatus.UNKNOWN) Text(stringResource(when (row.source.status) {
                            CapturedTransactionStatus.PURCHASE -> Res.string.capture_status_purchase
                            CapturedTransactionStatus.CANCELLED -> Res.string.capture_status_cancelled
                            CapturedTransactionStatus.REFUND -> Res.string.capture_status_refund
                            CapturedTransactionStatus.PENDING -> Res.string.capture_status_pending
                            CapturedTransactionStatus.UNKNOWN -> Res.string.capture_status_unknown
                        }), style = MaterialTheme.typography.labelSmall)
                        if (card != null && ((row.source.lastFour != null && card.lastFour != null && !matchesCapturedCardEnding(row.source.lastFour, card.lastFour)) ||
                            (canonicalCardIssuer(row.source.issuer) != null && canonicalCardIssuer(row.source.issuer) != canonicalCardIssuer(card.issuer)))) {
                            Text(stringResource(Res.string.capture_card_mismatch), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (row.duplicate) Text(stringResource(Res.string.capture_duplicate), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        if (row.saved) Text(stringResource(Res.string.capture_row_saved), color = MaterialTheme.colorScheme.primary)
                        else if (row.pendingInput != null) Text(stringResource(Res.string.capture_pending), style = MaterialTheme.typography.bodySmall)
                        row.error?.let { Text(com.woorisseum.feature.transaction.screen.expenseErrorText(it.toExpenseOperationError()), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (!row.saved && row.pendingInput == null) WoorisseumTextButton(enabled = !locked, onClick = { editing = row.id }) {
                            Text(stringResource(Res.string.capture_edit))
                        }
                    }
                }
            }
        }
    }
    state.rows.firstOrNull { it.id == editing }?.let { row ->
        var showRowSource by remember(row.id) { mutableStateOf(false) }
        ModalBottomSheet(onDismissRequest = { editing = null },
            sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(Res.string.capture_edit), style = MaterialTheme.typography.titleLarge)
                WoorisseumTextField(row.merchant, { onIntent(ExpenseCaptureIntent.Merchant(row.id, it)) },
                    label = { Text(stringResource(Res.string.capture_merchant)) }, modifier = Modifier.fillMaxWidth())
                WoorisseumTextField(row.amount, { onIntent(ExpenseCaptureIntent.Amount(row.id, it)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                    label = { Text(stringResource(Res.string.capture_amount)) }, modifier = Modifier.fillMaxWidth())
                WoorisseumTextField(row.date, { onIntent(ExpenseCaptureIntent.Date(row.id, it)) }, singleLine = true,
                    label = { Text(stringResource(Res.string.capture_date)) }, modifier = Modifier.fillMaxWidth())
                CardChoice(row.cardId, state.cards, state.scope, !locked,
                    stringResource(Res.string.capture_card_missing), onRefresh = { onIntent(ExpenseCaptureIntent.RefreshCards) }, onManage = onCards) { onIntent(ExpenseCaptureIntent.Card(row.id, it)) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExpenseCategory.entries.forEach { category ->
                        WoorisseumFilterChip(selected = row.category == category, onClick = { onIntent(ExpenseCaptureIntent.Category(row.id, category)) },
                            label = { Text(stringResource(when (category) {
                                ExpenseCategory.FIXED -> Res.string.expense_category_fixed
                                ExpenseCategory.VARIABLE -> Res.string.expense_category_variable
                                ExpenseCategory.IMPULSE -> Res.string.expense_category_impulse
                            })) })
                    }
                }
                WoorisseumTextButton(onClick = { onIntent(ExpenseCaptureIntent.Original(row.imageIndex)) }) {
                    Text(stringResource(Res.string.capture_view_original))
                }
                row.source.note?.let { original ->
                    WoorisseumTextButton(onClick = { showRowSource = !showRowSource }) { Text(stringResource(Res.string.capture_read_text)) }
                    if (showRowSource) SelectionContainer { Text(original, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                WoorisseumPrimaryButton(onClick = { editing = null }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.capture_done)) }
            }
        }
    }
    if (state.confirmingExit) AlertDialog(onDismissRequest = { onIntent(ExpenseCaptureIntent.CancelExit) },
        title = { Text(stringResource(Res.string.capture_leave)) },
        text = { Text(stringResource(if (state.rows.any { it.pendingInput != null }) Res.string.capture_pending else Res.string.capture_leave_hint)) },
        confirmButton = { if (state.rows.none { it.pendingInput != null }) WoorisseumTextButton(onClick = { onIntent(ExpenseCaptureIntent.ConfirmExit) }) { Text(stringResource(Res.string.expense_back)) } },
        dismissButton = { WoorisseumTextButton(onClick = { onIntent(ExpenseCaptureIntent.CancelExit) }) { Text(stringResource(Res.string.capture_stay)) } })
    if (showText) AlertDialog(onDismissRequest = { showText = false },
        title = { Text(stringResource(Res.string.capture_read_text)) },
        text = { SelectionContainer { Text(state.recognizedText, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) } },
        confirmButton = { WoorisseumTextButton(onClick = { showText = false }) { Text(stringResource(Res.string.capture_done)) } })
    val original = state.preview
    if (state.showOriginal && original != null) Dialog(onDismissRequest = { onIntent(ExpenseCaptureIntent.ToggleOriginal) }) {
        var scale by remember(state.originalIndex) { mutableFloatStateOf(1f) }; var offset by remember(state.originalIndex) { mutableStateOf(Offset.Zero) }
        val transform = rememberTransformableState { _, zoom, pan, _ -> scale = (scale * zoom).coerceIn(1f, 5f); offset += pan }
        Surface { Column(Modifier.fillMaxWidth()) {
            WoorisseumTextButton(onClick = { onIntent(ExpenseCaptureIntent.ToggleOriginal) }) { Text(stringResource(Res.string.capture_done)) }
            if (state.originals.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.originals.indices.forEach { index ->
                    WoorisseumFilterChip(selected = index == state.originalIndex, onClick = { onIntent(ExpenseCaptureIntent.Original(index)) },
                        label = { Text(stringResource(Res.string.capture_photo_number, index + 1)) })
                }
            }
            Image(original, stringResource(Res.string.capture_original), Modifier.fillMaxWidth().heightIn(max = 600.dp)
                .clipToBounds().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }.transformable(transform), contentScale = ContentScale.Fit)
        } }
    }
}

@Composable
private fun CardChoice(selected: String?, cards: List<RegisteredCard>, scope: com.woorisseum.core.domain.transaction.finance.FinanceScope?,
    enabled: Boolean, placeholder: String, onRefresh: () -> Unit, onManage: () -> Unit,
    openImmediately: Boolean = false, onClosed: () -> Unit = {}, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(openImmediately) { if(openImmediately) expanded=true }
    if(!openImmediately) com.woorisseum.core.designsystem.component.WoorisseumFilterChip(selected = selected != null, enabled = enabled,
        onClick = { expanded = true }, label = { Text(cards.firstOrNull { it.id == selected }?.let { cardLabel(it) } ?: placeholder) })
    if (expanded) com.woorisseum.feature.transaction.screen.ExpenseCardPickerSheet(
        choices = cards.map { card ->
            val reason = when {
                card.scope != scope -> stringResource(Res.string.expense_card_scope_unavailable)
                card.owner == null || card.kind == null -> stringResource(Res.string.expense_card_setup_required)
                else -> null
            }
            com.woorisseum.feature.transaction.screen.ExpenseCardChoice(card.id, card.alias,
                listOfNotNull(card.issuer, card.kind?.let { stringResource(if (it == com.woorisseum.core.domain.transaction.card.CardKind.CREDIT) Res.string.card_kind_credit else Res.string.card_kind_debit) },
                    card.lastFour, card.owner?.name).joinToString(" · "), reason == null, reason)
        }, selectedId = selected, onSelect = { expanded = false; onSelect(it); onClosed() }, onDismiss = { expanded = false; onClosed() },
        onRefresh = onRefresh, onManage = { expanded = false; onClosed(); onManage() })
}
@Composable
private fun captureGroupLabel(group: CaptureCardGroup): String = when {
    group.issuer != null && group.ending != null -> "${group.issuer} · ${group.ending}"
    group.issuer != null -> group.issuer
    group.ending != null -> stringResource(Res.string.capture_masked_card, group.ending)
    else -> stringResource(Res.string.capture_unknown)
}
private fun cardLabel(card: RegisteredCard) = listOfNotNull(card.alias, card.issuer, card.lastFour, card.owner?.name).joinToString(" · ")

@Composable
private fun captureFeedback(feedback: CaptureFeedback): String = stringResource(when (feedback) {
    CaptureFeedback.Photo -> Res.string.capture_photo_error
    CaptureFeedback.Size -> Res.string.capture_size_error
    CaptureFeedback.Failed -> Res.string.capture_analysis_error
    CaptureFeedback.Context -> Res.string.capture_context_error
    CaptureFeedback.Nothing -> Res.string.capture_nothing
    CaptureFeedback.Invalid -> Res.string.capture_invalid
    CaptureFeedback.Partial -> Res.string.capture_partial
    CaptureFeedback.Truncated -> Res.string.capture_truncated
    CaptureFeedback.PhotosPartial -> Res.string.capture_photos_partial
})
