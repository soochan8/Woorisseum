package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.domain.transaction.finance.FinanceScope

internal fun financeId(userId: String, householdId: String, id: String) = "finance/$userId/$householdId/$id"
internal fun serverId(id: String, userId: String, scope: FinanceScope.Shared): String {
    val prefix = "finance/$userId/${scope.householdId}/"
    require(id.startsWith(prefix))
    return id.removePrefix(prefix)
}
