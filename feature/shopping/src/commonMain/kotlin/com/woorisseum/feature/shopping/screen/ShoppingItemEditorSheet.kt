package com.woorisseum.feature.shopping.screen

import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import com.woorisseum.core.domain.shopping.ShoppingCategoryDefinition
import com.woorisseum.core.designsystem.component.WoorisseumPrimaryButton
import com.woorisseum.core.designsystem.component.WoorisseumSecondaryButton
import com.woorisseum.core.designsystem.component.WoorisseumTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import com.woorisseum.core.domain.shopping.ShoppingEditingField
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.woorisseum.feature.shopping.model.*
import com.woorisseum.feature.shopping.resources.*
import org.jetbrains.compose.resources.stringResource

/** 초안은 ViewModel이 보관한다. 시트 높이를 유지하고 내부 폼만 스크롤한다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppingItemEditorSheet(
    state: ShoppingItemEditorUiState,
    onIntent: (ShoppingListUiIntent) -> Unit,
    purchased: Boolean,
    categories: List<ShoppingCategoryDefinition> = emptyList(),
    editingUsers: List<ShoppingCollaboratorUiModel> = emptyList(),
    isSaving: Boolean = false,
    operationError: ShoppingStorageError? = null,
    readOnly: Boolean = false,
    shared: Boolean = false,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val saving = rememberUpdatedState(isSaving)
    // 저장 상태·키보드·입력값이 바뀌어도 같은 SheetState와 드래그 위치를 유지한다.
    val confirmSheetChange = remember {
        { target: SheetValue ->
            target != SheetValue.Hidden || !saving.value
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (!isSaving) { keyboard?.hide(); onIntent(ShoppingListUiIntent.CancelEdit) } },
        // 내용·메모 줄 수가 변해도 Expanded 앵커의 기준 높이는 바꾸지 않는다.
        modifier = Modifier.fillMaxHeight(0.9f),
        sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded), confirmValueChange = confirmSheetChange),
        sheetGesturesEnabled = !isSaving,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !isSaving,
            shouldDismissOnClickOutside = !isSaving,
        ),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        // 시트가 소유한 포커스를 해제한다. 부모 화면의 FocusManager와 구분한다.
        val focus = LocalFocusManager.current
        val sheetKeyboard = LocalSoftwareKeyboardController.current
        val hideKeyboard: () -> Unit = {
            focus.clearFocus()
            sheetKeyboard?.hide()
        }
        val scrollState = rememberScrollState()
        // IME 영역은 ModalBottomSheet의 기본 contentWindowInsets에서 한 번만 처리한다.
        Column(Modifier.fillMaxSize().pointerInput(focus, sheetKeyboard) {
            detectTapGestures(onTap = { focus.clearFocus(); sheetKeyboard?.hide() })
        }) {
            Text(stringResource(Res.string.shopping_edit_title), Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.titleLarge)
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scrollState)
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (purchased) Text(stringResource(Res.string.shopping_editor_purchased),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ShoppingPresenceField(editingUsers, ShoppingEditingField.Name) {
                    WoorisseumTextField(value = state.nameInput, onValueChange = { onIntent(ShoppingListUiIntent.EditName(it)) },
                        label = { Text(stringResource(Res.string.shopping_quick_name)) }, modifier = Modifier.fillMaxWidth().onFocusChanged {
                            onIntent(ShoppingListUiIntent.EditorFocusChanged(state.original.id, ShoppingEditingField.Name, it.isFocused))
                        },
                        singleLine = true, enabled = !isSaving && !readOnly, isError = state.nameError != null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { hideKeyboard() }),
                        supportingText = state.nameError?.let { error -> { Text(shoppingNameErrorText(error)) } })
                }
                Text(stringResource(Res.string.shopping_category_optional), style = MaterialTheme.typography.labelLarge)
                ShoppingPresenceField(editingUsers, ShoppingEditingField.Category) {
                    ShoppingCategorySelector(state.category, categories = categories, onBeforeOpen = hideKeyboard,
                        enabled = !isSaving && !readOnly,
                        onOpenChanged = { onIntent(ShoppingListUiIntent.EditorFocusChanged(state.original.id, ShoppingEditingField.Category, it)) }) {
                        onIntent(ShoppingListUiIntent.EditCategory(it))
                    }
                }
                ShoppingPresenceField(editingUsers, ShoppingEditingField.Quantity) {
                    WoorisseumTextField(value = state.quantityInput, onValueChange = { onIntent(ShoppingListUiIntent.EditQuantity(it)) },
                        label = { Text(stringResource(Res.string.shopping_quantity)) }, modifier = Modifier.fillMaxWidth().onFocusChanged {
                            onIntent(ShoppingListUiIntent.EditorFocusChanged(state.original.id, ShoppingEditingField.Quantity, it.isFocused))
                        }, singleLine = true, enabled = !isSaving && !readOnly,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { hideKeyboard() }),
                        supportingText = { Text(stringResource(Res.string.shopping_quantity_hint)) })
                }
                ShoppingPresenceField(editingUsers, ShoppingEditingField.Memo) {
                    WoorisseumTextField(value = state.memoInput, onValueChange = { onIntent(ShoppingListUiIntent.EditMemo(it)) },
                        label = { Text(stringResource(Res.string.shopping_memo)) }, modifier = Modifier.fillMaxWidth().onFocusChanged {
                            onIntent(ShoppingListUiIntent.EditorFocusChanged(state.original.id, ShoppingEditingField.Memo, it.isFocused))
                        }, enabled = !isSaving && !readOnly, minLines = 2, maxLines = 5)
                }
                Text(stringResource(if (shared) Res.string.shopping_shared_notice else Res.string.shopping_temporary_notice), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                operationError?.let { error ->
                    ShoppingOperationError(error)
                    WoorisseumTextButton(onClick = { onIntent(ShoppingListUiIntent.Retry) }, enabled = !isSaving) {
                        Text(stringResource(if (error == ShoppingStorageError.PENDING_WRITE) Res.string.shopping_resolve_write else Res.string.shopping_retry))
                    }
                    if (error == ShoppingStorageError.CONFLICT) {
                        WoorisseumSecondaryButton(onClick = { onIntent(ShoppingListUiIntent.ReloadEditor) }, enabled = !isSaving && !readOnly) {
                            Text(stringResource(Res.string.shopping_reload_editor))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WoorisseumSecondaryButton(onClick = { hideKeyboard(); onIntent(ShoppingListUiIntent.CancelEdit) }, enabled = !isSaving, modifier = Modifier.weight(1f)) {
                        Text(stringResource(if (readOnly) Res.string.shopping_close else Res.string.shopping_cancel))
                    }
                    WoorisseumPrimaryButton(onClick = {
                        hideKeyboard()
                        onIntent(ShoppingListUiIntent.SubmitEdit)
                    }, enabled = state.hasChanges && !isSaving && !readOnly, modifier = Modifier.weight(1f)) {
                        Text(stringResource(if (isSaving) Res.string.shopping_saving else Res.string.shopping_apply))
                    }
                }
            }
        }
    }
}
