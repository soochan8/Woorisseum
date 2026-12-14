package com.woorisseum.feature.transaction.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource

/** 등록·수정·캡처가 같은 카드 선택 동작을 사용한다. 선택 가능 여부는 호출자가 결정한다. */
internal data class ExpenseCardChoice(val id: String, val name: String, val subtitle: String, val enabled: Boolean = true, val unavailableReason: String? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpenseCardPickerSheet(choices: List<ExpenseCardChoice>, selectedId: String?, onSelect: (String) -> Unit,
    onDismiss: () -> Unit, onManage: (() -> Unit)? = null, onRefresh: (() -> Unit)? = null, loading: Boolean = false) {
    var query by remember { mutableStateOf("") }
    val visible = choices.filter { (it.name + it.subtitle).replace(" ", "").contains(query.replace(" ", ""), ignoreCase = true) }
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.expense_choose_card), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                onRefresh?.let { WoorisseumTextButton(enabled = !loading, onClick = it) { Text(stringResource(Res.string.card_retry)) } }
            }
            WoorisseumTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text(stringResource(Res.string.expense_card_search)) })
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
                if (visible.isEmpty()) item { Text(stringResource(Res.string.expense_card_search_empty), Modifier.padding(vertical = 24.dp), style = MaterialTheme.typography.bodyMedium) }
                items(visible, key = { it.id }) { choice ->
                    Row(Modifier.fillMaxWidth().selectable(selected = choice.id == selectedId, enabled = choice.enabled,
                        role = Role.RadioButton, onClick = { onSelect(choice.id) }).heightIn(min = 76.dp).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(choice.name, style = MaterialTheme.typography.titleSmall)
                            Text(choice.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            choice.unavailableReason?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                        }
                        RadioButton(selected = choice.id == selectedId, onClick = null, enabled = choice.enabled)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            onManage?.let { WoorisseumTextButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.card_management_title)) } }
        }
    }
}
