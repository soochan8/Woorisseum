package com.woorisseum.feature.shopping.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import com.woorisseum.feature.shopping.model.*
import com.woorisseum.feature.shopping.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ShoppingStorageStatus(state: ShoppingListUiState, onIntent: (ShoppingListUiIntent) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.scope is com.woorisseum.core.domain.shopping.ShoppingScope.Shared) {
            Text(stringResource(when (state.connection) {
                com.woorisseum.core.domain.shopping.ShoppingConnection.Live -> Res.string.shopping_live
                com.woorisseum.core.domain.shopping.ShoppingConnection.Reconnecting -> Res.string.shopping_reconnecting
                else -> Res.string.shopping_connecting
            }), style = MaterialTheme.typography.bodySmall)
        }
        if (state.scopeChanged) Text(stringResource(Res.string.shopping_scope_notice), style = MaterialTheme.typography.bodySmall)
        if (state.isLoading || state.isSaving) Text(stringResource(if (state.isSaving) Res.string.shopping_saving else Res.string.shopping_loading), style = MaterialTheme.typography.bodySmall)
        state.loadError?.let { ShoppingOperationError(it) }
        state.operationError?.let { ShoppingOperationError(it) }
        if (state.loadError != null || state.operationError != null ||
            state.scope is com.woorisseum.core.domain.shopping.ShoppingScope.Shared && state.connection != com.woorisseum.core.domain.shopping.ShoppingConnection.Live) {
            ShoppingRefreshButton(state, onIntent)
        }
    }
}

@Composable
internal fun ShoppingRefreshButton(state: ShoppingListUiState, onIntent: (ShoppingListUiIntent) -> Unit) {
    WoorisseumTextButton(onClick = { onIntent(ShoppingListUiIntent.Retry) }, enabled = !state.isSaving && !state.isLoading) {
        Text(stringResource(if (state.operationError == ShoppingStorageError.PENDING_WRITE || state.loadError == ShoppingStorageError.PENDING_WRITE)
            Res.string.shopping_resolve_write else Res.string.shopping_retry))
    }
}

@Composable
internal fun ShoppingOperationError(error: ShoppingStorageError) {
    Text(stringResource(when (error) {
        ShoppingStorageError.NOTHING_TO_FINISH -> Res.string.shopping_nothing_to_finish
        ShoppingStorageError.STORAGE -> Res.string.shopping_save_error
        ShoppingStorageError.NOT_FOUND -> Res.string.shopping_not_found
        ShoppingStorageError.CONFLICT -> Res.string.shopping_conflict
        ShoppingStorageError.INVALID_INPUT -> Res.string.shopping_input_limit
        ShoppingStorageError.NETWORK -> Res.string.shopping_network_error
        ShoppingStorageError.AUTHENTICATION -> Res.string.shopping_auth_error
        ShoppingStorageError.PERMISSION -> Res.string.shopping_permission_error
        ShoppingStorageError.RATE_LIMITED -> Res.string.shopping_rate_error
        ShoppingStorageError.UNAVAILABLE -> Res.string.shopping_server_error
        ShoppingStorageError.INVALID_RESPONSE -> Res.string.shopping_response_error
        ShoppingStorageError.CONFIGURATION -> Res.string.shopping_config_error
        ShoppingStorageError.SCOPE_CHANGED -> Res.string.shopping_scope_error
        ShoppingStorageError.CATEGORY_USAGE_CHANGED -> Res.string.shopping_usage_error
        ShoppingStorageError.PENDING_WRITE -> Res.string.shopping_pending_write
        ShoppingStorageError.SAVED_REFRESH_FAILED -> Res.string.shopping_saved_refresh_failed
        ShoppingStorageError.DUPLICATE_NAME -> Res.string.shopping_name_duplicate
        ShoppingStorageError.INITIALIZATION -> Res.string.shopping_initialization_error
    }), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
