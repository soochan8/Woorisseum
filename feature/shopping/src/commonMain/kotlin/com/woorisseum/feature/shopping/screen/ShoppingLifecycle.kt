package com.woorisseum.feature.shopping.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.woorisseum.feature.shopping.model.ShoppingListUiIntent
import com.woorisseum.feature.shopping.viewmodel.ShoppingListViewModel
import kotlin.uuid.Uuid

/** 같은 ViewModel을 쓰는 목록·분류 화면의 전환 순서와 무관하게 마지막 화면이 가려지면 구독을 멈춘다. */
@Composable
internal fun ObserveShoppingLifecycle(viewModel: ShoppingListViewModel, history: Boolean = false, showPresence: Boolean = !history) {
    com.woorisseum.core.designsystem.lifecycle.NetworkRecoveryEffect(viewModel) { viewModel.onIntent(ShoppingListUiIntent.Retry) }
    val lease = remember { Uuid.random().toString() }
    LifecycleResumeEffect(viewModel, history, showPresence) {
        viewModel.onIntent(ShoppingListUiIntent.ScreenVisible(lease, showPresence = showPresence))
        if (history) viewModel.onIntent(ShoppingListUiIntent.HistoryEntered(lease))
        onPauseOrDispose {
            if (history) viewModel.onIntent(ShoppingListUiIntent.HistoryExited(lease))
            viewModel.onIntent(ShoppingListUiIntent.ScreenHidden(lease))
        }
    }
}
