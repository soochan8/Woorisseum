package com.woorisseum.feature.shopping.screen

import com.woorisseum.core.domain.shopping.ShoppingCategoryDefinition
import com.woorisseum.core.designsystem.component.WoorisseumTopAppBar
import com.woorisseum.core.designsystem.theme.WoorisseumSpacing
import com.woorisseum.core.designsystem.component.WoorisseumPrimaryButton
import com.woorisseum.core.designsystem.component.WoorisseumSecondaryButton
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import com.woorisseum.core.designsystem.component.WoorisseumTextField
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.SwipeToRevealDeleteRow
import com.woorisseum.core.designsystem.component.WoorisseumBottomActionBar
import com.woorisseum.core.domain.shopping.ShoppingItem
import com.woorisseum.feature.shopping.model.*
import com.woorisseum.feature.shopping.resources.*
import org.jetbrains.compose.resources.stringResource

/** 목록은 표시와 사용자 의도 전달만 담당한다. ID 기반 수정·그룹 전이는 ViewModel이 소유한다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppingListScreen(
    state: ShoppingListUiState,
    onIntent: (ShoppingListUiIntent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    showBackButton: Boolean = true,
    onOpenHistory: () -> Unit = {},
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hideKeyboard: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
    }
    var revealedItemId by remember { mutableStateOf<String?>(null) }
    val onRevealItem: (String?) -> Unit = { itemId ->
        revealedItemId = itemId
        if (itemId != null) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    val listState = rememberLazyListState()
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) {
        if (dragging) hideKeyboard()
    }
    LaunchedEffect(listState.isScrollInProgress, state.editor) {
        if (listState.isScrollInProgress || state.editor != null) revealedItemId = null
    }
    val pending = state.pendingItems
    val purchased = state.purchasedItems
    Scaffold(
        modifier = modifier.imePadding().pointerInput(focus, keyboard) {
            // 자식 버튼·입력창이 소비하지 않은 빈 공간의 탭만 처리한다.
            detectTapGestures(onTap = { focus.clearFocus(); keyboard?.hide() })
        }, containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { WoorisseumTopAppBar(title = { Text(stringResource(Res.string.shopping_title), style = MaterialTheme.typography.headlineSmall) },
            navigationIcon = { if (showBackButton) WoorisseumTextButton(onClick = onBack) { Text(stringResource(Res.string.shopping_back)) } },
            actions = {
                WoorisseumTextButton(onClick = { hideKeyboard(); onOpenHistory() }) {
                    Text(stringResource(Res.string.shopping_history_count, state.trips.size))
                }
            }) },
        bottomBar = {
            WoorisseumBottomActionBar {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ShoppingCategorySelector(state.quickCategory, categories = state.categories, onBeforeOpen = hideKeyboard) { onIntent(ShoppingListUiIntent.QuickCategoryChanged(it)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        WoorisseumTextField(
                            value = state.quickNameInput, enabled = state.canWrite,
                            onValueChange = { onIntent(ShoppingListUiIntent.QuickNameChanged(it)) },
                            label = { Text(stringResource(Res.string.shopping_quick_name)) },
                            isError = state.quickNameError != null,
                            singleLine = true, modifier = Modifier.weight(1f).onFocusChanged { if (it.isFocused) revealedItemId = null },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { hideKeyboard() }),
                        )
                        WoorisseumPrimaryButton(onClick = { onIntent(ShoppingListUiIntent.AddItem) }, enabled = state.canWrite) {
                            Text(stringResource(Res.string.shopping_add))
                        }
                    }
                    state.quickNameError?.let { Text(shoppingNameErrorText(it),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (state.duplicateItemId != null) {
                        WoorisseumTextButton(onClick = {
                            focus.clearFocus(); keyboard?.hide()
                            onIntent(ShoppingListUiIntent.OpenDuplicateItem)
                        }) { Text(stringResource(Res.string.shopping_open_existing)) }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState, contentPadding = PaddingValues(horizontal = WoorisseumSpacing.screenHorizontal, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "notice") {
                Text(stringResource(if (state.scope is com.woorisseum.core.domain.shopping.ShoppingScope.Shared) Res.string.shopping_shared_notice else Res.string.shopping_temporary_notice), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(key = "storage") { ShoppingStorageStatus(state, onIntent) }
            item(key = "presence") {
                ShoppingPresenceHeader(state.presence)
            }
            item(key = "finish") {
                WoorisseumSecondaryButton(onClick = {
                    revealedItemId = null
                    focus.clearFocus(); keyboard?.hide()
                    onIntent(ShoppingListUiIntent.RequestFinish)
                }, enabled = state.canFinish && state.canWrite && state.totalPurchasedCount > 0, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.shopping_finish_count, state.totalPurchasedCount))
                }
            }
            if (!state.canFinish) item(key = "finish-unavailable") {
                Text(stringResource(Res.string.shopping_finish_unavailable), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(key = "category-filter") {
                ShoppingCategoryFilters(state.categoryFilter, state.categories) {
                    revealedItemId = null
                    hideKeyboard()
                    onIntent(ShoppingListUiIntent.CategoryFilterChanged(it))
                }
            }
            item(key = "pending-header") {
                Text(stringResource(Res.string.shopping_pending_count, pending.size),
                    style = MaterialTheme.typography.titleMedium)
            }
            if (pending.isEmpty() && !state.isLoading && state.loadError == null) {
                item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(when {
                            purchased.isNotEmpty() -> Res.string.shopping_all_purchased
                            state.categoryFilter != ShoppingCategoryFilter.All -> Res.string.shopping_category_empty
                            else -> Res.string.shopping_empty_title
                        }))
                        if (purchased.isEmpty() && state.categoryFilter == ShoppingCategoryFilter.All) Text(stringResource(Res.string.shopping_empty_description),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            items(pending, key = { it.id }) { item -> ShoppingItemRow(item, state.presence, onIntent,
                    revealed = revealedItemId == item.id, onReveal = onRevealItem, onBeforeAction = hideKeyboard, categories = state.categories, enabled = state.canWrite) }
            item(key = "purchased-header") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                WoorisseumTextButton(onClick = { revealedItemId = null; onIntent(ShoppingListUiIntent.TogglePurchasedSection) }, enabled = purchased.isNotEmpty()) {
                    Text(stringResource(Res.string.shopping_purchased_count, purchased.size))
                    if (purchased.isNotEmpty()) Text(" · " + stringResource(if (state.purchasedExpanded)
                        Res.string.shopping_collapse else Res.string.shopping_expand))
                }
            }
            if (state.purchasedExpanded) {
                items(purchased, key = { it.id }) { item -> ShoppingItemRow(item, state.presence, onIntent,
                    revealed = revealedItemId == item.id, onReveal = onRevealItem, onBeforeAction = hideKeyboard, categories = state.categories, enabled = state.canWrite) }
            }
        }
    }
}

@Composable
private fun ShoppingItemRow(item: ShoppingItem, presence: ShoppingPresenceUiState,
    onIntent: (ShoppingListUiIntent) -> Unit, revealed: Boolean, onReveal: (String?) -> Unit,
    onBeforeAction: () -> Unit, categories: List<ShoppingCategoryDefinition>, enabled: Boolean) {
    val live = presence as? ShoppingPresenceUiState.Connected
    val editing = live?.editing?.get(item.id).orEmpty()
    val recent = live?.recentChanges?.get(item.id)
    val checkLabel = stringResource(if (item.purchased) Res.string.shopping_uncomplete_item
        else Res.string.shopping_complete_item, item.name)
    val deleteLabel = stringResource(Res.string.shopping_delete_item, item.name)
    SwipeToRevealDeleteRow(item.id, revealed, onReveal, deleteLabel, stringResource(Res.string.shopping_delete), enabled = enabled,
        onDelete = { onBeforeAction(); onReveal(null); onIntent(ShoppingListUiIntent.DeleteItem(item.id)) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Checkbox(checked = item.purchased, enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primaryContainer,
                    checkmarkColor = MaterialTheme.colorScheme.onPrimaryContainer),
                onCheckedChange = { onBeforeAction(); onReveal(null); onIntent(ShoppingListUiIntent.SetPurchased(item.id, it)) },
                modifier = Modifier.semantics { contentDescription = checkLabel })
            val editLabel = stringResource(Res.string.shopping_edit_item, item.name)
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (recent != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
                else Color.Transparent).clickable(interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = MaterialTheme.colorScheme.primary), enabled = enabled, role = Role.Button, onClickLabel = editLabel,
                onClick = { onBeforeAction(); if (revealed) onReveal(null) else { onReveal(null); onIntent(ShoppingListUiIntent.OpenEditor(item.id)) } }).padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(item.name, Modifier.weight(1f), textDecoration = if (item.purchased) TextDecoration.LineThrough else null,
                        color = if (item.purchased) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    editing.firstOrNull()?.let { user ->
                        ShoppingEditorBubble(user, Modifier.widthIn(max = 120.dp), compact = true)
                    }
                }
                item.quantity?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                item.category?.let { Text(shoppingCategoryLabel(it, categories),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall) }
                item.memo?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                if (editing.isEmpty() && recent != null) Text(stringResource(Res.string.shopping_recent_change, recent.displayName),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun ShoppingPresenceHeader(presence: ShoppingPresenceUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (presence) {
            ShoppingPresenceUiState.NotConnected -> {
                Text(stringResource(Res.string.shopping_disconnected), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(Res.string.shopping_shared_presence_unavailable), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ShoppingPresenceUiState.Connecting -> Text(stringResource(Res.string.shopping_presence_connecting), style = MaterialTheme.typography.bodySmall)
            ShoppingPresenceUiState.Reconnecting -> Text(stringResource(Res.string.shopping_presence_reconnecting), style = MaterialTheme.typography.bodySmall)
            ShoppingPresenceUiState.Unavailable -> Text(stringResource(Res.string.shopping_presence_failed), style = MaterialTheme.typography.bodySmall)
            is ShoppingPresenceUiState.Connected -> Text(
                if (presence.viewers.isEmpty()) stringResource(Res.string.shopping_no_viewers)
                else stringResource(Res.string.shopping_viewers, presence.viewers.joinToString(", ") { it.displayName }),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun shoppingNameErrorText(error: ShoppingNameError): String = stringResource(when (error) {
    ShoppingNameError.REQUIRED -> Res.string.shopping_name_required
    ShoppingNameError.DUPLICATE -> Res.string.shopping_name_duplicate
    ShoppingNameError.TOO_LONG -> Res.string.shopping_input_limit
})
