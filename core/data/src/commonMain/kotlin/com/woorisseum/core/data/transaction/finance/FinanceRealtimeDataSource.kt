package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.finance.FinanceScope
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.query.filter.FilterOperator
import io.github.jan.supabase.realtime.*
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.io.IOException
import kotlin.uuid.Uuid

internal enum class FinanceRealtimeSignal { Ready, Changed, Reconnecting, Reconcile, Unavailable }
private class FinanceSubscriptionUnavailable : Exception()

/** 이벤트는 재조회 신호다. 서버 행을 UI 목록에 직접 합치지 않는다. 수집 취소 시 채널도 해제한다. */
internal class FinanceRealtimeDataSource(private val client: SupabaseClient, private val sessions: SessionRepository) {
    fun observe(scope: FinanceScope.Shared): Flow<FinanceRealtimeSignal> = channelFlow {
        var backoff = 1_000L
        while (isActive) {
            if (sessions.ensureSession() is AppResult.Failure) {
                send(FinanceRealtimeSignal.Unavailable)
                delay(backoff); backoff = (backoff * 2).coerceAtMost(30_000)
                continue
            }
            val channel = client.channel("finance-${Uuid.random()}") { broadcast { replicationReady = true } }
            try {
                coroutineScope {
                    val changes = channel.postgresChangeFlow<PostgresAction>("public") {
                        table = "finance_workspaces"
                        filter("household_id", FilterOperator.EQ, scope.householdId)
                    }
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        changes.collect { send(FinanceRealtimeSignal.Changed) }
                    }
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        channel.status.collect {
                            if (it == RealtimeChannel.Status.SUBSCRIBED) {
                                send(FinanceRealtimeSignal.Ready)
                            } else send(FinanceRealtimeSignal.Reconnecting)
                        }
                    }
                    launch {
                        client.realtime.status.collect {
                            if (it != Realtime.Status.CONNECTED) send(FinanceRealtimeSignal.Reconnecting)
                        }
                    }
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        channel.systemFlow().collect {
                            if (it.status == "error") throw FinanceSubscriptionUnavailable()
                            if (it.status == "ok") send(FinanceRealtimeSignal.Ready)
                        }
                    }
                    withTimeout(20_000) { channel.subscribe(blockUntilSubscribed = true) }
                    backoff = 1_000
                    send(FinanceRealtimeSignal.Reconcile) // 구독 전에 조회한 스냅샷과 구독 사이의 틈도 복구한다.
                    launch {
                        while (isActive) {
                            delay(30_000)
                            val token = client.auth.currentAccessTokenOrNull()
                            if (sessions.ensureSession() is AppResult.Failure) throw FinanceSubscriptionUnavailable()
                            if (token != client.auth.currentAccessTokenOrNull()) send(FinanceRealtimeSignal.Reconcile)
                            if (channel.status.value != RealtimeChannel.Status.SUBSCRIBED ||
                                client.realtime.status.value != Realtime.Status.CONNECTED) throw FinanceSubscriptionUnavailable()
                        }
                    }
                    awaitCancellation()
                }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive() // 실제 화면 수집 취소는 재접속으로 바꾸지 않는다.
                when (error) {
                    is TimeoutCancellationException, is FinanceSubscriptionUnavailable,
                    is IOException, is HttpRequestException, is HttpRequestTimeoutException, is RestException ->
                        send(FinanceRealtimeSignal.Unavailable)
                    else -> throw error
                }
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(2_000) { client.realtime.removeChannel(channel) }
                }
            }
            delay(backoff); backoff = (backoff * 2).coerceAtMost(30_000)
        }
    }.buffer(Channel.BUFFERED)
}
