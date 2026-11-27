package com.woorisseum.core.data.shopping

import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.household.HouseholdRepository
import com.woorisseum.core.domain.shopping.*
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.realtime.*
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException
import kotlinx.serialization.json.*
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

private class PresenceDisconnected : Exception()
private data class PeerPresence(val ref: String, val participant: ShoppingParticipant, val seen: TimeSource.Monotonic.ValueTimeMark)

/** 채널은 공유 공간별 private topic이다. 프로필은 서버 명단으로 매핑하고 입력값은 송신하지 않는다. */
internal class SupabaseShoppingPresenceRepository(
    private val client: SupabaseClient?,
    private val sessions: SessionRepository,
    private val households: HouseholdRepository,
) : ShoppingPresenceRepository {
    override fun observe(scope: ShoppingScope.Shared, target: StateFlow<ShoppingEditingTarget?>): Flow<ShoppingPresence> = channelFlow {
        val client = client ?: run { send(ShoppingPresence(ShoppingPresenceConnection.Unavailable)); return@channelFlow }
        var backoff = 1_000L
        send(ShoppingPresence(ShoppingPresenceConnection.Connecting))
        while (isActive) {
            val session = sessions.ensureSession()
            val state = households.load()
            if (session !is AppResult.Success || state !is AppResult.Success) {
                send(ShoppingPresence(ShoppingPresenceConnection.Reconnecting))
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000)
                continue
            }
            val home = state.data.household
            if (!state.data.connected || home?.id != scope.householdId) {
                send(ShoppingPresence(ShoppingPresenceConnection.Unavailable)); return@channelFlow
            }
            val self = session.data.userId
            val roster = home.members.associateBy { it.userId }
            val channel = client.channel("shopping-presence:${scope.householdId}") {
                isPrivate = true
                presence { key = "$self:${Uuid.random()}" }
            }
            try {
                coroutineScope {
                    val peers = mutableMapOf<String, PeerPresence>()
                    val mutex = Mutex()
                    var connected = false
                    suspend fun publish() {
                        val people = if (connected) peers.values.groupBy { it.participant.profile.userId }
                            .values.map { sessions -> sessions.minBy { it.seen.elapsedNow() }.participant }
                            .sortedBy { it.profile.userId } else emptyList()
                        send(ShoppingPresence(if (connected) ShoppingPresenceConnection.Live else ShoppingPresenceConnection.Reconnecting, people))
                    }
                    // SDK는 같은 key의 갱신을 join+leave로 전달할 수 있다. 이전 ref의 leave가 새 상태를 지우지 않게 한다.
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        channel.presenceChangeFlow().collect { event -> mutex.withLock {
                            event.leaves.forEach { (key, value) -> if (peers[key]?.ref == value.presenceRef) peers.remove(key) }
                            event.joins.forEach { (key, value) ->
                                val userId = key.substringBefore(':')
                                val profile = roster[userId]?.takeIf { it.userId != self } ?: return@forEach
                                val item = (value.state["item_id"] as? JsonPrimitive)?.contentOrNull
                                val field = (value.state["field"] as? JsonPrimitive)?.contentOrNull
                                val validItem = item?.takeIf { runCatching { Uuid.parse(it) }.isSuccess }
                                val editing = validItem?.let { ShoppingEditingTarget(it, ShoppingEditingField.entries.find { f -> f.name == field }) }
                                peers[key] = PeerPresence(value.presenceRef, ShoppingParticipant(profile, editing), TimeSource.Monotonic.markNow())
                            }
                            publish()
                        } }
                    }
                    launch {
                        combine(channel.status, client.realtime.status) { channelState, socket ->
                            channelState == RealtimeChannel.Status.SUBSCRIBED && socket == Realtime.Status.CONNECTED
                        }.distinctUntilChanged().collect { ready -> mutex.withLock {
                            connected = ready
                            if (!ready) peers.clear()
                            publish()
                        } }
                    }
                    launch {
                        channel.systemFlow().collect { if (it.status == "error") throw PresenceDisconnected() }
                    }
                    withTimeout(20_000) { channel.subscribe(blockUntilSubscribed = true) }
                    backoff = 1_000
                    val heartbeat = flow { while (currentCoroutineContext().isActive) { emit(Unit); delay(15_000) } }
                    launch {
                        var sequence = 0L
                        // 순서대로 발행하여 이전 focus의 늦은 송신이 최신 위치를 덮어쓰지 않게 한다.
                        combine(target, channel.status, heartbeat) { activity, status, _ -> activity to status }
                            .collect { (activity, status) ->
                                if (status != RealtimeChannel.Status.SUBSCRIBED) return@collect
                                if (sessions.ensureSession() !is AppResult.Success) throw PresenceDisconnected()
                                if (channel.status.value != RealtimeChannel.Status.SUBSCRIBED) throw PresenceDisconnected()
                                channel.track(buildJsonObject {
                                    put("sequence", ++sequence) // 같은 위치의 heartbeat도 서버에서 새 상태로 취급한다.
                                    put("item_id", activity?.itemId?.let(::JsonPrimitive) ?: JsonNull)
                                    put("field", activity?.field?.name?.let(::JsonPrimitive) ?: JsonNull)
                                })
                            }
                    }
                    launch {
                        while (isActive) {
                            delay(5_000)
                            mutex.withLock {
                                peers.entries.removeAll { it.value.seen.elapsedNow().inWholeSeconds >= 45 }
                                publish()
                            }
                            if (channel.status.value != RealtimeChannel.Status.SUBSCRIBED || client.realtime.status.value != Realtime.Status.CONNECTED)
                                throw PresenceDisconnected()
                        }
                    }
                    awaitCancellation()
                }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                when (error) {
                    is TimeoutCancellationException, is PresenceDisconnected, is IOException,
                    is HttpRequestException, is HttpRequestTimeoutException, is RestException ->
                        send(ShoppingPresence(ShoppingPresenceConnection.Reconnecting))
                    else -> throw error
                }
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(2_000) {
                        if (channel.status.value == RealtimeChannel.Status.SUBSCRIBED) channel.untrack()
                        client.realtime.removeChannel(channel)
                    }
                }
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(30_000)
        }
    }.buffer(Channel.CONFLATED)
}
