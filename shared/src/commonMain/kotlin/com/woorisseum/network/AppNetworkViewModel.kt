package com.woorisseum.network

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.network.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.koin.dsl.module
import org.koin.core.module.dsl.viewModel

internal data class AppNetworkUiState(val blocked: Boolean = false, val checking: Boolean = false, val recovery: Long = 0)
internal sealed interface AppNetworkIntent {
    data class Monitoring(val active: Boolean) : AppNetworkIntent
    data object Check : AppNetworkIntent
}
internal class AppNetworkViewModel(private val repository: AppNetworkRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(AppNetworkUiState())
    val state = mutableState.asStateFlow()
    private var disconnected = false
    init {
        viewModelScope.launch {
            repository.status.collect { status ->
                val recovered = disconnected && status == NetworkStatus.Connected
                if (status == NetworkStatus.Disconnected) disconnected = true
                if (status == NetworkStatus.Connected) disconnected = false
                mutableState.update { previous -> previous.copy(
                    blocked = when (status) { NetworkStatus.Checking -> previous.blocked; NetworkStatus.Connected -> false; NetworkStatus.Disconnected -> true },
                    checking = status == NetworkStatus.Checking,
                    recovery = previous.recovery + if (recovered) 1 else 0,
                ) }
            }
        }
    }
    fun onIntent(intent: AppNetworkIntent) = when (intent) {
        is AppNetworkIntent.Monitoring -> repository.setMonitoring(intent.active)
        AppNetworkIntent.Check -> repository.requestCheck()
    }
}
internal val appNetworkModule = module { viewModel { AppNetworkViewModel(get()) } }
