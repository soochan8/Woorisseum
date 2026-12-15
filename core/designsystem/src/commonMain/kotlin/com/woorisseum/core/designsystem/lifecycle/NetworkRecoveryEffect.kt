package com.woorisseum.core.designsystem.lifecycle

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/** 앱이 복구한 세대만 전달한다. 데이터 조회·내비게이션 정책은 각 Route가 소유한다. */
val LocalNetworkRecovery = staticCompositionLocalOf { 0L }

@Composable
fun NetworkRecoveryEffect(key: Any, onRecovered: () -> Unit) {
    val generation = rememberUpdatedState(LocalNetworkRecovery.current)
    val callback = rememberUpdatedState(onRecovered)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var handled by remember(key) { mutableLongStateOf(generation.value) }
    LaunchedEffect(key, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { generation.value }.collect { value ->
                if (value > handled) { handled = value; callback.value() }
            }
        }
    }
}
