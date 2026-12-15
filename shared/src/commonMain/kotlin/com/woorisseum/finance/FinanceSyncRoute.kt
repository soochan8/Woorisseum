package com.woorisseum.finance

import androidx.compose.runtime.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.woorisseum.core.domain.transaction.finance.FinanceWorkspaceRepository
import kotlinx.coroutines.*
import org.koin.compose.koinInject

/** 앱 실행 경계에서 한 번만 조립한다. 화면 이동과 무관하게 전경 수명에 맞춰 구독한다. */
@Composable
internal fun FinanceSyncRoute(repository: FinanceWorkspaceRepository = koinInject()) {
    val model = viewModel { FinanceSyncViewModel(repository) }
    com.woorisseum.core.designsystem.lifecycle.NetworkRecoveryEffect(model) { model.refresh() }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(model, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.start()
            try { awaitCancellation() } finally { model.stop() }
        }
    }
}

/** 네트워크 작업 수명을 소유하며 화면에서 Repository를 직접 호출하지 않는다. */
internal class FinanceSyncViewModel(private val repository: FinanceWorkspaceRepository) : ViewModel() {
    private var job: Job? = null
    fun start() {
        if (job?.isActive == true) return
        val previous = job
        job = viewModelScope.launch { previous?.join(); repository.synchronize() }
    }
    private var refreshJob: Job? = null
    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch { repository.refresh() }
    }
    fun stop() { job?.cancel(); refreshJob?.cancel() }
}
