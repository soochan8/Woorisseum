package com.woorisseum.feature.shopping.screen

import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.woorisseum.feature.shopping.model.ShoppingStorageError
import com.woorisseum.feature.shopping.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ShoppingFinishDialog(completedCount: Int, remainingCount: Int, onCancel: () -> Unit, onConfirm: () -> Unit,
    isSaving: Boolean = false, canSubmit: Boolean = true, error: ShoppingStorageError? = null, onRetry: () -> Unit = {}) {
    AlertDialog(onDismissRequest = { if (!isSaving) onCancel() }, containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(Res.string.shopping_finish_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Res.string.shopping_finish_description, completedCount, remainingCount))
                Text(stringResource(Res.string.shopping_history_notice), style = MaterialTheme.typography.bodySmall)
                error?.let {
                    ShoppingOperationError(it)
                    if (it == ShoppingStorageError.PENDING_WRITE) WoorisseumTextButton(onClick = onRetry, enabled = !isSaving) {
                        Text(stringResource(Res.string.shopping_resolve_write))
                    }
                }
            }
        },
        dismissButton = { WoorisseumTextButton(onClick = onCancel, enabled = !isSaving) { Text(stringResource(Res.string.shopping_cancel)) } },
        confirmButton = { WoorisseumTextButton(onClick = onConfirm, enabled = completedCount > 0 && !isSaving && canSubmit) { Text(stringResource(if (isSaving) Res.string.shopping_saving else Res.string.shopping_finish)) } })
}
