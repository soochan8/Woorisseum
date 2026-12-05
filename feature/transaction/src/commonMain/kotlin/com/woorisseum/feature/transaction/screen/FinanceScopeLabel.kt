package com.woorisseum.feature.transaction.screen

import androidx.compose.runtime.Composable
import androidx.compose.material3.*
import com.woorisseum.core.domain.transaction.finance.FinanceScope
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun FinanceScopeLabel(scope: FinanceScope?) {
    Text(stringResource(when(scope) {
        null -> Res.string.finance_scope_loading
        FinanceScope.Personal -> Res.string.finance_scope_personal
        is FinanceScope.Shared -> Res.string.finance_scope_shared
    }),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
