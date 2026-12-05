package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.finance.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 동일 공간의 이벤트 폭주는 합치고, 조회 중 추가 이벤트는 버리지 않고 한 번 더 확인한다. */
internal suspend fun synchronizeFinance(
    remote: SupabaseFinanceDataSource,
    contexts: StateFlow<FinanceWorkspace?>,
    resolve: suspend () -> AppResult<FinanceWorkspace>,
    refresh: suspend (FinanceWorkspace) -> AppResult<Unit>,
    publish: (FinanceSyncState) -> Unit,
) = coroutineScope {
    // 초대 수락·인증 변경·단절 복구는 Realtime과 독립적으로 다시 확인한다.
    launch {
        var backoff = 1_000L
        while (isActive) {
            when (val result = resolve()) {
                is AppResult.Success -> { backoff = 1_000L; delay(30_000) }
                is AppResult.Failure -> {
                    publish(FinanceSyncState(contexts.value,result.error))
                    delay(backoff); backoff = (backoff * 2).coerceAtMost(30_000)
                }
            }
        }
    }
    contexts.filterNotNull().distinctUntilChangedBy { it.userId to it.scope }.collectLatest { workspace ->
        val scope = workspace.scope as? FinanceScope.Shared
        if (scope == null) {
            publish(FinanceSyncState(workspace))
            return@collectLatest
        }
        coroutineScope {
            val requests = Channel<Unit>(Channel.CONFLATED)
            var subscribed = false
            var connectedOnce = false
            var unavailable = false
            try {
                launch {
                    remote.changes(scope).collect { signal ->
                        when (signal) {
                            FinanceRealtimeSignal.Ready -> { subscribed = true; connectedOnce = true; unavailable = false; requests.trySend(Unit) }
                            FinanceRealtimeSignal.Reconnecting -> {
                                subscribed = false
                                if (connectedOnce) publish(FinanceSyncState(workspace,AppError.Remote(RemoteFailure.Network)))
                            }
                            FinanceRealtimeSignal.Unavailable -> {
                                subscribed = false; unavailable = true
                                publish(FinanceSyncState(workspace,AppError.Remote(RemoteFailure.Network)))
                            }
                            FinanceRealtimeSignal.Changed, FinanceRealtimeSignal.Reconcile -> requests.trySend(Unit)
                        }
                    }
                }
                launch {
                    // 소켓이 연결 상태로 남은 채 이벤트가 유실되는 경우도 제한 간격으로 복구한다.
                    while (isActive) { delay(30_000); requests.trySend(Unit) }
                }
                requests.trySend(Unit) // 구독 완료 전 변경도 전체 스냅샷으로 확인한다.
                var backoff = 1_000L
                for (ignored in requests) {
                    when (val result = refresh(workspace)) {
                        is AppResult.Success -> {
                            backoff = 1_000
                            publish(FinanceSyncState(workspace,if (subscribed || !connectedOnce && !unavailable) null else AppError.Remote(RemoteFailure.Network)))
                        }
                        is AppResult.Failure -> {
                            publish(FinanceSyncState(workspace,result.error))
                            delay(backoff); backoff = (backoff * 2).coerceAtMost(30_000)
                            requests.trySend(Unit)
                        }
                    }
                }
            } finally { requests.close() }
        }
    }
}
