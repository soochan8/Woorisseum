package com.woorisseum.core.data.network

import com.woorisseum.core.data.auth.SupabaseConfig
import com.woorisseum.core.domain.network.*
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.selects.onTimeout
import kotlinx.io.IOException

internal interface NetworkLinkSource { fun observe(): Flow<Boolean> }

/** 전경에서 한 번만 관찰한다. 정상 때 15초, 복구 대기 때 3초 간격이며 쓰기 요청은 보내지 않는다. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultAppNetworkRepository(private val link: NetworkLinkSource, private val config: SupabaseConfig) : AppNetworkRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val monitoring = MutableStateFlow(false)
    private val manualChecks = MutableStateFlow(0L)
    private val checks = Channel<Unit>(Channel.CONFLATED)
    private val mutableStatus = MutableStateFlow(NetworkStatus.Checking)
    override val status = mutableStatus.asStateFlow()
    private val client = HttpClient {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 5000; connectTimeoutMillis = 5000; socketTimeoutMillis = 5000 }
    }

    init {
        scope.launch {
            combine(monitoring, manualChecks) { active, generation -> active to generation }.collectLatest { (active, _) ->
                if (!active) return@collectLatest
                mutableStatus.value = NetworkStatus.Checking
                link.observe().distinctUntilChanged().collectLatest { connected ->
                    if (!connected) {
                        delay(350) // Wi-Fi와 이동통신 전환의 짧은 틈은 화면 깜빡임으로 만들지 않는다.
                        mutableStatus.value = NetworkStatus.Disconnected
                        awaitCancellation()
                    }
                    var recovering = mutableStatus.value != NetworkStatus.Connected
                    while (currentCoroutineContext().isActive) {
                        if (recovering) mutableStatus.value = NetworkStatus.Checking
                        var reachable = probe()
                        if (reachable && recovering) {
                            delay(1000) // 한 번의 연결 이벤트로 바로 화면을 오가게 하지 않는다.
                            reachable = probe()
                        }
                        mutableStatus.value = if (reachable) NetworkStatus.Connected else NetworkStatus.Disconnected
                        recovering = !reachable
                        select<Unit> {
                            checks.onReceive { }
                            onTimeout(if (reachable) 15_000L else 3000L) { }
                        }
                    }
                }
            }
        }
    }
    override fun setMonitoring(active: Boolean) { monitoring.value = active }
    override fun requestCheck() { manualChecks.update { it + 1 } }
    override fun reportTransportFailure() { checks.trySend(Unit) }

    private suspend fun probe(): Boolean {
        if (!config.isConfigured) return true
        return try {
            // HTTP 상태가 401·5xx여도 서버까지 닿았으면 네트워크는 연결된 것이다.
            // 서버/인증 오류는 각 기능의 오류 처리에 남긴다. 인증 세션·개인정보는 전송하지 않는다.
            client.get(config.url.trimEnd('/') + "/auth/v1/health") { header("apikey", config.publishableKey) }
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: HttpRequestTimeoutException) { false }
        catch (_: IOException) { false }
    }
}
